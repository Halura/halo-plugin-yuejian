package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /book/bookmarklist} 的划线与章节（§7.2-6、§2.4）。
 *
 * <p>三个必须记住的上游事实：
 * <ol>
 *   <li>接口名字里有 bookmark，但 {@code updated[]} 返回的是<b>划线</b>（已过滤书签，type=0）；</li>
 *   <li>{@code bookmarkId} 是稳定去重键；</li>
 *   <li><b>书签内容不可导出</b>——没有正文可用时不能编造，只能展示计数。</li>
 * </ol>
 *
 * <p>UNKNOWN：本次调用返回的是全量还是增量（由真实样本核验，见 weread-contract.md 的缺口表）。
 */
public record BookmarkList(
    List<Bookmark> updated,
    List<ChapterRef> chapters,
    BookBrief book,
    String bookId
) {

    public BookmarkList {
        updated = List.copyOf(updated);
        chapters = List.copyOf(chapters);
    }

    public static BookmarkList fromJson(JsonNode root) {
        List<Bookmark> updated = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "updated")) {
            Bookmark bookmark = Bookmark.fromJson(item);
            if (bookmark != null) {
                updated.add(bookmark);
            }
        }
        List<ChapterRef> chapters = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "chapters")) {
            ChapterRef chapter = ChapterRef.fromJson(item);
            if (chapter != null) {
                chapters.add(chapter);
            }
        }
        JsonNode book = WereadJson.object(root, "book");
        return new BookmarkList(updated, chapters, BookBrief.fromJson(book),
            WereadJson.text(root, "bookId") != null ? WereadJson.text(root, "bookId")
                : WereadJson.text(book, "bookId"));
    }

    /** 章节标题：找不到就 null，调用方按"未标注章节"处理，不自动配对。 */
    public String chapterTitle(Long chapterUid) {
        if (chapterUid == null) {
            return null;
        }
        for (ChapterRef chapter : chapters) {
            if (chapterUid.equals(chapter.chapterUid())) {
                return chapter.title();
            }
        }
        return null;
    }

    /**
     * 按 {@code bookmarkId} 去重：保留首次出现的顺序；没有 ID 的条目<b>不被丢弃</b>
     * （丢掉就无法向上游核对），但也不参与去重判定。
     */
    public List<Bookmark> deduplicated() {
        List<Bookmark> result = new ArrayList<>(updated.size());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Bookmark bookmark : updated) {
            String id = bookmark.bookmarkId();
            if (id == null || id.isBlank()) {
                result.add(bookmark);
                continue;
            }
            if (seen.add(id)) {
                result.add(bookmark);
            }
        }
        return List.copyOf(result);
    }

    public record Bookmark(
        String bookmarkId,
        String bookId,
        Long chapterUid,
        String markText,
        Long createTime,
        Integer type,
        String range,
        Integer colorStyle
    ) {

        static Bookmark fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new Bookmark(
                WereadJson.text(node, "bookmarkId"),
                WereadJson.text(node, "bookId"),
                WereadJson.longValue(node, "chapterUid"),
                WereadJson.text(node, "markText"),
                WereadJson.longValue(node, "createTime"),
                WereadJson.integer(node, "type"),
                WereadJson.text(node, "range"),
                WereadJson.integer(node, "colorStyle"));
        }

        /** type==0 表示被过滤掉的书签；这里只记录原始值，不据此丢弃数据。 */
        public boolean typeIsBookmark() {
            return type != null && type == 0;
        }
    }

    /** 划线引用的章节；只有 uid/idx/title。 */
    public record ChapterRef(Long chapterUid, Integer chapterIdx, String title) {

        static ChapterRef fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new ChapterRef(
                WereadJson.longValue(node, "chapterUid"),
                WereadJson.integer(node, "chapterIdx"),
                WereadJson.text(node, "title"));
        }
    }
}
