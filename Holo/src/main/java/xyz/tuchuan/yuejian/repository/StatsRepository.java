package xyz.tuchuan.yuejian.repository;

import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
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

    private final ReactiveExtensionClient client;
    private final PublicationRepository publications;

    public StatsRepository(ReactiveExtensionClient client, PublicationRepository publications) {
        this.client = client;
        this.publications = publications;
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

    /** 按周期键 upsert 整份统计。 */
    public Mono<YuejianReadingStats> upsert(String name,
        YuejianReadingStats.YuejianReadingStatsSpec spec) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(spec, "spec");
        return Retries.onConflict(fetchIncludingDeleted(name)
            .switchIfEmpty(Mono.fromSupplier(() -> newStats(name)))
            .flatMap(stats -> {
                stats.setSpec(spec);
                return stats.getMetadata().getVersion() == null
                    ? client.create(stats) : client.update(stats);
            }));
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

    private YuejianReadingStats newStats(String name) {
        YuejianReadingStats stats = new YuejianReadingStats();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        stats.setMetadata(metadata);
        stats.setSpec(new YuejianReadingStats.YuejianReadingStatsSpec());
        return stats;
    }
}
