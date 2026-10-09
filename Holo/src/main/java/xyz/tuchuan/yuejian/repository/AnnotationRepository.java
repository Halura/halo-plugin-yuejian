package xyz.tuchuan.yuejian.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import org.springframework.data.domain.Sort;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.support.BeanFields;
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

    private final ReactiveExtensionClient client;

    public AnnotationRepository(ReactiveExtensionClient client) {
        this.client = client;
    }

    public Mono<YuejianAnnotation> fetch(String name) {
        Objects.requireNonNull(name, "name");
        return client.fetch(YuejianAnnotation.class, name);
    }

    public Flux<YuejianAnnotation> listAll() {
        return client.listAll(YuejianAnnotation.class, ListOptions.builder().build(),
            Sort.unsorted());
    }

    /** 某条目下的注解（内存过滤）。 */
    public Flux<YuejianAnnotation> listByEntry(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        return listAll().filter(annotation -> annotation.getSpec() != null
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
        return Retries.onConflict(fetch(name)
            .switchIfEmpty(Mono.fromSupplier(() -> newAnnotation(name)))
            .flatMap(annotation -> {
                boolean creating = annotation.getMetadata().getVersion() == null;
                Collection<String> written = FieldMerge.mergeNonNull(
                    annotation.getSpec(), patch, fields);
                if (!creating && written.isEmpty()) {
                    return Mono.just(annotation);
                }
                return creating ? client.create(annotation) : client.update(annotation);
            }))
            .then(Mono.fromSupplier(() -> fields));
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
        return listByEntry(entryId)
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
