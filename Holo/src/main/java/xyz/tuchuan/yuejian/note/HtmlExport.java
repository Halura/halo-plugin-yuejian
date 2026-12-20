package xyz.tuchuan.yuejian.note;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;

/**
 * 单篇私人笔记导出（F05-5a：由 Markdown 改为 **HTML**）。
 *
 * <p>为什么导出也要过白名单：落库内容理论上已被 {@link HtmlSafety} 净化，但导出是**对外文件**，
 * 且历史记录可能早于净化器生效。这里再净化一次（幂等），保证导出的 HTML 永远不含脚本/事件；
 * 安全外链图片会保留引用，但导出为离线单文件：私有媒体图片不内嵌、离线打开不会显示。
 *
 * <p>正文来源：优先 {@code bodyHtml}（迁移后的唯一真身）；若尚未迁移（只有 {@code markdown}），
 * 用 {@link HtmlSafety#fromMarkdown} 现场渲染——**不让过渡期导出一片空白**。
 *
 * <p>响应头约定（用户要求 ⑤）：{@code Content-Disposition: attachment}、
 * {@code X-Content-Type-Options: nosniff}、{@code charset=utf-8}；文件名固定 {@code note-<entryId>.html}。
 */
public final class HtmlExport {

    private static final String EXPORT_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    private HtmlExport() {
    }

    /** 生成导出文件（内容 + 建议文件名），时区取默认值。 */
    public static ExportFile format(YuejianPrivateNote note, YuejianEntry entry) {
        return format(note, entry, ZoneId.of(YuejianConstants.DEFAULT_TIME_ZONE));
    }

    /** 生成导出文件；{@code zone} 为 null 时回退默认时区（T6 口径：按插件设置格式化）。 */
    public static ExportFile format(YuejianPrivateNote note, YuejianEntry entry, ZoneId zone) {
        DateTimeFormatter exportTime = DateTimeFormatter.ofPattern(EXPORT_TIME_PATTERN)
            .withZone(zone == null ? ZoneId.of(YuejianConstants.DEFAULT_TIME_ZONE) : zone);

        String noteTitle = note != null && note.getSpec() != null ? note.getSpec().getTitle() : null;
        String updatedAt = note != null && note.getSpec() != null
            && note.getSpec().getUpdatedAt() != null
            ? exportTime.format(note.getSpec().getUpdatedAt()) : "未知";
        String bookTitle = entry != null && entry.getSpec() != null
            && entry.getSpec().getTitle() != null ? entry.getSpec().getTitle() : "未知";
        String author = entry != null && entry.getSpec() != null
            && entry.getSpec().getAuthor() != null ? entry.getSpec().getAuthor() : "未知";

        String headTitle = (noteTitle == null || noteTitle.isBlank()) ? bookTitle : noteTitle;
        String body = resolveBody(note);
        String entryId = note != null && note.getMetadata() != null
            ? note.getMetadata().getName() : "unknown";

        String content = """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src http: https:">
            <title>%s</title>
            </head>
            <body>
            <h1>%s</h1>
            <p>书名：%s<br>作者：%s<br>修改时间：%s</p>
            <p>说明：这是单文件 HTML 导出。外链图片打开时由浏览器向第三方加载；在本站上传的私有图片不会内嵌到这个文件，离线或未登录时不会显示，需登录本站回到私人笔记查看。</p>
            <hr>
            <article>
            %s
            </article>
            </body>
            </html>
            """.formatted(escape(headTitle), escape(headTitle), escape(bookTitle), escape(author),
            escape(updatedAt), body);

        return new ExportFile(content, filename(entryId));
    }

    /** 正文：优先 bodyHtml（再净化一次）；没有则用 legacy markdown 现场渲染。 */
    static String resolveBody(YuejianPrivateNote note) {
        var spec = note == null ? null : note.getSpec();
        if (spec == null) {
            return "";
        }
        String html = spec.getBodyHtml();
        if (html != null && !html.isBlank()) {
            return HtmlSafety.sanitize(html);
        }
        return HtmlSafety.fromMarkdown(spec.getLegacyMarkdown());
    }

    /** 固定文件名：{@code note-<entryId>.html}（entryId 是稳定 ID，字符集安全）。 */
    public static String filename(String entryId) {
        String safe = entryId == null || entryId.isBlank() ? "unknown"
            : entryId.replaceAll("[^A-Za-z0-9_.-]", "-");
        return "note-" + safe + ".html";
    }

    /** Content-Disposition：ASCII 回退 + RFC 5987 UTF-8 文件名。 */
    public static String contentDisposition(String filename) {
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
        String ascii = filename.replaceAll("[^A-Za-z0-9_.-]", "-");
        return "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + encoded;
    }

    /** 头部文本转义（只用于我们自己拼的标题/书名，正文走白名单）。 */
    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replaceAll("[\\p{Cntrl}&&[^\\n\\t]]+", " ").strip();
    }

    /** 导出结果：内容（HTML）+ 建议文件名。 */
    public record ExportFile(String content, String filename) {
    }
}
