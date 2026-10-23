package xyz.tuchuan.yuejian.repository;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.support.BeanFields;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.FieldMerge;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * {@link YuejianEntry} 仓库。
 *
 * <p>DEVELOPMENT_PLAN.md §4.1/§4.2/§4.3：
 * <ul>
 *   <li>条目 name 是稳定 ID（{@code e-} + sha256 完整十六进制）；</li>
 *   <li>字段写入职责分开，<strong>只按字段白名单合并</strong>，绝不整份盲写：
 *       {@code inShelf}/{@code sourceSecret}/{@code privacyCheckedAt} 三项书架隐私字段
 *        <strong>只有完整书架同步可以写</strong>（§4.1「仅完整书架同步可更新…」），
 *        {@code book/info}、发现与笔记概览等来源路径带这三项时必须被拒绝、且不落库，
 *        也不允许用缺省 null 覆盖已有隐私值；</li>
 *   <li>元数据更新冲突最多重读重试 3 次（{@link Retries}）。</li>
 * </ul>
 *
 * <p>2026-10-08（t19，reviewer1 的 T02-R2-F02）：上一版只提供通用的
 * {@code upsert(Consumer)} / {@code mergeFrom(fields)}，任何调用方都能顺手改隐私字段。
 * 现在按「谁有权写」拆成两组 API，非书架路径命中隐私字段直接 400 且不写库。
 */
@Component
public class EntryRepository {

    /**
     * 只有完整书架同步可以写的三项书架隐私/成员字段。
     *
     * <p>字段名与 {@code YuejianEntry.YuejianEntrySpec} 的属性名一致，供守卫与测试引用。
     */
    public static final Set<String> SHELF_PRIVACY_FIELDS =
        Set.of("inShelf", "sourceSecret", "privacyCheckedAt");

    private static final Logger log = LoggerFactory.getLogger(EntryRepository.class);

    private final ReactiveExtensionClient client;
    private final TombstoneAwareWriter writer;

    public EntryRepository(ReactiveExtensionClient client, TombstoneAwareWriter writer) {
        this.client = client;
        this.writer = writer;
    }

    /** 读路径：墓碑（deletionTimestamp 非空）当作不存在。 */
    public Mono<YuejianEntry> fetch(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        return ExtensionLiveness.liveOnly(client.fetch(YuejianEntry.class, entryId));
    }

    /** 写前读：保留墓碑，供"创建还是更新"判断（写侧保护见 T4）。 */
    public Mono<YuejianEntry> fetchIncludingDeleted(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        return client.fetch(YuejianEntry.class, entryId);
    }

    /** 按 ID 取，缺失（含已删除）抛 404。 */
    public Mono<YuejianEntry> require(String entryId) {
        return fetch(entryId).switchIfEmpty(Mono.error(
            YuejianApiException.notFound("条目不存在")));
    }

    /** 读路径：列表过滤墓碑。 */
    public Flux<YuejianEntry> listAll() {
        return ExtensionLiveness.liveOnly(rawListAll());
    }

    /** 写前读：列表保留墓碑（逐条 upsert 的写路径用）。 */
    public Flux<YuejianEntry> listAllIncludingDeleted() {
        return rawListAll();
    }

    private Flux<YuejianEntry> rawListAll() {
        return client.listAll(YuejianEntry.class, ListOptions.builder().build(), Sort.unsorted());
    }

    /** 计数（含墓碑）；如需只数存活对象，请用 {@link #listAll()} 的长度。 */
    public Mono<Long> countAll() {
        return client.countBy(YuejianEntry.class, ListOptions.builder().build());
    }

    // ---- 完整书架同步（唯一有权写隐私三字段的路径）----

    /**
     * 读改写：不存在则按 ID 创建，存在则只改动 mutator 触及的字段。
     *
     * <p><strong>仅完整书架同步可以调用</strong>：它可以直接改
     * {@code inShelf}/{@code sourceSecret}/{@code privacyCheckedAt}。
     * 其它来源（book/info、发现、笔记概览）必须用 {@link #mergeFromSource}。
     */
    public Mono<YuejianEntry> upsertFromShelfSync(String entryId,
        Consumer<YuejianEntry.YuejianEntrySpec> mutator) {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(mutator, "mutator");
        return writer.upsert(YuejianEntry.class, entryId,
                entry -> Retries.onConflict(Mono.defer(() -> {
                    mutator.accept(entry.getSpec());
                    return save(entry, false, true);
                })),
                () -> {
                    YuejianEntry created = newEntry(entryId);
                    mutator.accept(created.getSpec());
                    return created;
                },
                TombstoneAwareWriter.Policy.BACKGROUND)
            .flatMap(result -> {
                if (result.isSkipped()) {
                    log.warn("条目写入跳过（墓碑未释放）：entryId={} 路径=shelf-sync 原因={}", entryId,
                        ((TombstoneAwareWriter.Result.Skipped<YuejianEntry>) result).reason());
                    return Mono.empty();
                }
                return Mono.just(((TombstoneAwareWriter.Result.Written<YuejianEntry>) result)
                    .entity());
            });
    }

    /**
     * 完整书架同步的字段白名单合并（null 不覆盖已有值）。
     *
     * @param fields 本次流程允许写入的字段名（spec 属性名），可包含三个隐私字段
     * @return 实际写入的字段名
     */
    public Mono<Collection<String>> mergeFromShelfSync(String entryId,
        YuejianEntry.YuejianEntrySpec patch, Collection<String> fields) {
        return merge(entryId, patch, fields, true);
    }

    // ---- 其它来源（禁止触碰隐私三字段）----

