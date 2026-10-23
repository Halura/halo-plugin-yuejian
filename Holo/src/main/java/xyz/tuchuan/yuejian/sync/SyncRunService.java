package xyz.tuchuan.yuejian.sync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.SyncRunRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 同步作业生命周期（§5.3：{@code POST O/sync-runs} 立即 202 + runId）。
 *
 * <p>规则：
 * <ul>
 *   <li>同一运行请求（LIBRARY 全局、BOOK 按 entryId+组件集合）重复提交 → <strong>返回同一个 runId</strong>，
 *       不产生第二个作业；</li>
 *   <li>不同作业正在运行 → 409 {@code SYNC_BUSY}；</li>
 *   <li>作业在后台执行，结束（无论成功失败）都要写终态并<strong>释放互斥锁</strong>；</li>
 *   <li>只保留最近 {@link YuejianConstants#SYNC_RUN_KEEP} 个作业记录。</li>
 * </ul>
 */
@Component
public class SyncRunService {

    private static final Logger log = LoggerFactory.getLogger(SyncRunService.class);

    /** LIBRARY 作业的请求键（与触发器无关，所以定时与手动不会互相插队）。 */
    public static final String REQUEST_KEY_LIBRARY = "LIBRARY";

    private final SyncRunRepository runs;
    private final SyncMutex mutex;
    private final SafeMode safeMode;

    /** 在途作业的订阅句柄，供插件停用时取消；作业终止（含取消）后自行移除。 */
    private final Map<String, Disposable> inFlight = new ConcurrentHashMap<>();
    private final LibrarySyncService librarySync;
    private final BookSyncService bookSync;
    private final Clock clock;
    private final Scheduler worker = Schedulers.boundedElastic();

    public SyncRunService(SyncRunRepository runs, SyncMutex mutex, SafeMode safeMode,
        LibrarySyncService librarySync, BookSyncService bookSync, Clock clock) {
        this.runs = runs;
        this.mutex = mutex;
        this.safeMode = safeMode;
        this.librarySync = librarySync;
        this.bookSync = bookSync;
        this.clock = clock;
    }

    /** 一次同步请求（端点入参 → 请求对象）。 */
    public record Request(String kind, String entryId, List<String> components, String trigger) {

        public static Request library(String trigger) {
            return new Request(YuejianSyncRun.RUN_KIND_LIBRARY, null, null, trigger);
        }

        public static Request book(String entryId, List<String> components, String trigger) {
            return new Request(YuejianSyncRun.RUN_KIND_BOOK, entryId, components, trigger);
        }

        public String requestKey() {
            if (YuejianSyncRun.RUN_KIND_BOOK.equals(kind)) {
                List<String> sorted = new ArrayList<>(components == null ? List.of() : components);
                sorted.sort(String::compareTo);
                return "BOOK:" + entryId + ":" + String.join(",", sorted);
            }
            return REQUEST_KEY_LIBRARY;
        }
    }

    /** 提交结果：{@code created=false} 表示复用了正在运行的同一作业。 */
    public record Handle(String runId, boolean created) {
    }

    public Mono<Handle> start(Request request) {
        return Mono.defer(() -> {
            if (safeMode.enabled()) {
                // 安全模式：连作业记录都不建，直接 503 —— 需要出站的操作一律 fail-closed（§10.3）。
                return Mono.error(YuejianApiException.safeMode(
                    "安全模式已开启：同步与所有出站请求被暂停"));
            }
            String problem = validate(request);
            if (problem != null) {
                return Mono.error(YuejianApiException.validationFailed(problem));
            }
            String runId = newRunId();
            SyncMutex.Decision decision = mutex.tryAcquire(request.requestKey(), runId);
            if (!decision.acquired()) {
                if (decision.sameRequest()) {
                    return Mono.just(new Handle(decision.activeRunId(), false));
                }
                return Mono.error(YuejianApiException.syncBusy(
                    "已有同步作业正在运行：" + decision.activeRunId()));
            }
            return createRun(request, runId)
                .doOnNext(run -> executeAsync(request, runId))
                .map(run -> new Handle(runId, true))
                .onErrorResume(throwable -> {
                    mutex.release(runId);
                    return Mono.error(throwable);
                });
        });
    }

    public Mono<YuejianSyncRun> find(String runId) {
        return runs.fetch(runId);
    }

    public boolean busy() {
        return mutex.activeRunId().isPresent();
    }

    private static String validate(Request request) {
        if (request == null) {
            return "缺少同步请求";
        }
        if (YuejianSyncRun.RUN_KIND_BOOK.equals(request.kind())) {
            if (request.entryId() == null || request.entryId().isBlank()) {
                return "单书同步必须提供 entryId";
            }
            if (request.components() == null || request.components().isEmpty()) {
                return "单书同步必须提供非空 components（DETAIL/PROGRESS/ANNOTATIONS）";
            }
            for (String component : request.components()) {
                if (!SyncComponent.isBookAllowed(component)) {
                    return "单书同步不支持组件：" + component + "（只允许 DETAIL/PROGRESS/ANNOTATIONS）";
                }
            }
            return null;
        }
        if (!YuejianSyncRun.RUN_KIND_LIBRARY.equals(request.kind())) {
            return "不支持的同步类型：" + request.kind() + "（只允许 LIBRARY 或 BOOK）";
        }
        return null;
    }

    private Mono<YuejianSyncRun> createRun(Request request, String runId) {
        YuejianSyncRun run = new YuejianSyncRun();
        Metadata metadata = new Metadata();
        metadata.setName(runId);
        run.setMetadata(metadata);
        YuejianSyncRun.YuejianSyncRunSpec spec = new YuejianSyncRun.YuejianSyncRunSpec();
        spec.setKind(request.kind());
        spec.setEntryId(request.entryId());
        spec.setTrigger(request.trigger() == null ? YuejianSyncRun.TRIGGER_MANUAL : request.trigger());
        spec.setState(YuejianSyncRun.STATE_QUEUED);
        spec.setStartedAt(clock.instant());
        List<YuejianSyncRun.Component> components = new ArrayList<>();
        for (String name : requestedComponents(request)) {
            YuejianSyncRun.Component component = new YuejianSyncRun.Component();
            component.setName(name);
            components.add(component);
        }
        spec.setComponents(components);
        run.setSpec(spec);
        return runs.create(run);
    }

    private static List<String> requestedComponents(Request request) {
        if (YuejianSyncRun.RUN_KIND_BOOK.equals(request.kind())) {
            return List.copyOf(request.components());
        }
        return SyncComponent.LIBRARY_ORDER;
    }

    private void executeAsync(Request request, String runId) {
        Mono<RunResult> work = YuejianSyncRun.RUN_KIND_BOOK.equals(request.kind())
            ? bookSync.sync(request.entryId(), request.components(), runId, clock.instant())
            : librarySync.run(runId, clock.instant());
        Disposable subscription = work.subscribeOn(worker)
            .onErrorResume(throwable -> Mono.just(RunResult.of(
                List.of(ComponentOutcome.skipped("RUN",
                    "作业异常终止：" + ComponentOutcome.describe(throwable))), null)))
            .flatMap(result -> finish(runId, result))
            .doFinally(signal -> {
                inFlight.remove(runId);
                mutex.release(runId);
            })
            .subscribe(ignored -> {
            }, throwable -> log.error("同步作业 {} 收尾失败", runId, throwable));
        inFlight.put(runId, subscription);
        // 若作业在被登记之前就已同步终止，doFinally 已经移除过 key，这里补一次避免残留死句柄
        if (subscription.isDisposed()) {
            inFlight.remove(runId);
        }
    }

    /**
     * 取消所有在途作业并释放互斥（插件停用路径，DEC-006）。
     *
     * <p>只取消订阅与放锁，<strong>不写任何作业终态</strong>：遗留的 QUEUED/RUNNING 记录由下次启动的
     * {@code SyncRunRepository.markUnfinishedInterrupted()} 收敛成 INTERRUPTED。
     * 这样"停用"是纯清理动作，不产生数据写入，也就无从破坏业务记录。
     */
    public void cancelInFlight() {
        int cancelled = inFlight.size();
        if (cancelled > 0) {
            log.info("停用插件：取消 {} 个在途同步作业", cancelled);
            inFlight.values().forEach(Disposable::dispose);
            inFlight.clear();
        }
        // 兜底放锁：在途作业被取消时可能来不及走 doFinally，不放锁会让重新启用后的同步永远 409
        mutex.releaseAll();
    }

    private Mono<Void> finish(String runId, RunResult result) {
        // 写前读（T3）：结束作业是 update，墓碑也要能读到（写侧保护见 T4）。
        return runs.fetchIncludingDeleted(runId)
            .flatMap(run -> {
                if (run.getSpec() == null) {
                    return Mono.error(new IllegalStateException("作业缺少 spec：" + runId));
                }
                run.getSpec().setState(result.state());
                run.getSpec().setFinishedAt(clock.instant());
                run.getSpec().setComponents(result.toComponents());
                run.getSpec().setMessage(result.message());
                return runs.update(run);
            })
            .then(prune())
            .then();
    }

    private Mono<Void> prune() {
        return runs.listRecent(YuejianConstants.SYNC_RUN_KEEP + 5)
            .skip(YuejianConstants.SYNC_RUN_KEEP)
            .concatMap(runs::delete)
            .then();
    }

    private static String newRunId() {
        return "r-" + UUID.randomUUID().toString().replace("-", "");
    }
}
