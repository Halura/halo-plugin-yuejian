package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /review/list/mine} 的想法/点评（§7.2-7、§2.4）。
 *
 * <p>参数名是<b>小写 {@code bookid}</b>（写成 bookId 会被上游当成未知参数，看起来像"没数据"）；
 * 翻页用<b>回包自带的 {@code synckey} + hasMore</b>，不是 offset/limit。
 *
 * <p>{@code abstract} 是 Java 关键字，映射为 {@link Review#abstractText()}：
 * <b>只有能定位到原文时上游才给这个字段</b>。没有它时想法单独展示，
 * <b>不允许按相近文本自动配对</b>（§2.4），也不允许编造"原文"。
 */
public record MyReviews(
    List<Review> reviews,
    Integer totalCount,
    Boolean hasMore,
    String synckey
) {

    public MyReviews {
        reviews = List.copyOf(reviews);
    }

    public static MyReviews fromJson(JsonNode root) {
        List<Review> reviews = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "reviews")) {
            // 资料声明的结构是 reviews[].review.*（嵌套一层）。这里同时容忍 reviews[] 直接
            // 就是想法对象（item 自身带 reviewId）的形态：宁可多容忍一种已知可能的结构，
            // 也不要因为形态变化把整页想法静默丢成空列表。
            JsonNode nested = WereadJson.object(item, "review");
            JsonNode target = nested != null ? nested
                : (item != null && item.isObject() && item.hasNonNull("reviewId") ? item : null);
            Review review = Review.fromJson(target);
            if (review != null) {
                reviews.add(review);
            }
        }
        return new MyReviews(reviews,
            WereadJson.integer(root, "totalCount"),
            WereadJson.flag(root, "hasMore"),
            WereadJson.textOrNumber(root, "synckey"));
    }

    public boolean hasNextPage() {
        return Boolean.TRUE.equals(hasMore);
    }

    /** 下一页游标：回包 synckey（未给或与请求相同由 {@code CursorPager} 终止）。 */
    public String nextCursor() {
        return synckey;
    }

    public record Review(
        String reviewId,
        String content,
        String abstractText,
        String range,
        Long chapterUid,
        Integer chapterIdx,
        Long createTime,
        Integer star,
        String chapterName,
        Boolean isFinish
    ) {

        static Review fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new Review(
                WereadJson.text(node, "reviewId"),
                WereadJson.text(node, "content"),
                WereadJson.text(node, "abstract"),
                WereadJson.text(node, "range"),
                WereadJson.longValue(node, "chapterUid"),
                WereadJson.integer(node, "chapterIdx"),
                WereadJson.longValue(node, "createTime"),
                WereadJson.integer(node, "star"),
                WereadJson.text(node, "chapterName"),
                WereadJson.flag(node, "isFinish"));
        }

        /** 有可定位原文时才算"原文+想法"；否则想法单独展示。 */
        public boolean hasAbstract() {
            return abstractText != null && !abstractText.isBlank();
        }

        /** star 的 -1 表示无评分；null 表示上游没给。两者都要与 0 区分。 */
        public boolean hasStar() {
            return star != null && star >= 0;
        }

        /** 章节名缺失 → 调用方归入"未标注章节"。 */
        public String chapterLabel() {
            return chapterName;
        }
    }
}
