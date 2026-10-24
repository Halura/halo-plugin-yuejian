package xyz.tuchuan.yuejian.note;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.config.YuejianZoneResolver;
import xyz.tuchuan.yuejian.repository.NoteRepository;
import xyz.tuchuan.yuejian.support.Revisions;
import xyz.tuchuan.yuejian.support.Validations;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 私人笔记用例服务（DEVELOPMENT_PLAN.md §2.3/§4.2/§5.3）。
 *
 * <p>边界（§2.3）：
 * <ul>
 *   <li>私人笔记<strong>永不公开</strong>：所有方法都只被主人端点调用，owner 由会话注入；</li>
 *   <li>未知条目 404（{@link EntryRepository#require}），已离开书架的已知条目
 *       <strong>仍可读写笔记</strong>（§4.1：编辑不依赖 inShelf）；</li>
 *   <li>乐观锁语义由 {@link NoteRepository#put} 实现：null=要求创建（已存在 409）、
 *       十进制字符串=条件更新（不符 409）、缺失=428；</li>
 *   <li>原始 HTML 禁用：渲染原语 {@link MarkdownSafety} fail-closed 拒绝。</li>
 * </ul>
 */
@Component
public class PrivateNoteService {

    private final NoteRepository notes;
    private final EntryRepository entries;
    private final YuejianZoneResolver zones;

    public PrivateNoteService(NoteRepository notes, EntryRepository entries,
        YuejianZoneResolver zones) {
        this.notes = notes;
        this.entries = entries;
        this.zones = zones;
    }

    /** 读取：未创建返回 exists=false 骨架（不是 404）。 */
    public Mono<NoteDetail> detail(String entryId) {
        return entries.require(entryId)
            .flatMap(entry -> supported(entry).then(notes.fetch(entryId)
                .map(note -> NoteDetail.of(note, entry))
                .defaultIfEmpty(NoteDetail.empty(entryId))));
    }

    /**
     * 创建或更新（expectedRevision 语义见 {@link NoteRepository#put}）。
     *
     * <p>校验顺序：条目存在性 → HTML 拒绝 → 仓库（长度/字节/乐观锁/owner）。
     */
    /**
     * 创建或更新（F05-5a：正文改为 HTML，走 {@link NoteRepository#putHtml}）。
     *
     * <p>净化、大小（413）、墓碑 409 语义全部在仓库层：这里只做条目存在性与能力校验，
     * 避免同一套规则在两层各写一遍。
     */
    public Mono<NoteDetail> save(String entryId, String ownerUsername, String title,
        String bodyHtml, String expectedRevision) {
        return entries.require(entryId)
            .flatMap(entry -> supported(entry)
                .then(notes.putHtml(entryId, ownerUsername, title, bodyHtml, expectedRevision))
                .map(saved -> NoteDetail.of(saved, entry)));
    }

    /** 按版本删除（If-Match 头由端点传入）。删除不存在 → 404。 */
    public Mono<Void> delete(String entryId, String expectedRevision) {
        // flatMap 而非 then(…)：F06-2 教训——then 的参数会急切求值，
        // 条目不存在时不应构建（更不应触发）笔记删除链。
        return entries.require(entryId)
            .flatMap(entry -> supported(entry).then(notes.delete(entryId, expectedRevision)))
            .then();
    }

    /** 单篇导出仅针对已保存的笔记；未创建的内存草稿由前端自行导出。 */
    public Mono<HtmlExport.ExportFile> export(String entryId) {
        // T6：导出头部的"最后更新"按插件设置时区格式化；F05-5a 起导出为 HTML。
        return entries.require(entryId)
            .flatMap(entry -> supported(entry).then(notes.fetch(entryId)
                .switchIfEmpty(Mono.error(YuejianApiException.notFound("笔记尚未保存")))
                .flatMap(note -> zones.resolve()
                    .map(zone -> HtmlExport.format(note, entry, zone)))));
    }

    private static Mono<Void> supported(YuejianEntry entry) {
        String type = entry.getSpec() == null ? null : entry.getSpec().getSourceType();
        if (!"BOOK".equals(type) && !"ALBUM".equals(type)) {
            return Mono.error(new YuejianApiException(
                xyz.tuchuan.yuejian.support.ApiErrorCode.CAPABILITY_UNAVAILABLE,
                "仅 BOOK/ALBUM 支持私人笔记"));
        }
        return Mono.empty();
    }

    /**
     * 列表：q 只匹配书名/笔记标题（§5.3「仅书名/标题」），大小写不敏感；
     * 按修改时间倒序；条目缺失（数据残留）仍列出，书籍信息为 null。
     */
    public Mono<NoteListPage> list(String q, int page, int size) {
        return notes.listAll()
            .collectList()
            .flatMap(all -> Mono.zip(
                Mono.just(all),
                entries.listAll()
                    .collectMap(PrivateNoteService::entryKeyOf, entry -> entry)
                    .defaultIfEmpty(java.util.Map.of())))
            .flatMap(tuple -> {
                List<YuejianPrivateNote> all = tuple.getT1();
                var entryById = tuple.getT2();
                String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
                List<NoteSummary> matched = all.stream()
                    .map(note -> NoteSummary.of(note, entryById.get(note.getMetadata().getName())))
                    .filter(summary -> matches(summary, needle))
                    .sorted(Comparator.comparing(
                        NoteSummary::updatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                    .toList();
                int total = matched.size();
                int from = (Math.max(page, 1) - 1) * size;
                List<NoteSummary> slice =
                    from >= total ? List.of() : matched.subList(from, Math.min(from + size, total));
                return Mono.just(new NoteListPage(List.copyOf(slice), page, size, total));
            });
    }

    private static boolean matches(NoteSummary summary, String needle) {
        if (needle.isEmpty()) {
            return true;
        }
        String title = summary.title() == null ? "" : summary.title().toLowerCase(Locale.ROOT);
        String book = summary.bookTitle() == null ? "" : summary.bookTitle().toLowerCase(Locale.ROOT);
        return title.contains(needle) || book.contains(needle);
    }

    private static void requireMarkdownSafe(String markdown) {
        try {
            MarkdownSafety.requireNoHtml(markdown);
        } catch (IllegalArgumentException illegal) {
            throw YuejianApiException.validationFailed(illegal.getMessage());
        }
    }

    /** 笔记视图：revision 是十进制字符串（Revisions 口径），未创建时 exists=false。 */
    public record NoteDetail(
        String entryId,
        boolean exists,
        String revision,
        String title,
        String bodyHtml,
        String bodyFormat,
        Instant updatedAt) {

        static NoteDetail of(YuejianPrivateNote note, YuejianEntry entry) {
            Objects.requireNonNull(entry, "entry");
            var spec = note.getSpec();
            return new NoteDetail(
                note.getMetadata().getName(),
                true,
                Revisions.of(note.getMetadata().getVersion()),
                spec != null ? spec.getTitle() : null,
                spec != null ? spec.getBodyHtml() : null,
                spec != null ? spec.getBodyFormat() : null,
                spec != null ? spec.getUpdatedAt() : null);
        }

        static NoteDetail empty(String entryId) {
            return new NoteDetail(entryId, false, null, "", "",
                YuejianPrivateNote.BODY_FORMAT_HTML, null);
        }
    }

    /** 列表摘要（不含正文——正文只走 detail/export，缩小泄露面）。 */
    public record NoteSummary(
        String entryId,
        String revision,
        String title,
        String bookId,
        String bookTitle,
        String author,
        Instant updatedAt) {

        static NoteSummary of(YuejianPrivateNote note, YuejianEntry entry) {
            var spec = note.getSpec();
            String entryId = note.getMetadata().getName();
            return new NoteSummary(
                entryId,
                Revisions.of(note.getMetadata().getVersion()),
                spec != null ? spec.getTitle() : null,
                entry != null && entry.getSpec() != null ? entry.getSpec().getSourceId() : null,
                entry != null && entry.getSpec() != null ? entry.getSpec().getTitle() : null,
                entry != null && entry.getSpec() != null ? entry.getSpec().getAuthor() : null,
                spec != null ? spec.getUpdatedAt() : null);
        }
    }

    /** 列表页（F06-1 同款 1 基分页公式）。 */
    public record NoteListPage(List<NoteSummary> items, int page, int size, long total) {
    }

    /** 条目键（YuejianEntry.metadata.name）。 */
    static String entryKeyOf(YuejianEntry entry) {
        return entry.getMetadata().getName();
    }

    /** 供端点复用的 UTF-8 字节数（与仓库 413 阈值同一口径）。 */
    static int utf8Bytes(String markdown) {
        return markdown == null ? 0 : markdown.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 空正文校验复用常量（YuejianConstants 与 Validations 同包语义）。 */
    static String requireNonBlankTitle(String title) {
        return Validations.requireNonBlank(title, "title");
    }
}
