package xyz.tuchuan.yuejian.note;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;

/**
 * F05-5a：导出现在是 **HTML**（原 Markdown 导出的等价覆盖，按 HTML 语义改写）。
 *
 * <p>覆盖：正文来源（bodyHtml 优先 / 未迁移回退 markdown）、再净化、头部转义、文件名、
 * Content-Disposition、时区格式化（T6 口径）、空数据兜底。
 */
@DisplayName("F05-5a HTML 导出")
class HtmlExportTest {

    private static YuejianPrivateNote note(String title, String bodyHtml, String legacyMarkdown,
        Instant updatedAt) {
        YuejianPrivateNote note = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName("e-abc123");
        note.setMetadata(metadata);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-abc123");
        spec.setTitle(title);
        spec.setBodyHtml(bodyHtml);
        spec.setLegacyMarkdown(legacyMarkdown);
        spec.setUpdatedAt(updatedAt);
        note.setSpec(spec);
        return note;
    }

    private static YuejianEntry entry(String bookTitle, String author) {
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName("e-abc123");
        entry.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setTitle(bookTitle);
        spec.setAuthor(author);
        entry.setSpec(spec);
        return entry;
    }

    @Test
    @DisplayName("正文取自 bodyHtml，包在 article 里；标题与书名列在头部")
    void usesBodyHtml() {
        var file = HtmlExport.format(
            note("我的标题", "<p>正文</p>", "旧 Markdown", Instant.parse("2026-10-01T00:00:00Z")),
            entry("书名", "作者"));

        assertThat(file.content()).contains("<h1>我的标题</h1>", "书名：书名", "作者：作者",
            "<article>", "<p>正文</p>", "<meta charset=\"utf-8\">");
        assertThat(file.content()).doesNotContain("旧 Markdown");
    }

    @Test
    @DisplayName("未迁移记录（只有 markdown）回退现场渲染，导出不会空白")
    void fallsBackToLegacyMarkdown() {
        YuejianPrivateNote legacy = note("标题", null, null, Instant.now());
        legacy.getSpec().setLegacyMarkdown("# 旧标题\n\n- 项");
        var file = HtmlExport.format(legacy, entry("书", "人"));

        assertThat(file.content()).contains("<h1>旧标题</h1>", "<li>项</li>");
    }

    @Test
    @DisplayName("导出前再净化：脚本/javascript 被剥，安全外链保留；私有媒体引用不内嵌")
    void sanitizesAgain() {
        String privateUrl = "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/e-"
            + "a".repeat(64) + "/images/med_" + "b".repeat(32);
        var file = HtmlExport.format(note("标题",
            "<p>正文</p><script>alert(1)</script><img src=\"https://cdn.example/x.png\">"
                + "<img src=\"" + privateUrl + "\">"
                + "<img src=\"javascript:alert(3)\" onerror=\"alert(4)\">"
                + "<a href=\"javascript:alert(2)\">坏</a>", null, Instant.now()), entry("书", "人"));

        assertThat(file.content()).contains("<p>正文</p>",
            "<img src=\"https://cdn.example/x.png\">", "<img src=\"" + privateUrl + "\">",
            "不会内嵌到这个文件")
            .doesNotContain("<script", "javascript:", "onerror", "data:image", "base64,");
    }

    @Test
    @DisplayName("头部字段转义：标题里的尖括号不会破坏文档结构")
    void escapesHeaderFields() {
        var file = HtmlExport.format(note("<b>不是标签</b>", "<p>x</p>", null, Instant.now()),
            entry("书<1>", "作者 & 合著"));

        assertThat(file.content()).contains("&lt;b&gt;不是标签&lt;/b&gt;")
            .doesNotContain("<b>不是标签</b>");
        assertThat(file.content()).contains("书&lt;1&gt;", "作者 &amp; 合著");
    }

    @Test
    @DisplayName("文件名固定 note-<entryId>.html")
    void filenameIsDerivedFromEntryId() {
        assertThat(HtmlExport.filename("e-abc123")).isEqualTo("note-e-abc123.html");
        assertThat(HtmlExport.filename(null)).isEqualTo("note-unknown.html");
        assertThat(HtmlExport.filename("e/weird name")).isEqualTo("note-e-weird-name.html");
    }

    @Test
    @DisplayName("Content-Disposition：attachment + ASCII 回退 + filename* UTF-8")
    void contentDisposition() {
        String header = HtmlExport.contentDisposition("note-e-abc123.html");

        assertThat(header).startsWith("attachment;").contains("filename=\"note-e-abc123.html\"")
            .contains("filename*=UTF-8''note-e-abc123.html");
    }

    @Test
    @DisplayName("T6 回归：导出头部时间按传入时区格式化（不硬编码 Asia/Shanghai）")
    void formatsTimeInGivenZone() {
        Instant at = Instant.parse("2026-10-24T16:30:00Z");
        var shanghai = HtmlExport.format(note("t", "<p>x</p>", null, at), entry("b", "a"),
            ZoneId.of("Asia/Shanghai"));
        var utc = HtmlExport.format(note("t", "<p>x</p>", null, at), entry("b", "a"),
            ZoneId.of("UTC"));

        assertThat(shanghai.content()).contains("修改时间：2026-10-25 00:30:00");
        assertThat(utc.content()).contains("修改时间：2026-10-24 16:30:00");
    }

    @Test
    @DisplayName("空数据兜底：note/entry 为 null 不抛异常，正文为空")
    void toleratesMissingData() {
        var file = HtmlExport.format(null, null);

        assertThat(file.content()).contains("<article>", "<h1>未知</h1>");
        assertThat(file.filename()).isEqualTo("note-unknown.html");
    }

    @Test
    @DisplayName("未知时间显示「未知」，不抛异常")
    void unknownTime() {
        var file = HtmlExport.format(note("t", "<p>x</p>", null, null), entry("b", "a"));

        assertThat(file.content()).contains("修改时间：未知");
    }

    @Test
    @DisplayName("导出文档自带 CSP 元信息（default-src 'none'），离线打开也不会拉外部资源")
    void carriesRestrictiveCsp() {
        var file = HtmlExport.format(note("t", "<p>x</p>", null, Instant.now()), entry("b", "a"));

        assertThat(file.content()).contains("Content-Security-Policy")
            .contains("default-src 'none'", "img-src http: https:")
            .doesNotContain("script-src", "default-src *");
    }

    @Test
    @DisplayName("正文里的空前缀/空白 legacyMarkdown 不会覆盖 bodyHtml")
    void blankLegacyDoesNotOverrideBody() {
        var file = HtmlExport.format(note("t", "<p>真身</p>", "   ", Instant.now()), entry("b", "a"));

        assertThat(file.content()).contains("<p>真身</p>");
    }

    @Test
    @DisplayName("entryId 里的控制字符不会进文件名（防头注入）")
    void controlCharsInEntryIdAreStripped() {
        assertThat(HtmlExport.filename("e-1\r\nX-Evil: 1")).isEqualTo("note-e-1--X-Evil--1.html");
    }
}
