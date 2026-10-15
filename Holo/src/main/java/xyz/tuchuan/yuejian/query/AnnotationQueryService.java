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
 * 从未同步过（无 lastSeenRun 且无缓存）→ 明确 UNFETCHED，不冒充空列表。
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
            String state = entry.getSpec().getLastSeenRun() == null && localTotal == 0
                ? "UNFETCHED" : "FRESH";
            String completeness = remoteCount == null
                ? null
                : (localTotal >= remoteCount ? "COMPLETE" : "PARTIAL");
            List<YuejianAnnotation> pageItems =
                KIND_BOOKMARK.equals(kind) ? List.of()
                    : NotebooksQueryService.safeSlice(items, page, size);
            return new AnnotationPage(kind, state, completeness, remoteCount,
                pageItems, page, size, localTotal);
        });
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
