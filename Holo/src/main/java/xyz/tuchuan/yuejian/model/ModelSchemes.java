package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import run.halo.app.extension.Extension;
import run.halo.app.extension.SchemeManager;
import run.halo.app.extension.index.IndexSpecs;
import run.halo.app.extension.index.SingleValueIndexSpecBuilder;

/**
 * 八个业务模型的 Scheme 注册与索引声明。
 *
 * <p>DEVELOPMENT_PLAN.md §4.2：只为确实参与查询的字段建索引。
 * 注册必须在 {@code YuejianPlugin.start()} 中调用、在 {@code stop()} 中注销；
 * 注销 Scheme <strong>不等于删除数据</strong>（§4.5）。
 */
@Component
public class ModelSchemes {

    private static final Logger log = LoggerFactory.getLogger(ModelSchemes.class);

    /** 本插件的全部持久化模型（注销顺序与注册顺序相反）。 */
    public static final List<Class<? extends Extension>> MODELS = List.of(
        YuejianEntry.class,
        YuejianPrivateNote.class,
        YuejianMedia.class,
        YuejianAnnotation.class,
        YuejianReadingStats.class,
        YuejianPublication.class,
        YuejianSyncRun.class,
        YuejianState.class);

    private final SchemeManager schemeManager;

    public ModelSchemes(SchemeManager schemeManager) {
        this.schemeManager = schemeManager;
    }

    /** 注册所有模型与索引；重复注册由 Halo 的 SchemeManager 自己去重。 */
    public void registerAll() {
        schemeManager.register(YuejianEntry.class, specs -> {
            single(specs, "spec.sourceType", String.class,
                entry -> entry.getSpec().getSourceType());
            single(specs, "spec.inShelf", Boolean.class,
                entry -> entry.getSpec().getInShelf(), true);
            single(specs, "spec.readingState", String.class,
                entry -> entry.getSpec().getReadingState(), true);
            single(specs, "spec.readUpdatedAt", Instant.class,
                entry -> entry.getSpec().getReadUpdatedAt(), true);
            single(specs, "spec.titleNormalized", String.class,
                entry -> entry.getSpec().getTitleNormalized(), true);
        });

        schemeManager.register(YuejianPrivateNote.class, specs -> {
            single(specs, "spec.ownerUsername", String.class,
                note -> note.getSpec().getOwnerUsername());
            single(specs, "spec.updatedAt", Instant.class,
                note -> note.getSpec().getUpdatedAt(), true);
        });

        schemeManager.register(YuejianMedia.class, specs -> {
            single(specs, "spec.entryId", String.class,
                media -> media.getSpec().getEntryId());
        });

        schemeManager.register(YuejianAnnotation.class, specs -> {
            single(specs, "spec.entryId", String.class,
                annotation -> annotation.getSpec().getEntryId());
            single(specs, "spec.sourceKind", String.class,
                annotation -> annotation.getSpec().getSourceKind());
            single(specs, "spec.createdAt", Instant.class,
                annotation -> annotation.getSpec().getCreatedAt(), true);
        });

        schemeManager.register(YuejianReadingStats.class, specs -> {
            single(specs, "spec.mode", String.class, stats -> stats.getSpec().getMode());
            single(specs, "spec.periodKey", String.class, stats -> stats.getSpec().getPeriodKey());
        });

        schemeManager.register(YuejianPublication.class, specs -> {
            single(specs, "spec.kind", String.class,
                publication -> publication.getSpec().getKind());
            single(specs, "spec.status", String.class,
                publication -> publication.getSpec().getStatus());
            single(specs, "spec.entryId", String.class,
                publication -> publication.getSpec().getEntryId(), true);
            single(specs, "spec.publishedAt", Instant.class,
                publication -> publication.getSpec().getPublishedAt(), true);
        });

        schemeManager.register(YuejianSyncRun.class, specs -> {
            single(specs, "spec.startedAt", Instant.class,
                run -> run.getSpec().getStartedAt(), true);
            single(specs, "spec.state", String.class, run -> run.getSpec().getState());
        });

        // 单例状态不参与按字段查询，不建索引（§4.2）
        schemeManager.register(YuejianState.class);
    }

    /** 注销全部模型；找不到的忽略（可能注册失败或已被注销）。 */
    public void unregisterAll() {
        for (var model : MODELS) {
            try {
                var scheme = schemeManager.get(model);
                if (scheme != null) {
                    schemeManager.unregister(scheme);
                }
            } catch (RuntimeException e) {
                log.debug("注销模型 {} 时未找到 Scheme", model.getSimpleName());
            }
        }
    }

    private <E extends Extension, K extends Comparable<K>> void single(IndexSpecs<E> specs,
        String field, Class<K> type, Function<E, K> getter) {
        single(specs, field, type, getter, false);
    }

    private <E extends Extension, K extends Comparable<K>> void single(IndexSpecs<E> specs,
        String field, Class<K> type, Function<E, K> getter, boolean nullable) {
        // 显式类型见证：链式调用无法从赋值目标推断 E，缺省会退化成 Extension
        SingleValueIndexSpecBuilder<E, K> builder =
            IndexSpecs.<E, K>single(field, type).indexFunc(getter);
        if (nullable) {
            builder.nullable(true);
        }
        specs.add(builder);
    }
}
