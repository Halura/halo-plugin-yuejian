package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /book/chapterinfo} 的目录（§7.2-3）。
 *
 * <p>章节<b>按上游返回的顺序</b>保存（不重排）；{@code chapterUid} 是后续引用划线/想法时
 * 使用的稳定章节 ID，{@code level} 表示层级。{@code anchors} 的内层结构未在快照中证实，
 * 记录为 UNKNOWN 且不解析。
 *
 * <p>UNKNOWN：{@code price} 的单位（分或其它）与 {@code chapterUpdateTime}、
 * {@code synckey} 的语义未证实，这里一律原样保留整数值，不做换算。
 */
public record ChapterCatalog(
    String bookId,
    Long synckey,
    Long chapterUpdateTime,
    List<Chapter> chapters
) {

    public ChapterCatalog {
        chapters = List.copyOf(chapters);
    }

    public static ChapterCatalog fromJson(JsonNode root) {
        List<Chapter> chapters = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "chapters")) {
            Chapter chapter = Chapter.fromJson(item);
            if (chapter != null) {
                chapters.add(chapter);
            }
        }
        return new ChapterCatalog(WereadJson.text(root, "bookId"),
            WereadJson.longValue(root, "synckey"),
            WereadJson.longValue(root, "chapterUpdateTime"), chapters);
    }

    /** 按 chapterUid 找章节；找不到返回 null（调用方按"章节缺失"处理，不编造标题）。 */
    public Chapter byUid(Long chapterUid) {
        if (chapterUid == null) {
            return null;
        }
        for (Chapter chapter : chapters) {
            if (chapterUid.equals(chapter.chapterUid())) {
                return chapter;
            }
        }
        return null;
    }

    public record Chapter(
        Long chapterUid,
        Integer chapterIdx,
        String title,
        Integer wordCount,
        Integer level,
        Long updateTime,
        Integer price,
        Boolean paid,
        Boolean isMPChapter
    ) {

        static Chapter fromJson(JsonNode node) {
            if (node == null || !node.isObject()) {
                return null;
            }
            return new Chapter(
                WereadJson.longValue(node, "chapterUid"),
                WereadJson.integer(node, "chapterIdx"),
                WereadJson.text(node, "title"),
                WereadJson.integer(node, "wordCount"),
                WereadJson.integer(node, "level"),
                WereadJson.longValue(node, "updateTime"),
                WereadJson.integer(node, "price"),
                WereadJson.flag(node, "paid"),
                WereadJson.flag(node, "isMPChapter"));
        }
    }
}
