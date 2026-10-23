package xyz.tuchuan.yuejian.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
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
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.support.BeanFields;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.FieldMerge;
import xyz.tuchuan.yuejian.support.Retries;

/**
 * 划线/想法仓库。
 *
 * <p>列出某个条目的注解走内存过滤：注解总量受单本书规模约束，索引驱动的查询留给 T06；
 * 合并只写同步自己负责的字段，<strong>永不</strong>触碰私人笔记（那是另一个模型）。
 */
@Component
public class AnnotationRepository {

    private static final Logger log = LoggerFactory.getLogger(AnnotationRepository.class);

    private final ReactiveExtensionClient client;
    private final TombstoneAwareWriter writer;

    public AnnotationRepository(ReactiveExtensionClient client, TombstoneAwareWriter writer) {
        this.client = client;
        this.writer = writer;
    }

    /** 读路径：墓碑（deletionTimestamp 非空）当作不存在。 */
    public Mono<YuejianAnnotation> fetch(String name) {
        Objects.requireNonNull(name, "name");
        return ExtensionLiveness.liveOnly(client.fetch(YuejianAnnotation.class, name));
    }

    /** 写前读：保留墓碑，供 upsert 判断"创建还是更新"（写侧保护见 T4）。 */
    public Mono<YuejianAnnotation> fetchIncludingDeleted(String name) {
        Objects.requireNonNull(name, "name");
        return client.fetch(YuejianAnnotation.class, name);
    }

    /** 读路径：列表过滤墓碑。 */
    public Flux<YuejianAnnotation> listAll() {
        return ExtensionLiveness.liveOnly(rawListAll());
    }

    /** 写前读：列表保留墓碑（逐条 update 的写路径用）。 */
    public Flux<YuejianAnnotation> listAllIncludingDeleted() {
        return rawListAll();
    }

    private Flux<YuejianAnnotation> rawListAll() {
        return client.listAll(YuejianAnnotation.class, ListOptions.builder().build(),
            Sort.unsorted());
    }

    /** 某条目下的注解（内存过滤；读路径，已排除墓碑）。 */
    public Flux<YuejianAnnotation> listByEntry(String entryId) {
        return listByEntry(entryId, false);
    }

    private Flux<YuejianAnnotation> listByEntry(String entryId, boolean includeDeleted) {
        Objects.requireNonNull(entryId, "entryId");
        Flux<YuejianAnnotation> source = includeDeleted ? rawListAll() : listAll();
        return source.filter(annotation -> annotation.getSpec() != null
            && entryId.equals(annotation.getSpec().getEntryId()));
    }

    /**
     * 逐条 upsert；不存在则按稳定 ID 创建。
     *
     * @param patch  本次要写的字段（null 值不覆盖已有值）
     * @param fields 允许写入的字段名
     */
    public Mono<Collection<String>> upsert(String name,
        YuejianAnnotation.YuejianAnnotationSpec patch, Collection<String> fields) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(patch, "patch");
        Objects.requireNonNull(fields, "fields");
        return writer.upsert(YuejianAnnotation.class, name,
                annotation -> Retries.onConflict(Mono.defer(() -> {
                    Collection<String> written = FieldMerge.mergeNonNull(annotation.getSpec(), patch,
                        fields);
                    return written.isEmpty() ? Mono.just(annotation) : client.update(annotation);
                })),
                () -> {
                    YuejianAnnotation created = newAnnotation(name);
                    FieldMerge.mergeNonNull(created.getSpec(), patch, fields);
                    return created;
                },
                TombstoneAwareWriter.Policy.BACKGROUND)
            .map(result -> {
                if (result.isSkipped()) {
                    log.warn("划线/想法写入跳过（墓碑未释放）：name={} 原因={}", name,
                        ((TombstoneAwareWriter.Result.Skipped<YuejianAnnotation>) result).reason());
                    return java.util.List.<String>of();
                }
                return fields;
            });
    }

    /**
     * 把"本次快照里没有出现"的旧注解标 {@code sourcePresent=false}。
     *
     * <p>调用方必须已经证明来源是<strong>完整快照</strong>（compaction）且本次全部分页成功；
     * 否则只能 UPSERT_ONLY，不得清理旧记录（DEVELOPMENT_PLAN.md §4.3 划线合并）。
     */
    public Mono<Integer> markAbsent(String entryId, String sourceKind, Set<String> presentNames,
        String runId, Instant now) {
        Set<String> present = new LinkedHashSet<>(presentNames);
        // 写路径：逐条 update 已有注解，必须看见墓碑（否则墓碑会被当成"本次不存在"而漏标）。
        return listByEntry(entryId, true)
            .filter(annotation -> annotation.getSpec() != null
                && Objects.equals(sourceKind, annotation.getSpec().getSourceKind())
                && annotation.getMetadata().getName() != null
                && !present.contains(annotation.getMetadata().getName())
                && !Boolean.FALSE.equals(annotation.getSpec().getSourcePresent()))
            .concatMap(annotation -> Retries.onConflict(
                Mono.defer(() -> {
                    annotation.getSpec().setSourcePresent(false);
                    annotation.getSpec().setLastSeenRun(runId);
                    return client.update(annotation);
                })))
            .count()
            .map(Long::intValue);
    }

    /** 允许写入的字段（除入参与归属字段外的全部属性）。 */
    public static Set<String> writableFields() {
        return new LinkedHashSet<>(
            BeanFields.readableProperties(YuejianAnnotation.YuejianAnnotationSpec.class));
    }

    private YuejianAnnotation newAnnotation(String name) {
        YuejianAnnotation annotation = new YuejianAnnotation();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        annotation.setMetadata(metadata);
        annotation.setSpec(new YuejianAnnotation.YuejianAnnotationSpec());
        return annotation;
    }
}
