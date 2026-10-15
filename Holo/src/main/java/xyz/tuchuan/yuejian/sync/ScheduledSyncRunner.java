package xyz.tuchuan.yuejian.sync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.StateRepository;

/**
 * 定时同步调度器（DEVELOPMENT_PLAN.md T04 交付物「定时同步」）。
 *
 * <p>独立长循环，不与 {@link SyncRunService#start} 共享执行器：
 * <ul>
 *   <li>每 {@link #TICK} 自查一次「是否到点」；到点后经 {@link SyncRunService#start} 正常排队
 *       ——SCHEDULED 与 MANUAL 请求键相同，天然共享互斥与审计，不另开执行通道；</li>
 *   <li>门禁缺一不可：开关开启 && 已有成功过书架同步（lastSuccessfulShelfAt 非空，即主人手动
 *       同步至少完整成功过一次）&& 当前时间 ≥ 上次成功 + 间隔；</li>
 *   <li>忙时不报错：与进行中同键作业复用（created=false）；与手动作业互斥则本轮静默跳过；</li>
 *   <li>启动失败冷却 {@link #COOLDOWN}，避免每分钟空转重试燃烧上游配额；</li>
 *   <li>循环生命周期可由外部显式控制：{@code afterPropertiesSet}/{@code destroy} 之外还提供
 *       {@link #start()}/{@link #stop()}，由 {@code SyncRuntime} 在插件启停时调用（二者都幂等）；</li>
 *   <li>安全模式下一律不开工（{@code tick()} 直接返回 false），保证停用/演练期间出站请求数为 0。</li>
 * </ul>
 */
@Component
public class ScheduledSyncRunner implements InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ScheduledSyncRunner.class);

    /** 自查间隔：到点判定精度，非上游调用频率（上游调用严格受门禁约束）。 */
    static final Duration TICK = Duration.ofSeconds(60);

    /** 失败冷却：一次启动失败后的静默期。 */
    static final Duration COOLDOWN = Duration.ofMinutes(30);

    private final SafeMode safeMode;
    private final YuejianConfigService config;
    private final StateRepository states;
    private final SyncRunService syncRuns;
    private final Clock clock;
    private final Scheduler scheduler;

    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicReference<Disposable> loop = new AtomicReference<>();
    private final AtomicReference<Instant> cooldownUntil = new AtomicReference<>();

    @Autowired
    public ScheduledSyncRunner(SafeMode safeMode, YuejianConfigService config,
        StateRepository states, SyncRunService syncRuns, Clock clock) {
        this(safeMode, config, states, syncRuns, clock, Schedulers.boundedElastic());
    }

    /** 测试构造器：可注入 fake scheduler 与固定时钟。 */
    ScheduledSyncRunner(SafeMode safeMode, YuejianConfigService config,
        StateRepository states, SyncRunService syncRuns, Clock clock, Scheduler scheduler) {
        this.safeMode = safeMode;
        this.config = config;
        this.states = states;
        this.syncRuns = syncRuns;
        this.clock = clock;
        this.scheduler = scheduler;
    }

    @Override
    public void afterPropertiesSet() {
        start();
    }

    /**
     * 启动自查循环（幂等）。
     *
     * <p>由 {@code YuejianPlugin.start()} 经 {@code SyncRuntime} 显式调用：
     * 插件"停用→启用"时上下文不一定会被销毁重建，所以循环必须能停也能再开。
     */
    public void start() {
        if (running.compareAndSet(false, true)) {
            loop.set(Flux.interval(TICK, TICK, scheduler)
                .concatMap(ignored -> tick())
                .subscribe(ignored -> { },
                    ex -> log.warn("定时同步循环异常终止：{}", ex.toString())));
            log.info("定时同步调度器已启动（自查间隔 {}）", TICK);
        }
    }

    /** 停止自查循环（幂等）；只取消订阅，不动任何业务数据。 */
    public void stop() {
        running.set(false);
        Disposable disposable = loop.getAndSet(null);
        if (disposable != null && !disposable.isDisposed()) {
            disposable.dispose();
            log.info("定时同步调度器已停止");
        }
    }

    /** 单次「是否到点」判定与启动；测试直接调用以避免等待真实间隔。 */
    public Mono<Boolean> tick() {
        if (safeMode.enabled()) {
            // 安全模式：连"是否到点"都不判，直接不开工——出站请求数必须为 0（§10.3）。
            return Mono.just(false);
        }
        if (cooldownUntil.get() != null && !Instant.now(clock).isBefore(cooldownUntil.get())) {
            cooldownUntil.set(null);
        }
        if (cooldownUntil.get() != null) {
            return Mono.just(false);
        }
        return config.load()
            .flatMap(settings -> {
                if (!Boolean.TRUE.equals(settings.getSyncEnabled())) {
                    return Mono.just(false);
                }
                return states.fetch().flatMap(state -> {
                    Instant last = state.getSpec() != null
                        ? state.getSpec().getLastSuccessfulShelfAt() : null;
                    if (last == null) {
                        // 门禁：主人手动同步完整成功过之前绝不自动同步（§4.5 自动同步前置条件）。
                        return Mono.just(false);
                    }
                    Duration interval = Duration.ofHours(settings.getSyncIntervalHours());
                    if (Instant.now(clock).isBefore(last.plus(interval))) {
                        return Mono.just(false);
                    }
                    return syncRuns.start(SyncRunService.Request.library(
                            YuejianSyncRun.TRIGGER_SCHEDULED))
                        .map(SyncRunService.Handle::created)
                        .onErrorResume(ex -> {
                            log.warn("定时同步启动失败（冷却 {} 分钟）：{}", COOLDOWN.toMinutes(),
                                ex.toString());
                            cooldownUntil.set(Instant.now(clock).plus(COOLDOWN));
                            return Mono.just(false);
                        });
                });
            })
            .onErrorResume(ex -> {
                log.warn("定时同步自检失败：{}", ex.toString());
                return Mono.just(false);
            })
            .defaultIfEmpty(false);
    }

    /** 是否处于失败冷却期（测试断言用）。 */
    boolean coolingDown() {
        return cooldownUntil.get() != null;
    }

    @Override
    public void destroy() {
        stop();
    }
}
