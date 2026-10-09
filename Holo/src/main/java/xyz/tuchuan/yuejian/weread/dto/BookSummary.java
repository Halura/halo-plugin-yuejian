package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * 搜索结果 / 推荐 / 相似推荐共用的书籍卡片。
 *
 * <p>三个端点的同名字段在这里取并集，缺失一律 null：{@code /store/search} 用
 * {@code books[].bookInfo}，{@code /book/recommend} 用扁平的 {@code books[]}，
 * {@code /book/similar} 用 {@code books[].book.bookInfo}。
 *
 * <p>单位口径：{@code newRating} 是 <b>0—100</b> 百分制（不是 10 分制、不是 5 星）；
 * {@code price} 是<b>分</b>；{@code searchIdx} 是该条目的翻页游标（只在结果集里有意义）。
 */
public record BookSummary(
    String bookId,
    String deepLink,
    String title,
    String author,
    String cover,
    String intro,
    String category,
    String publisher,
    Integer payType,
    Integer price,
    Boolean soldout,
    Integer readingCount,
    Integer newRating,
    Integer newRatingCount,
    RatingDetail ratingDetail,
    String reason,
    String searchIdx,
    Integer type
) {

    public static BookSummary fromJson(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new BookSummary(
            WereadJson.text(node, "bookId"),
            WereadJson.text(node, "deepLink"),
            WereadJson.text(node, "title"),
            WereadJson.text(node, "author"),
            WereadJson.text(node, "cover"),
            WereadJson.text(node, "intro"),
            WereadJson.text(node, "category"),
            WereadJson.text(node, "publisher"),
            WereadJson.integer(node, "payType"),
            WereadJson.integer(node, "price"),
            WereadJson.flag(node, "soldout"),
            WereadJson.integer(node, "readingCount"),
            WereadJson.integer(node, "newRating"),
            WereadJson.integer(node, "newRatingCount"),
            RatingDetail.fromJson(WereadJson.object(node, "newRatingDetail")),
            WereadJson.text(node, "reason"),
            WereadJson.textOrNumber(node, "searchIdx"),
            WereadJson.integer(node, "type"));
    }
}
