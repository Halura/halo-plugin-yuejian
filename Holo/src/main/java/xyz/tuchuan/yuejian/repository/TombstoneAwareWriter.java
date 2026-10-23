package xyz.tuchuan.yuejian.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Extension;
import run.halo.app.extension.MetadataOperator;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.Retries;

/**
 * 稳定 name 写路径的统一写入助手（FOLLOWUP_PLAN T4）。
 *
 * <p>背景：7 个模型里 6 个用稳定 name（同周期/同来源重建会复用同一个 name）。Halo 的删除是软删除，
 * 墓碑在 GC 物理删除前仍占着那个 name：直接 {@code create} 撞 409，直接 {@code update} 会把
 * 业务数据写到墓碑上（T3 之前的口径）。本助手把"先判状态再写"收敛到一处：
 *
 * <table>
 *   <tr><th>原始读取结果</th><th>行为</th></tr>
 *   <tr><td>存活对象</td><td>交给调用方的 updater（原行为不变）</td></tr>
 *   <tr><td>不存在</td><td>create；撞 409 就重读再判，最多 {@link #CREATE_ATTEMPTS} 次</td></tr>
 *   <tr><td>墓碑</td><td>nudge 一次（只加 {@value #GC_PROBE_ANNOTATION}）→ 短轮询；消失就 create；
 *       到上限按 {@link Policy} 返回 {@link Result.Skipped}，由调用方决定报错文案</td></tr>
 * </table>
 *
 * <p><strong>复活防御</strong>（T2 E3 判定「nudge 能触发 GC」）：判据是令牌，不依赖 creationTimestamp。
 * 无 {@code deletionTimestamp} 且带本次令牌 = 同一对象复活 → 立即再 DELETE、打 WARN 并熔断 nudge；
 * 无 {@code deletionTimestamp} 也不带本次令牌 = 之后新建的同名对象，**不得删除**，按存活对象处理。
 *
 * <p>任何情况下都不会把业务字段写到墓碑上：对墓碑只做 annotation 级的 nudge。
 */
@Component
public class TombstoneAwareWriter {

    /** nudge 令牌所在的 annotation 键（与 T2 运行时探针一致）。 */
    public static final String GC_PROBE_ANNOTATION = "yuejian.tuchuan.xyz/gc-probe";

    /** 不存在 → create 撞 409 后的重读重试上限。 */
    public static final int CREATE_ATTEMPTS = 3;

    private static final Logger log = LoggerFactory.getLogger(TombstoneAwareWriter.class);

    private final ReactiveExtensionClient client;

    /** 进程内熔断开关：一旦观察到复活就关掉 nudge，后续只轮询/跳过。 */
    private final AtomicBoolean nudgeEnabled = new AtomicBoolean(true);

    public TombstoneAwareWriter(ReactiveExtensionClient client) {
        this.client = client;
    }

    /**
     * 等待策略（重试参数集中定义）。
     *
     * @param label        日志用标签（背景任务 / 笔记保存 / 备份导入…）
     * @param pollInterval 轮询间隔
     * @param maxWait      总等待上限
     */
    public record Policy(String label, Duration pollInterval, Duration maxWait) {

        /** 后台写路径：按 T2 实测 GC 耗时（≈1.1s）留足余量，1 秒 × 10 次。 */
        public static final Policy BACKGROUND =
            new Policy("background", Duration.ofSeconds(1), Duration.ofSeconds(10));

        /** 主人交互保存：总计不超过 3 秒，避免请求长时间挂起。 */
        public static final Policy NOTE_SAVE =
            new Policy("note-save", Duration.ofMillis(250), Duration.ofSeconds(3));

        public Policy {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(pollInterval, "pollInterval");
            Objects.requireNonNull(maxWait, "maxWait");
        }

        int maxPolls() {
            long count = maxWait.toMillis() / Math.max(1L, pollInterval.toMillis());
            return (int) Math.max(1L, count);
        }
    }

    /** 写入结果：要么真写了（返回对象），要么按策略跳过（调用方给文案/计数）。 */
    public sealed interface Result<E extends Extension> {

        static <E extends Extension> Result<E> written(E entity) {
            return new Written<>(entity);
        }

