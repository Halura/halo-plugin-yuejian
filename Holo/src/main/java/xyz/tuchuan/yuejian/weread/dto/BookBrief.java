package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * 书籍的精简标识（{@code {title, author, cover}}；部分端点还会带 {@code bookId}）。
 *
 * <p>用于书架条目内嵌的 book、笔记本概览的书籍信息和统计里的"读得最久的书"。
 */
public record BookBrief(String bookId, String title, String author, String cover) {

    public static BookBrief fromJson(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new BookBrief(WereadJson.text(node, "bookId"), WereadJson.text(node, "title"),
            WereadJson.text(node, "author"), WereadJson.text(node, "cover"));
    }
}
