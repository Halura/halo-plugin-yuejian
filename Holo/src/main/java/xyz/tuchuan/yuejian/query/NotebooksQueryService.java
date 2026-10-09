package xyz.tuchuan.yuejian.query;

import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 源笔记概览（§5.3 GET O/notebooks，含书架外）。
 *
 * <p>数据全部来自本地（笔记本同步落库的计数），本服务零出站。
 * 书架外笔记本也在列（inShelf=false/null）；从未同步过笔记本 → 空列表。
 * 排序与书架一致（titleNormalized → entryId 双键），保证分页稳定。
 */
@Component
public class NotebooksQueryService {

    private final EntryRepository entries;

    public NotebooksQueryService(EntryRepository entries) {
        this.entries = entries;
    }

    /**
     * @param page 从 1 开始
     * @param size 1—100
     * @param q 标题/作者子串（大小写不敏感）或 null
     */
    public Mono<NotebooksPage> list(int page, int size, String q) {
        if (page < 1) {
            throw YuejianApiException.validationFailed("page 必须 ≥ 1");
        }
        if (size < 1 || size > 100) {
            throw YuejianApiException.validationFailed("size 必须在 1—100 之间");
        }
        String keyword = q == null || q.isBlank() ? null : q.trim().toLowerCase(Locale.ROOT);
        return entries.listAll()
            .filter(entry -> "BOOK".equalsIgnoreCase(entry.getSpec().getSourceType()))
            .filter(entry -> matches(entry, keyword))
            .sort(Comparator
                .comparing(this::titleKey, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(entry -> entry.getMetadata().getName()))
            .collectList()
            .map(all -> new NotebooksPage(all.size(), safeSlice(all, page, size)));
    }

    private String titleKey(YuejianEntry entry) {
        String normalized = entry.getSpec().getTitleNormalized();
        return normalized == null || normalized.isBlank()
            ? orEmpty(entry.getSpec().getTitle())
            : normalized;
    }

    private boolean matches(YuejianEntry entry, String keyword) {
        if (keyword == null) {
            return true;
        }
        return orEmpty(entry.getSpec().getTitle()).toLowerCase(Locale.ROOT).contains(keyword)
            || orEmpty(entry.getSpec().getAuthor()).toLowerCase(Locale.ROOT).contains(keyword);
    }

    static <T> List<T> safeSlice(List<T> all, int page, int size) {
        // page 为 1 基（端点默认 page=1），第 1 页偏移必须为 0
        int from = Math.min((Math.max(page, 1) - 1) * size, all.size());
        int to = Math.min(from + size, all.size());
        return all.subList(from, to);
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 单本笔记本概览（计数口径 = §2.4：highlightCount=划线数，thoughtCount=想法数）。 */
    public record NotebookSummary(String entryId, String bookId, String title, String author,
                                  String coverUrl, Integer highlightCount, Integer thoughtCount,
                                  Integer bookmarkCount, Boolean inShelf) {

        public static NotebookSummary of(YuejianEntry entry) {
            return new NotebookSummary(
                entry.getMetadata().getName(),
                entry.getSpec().getSourceId(),
                entry.getSpec().getTitle(),
                entry.getSpec().getAuthor(),
                entry.getSpec().getCoverUrl(),
                entry.getSpec().getHighlightCount(),
                entry.getSpec().getThoughtCount(),
                entry.getSpec().getBookmarkCount(),
                entry.getSpec().getInShelf());
        }
    }

    /** 查询结果页。 */
    public record NotebooksPage(int total, List<YuejianEntry> items) {

        public List<NotebookSummary> summaries() {
            return items.stream().map(NotebookSummary::of).toList();
        }
    }
}
