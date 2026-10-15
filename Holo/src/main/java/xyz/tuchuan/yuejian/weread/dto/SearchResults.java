package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /store/search} 的搜索结果（§7.2-9、§9.1-C17）。
 *
 * <p>关键口径：<b>回包的 {@code results[].scope} 不保证等于请求的 scope</b>，
 * 搜电子书（请求 scope=10）时回包常见 <b>17</b>，所以<b>绝不能按 scope==10 过滤</b>，
 * 否则会把真实结果整组丢掉。请求参数不传 {@code count}（用接口默认 15），
 * 翻页把最后一条 {@code searchIdx} 作为下一次的 {@code maxIdx}。
 */
public record SearchResults(String sid, Boolean hasMore, List<Group> results) {

    public SearchResults {
        results = List.copyOf(results);
    }

    public static SearchResults fromJson(JsonNode root) {
        List<Group> groups = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "results")) {
            Group group = Group.fromJson(item);
            if (group != null) {
                groups.add(group);
            }
        }
        return new SearchResults(WereadJson.text(root, "sid"), WereadJson.flag(root, "hasMore"),
            groups);
    }

    /** 所有分组里的条目（保留上游分组顺序，不做 scope 过滤）。 */
    public List<Hit> allHits() {
        List<Hit> hits = new ArrayList<>();
        for (Group group : results) {
            hits.addAll(group.books());
        }
        return List.copyOf(hits);
    }

    /**
     * 还有下一页（上游没给 {@code hasMore} 时按"没有"处理，宁可少取也不死循环）。
     */
    public boolean hasNextPage() {
        return Boolean.TRUE.equals(hasMore);
    }

    /** 是否只拿到空结果（与"分页没取全"不同）。 */
    public boolean isEmpty() {
        return allHits().isEmpty();
    }

    /** 下一页游标：所有条目里最后一个非空 searchIdx；没有则 null（停止，不自加）。 */
    public String nextCursor() {
        List<Hit> hits = allHits();
        for (int index = hits.size() - 1; index >= 0; index--) {
            String cursor = hits.get(index).searchIdx();
            if (cursor != null && !cursor.isBlank()) {
                return cursor;
            }
        }
        return null;
    }

    public record Group(
        String title,
        Integer scope,
        Integer scopeCount,
        Integer currentCount,
        List<Hit> books
    ) {

        public Group {
            books = List.copyOf(books);
        }

        static Group fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            List<Hit> hits = new ArrayList<>();
            for (JsonNode item : WereadJson.array(node, "books")) {
                Hit hit = Hit.fromJson(item);
                if (hit != null) {
                    hits.add(hit);
                }
            }
            return new Group(WereadJson.text(node, "title"), WereadJson.integer(node, "scope"),
                WereadJson.integer(node, "scopeCount"), WereadJson.integer(node, "currentCount"),
                hits);
        }
    }

    /**
     * 单条命中：{@code bookInfo} 是书籍卡片，{@code searchIdx} 是翻页游标。
     *
     * <p>外层也可能带 {@code readingCount}/{@code newRating} 等字段；这里保留原值，
     * 不做"外层优先还是内层优先"的猜测（缺失就为 null）。
     */
    public record Hit(
        String searchIdx,
        BookSummary bookInfo,
        Integer readingCount,
        Integer newRating,
        Integer newRatingCount,
        RatingDetail ratingDetail
    ) {

        static Hit fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new Hit(
                WereadJson.textOrNumber(node, "searchIdx"),
                BookSummary.fromJson(WereadJson.object(node, "bookInfo")),
                WereadJson.integer(node, "readingCount"),
                WereadJson.integer(node, "newRating"),
                WereadJson.integer(node, "newRatingCount"),
                RatingDetail.fromJson(WereadJson.object(node, "newRatingDetail")));
        }

        public String title() {
            return bookInfo != null ? bookInfo.title() : null;
        }
    }
}
