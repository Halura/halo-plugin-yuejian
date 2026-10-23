package xyz.tuchuan.yuejian.repository;

import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import org.springframework.data.domain.Sort;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.Retries;

/**
 * 阅读统计仓库（§2.4、§4.4）。
 *
 * <p>每个周期一条记录（名 = {@code s-<sha256(periodKey)>}），整份字段由同步覆写：
 * 统计是上游快照，不做字段级合并。每种模式只保留最近
 * {@link YuejianConstants#READING_STATS_KEEP_PER_MODE} 份。
 */
@Component
public class StatsRepository {

    private static final Logger log = LoggerFactory.getLogger(StatsRepository.class);

    private final ReactiveExtensionClient client;
    private final PublicationRepository publications;
    private final TombstoneAwareWriter writer;

    public StatsRepository(ReactiveExtensionClient client, PublicationRepository publications,
        TombstoneAwareWriter writer) {
        this.client = client;
        this.publications = publications;
        this.writer = writer;
    }

    /** 读路径：墓碑（deletionTimestamp 非空）当作不存在。 */
    public Mono<YuejianReadingStats> fetch(String name) {
        Objects.requireNonNull(name, "name");
        return ExtensionLiveness.liveOnly(client.fetch(YuejianReadingStats.class, name));
    }

    /** 写前读：保留墓碑，供 upsert 判断"创建还是更新"（写侧保护见 T4）。 */
    public Mono<YuejianReadingStats> fetchIncludingDeleted(String name) {
        Objects.requireNonNull(name, "name");
        return client.fetch(YuejianReadingStats.class, name);
    }

    /** 读路径：列表过滤墓碑。 */
    public Flux<YuejianReadingStats> listAll() {
        return ExtensionLiveness.liveOnly(rawListAll());
    }

    /** 写前读：列表保留墓碑。 */
    public Flux<YuejianReadingStats> listAllIncludingDeleted() {
        return rawListAll();
    }

    private Flux<YuejianReadingStats> rawListAll() {
        return client.listAll(YuejianReadingStats.class, ListOptions.builder().build(),
            Sort.unsorted());
    }

    /** 某模式的全部已存统计（读路径：不含墓碑）。 */
    public Flux<YuejianReadingStats> listByMode(String mode) {
        return listAll().filter(stats -> stats.getSpec() != null
            && Objects.equals(mode, stats.getSpec().getMode()));
    }

    /**
     * 按周期键 upsert 整份统计（写侧保护，T4）。
     *
     * <p>统计的 name 是 {@code s-<sha256(periodKey)>}，同周期重建会复用；因此写入必须经过
     * {@link TombstoneAwareWriter}：存活 → 覆写；不存在 → create；墓碑 → nudge 后短轮询，
     * 到上限返回 {@link TombstoneAwareWriter.Result.Skipped}（调用方记为"组件未更新"），
     * <strong>绝不把统计写到墓碑上</strong>。
     */
    public Mono<TombstoneAwareWriter.Result<YuejianReadingStats>> upsert(String name,
        YuejianReadingStats.YuejianReadingStatsSpec spec) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(spec, "spec");
        return writer.upsert(YuejianReadingStats.class, name,
                stats -> Retries.onConflict(Mono.defer(() -> {
                    stats.setSpec(spec);
                    return client.update(stats);
                })),
                () -> newStats(name, spec),
                TombstoneAwareWriter.Policy.BACKGROUND)
            .doOnNext(result -> {
                if (result.isSkipped()) {
                    log.warn("统计写入跳过（墓碑未消失）：name={} periodKey={} mode={} 原因={}",
                        name, spec.getPeriodKey(), spec.getMode(),
                        ((TombstoneAwareWriter.Result.Skipped<YuejianReadingStats>) result).reason());
                }
            });
    }

    /** 最近 N 份以及任何发布记录仍引用的缓存均保留；无法读取引用时禁止误删。 */
    public Mono<Integer> pruneToKeep(String mode, int keep) {
        return publications.listAll()
            .filter(p -> p.getSpec() != null
                && YuejianPublication.KIND_STATS.equals(p.getSpec().getKind()))
            .map(p -> p.getSpec().getSourceRef())
            .filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet())
            .flatMapMany(referenced -> listByMode(mode)
                .sort(Comparator.comparing((YuejianReadingStats stats) ->
                    stats.getSpec() == null || stats.getSpec().getPeriodStart() == null
                        ? java.time.Instant.EPOCH : stats.getSpec().getPeriodStart()).reversed())
                .index()
                .filter(tuple -> tuple.getT1() >= keep
                    && !referenced.contains(tuple.getT2().getSpec().getPeriodKey()))
                .map(tuple -> tuple.getT2()))
            .concatMap(item -> client.delete(item).thenReturn(1))
            .count().map(Long::intValue);
    }

    private YuejianReadingStats newStats(String name,
        YuejianReadingStats.YuejianReadingStatsSpec spec) {
        YuejianReadingStats stats = new YuejianReadingStats();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        stats.setMetadata(metadata);
        // 新建对象只带 name 与 spec，不复制旧对象的 annotation（复活判据依赖这一点）
        stats.setSpec(spec);
        return stats;
    }
}
