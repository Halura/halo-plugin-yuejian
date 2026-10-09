package xyz.tuchuan.yuejian.query;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 主人书架查询（DEVELOPMENT_PLAN.md §5.3 GET O/shelf）。
 *
 * <p>筛选（type/status/q）、稳定排序（titleNormalized→entryId 双键，总第一页与总最后一页
 * 之间不漂移）、总数=筛选后的可见集合大小。MP 条目仅作入口说明（单条返回，无详情能力）。
 * 同步时间取自 YuejianState.lastSuccessfulShelfAt，不做本地猜测。
 */
@Component
public class ShelfQueryService {

    /** 排序键：仅支持 title / recent（默认 title）。 */
    public static final String SORT_TITLE = "title";
    public static final String SORT_RECENT = "recent";

    private final EntryRepository entries;
    private final StateRepository states;

    public ShelfQueryService(EntryRepository entries, StateRepository states) {
        this.entries = entries;
        this.states = states;
    }

    /**
     * @param type BOOK / ALBUM / MP 或 null（全部）
     * @param status FINISHED / READING / NOT_STARTED / UNKNOWN 或 null（全部）
     * @param q 标题/作者子串（大小写不敏感）或 null
     * @param sort title（默认）或 recent
     */
    public Mono<ShelfPage> list(String type, String status, String q, String sort,
                                int page, int size) {
        String typeFilter = normalizeType(type);
        String statusFilter = normalizeStatus(status);
        String keyword = q == null || q.isBlank() ? null : q.trim().toLowerCase(Locale.ROOT);
        boolean recent = SORT_RECENT.equalsIgnoreCase(sort);
        return entries.listAll()
            .filter(entry -> matchesType(entry, typeFilter))
            .filter(entry -> matchesStatus(entry, statusFilter))
            .filter(entry -> matchesKeyword(entry, keyword))
            .sort(recent ? recentOrder() : titleOrder())
            .collectList()
            .flatMap(all -> states.fetch()
                .map(state -> new ShelfPage(all.size(), safeSlice(all, page, size),
                    state.getSpec().getLastCompleteShelfCounts(),
                    state.getSpec().getLastSuccessfulShelfAt()))
                .defaultIfEmpty(new ShelfPage(all.size(), safeSlice(all, page, size),
                    null, null)));
    }

    private Comparator<YuejianEntry> titleOrder() {
        return Comparator.comparing(this::titleKey, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(entry -> entry.getMetadata().getName());
    }

    private Comparator<YuejianEntry> recentOrder() {
        return Comparator.comparing(
                (YuejianEntry entry) -> orNull(entry.getSpec().getReadUpdatedAt()),
                Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(entry -> entry.getMetadata().getName());
    }

    private String titleKey(YuejianEntry entry) {
        String normalized = entry.getSpec().getTitleNormalized();
        return normalized == null || normalized.isBlank()
            ? orEmpty(entry.getSpec().getTitle())
            : normalized;
    }

    private boolean matchesType(YuejianEntry entry, String type) {
        return type == null || type.equalsIgnoreCase(entry.getSpec().getSourceType());
    }

    private boolean matchesStatus(YuejianEntry entry, String status) {
        if (status == null) {
            return true;
        }
        return status.equalsIgnoreCase(
            entry.getSpec().getReadingState() == null ? "UNKNOWN" : entry.getSpec().getReadingState());
    }

    private boolean matchesKeyword(YuejianEntry entry, String keyword) {
        if (keyword == null) {
            return true;
        }
        String title = orEmpty(entry.getSpec().getTitle()).toLowerCase(Locale.ROOT);
        String author = orEmpty(entry.getSpec().getAuthor()).toLowerCase(Locale.ROOT);
        return title.contains(keyword) || author.contains(keyword);
    }

    private static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        if (!"BOOK".equals(upper) && !"ALBUM".equals(upper) && !"MP".equals(upper)) {
            throw YuejianApiException.validationFailed(
                "不支持的类型筛选：" + type + "（只允许 BOOK/ALBUM/MP）");
        }
        return upper;
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        if (!"FINISHED".equals(upper) && !"READING".equals(upper)
            && !"NOT_STARTED".equals(upper) && !"UNKNOWN".equals(upper)) {
            throw YuejianApiException.validationFailed(
                "不支持的进度筛选：" + status + "（只允许 FINISHED/READING/NOT_STARTED/UNKNOWN）");
        }
        return upper;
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

    private static Instant orNull(Instant value) {
        return value;
    }

    /** 查询结果页。 */
    public record ShelfPage(int total, List<YuejianEntry> items,
                            YuejianState.ShelfCounts lastCompleteShelfCounts,
                            Instant lastSuccessfulShelfAt) {
    }
}
