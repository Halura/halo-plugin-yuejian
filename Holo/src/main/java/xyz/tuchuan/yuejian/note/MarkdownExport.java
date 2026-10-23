package xyz.tuchuan.yuejian.note;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;

/**
 * 单篇私人笔记导出（DEVELOPMENT_PLAN.md §5.3）。
 *
 * <p>导出是<strong>逐字复制</strong>：正文不做任何渲染/转义/改写，
 * 文件为 UTF-8 纯文本 Markdown。头部信息（标题/书名/作者/修改时间）与正文之间
 * 用固定分隔线隔开，便于逐字验收比对。
 *
 * <p>文件名安全：去除路径分隔符与控制字符，压缩空白，空标题回退书名再回退条目 ID，
 * 防止 Content-Disposition 注入。
 */
public final class MarkdownExport {

    /** 导出头部与正文之间的分隔线（正文为空也存在，保证格式稳定）。 */
    static final String SEPARATOR = "\n\n---\n\n";

    /** 时间格式固定；时区由调用方按插件设置传入（T6，修复前硬编码 Asia/Shanghai）。 */
    private static final String EXPORT_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    private MarkdownExport() {
    }

    /**
     * 生成导出文件（内容 + 建议文件名）。
     *
     * @param note 私人笔记（可为 null：仍允许导出骨架，正文为空）
     * @param entry 关联条目（可为 null：书名/作者显示"未知"）
     */
    public static ExportFile format(YuejianPrivateNote note, YuejianEntry entry) {
        return format(note, entry, ZoneId.of(xyz.tuchuan.yuejian.YuejianConstants.DEFAULT_TIME_ZONE));
    }

    /**
     * 生成导出文件（按指定时区格式化"最后更新"时间）。
     *
     * @param zone 插件设置里解析出的时区；为 {@code null} 时回退默认时区
     */
    public static ExportFile format(YuejianPrivateNote note, YuejianEntry entry, ZoneId zone) {
        DateTimeFormatter exportTime = DateTimeFormatter.ofPattern(EXPORT_TIME_PATTERN)
            .withZone(zone == null
                ? ZoneId.of(xyz.tuchuan.yuejian.YuejianConstants.DEFAULT_TIME_ZONE) : zone);
        String noteTitle = note != null && note.getSpec() != null
            ? note.getSpec().getTitle() : null;
        String markdown = note != null && note.getSpec() != null
            ? note.getSpec().getMarkdown() : "";
        String updatedAt = note != null && note.getSpec() != null
            && note.getSpec().getUpdatedAt() != null
            ? exportTime.format(note.getSpec().getUpdatedAt()) : "未知";

        String bookTitle = entry != null && entry.getSpec() != null
            && entry.getSpec().getTitle() != null ? entry.getSpec().getTitle() : "未知";
        String author = entry != null && entry.getSpec() != null
            && entry.getSpec().getAuthor() != null ? entry.getSpec().getAuthor() : "未知";

        String headTitle = (noteTitle == null || noteTitle.isBlank()) ? bookTitle : noteTitle;
        StringBuilder content = new StringBuilder();
        content.append("# ").append(singleLine(headTitle)).append(SEPARATOR);
        content.append("书名：").append(singleLine(bookTitle)).append('\n');
        content.append("作者：").append(singleLine(author)).append('\n');
        content.append("修改时间：").append(updatedAt).append(SEPARATOR);
        content.append(markdown == null ? "" : markdown);

        String entryId = note != null ? note.getMetadata().getName() : "unknown";
        return new ExportFile(content.toString(), safeFilename(headTitle, entryId));
    }

    /**
     * Content-Disposition 头值：ASCII 回退 + RFC 5987 UTF-8 文件名。
     */
    public static String contentDisposition(String filename) {
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8)
            .replace("+", "%20");
        return "attachment; filename=\"export.md\"; filename*=UTF-8''" + encoded;
    }

    /**
     * 安全文件名：只保留安全字符，其余压成 "-"；控制字符与路径分隔符直接去除。
     */
    static String safeFilename(String title, String entryId) {
        String base = title == null || title.isBlank() ? entryId : title;
        StringBuilder sb = new StringBuilder();
        boolean lastDash = false;
        for (int i = 0; i < base.length();) {
            int c = base.codePointAt(i);
            i += Character.charCount(c);
            boolean safe = Character.isLetterOrDigit(c) || c == '_' || c == '.';
            if (!safe || Character.getType(c) == Character.FORMAT || c == '/' || c == '\\') {
                if (sb.length() > 0 && !lastDash) {
                    sb.append('-');
                    lastDash = true;
                }
            } else {
                sb.appendCodePoint(c);
                lastDash = false;
            }
            if (sb.codePointCount(0, sb.length()) >= 80) {
                break;
            }
        }
        String name = sb.toString().replaceAll("^[.\\-]+|[.\\-]+$", "");
        return (name.isBlank() ? entryId : name) + ".md";
    }

    private static String singleLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\p{Cf}]+", " ").strip();
    }

    /** 导出结果：内容（逐字正文）+ 建议文件名。 */
    public record ExportFile(String content, String filename) {
    }
}
