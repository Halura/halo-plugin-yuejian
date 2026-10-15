package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /book/info} 的书籍详情（§7.2-2）。
 *
 * <p>单位口径：{@code newRating} 是 <b>0—100</b> 百分制，不折算成 10 分制也不折算成星级；
 * {@code price} 是<b>分</b>。没有值的字段保持 null，<b>不编造</b>（§7.2-2）。
 *
 * <p>UNKNOWN：{@code publishTime} 的类型在技能快照里没有证实，可能是纪元秒也可能是
 * 格式化字符串，所以这里两个字段都保留：{@code publishTime}（原文）与
 * {@code publishTimeEpochSeconds}（只在确实是整数时填），<b>不做任何换算</b>。
 */
public record BookDetail(
    String bookId,
    String deepLink,
    String title,
    String author,
    String translator,
    String cover,
    String intro,
    String category,
    String publisher,
    String publishTime,
    Long publishTimeEpochSeconds,
    String isbn,
    Integer wordCount,
    Integer newRating,
    Integer newRatingCount,
    RatingDetail ratingDetail
) {

    public static BookDetail fromJson(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new BookDetail(
            WereadJson.text(node, "bookId"),
            WereadJson.text(node, "deepLink"),
            WereadJson.text(node, "title"),
            WereadJson.text(node, "author"),
            WereadJson.text(node, "translator"),
            WereadJson.text(node, "cover"),
            WereadJson.text(node, "intro"),
            WereadJson.text(node, "category"),
            WereadJson.text(node, "publisher"),
            WereadJson.text(node, "publishTime"),
            WereadJson.longValue(node, "publishTime"),
            WereadJson.text(node, "isbn"),
            WereadJson.integer(node, "wordCount"),
            WereadJson.integer(node, "newRating"),
            WereadJson.integer(node, "newRatingCount"),
            RatingDetail.fromJson(WereadJson.object(node, "newRatingDetail")));
    }

    /** 有没有任何可用于展示的标题信息（用于"信息缺失"判定，不编造）。 */
    public boolean hasTitle() {
        return title != null && !title.isBlank();
    }
}
