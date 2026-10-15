package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /book/recommend} 的推荐列表（§7.2-10）。
 *
 * <p>翻页：用<b>最后一个有效的 {@code searchIdx}</b> 作为下一次的 {@code maxIdx}；
 * 没有可用游标就停止——<b>不允许自己 +12 冒充下一页</b>（那样会重复/跳过内容）。
 * 返回条目里 {@code type=0} 表示电子书。
 */
public record Recommendations(List<BookSummary> books) {

    public Recommendations {
        books = List.copyOf(books);
    }

    public static Recommendations fromJson(JsonNode root) {
        List<BookSummary> books = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "books")) {
            BookSummary book = BookSummary.fromJson(item);
            if (book != null) {
                books.add(book);
            }
        }
        return new Recommendations(books);
    }

    public boolean isEmpty() {
        return books.isEmpty();
    }

    /** 下一页游标：最后一个非空 searchIdx；没有则 null。 */
    public String nextCursor() {
        for (int index = books.size() - 1; index >= 0; index--) {
            String cursor = books.get(index).searchIdx();
            if (cursor != null && !cursor.isBlank()) {
                return cursor;
            }
        }
        return null;
    }
}