    /**
     * 按字段白名单从**非书架来源**（book/info、发现、笔记概览等）合并进条目。
     *
     * <p>命中 {@link #SHELF_PRIVACY_FIELDS} 中任意字段时立即 400 且<strong>不落库</strong>
     * ——宁可整单失败，也不做"偷偷丢掉该字段"的部分写入，避免调用方误以为已写入。
     *
     * @param fields 本次流程允许写入的字段名（spec 属性名）
     * @return 实际写入的字段名
     */
    public Mono<Collection<String>> mergeFromSource(String entryId,
        YuejianEntry.YuejianEntrySpec patch, Collection<String> fields) {
        return merge(entryId, patch, fields, false);
    }

    /**
     * 用一次 {@link Consumer} 修改条目（**非书架来源**：进度、book/info、发现、笔记概览等）。
     *
     * <p>与书架路径的区别：字段白名单已排除 {@link #SHELF_PRIVACY_FIELDS}，所以本入口
     * <strong>永远不可能</strong>改写 {@code inShelf}/{@code sourceSecret}/{@code privacyCheckedAt}，
     * 典型用途是给"书架外仍有笔记"的书建条目（§2.2：可写笔记但不入书架、不计入总量）。
     *
     * @return 保存后的条目
     */
    public Mono<YuejianEntry> upsertFromSource(String entryId,
        Consumer<YuejianEntry.YuejianEntrySpec> mutator) {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(mutator, "mutator");
        Set<String> fields = new LinkedHashSet<>(
            BeanFields.readableProperties(YuejianEntry.YuejianEntrySpec.class));
        fields.removeAll(SHELF_PRIVACY_FIELDS);
        return fetchIncludingDeleted(entryId)
            .switchIfEmpty(Mono.fromSupplier(() -> newEntry(entryId)))
            .flatMap(existing -> {
                YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
                FieldMerge.merge(patch, existing.getSpec(),
                    BeanFields.readableProperties(YuejianEntry.YuejianEntrySpec.class));
                mutator.accept(patch);
                return merge(entryId, patch, fields, false);
            })
            .flatMap(written -> fetch(entryId));
    }

    // ---- 内部 ----

    private Mono<Collection<String>> merge(String entryId, YuejianEntry.YuejianEntrySpec patch,
        Collection<String> fields, boolean allowShelfPrivacy) {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(patch, "patch");
        Objects.requireNonNull(fields, "fields");
        if (!allowShelfPrivacy) {
            Set<String> offending = offendingShelfPrivacyFields(fields);
            if (!offending.isEmpty()) {
                // 用错误信号而不是同步抛：调用方用 flatMap 串联时才能被 onErrorResume 接住
                return Mono.error(YuejianApiException.validationFailed(
                    "只有完整书架同步可以写入书架隐私字段，本次请求包含："
                        + String.join("、", offending)));
            }
        }
        AtomicReference<Collection<String>> writtenRef = new AtomicReference<>(java.util.List.of());
        return writer.upsert(YuejianEntry.class, entryId,
                entry -> Retries.onConflict(Mono.defer(() -> {
                    Collection<String> written = FieldMerge.mergeNonNull(entry.getSpec(), patch,
                        fields);
                    writtenRef.set(written);
                    if (written.isEmpty()) {
                        return Mono.just(entry);
                    }
                    return save(entry, false, allowShelfPrivacy);
                })),
                () -> {
                    YuejianEntry created = newEntry(entryId);
                    writtenRef.set(FieldMerge.mergeNonNull(created.getSpec(), patch, fields));
                    return created;
                },
                TombstoneAwareWriter.Policy.BACKGROUND)
            .map(result -> {
                if (result.isSkipped()) {
                    log.warn("条目字段写入跳过（墓碑未释放）：entryId={} 原因={}", entryId,
                        ((TombstoneAwareWriter.Result.Skipped<YuejianEntry>) result).reason());
                    return java.util.List.<String>of();
                }
                return writtenRef.get();
            });
    }

    /** 非书架来源命中的隐私字段（点名全部命中项，便于定位调用方）。 */
    private static Set<String> offendingShelfPrivacyFields(Collection<String> fields) {
        Set<String> offending = new TreeSet<>();
        for (String field : fields) {
            if (field != null && SHELF_PRIVACY_FIELDS.contains(field)) {
                offending.add(field);
            }
        }
        return offending;
    }

    private Mono<YuejianEntry> save(YuejianEntry entry, boolean creating,
        boolean allowShelfPrivacy) {
        if (!creating) {
            return client.update(entry);
        }
        return client.create(entry)
            .onErrorResume(throwable -> fetchIncludingDeleted(entry.getMetadata().getName())
                .flatMap(existing -> {
                    // 并发创建撞名：把本次新建对象里的非空字段合并进已存在对象。
                    // 非书架来源必须排除隐私三字段，否则新对象里的取值会影响已有隐私判断。
                    Set<String> mergeable = new LinkedHashSet<>(
                        BeanFields.readableProperties(YuejianEntry.YuejianEntrySpec.class));
                    if (!allowShelfPrivacy) {
                        mergeable.removeAll(SHELF_PRIVACY_FIELDS);
                    }
                    FieldMerge.mergeNonNull(existing.getSpec(), entry.getSpec(), mergeable);
                    return client.update(existing);
                })
                .switchIfEmpty(Mono.error(throwable)));
    }

    /** 写入结果：对象 + 本次实际写入的字段名。 */
    private record WriteResult(YuejianEntry entry, Collection<String> written) {
    }

    private YuejianEntry newEntry(String entryId) {
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        entry.setMetadata(metadata);
        entry.setSpec(new YuejianEntry.YuejianEntrySpec());
        return entry;
    }
}
