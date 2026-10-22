package xyz.tuchuan.yuejian.query;

import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.AnnotationRepository;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 源笔记查询（§5.3 GET O/entries/{entryId}/annotations）。
 *
 * <p>内容只来自本地缓存（划线/想法分页）；「远端计数」取笔记本同步落库的
 * highlightCount/thoughtCount/bookmarkCount（不因此端点出站）；completeness=
 * 本地缓存数与远端计数的对比。书签（BOOKMARK）只回计数，不支持内容查询。
 * 状态（FRESH/UNFETCHED）只按可核对证据判定：本地有正文即 FRESH；正文 0 条时，
 * 远端计数 &gt;0 或计数未知都算 UNFETCHED（不假空、不假 FRESH）；仅当计数明确为 0
 * 才回 FRESH + COMPLETE。{@code entry.lastSeenRun} 不参与判定（F06）。
 */
@Component
public class AnnotationQueryService {

    public static final String KIND_HIGHLIGHT = "HIGHLIGHT";
    public static final String KIND_THOUGHT = "THOUGHT";
    public static final String KIND_BOOKMARK = "BOOKMARK";

    private final AnnotationRepository annotations;
    private final EntryRepository entries;

    public AnnotationQueryService(AnnotationRepository annotations, EntryRepository entries) {
        this.annotations = annotations;
        this.entries = entries;
    }

    /**
     * @param kind HIGHLIGHT（默认）/ THOUGHT / BOOKMARK（仅计数）
     */
    public Mono<AnnotationPage> list(String entryId, String kind, int page, int size) {
        if (page < 1) {
            throw YuejianApiException.validationFailed("page 必须 ≥ 1");
        }
        if (size < 1 || size > 100) {
            throw YuejianApiException.validationFailed("size 必须在 1—100 之间");
        }
        String normalized = kind == null || kind.isBlank()
            ? KIND_HIGHLIGHT : kind.trim().toUpperCase(Locale.ROOT);
        if (!KIND_HIGHLIGHT.equals(normalized) && !KIND_THOUGHT.equals(normalized)
            && !KIND_BOOKMARK.equals(normalized)) {
            throw YuejianApiException.validationFailed(
                "不支持的笔记类型：" + kind + "（只允许 HIGHLIGHT/THOUGHT/BOOKMARK）");
        }
        return entries.require(entryId).flatMap(entry -> assemble(entry, normalized, page, size));
    }

    private Mono<AnnotationPage> assemble(YuejianEntry entry, String kind, int page, int size) {
        Mono<List<YuejianAnnotation>> cached = KIND_BOOKMARK.equals(kind)
            ? Mono.just(List.of())
            : annotations.listByEntry(entry.getMetadata().getName())
                .filter(a -> kind.equalsIgnoreCase(a.getSpec().getSourceKind()))
                .sort(Comparator
                    .comparing((YuejianAnnotation a) -> orEmpty(a.getSpec().getChapterUid()))
                    .thenComparing(a -> a.getSpec().getCreatedAt() == null
                        ? java.time.Instant.EPOCH : a.getSpec().getCreatedAt())
                    .thenComparing(a -> a.getMetadata().getName()))
                .collectList();
        return cached.map(items -> {
            Integer remoteCount = remoteCountOf(entry, kind);
            Integer localTotal = items.size();
            // F06：状态只按**可核对的证据**判定，不再单凭 entry.lastSeenRun——它由整架 NOTEBOOKS
            // 组件写入，而那一步只更新计数、不抓正文。判定表见 stateOf()。
            String state = stateOf(kind, localTotal, remoteCount);
            String completeness = completenessOf(kind, localTotal, remoteCount);
            List<YuejianAnnotation> pageItems =
                KIND_BOOKMARK.equals(kind) ? List.of()
                    : NotebooksQueryService.safeSlice(items, page, size);
            return new AnnotationPage(kind, state, completeness, remoteCount,
                pageItems, page, size, localTotal);
        });
    }

    /**
     * 内容状态（F06）。契约只允许 FRESH/UNFETCHED，因此判定必须基于可核对证据：
     *
     * <ul>
     *   <li>本地已有条目 → {@code FRESH}（内容在手，先给用户看，不重同步）；</li>
     *   <li>本地 0 条、远端计数 &gt; 0 → {@code UNFETCHED}（正文确实未抓：属“尚未缓存/不完整”）；</li>
     *   <li>本地 0 条、远端计数 = 0 → {@code FRESH}（有计数证据的“真空”，不冒充未抓取）；</li>
     *   <li>本地 0 条、计数未知（null）→ {@code UNFETCHED}（没有证据说空，不假 FRESH）；</li>
     *   <li>BOOKMARK 只回计数、从不存正文 → 有计数即 {@code FRESH}，否则 {@code UNFETCHED}。</li>
     * </ul>
     *
     * <p>{@code entry.lastSeenRun} 不再参与判定：它是“这本书被某个同步流程见过”的痕迹，
     * 不是“正文已抓取”的证明。
     */
    private static String stateOf(String kind, int localTotal, Integer remoteCount) {
        if (KIND_BOOKMARK.equals(kind)) {
            return remoteCount == null ? "UNFETCHED" : "FRESH";
        }
        if (localTotal > 0) {
            return "FRESH";
        }
        return remoteCount != null && remoteCount == 0 ? "FRESH" : "UNFETCHED";
    }

    /** 完整性：仅凭远端计数与本地条数的对比；计数未知为 null（不编造 COMPLETE）。 */
    private static String completenessOf(String kind, int localTotal, Integer remoteCount) {
        if (remoteCount == null) {
            return null;
        }
        if (KIND_BOOKMARK.equals(kind)) {
            return "COMPLETE";
        }
        return localTotal >= remoteCount ? "COMPLETE" : "PARTIAL";
    }

    private static Integer remoteCountOf(YuejianEntry entry, String kind) {
        return switch (kind) {
            case KIND_HIGHLIGHT -> entry.getSpec().getHighlightCount();
            case KIND_THOUGHT -> entry.getSpec().getThoughtCount();
            case KIND_BOOKMARK -> entry.getSpec().getBookmarkCount();
            default -> null;
        };
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 查询结果页。 */
    public record AnnotationPage(String kind, String state, String completeness,
                                 Integer remoteTotal, List<YuejianAnnotation> items,
                                 int page, int size, int total) {
    }
}
