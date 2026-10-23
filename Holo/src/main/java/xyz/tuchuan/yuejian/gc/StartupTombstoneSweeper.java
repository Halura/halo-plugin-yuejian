package xyz.tuchuan.yuejian.gc;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.extension.Extension;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.ModelSchemes;
import xyz.tuchuan.yuejian.repository.TombstoneAwareWriter;

/**
 * 插件启动后的一次性墓碑清扫（FOLLOWUP_PLAN T4.5）。
 *
 * <p>为什么需要它（T2 运行态结论）：Halo 的重启补扫（{@code GcSynchronizer} 监听
 * {@code SchemeAddedEvent}）确实执行了，但它的 {@code listDeleted} 走索引查询，而同一事件上
 * 负责装载索引的 {@code DefaultIndicesInitializer} 比它晚 2 毫秒才开始工作——补扫那一刻索引是空的，
 * 于是返回 0 条、墓碑永远不进 GC 队列，索引建好后也没有第二次补扫。结果就是"每次重启都清不掉"。
 *
 * <p>本清扫在启动后延迟 {@link #STARTUP_DELAY} 再跑（给 scheme 注册与索引装载留时间），
 * 只处理本插件 7 个 GVK 里<b>{@code deletionTimestamp} 非空且 {@code finalizers} 为空</b>的对象，
 * 动作是 T4 助手的 nudge（只加 {@code gc-probe} 令牌，删除标记原样保留）+ 同一套复活防御。
 *
 * <p>硬约束：
 * <ul>
 *   <li>不阻塞启动：整个流程异步执行，异常只记日志；</li>
 *   <li>只碰墓碑：存活对象、带 finalizer 的对象一律不动；</li>
 *   <li>每次启动最多处理 {@link #MAX_PER_START} 个，超出留待下次并打 WARN；</li>
 *   <li>检测到复活 → 立即熔断，剩余对象全部跳过并打 ERROR；版本冲突视为 GC 处理中，跳过不重试；</li>
 *   <li>不新增设置项。</li>
 * </ul>
 */
@Component
public class StartupTombstoneSweeper {

    /** 启动后延迟：T2 实测 scheme 注册 + 索引装载在启动后 1 秒内完成，这里留足余量。 */
    public static final Duration STARTUP_DELAY = Duration.ofSeconds(30);

    /** 每次启动最多处理的墓碑数。 */
    public static final int MAX_PER_START = 500;

    private static final Logger log = LoggerFactory.getLogger(StartupTombstoneSweeper.class);

    private final ReactiveExtensionClient client;
    private final TombstoneAwareWriter writer;

    public StartupTombstoneSweeper(ReactiveExtensionClient client, TombstoneAwareWriter writer) {
        this.client = client;
        this.writer = writer;
    }

    /** 启动后异步调度一次清扫；立即返回，不阻塞插件启动。 */
    public void scheduleAfterStartup() {
        Mono.delay(STARTUP_DELAY)
            .then(sweep())
            .subscribeOn(Schedulers.boundedElastic())
            .subscribe(
                summary -> {
                    // 汇总日志已在 sweep() 里输出
                },
                error -> log.error("阅间启动清扫执行失败（不影响插件运行）", error));
    }

    /** 执行一次清扫并输出汇总；返回汇总供测试断言。 */
    public Mono<Summary> sweep() {
        Summary summary = new Summary();
        return sweepTypes(ModelSchemes.MODELS, summary)
            .then(Mono.fromSupplier(() -> {
                if (!summary.aborted) {
                    log.info("阅间启动清扫完成：扫描={} nudge={} 跳过={} 失败={} 复活后重删={}{}",
                        summary.scanned, summary.nudged, summary.skipped, summary.failed,
                        summary.revivedRedelivered,
                        summary.truncated ? "（已达上限 " + MAX_PER_START + "，剩余留待下次启动）" : "");
                }
                return summary;
            }));
    }

    private Mono<Void> sweepTypes(List<Class<? extends Extension>> types, Summary summary) {
        return Flux.fromIterable(types)
            .concatMap(type -> sweepType(type, summary))
            .then();
    }

    private <E extends Extension> Mono<Void> sweepType(Class<E> type, Summary summary) {
        return client.listAll(type, ListOptions.builder().build(), Sort.unsorted())
            .concatMap(entity -> sweepOne(type, entity, summary))
            .then();
    }

    private <E extends Extension> Mono<Void> sweepOne(Class<E> type, E entity, Summary summary) {
        summary.scanned++;
        if (summary.aborted) {
            summary.skipped++;
            return Mono.empty();
        }
        if (!isSweepable(entity)) {
            if (entity.getMetadata() != null && entity.getMetadata().getDeletionTimestamp() != null) {
                summary.skipped++;   // 墓碑但带 finalizer：别的组件在处理，跳过
            }
            return Mono.empty();
        }
        if (summary.nudged >= MAX_PER_START) {
            summary.truncated = true;
            summary.skipped++;
            return Mono.empty();
        }
        String name = entity.getMetadata().getName();
        return writer.nudge(type, name, entity)
            .doOnNext(outcome -> {
                switch (outcome) {
                    case NUDGED -> summary.nudged++;
                    case GONE -> summary.nudged++;
                    case REVIVED_REDELETED -> {
                        summary.revivedRedelivered++;
                        summary.aborted = true;
                        log.error("启动清扫检测到复活并已重删，立即熔断本次清扫：{} name={}",
                            type.getSimpleName(), name);
                    }
                    case NEW_OBJECT -> {
                        summary.skipped++;
                        log.warn("启动清扫遇到不带本次令牌的同名新对象，跳过且不删除：{} name={}",
                            type.getSimpleName(), name);
                    }
                    case CONFLICT -> {
                        summary.skipped++;
                        log.warn("启动清扫遇到版本冲突（视为 GC 正在处理，跳过）：{} name={}",
                            type.getSimpleName(), name);
                    }
                    case DISABLED -> {
                        summary.skipped++;
                        summary.aborted = true;
                    }
                    case FAILED -> {
                        summary.failed++;
                        log.warn("启动清扫 nudge 失败（已跳过）：{} name={}", type.getSimpleName(),
                            name);
                    }
                }
            })
            .then();
    }

    /** 只处理「墓碑 + 无 finalizer」的对象。 */
    static boolean isSweepable(Extension entity) {
        if (entity == null || entity.getMetadata() == null) {
            return false;
        }
        if (entity.getMetadata().getDeletionTimestamp() == null) {
            return false;
        }
        var finalizers = entity.getMetadata().getFinalizers();
        return finalizers == null || finalizers.isEmpty();
    }

    /** 一次清扫的计数（日志与测试共用）。 */
    public static final class Summary {
        int scanned;
        int nudged;
        int skipped;
        int failed;
        int revivedRedelivered;
        boolean truncated;
        boolean aborted;

        public int scanned() {
            return scanned;
        }

        public int nudged() {
            return nudged;
        }

        public int skipped() {
            return skipped;
        }

        public int failed() {
            return failed;
        }

        public int revivedRedelivered() {
            return revivedRedelivered;
        }

        public boolean truncated() {
            return truncated;
        }

        public boolean aborted() {
            return aborted;
        }

        @Override
        public String toString() {
            return "Summary{scanned=" + scanned + ", nudged=" + nudged + ", skipped=" + skipped
                + ", failed=" + failed + ", revived=" + revivedRedelivered
                + ", truncated=" + truncated + ", aborted=" + aborted + '}';
        }
    }
}
