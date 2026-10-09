package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /user/notebooks} 的笔记本概览（§7.2-5、§2.4 笔记统计口径）。
 *
 * <p>翻页：只有 {@code hasMore==1} 时才有下一页，游标是<b>当前页最后一项的 {@code sort}</b>；
 * <b>不使用 offset/limit</b>，也<b>不把当前页当全部</b>（§7.2-5）。
 *
 * <p>计数口径：{@code noteCount} 只是划线条数；单本书的笔记总数 =
 * {@code reviewCount + noteCount + bookmarkCount}（{@code reviewCount} 已含个人点评，
 * 不重复相加）。{@code /user/notebooks} <b>不返回 highlightCount</b>。
 *
 * <p>注意 {@code readingProgress} 与 {@code /book/getprogress} 的 progress 同为整数百分比，
 * 此处只保留原值，不判断阅读状态（状态机在 T06）。
 */
public record NotebookOverview(
    Integer totalBookCount,
    Integer totalNoteCount,
    Boolean hasMore,
    List<Notebook> books
) {

    public NotebookOverview {
        books = List.copyOf(books);
    }

    public static NotebookOverview fromJson(JsonNode root) {
        List<Notebook> books = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "books")) {
            Notebook notebook = Notebook.fromJson(item);
            if (notebook != null) {
                books.add(notebook);
            }
        }
        return new NotebookOverview(
            WereadJson.integer(root, "totalBookCount"),
            WereadJson.integer(root, "totalNoteCount"),
            WereadJson.flag(root, "hasMore"),
            books);
    }

    /** 还有下一页（上游没给 hasMore 时按"没有"处理，宁可少取也不死循环）。 */
    public boolean hasNextPage() {
        return Boolean.TRUE.equals(hasMore);
    }

    /** 下一页游标：当前页最后一项的 sort；没有条目或没有 sort 时为 null（停止）。 */
    public String nextCursor() {
        for (int index = books.size() - 1; index >= 0; index--) {
            String sort = books.get(index).sort();
            if (sort != null && !sort.isBlank()) {
                return sort;
            }
        }
        return null;
    }

    /** 本页声明的笔记合计（按口径求和，null 当 0）。 */
    public int noteSum() {
        int sum = 0;
        for (Notebook notebook : books) {
            sum += notebook.noteSum();
        }
        return sum;
    }

    public record Notebook(
        String bookId,
        BookBrief book,
        Integer reviewCount,
        Integer noteCount,
        Integer bookmarkCount,
        Integer readingProgress,
        Boolean markedStatus,
        String sort
    ) {

        static Notebook fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new Notebook(
                WereadJson.text(node, "bookId"),
                BookBrief.fromJson(WereadJson.object(node, "book")),
                WereadJson.integer(node, "reviewCount"),
                WereadJson.integer(node, "noteCount"),
                WereadJson.integer(node, "bookmarkCount"),
                WereadJson.integer(node, "readingProgress"),
                WereadJson.flag(node, "markedStatus"),
                WereadJson.textOrNumber(node, "sort"));
        }

        /** 单本书的笔记合计：reviewCount + noteCount + bookmarkCount。 */
        public int noteSum() {
            return orZero(reviewCount) + orZero(noteCount) + orZero(bookmarkCount);
        }

        private static int orZero(Integer value) {
            return value == null ? 0 : value;
        }
    }
}
