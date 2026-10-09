package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /book/similar} 的相似推荐（§7.2-11、§9.1-C17）。
 *
 * <p>上游实际转发的是 {@code /book/detailinfo?listtypes=2&synckey=0}，底层要求
 * listTypes/synckey/maxIdx/count 长度一致；所以 {@code count} 与 {@code maxIdx}
 * <b>必须显式传</b>（不能依赖默认值）。翻页要带上一次的 {@code sessionId}
 * 与<b>最后一条的 {@code idx}</b>。
 *
 * <p>回包结构是 {@code booksimilar.books[].{idx, book.bookInfo}}，
 * 这里的 {@code sessionId} 来自 {@code booksimilar.sessionId}。
 */
public record SimilarBooks(String sessionId, List<Item> books) {

    public SimilarBooks {
        books = List.copyOf(books);
    }

    public static SimilarBooks fromJson(JsonNode root) {
        JsonNode similar = WereadJson.object(root, "booksimilar");
        List<Item> books = new ArrayList<>();
        for (JsonNode item : WereadJson.array(similar, "books")) {
            Item parsed = Item.fromJson(item);
            if (parsed != null) {
                books.add(parsed);
            }
        }
        return new SimilarBooks(WereadJson.textOrNumber(similar, "sessionId"), books);
    }

    public boolean isEmpty() {
        return books.isEmpty();
    }

    /** 下一页游标：最后一条的 idx；没有则 null（停止）。 */
    public String nextCursor() {
        for (int index = books.size() - 1; index >= 0; index--) {
            String cursor = books.get(index).idx();
            if (cursor != null && !cursor.isBlank()) {
                return cursor;
            }
        }
        return null;
    }

    /** {@code idx} 是翻页游标（数字），{@code book.bookInfo} 是书籍卡片。 */
    public record Item(String idx, BookSummary bookInfo) {

        static Item fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            JsonNode book = WereadJson.object(node, "book");
            return new Item(WereadJson.textOrNumber(node, "idx"),
                BookSummary.fromJson(WereadJson.object(book, "bookInfo")));
        }

        public String title() {
            return bookInfo != null ? bookInfo.title() : null;
        }
    }
}