        static <E extends Extension> Result<E> skipped(String name, String reason) {
            return new Skipped<>(name, reason);
        }

        record Written<E extends Extension>(E entity) implements Result<E> {
        }

        record Skipped<E extends Extension>(String name, String reason) implements Result<E> {
        }

        default boolean isSkipped() {
            return this instanceof Skipped;
        }
    }

    /**
     * 按"存活 / 不存在 / 墓碑"三种状态执行一次写入。
     *
     * @param updater 存活对象上的写操作（调用方自己的字段合并 + client.update）
     * @param factory 不存在时构造新对象（只设 name 与 spec，不复制旧对象的 annotation）
     */
    public <E extends Extension> Mono<Result<E>> upsert(Class<E> type, String name,
        Function<E, Mono<E>> updater, Supplier<E> factory, Policy policy) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(updater, "updater");
        Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(policy, "policy");
        return rawFetch(type, name).flatMap(existing -> {
            if (existing.isEmpty()) {
                return create(type, name, updater, factory, policy, CREATE_ATTEMPTS);
            }
            E entity = existing.get();
            if (ExtensionLiveness.isLive(entity)) {
                return updater.apply(entity).map(Result::written);
            }
            return onTombstone(type, name, entity, updater, factory, policy);
        });
    }

    /** 单次 nudge 的结果（启动清扫与写路径共用同一套判定）。 */
    public enum NudgeOutcome {
        /** 已 nudge，对象仍是墓碑（GC 还没处理）。 */
        NUDGED,
        /** nudge 后对象已消失（404）。 */
        GONE,
        /** 带本次令牌复活，已重新 DELETE 并熔断 nudge。 */
        REVIVED_REDELETED,
        /** 不带令牌的同名新对象，不是复活（未删除）。 */
        NEW_OBJECT,
        /** nudge 因并发冲突失败（视为 GC 正在处理，跳过不重试）。 */
        CONFLICT,
        /** nudge 因其它异常失败。 */
        FAILED,
        /** nudge 已被熔断，未尝试。 */
        DISABLED
    }

    /**
     * 只做 nudge + 复活防御，不写业务字段（启动清扫用）。
     *
     * <p>判定与 {@link #upsert} 里墓碑分支完全一致：只加 {@value #GC_PROBE_ANNOTATION} annotation，
     * {@code deletionTimestamp} / {@code version} / {@code finalizers} 原样保留。
     */
    public <E extends Extension> Mono<NudgeOutcome> nudge(Class<E> type, String name, E tombstone) {
        if (!nudgeEnabled.get()) {
            return Mono.just(NudgeOutcome.DISABLED);
        }
        String token = UUID.randomUUID().toString();
        E probe = withProbe(tombstone, token);
        return client.update(probe)
            .then(rawFetch(type, name))
            .map(now -> {
                if (now.isEmpty()) {
                    return NudgeOutcome.GONE;
                }
                E entity = now.get();
                if (entity.getMetadata().getDeletionTimestamp() != null) {
                    return NudgeOutcome.NUDGED;
                }
                if (token.equals(probeTokenOf(entity))) {
                    return NudgeOutcome.REVIVED_REDELETED;
                }
                return NudgeOutcome.NEW_OBJECT;
            })
            .flatMap(outcome -> outcome == NudgeOutcome.REVIVED_REDELETED
                ? reDeleteRevived(type, name, tombstone)
                    .thenReturn(NudgeOutcome.REVIVED_REDELETED)
                    .onErrorResume(error -> {
                        log.error("复活对象再 DELETE 失败，按墓碑处理：{} name={} 原因={}",
                            type.getSimpleName(), name, error.getClass().getSimpleName());
                        return Mono.just(NudgeOutcome.FAILED);
                    })
                : Mono.just(outcome))
            .onErrorResume(Retries::isConflict, error -> Mono.just(NudgeOutcome.CONFLICT))
            .onErrorResume(error -> {
                log.warn("nudge 失败：{} name={} 原因={}", type.getSimpleName(), name,
                    error.getClass().getSimpleName());
                return Mono.just(NudgeOutcome.FAILED);
            });
    }

    /** nudge 是否仍启用（复活一次后本进程内关闭）。 */
    public boolean nudgeEnabled() {
        return nudgeEnabled.get();
    }

    // ---------------------------------------------------------------- 墓碑

    private <E extends Extension> Mono<Result<E>> onTombstone(Class<E> type, String name,
        E tombstone, Function<E, Mono<E>> updater, Supplier<E> factory, Policy policy) {
        if (!nudgeEnabled.get()) {
            return awaitWritable(type, name, updater, factory, policy, tombstone, true);
        }
        String token = UUID.randomUUID().toString();
        E probe = withProbe(tombstone, token);
        log.info("写入前发现墓碑，先 nudge 一次：{} type={} name={} deletionTimestamp={}", policy.label(),
            type.getSimpleName(), name, tombstone.getMetadata().getDeletionTimestamp());
        return client.update(probe)
            .onErrorResume(error -> {
                log.warn("nudge 失败，按墓碑处理：{} name={} 原因={}", type.getSimpleName(), name,
                    error.getClass().getSimpleName());
                return Mono.empty();
            })
            .then(rawFetch(type, name))
            .flatMap(now -> afterNudge(type, name, token, tombstone, now, updater, factory, policy));
    }

    private <E extends Extension> Mono<Result<E>> afterNudge(Class<E> type, String name, String token,
        E before, Optional<E> now, Function<E, Mono<E>> updater, Supplier<E> factory, Policy policy) {
        if (now.isEmpty()) {
            // 404：GC 已经物理删除，name 空出来了
            return create(type, name, updater, factory, policy, CREATE_ATTEMPTS);
        }
        E entity = now.get();
        Instant deletionTimestamp = entity.getMetadata().getDeletionTimestamp();
        if (deletionTimestamp != null) {
            // 仍是墓碑：nudge 没能立刻触发 GC，进入短轮询
            return awaitWritable(type, name, updater, factory, policy, entity, false);
        }
        if (token.equals(probeTokenOf(entity))) {
            return onRevived(type, name, before, entity);
        }
        // 不带本次令牌 → 是之后新建的同名对象，不是复活；不得删除，按存活对象处理
        log.info("nudge 后读到同名新建对象（不带本次令牌），按存活对象写入、不删除：{} name={}",
            type.getSimpleName(), name);
        return updater.apply(entity).map(Result::written);
    }

    /** 复活处置：熔断 nudge、打 WARN（含前后摘要）、再 DELETE 一次。 */
    private <E extends Extension> Mono<Void> reDeleteRevived(Class<E> type, String name, E before) {
        nudgeEnabled.set(false);
        log.warn("nudge 触发复活，已熔断 nudge：{} name={} before={}（复核发现 deletionTimestamp 被清空）",
            type.getSimpleName(), name, summary(before));
        // 用最新读到的对象做 DELETE（旧引用可能版本已过期）
        return rawFetch(type, name)
            .flatMap(now -> now.<Mono<Void>>map(entity -> client.delete(entity).then())
                .orElseGet(Mono::empty));
    }

    private <E extends Extension> Mono<Result<E>> onRevived(Class<E> type, String name, E before,
        E revived) {
        nudgeEnabled.set(false);
        log.warn("nudge 触发复活，已熔断 nudge：{} name={} before={} after={}", type.getSimpleName(),
            name, summary(before), summary(revived));
        return client.delete(revived)
            .doOnNext(deleted -> log.warn("已对复活对象再次 DELETE：{} name={}", type.getSimpleName(), name))
            .then(Mono.<Result<E>>just(Result.skipped(name, "nudge 触发复活，已重新 DELETE 并熔断 nudge")))
            .onErrorResume(error -> {
                log.error("复活对象再 DELETE 失败，按墓碑处理：{} name={} 原因={}",
                    type.getSimpleName(), name, error.getClass().getSimpleName());
                return Mono.just(Result.skipped(name, "复活对象再 DELETE 失败，按墓碑处理"));
            });
    }

    /** 短轮询：等墓碑消失（或变成存活对象）再写；到上限返回 Skipped。 */
    private <E extends Extension> Mono<Result<E>> awaitWritable(Class<E> type, String name,
        Function<E, Mono<E>> updater, Supplier<E> factory, Policy policy, E tombstone,
        boolean nudgeSkipped) {
        return pollForWritable(type, name, policy, policy.maxPolls())
            .flatMap(now -> {
                if (now.isEmpty()) {
                    return create(type, name, updater, factory, policy, CREATE_ATTEMPTS);
                }
                E entity = now.get();
                if (ExtensionLiveness.isLive(entity)) {
                    return updater.apply(entity).map(Result::written);
                }
                String reason = (nudgeSkipped ? "nudge 已熔断，" : "") + "等待上限内墓碑未消失";
                log.warn("写入跳过（墓碑未消失）：{} type={} name={} deletionTimestamp={} 等待={}",
                    policy.label(), type.getSimpleName(), name,
                    entity.getMetadata().getDeletionTimestamp(), policy.maxWait());
                return Mono.just(Result.skipped(name, reason));
            });
    }

    /**
     * 轮询到"可以写"为止：对象消失（空）或变成存活对象都算可写。
     *
     * <p>次数用尽时做一次**真实读取**再返回——绝不能把"轮询用尽"当成"对象已消失"，
     * 否则会在墓碑上走 create 分支（撞 409 或被 Halo 静默存活）。
     */
    private <E extends Extension> Mono<Optional<E>> pollForWritable(Class<E> type, String name,
        Policy policy, int remaining) {
        if (remaining <= 0) {
            return rawFetch(type, name);
        }
        return Mono.delay(policy.pollInterval())
            .then(rawFetch(type, name))
            .flatMap(found -> found.isPresent() && !ExtensionLiveness.isLive(found.get())
                ? pollForWritable(type, name, policy, remaining - 1)
                : Mono.just(found));
    }

    // ---------------------------------------------------------------- 基础

    private <E extends Extension> Mono<Result<E>> create(Class<E> type, String name,
        Function<E, Mono<E>> updater, Supplier<E> factory, Policy policy, int attemptsLeft) {
        return client.create(factory.get())
            .map(Result::written)
            .onErrorResume(Retries::isConflict, conflict -> rawFetch(type, name).flatMap(again -> {
                if (again.isEmpty()) {
                    if (attemptsLeft <= 1) {
                        log.warn("连续 {} 次 create 撞 409 后仍读不到对象：type={} name={}",
                            CREATE_ATTEMPTS, type.getSimpleName(), name);
                        return Mono.error(conflict);
                    }
                    return create(type, name, updater, factory, policy, attemptsLeft - 1);
                }
                E found = again.get();
                if (ExtensionLiveness.isLive(found)) {
                    return updater.apply(found).map(Result::written);
                }
                return onTombstone(type, name, found, updater, factory, policy);
            }));
    }

    private <E extends Extension> Mono<Optional<E>> rawFetch(Class<E> type, String name) {
        return client.fetch(type, name).map(Optional::of).defaultIfEmpty(Optional.empty());
    }

    /** 复制成"只加令牌"的对象：deletionTimestamp / version / finalizers 原样保留。 */
    private static <E extends Extension> E withProbe(E source, String token) {
        MetadataOperator metadata = source.getMetadata();
        Map<String, String> annotations =
            metadata.getAnnotations() == null ? new HashMap<>() : new HashMap<>(metadata.getAnnotations());
        annotations.put(GC_PROBE_ANNOTATION, token);
        metadata.setAnnotations(annotations);
        return source;
    }

    private static String probeTokenOf(Extension entity) {
        Map<String, String> annotations = entity.getMetadata().getAnnotations();
        return annotations == null ? null : annotations.get(GC_PROBE_ANNOTATION);
    }

    /** WARN 里的报文摘要：只记可诊断字段。 */
    private static String summary(Extension entity) {
        MetadataOperator metadata = entity.getMetadata();
        return "{name=" + metadata.getName()
            + ", deletionTimestamp=" + metadata.getDeletionTimestamp()
            + ", creationTimestamp=" + metadata.getCreationTimestamp()
            + ", version=" + metadata.getVersion() + "}";
    }
}
