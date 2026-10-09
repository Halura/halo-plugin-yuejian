package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /book/getprogress} 的阅读进度（§7.2-4、§9.1-C02）。
 *
 * <p>单位口径（不得改写）：
 * <ul>
 *   <li>{@code progress} 是<b>整数百分比</b>，1 就是 1%，不做任何缩放；</li>
 *   <li>{@code recordReadingTime} 是<b>秒</b>；</li>
 *   <li>{@code finishTime} <b>只在 progress==100 时才可能存在</b>——没有它就是没有，
 *       不许用 {@code updateTime} 之类的字段假造读完日期。</li>
 * </ul>
 *
 * <p>本类不判断"是否读完"：状态机在 T06。这里只保证原始值没丢、单位没转错。
 */
public record BookProgress(
    String bookId,
    Long chapterUid,
    Integer chapterOffset,
    Integer progress,
    Long updateTime,
    Long recordReadingTime,
    Long finishTime,
    Boolean isStartReading,
    Long timestamp
) {

    public static BookProgress fromJson(JsonNode root) {
        JsonNode book = WereadJson.object(root, "book");
        // 资料里 bookId 写在回包根层（book.* 放进度字段）；内层缺失时回退到根层，
        // 两处都没有就是 null（不编造）。
        String bookId = WereadJson.text(book, "bookId");
        if (bookId == null) {
            bookId = WereadJson.text(root, "bookId");
        }
        return new BookProgress(
            bookId,
            WereadJson.longValue(book, "chapterUid"),
            WereadJson.integer(book, "chapterOffset"),
            WereadJson.integer(book, "progress"),
            WereadJson.longValue(book, "updateTime"),
            WereadJson.longValue(book, "recordReadingTime"),
            WereadJson.longValue(book, "finishTime"),
            WereadJson.flag(book, "isStartReading"),
            WereadJson.longValue(root, "timestamp"));
    }

    /** 有没有拿到任何进度证据（连 book 对象都没有时为 false）。 */
    public boolean hasEvidence() {
        return progress != null || updateTime != null || isStartReading != null;
    }

    /** 上游声明的读完时间是否存在（不代表"应该展示"）。 */
    public boolean hasFinishTime() {
        return finishTime != null;
    }
}
