package xyz.tuchuan.yuejian.note;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;

/**
 * MarkdownExport 单元测试：逐字导出、UTF-8/Emoji、头部信息、文件名安全与 Content-Disposition。
 */
class MarkdownExportTest {

    private static YuejianPrivateNote note(String title, String markdown, Instant updatedAt) {
        YuejianPrivateNote n = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName("e-test");
        YuejianPrivateNote.YuejianPrivateNoteSpec spec =
            new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-test");
        spec.setTitle(title);
        spec.setMarkdown(markdown);
        spec.setUpdatedAt(updatedAt);
        n.setMetadata(metadata);
        n.setSpec(spec);
        return n;
    }

    private static YuejianEntry entry(String title, String author) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName("e-test");
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setTitle(title);
        spec.setAuthor(author);
        e.setMetadata(metadata);
        e.setSpec(spec);
        return e;
    }

    @Test
    void exportsBodyVerbatim() {
        // §5.3 验收：导出与保存内容逐字一致
        String markdown = "第一段\n\n- 列表\n\n```\ncode\n```\n尾行无换行";
        MarkdownExport.ExportFile file =
            MarkdownExport.format(note("我的笔记", markdown, null), entry("三体", "刘慈欣"));
        assertThat(file.content()).endsWith(markdown);
        assertThat(file.content()).startsWith("# 我的笔记");
    }

    @Test
    void utf8AndEmojiSurviveVerbatim() {
        String markdown = "emoji 🎉🈶 中文「引号」— 破折号\t制表符\n换行";
        MarkdownExport.ExportFile file =
            MarkdownExport.format(note("标题", markdown, null), entry("书", "作者"));
        assertThat(file.content()).contains(markdown);
    }

    @Test
    void headerContainsBookAuthorTime() {
        MarkdownExport.ExportFile file = MarkdownExport.format(
            note("笔记标题", "正文", Instant.parse("2026-10-09T00:30:00Z")),
            entry("围城", "钱锺书"));
        assertThat(file.content())
            .contains("书名：围城")
            .contains("作者：钱锺书")
            .contains("修改时间：2026-10-09 08:30:00"); // UTC → Asia/Shanghai
        String[] parts = file.content().split(MarkdownExport.SEPARATOR, -1);
        assertThat(parts).hasSize(3);
        assertThat(parts[1]).contains("书名：").contains("作者：").contains("修改时间：");
    }

    @Test
    void blankNoteTitleFallsBackToBookTitle() {
        MarkdownExport.ExportFile file =
            MarkdownExport.format(note("", "正文", null), entry("书名占位", "作者"));
        assertThat(file.content()).startsWith("# 书名占位");
        assertThat(file.filename()).startsWith("书名占位");
    }

    @Test
    void missingEntryShowsUnknownPlaceholders() {
        MarkdownExport.ExportFile file = MarkdownExport.format(note("标题", "正文", null), null);
        assertThat(file.content()).contains("书名：未知").contains("作者：未知");
    }

    @Test
    void missingNoteExportsSkeleton() {
        // 未创建笔记也允许导出骨架（§5.3 未创建状态）
        MarkdownExport.ExportFile file = MarkdownExport.format(null, entry("书", "作者"));
        assertThat(file.content()).startsWith("# 书").contains("书名：书").endsWith("");
        assertThat(file.filename()).isEqualTo("书.md");
    }

    @Test
    void safeFilenameStripsPathAndControlChars() {
        // 不保留可伪装父目录的前导点，也不截断 Unicode 代理对。
        assertThat(MarkdownExport.safeFilename("../../etc/passwd", "e-1"))
            .isEqualTo("etc-passwd.md");
        assertThat(MarkdownExport.safeFilename("a/b\\c", "e-1")).isEqualTo("a-b-c.md");
        assertThat(MarkdownExport.safeFilename("title\u0007bell", "e-1")).isEqualTo("title-bell.md");
        assertThat(MarkdownExport.safeFilename("正常中文", "e-1")).isEqualTo("正常中文.md");
        assertThat(MarkdownExport.safeFilename("a.b_c", "e-1")).isEqualTo("a.b_c.md");
    }

    @Test
    void safeFilenameNeverContainsPathSeparatorsOrControlChars() {
        // 不变式断言：任何输入都不产生路径分隔符/控制字符/引号（Content-Disposition 注入防护）
        for (String evil : new String[] {"../../etc/passwd", "a/b\\c\"; x=y", "t\u0000\u001Bx", "..\\..\\win"}) {
            String name = MarkdownExport.safeFilename(evil, "e-1");
            assertThat(name).doesNotContain("/").doesNotContain("\\");
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                assertThat(c >= 0x20 && c != '"').as("char in %s", name).isTrue();
            }
        }
    }

    @Test
    void safeFilenameEmptyFallsBackToEntryIdAndTruncates() {
        assertThat(MarkdownExport.safeFilename("***", "e-fallback")).isEqualTo("e-fallback.md");
        String longName = "长".repeat(120);
        assertThat(MarkdownExport.safeFilename(longName, "e-1"))
            .hasSize(83); // 80 + ".md"
    }

    @Test
    void filenameDoesNotCutSurrogateOrPermitDotOnlyName() {
        String result = MarkdownExport.safeFilename("🎉".repeat(79) + "汉🎉", "e-1");
        assertThat(result).endsWith("汉.md");
        assertThat(result.codePoints().filter(c -> c == 0xFFFD).count()).isZero();
        assertThat(MarkdownExport.safeFilename("..", "e-1")).isEqualTo("e-1.md");
    }

    @Test
    void contentDispositionUsesRfc5987Encoding() {
        String value = MarkdownExport.contentDisposition("中文名.md");
        assertThat(value).startsWith("attachment; filename=\"export.md\"; filename*=UTF-8''");
        assertThat(value).doesNotContain("中文名"); // 原文不出现在头值（注入防护）
        assertThat(value).endsWith(".md");
        assertThat(MarkdownExport.contentDisposition("plain.md"))
            .isEqualTo("attachment; filename=\"export.md\"; filename*=UTF-8''plain.md");
    }

    @Test
    @DisplayName("T6：导出头部时间按传入时区格式化（修复前硬编码 Asia/Shanghai）")
    void exportTimeUsesGivenZone() {
        java.time.Instant updatedAt = java.time.Instant.parse("2026-10-25T16:30:00Z");
        var note = note("标题", "正文", updatedAt);
        var entry = entry("书名", "作者");

        var shanghai = MarkdownExport.format(note, entry, java.time.ZoneId.of("Asia/Shanghai"));
        var utc = MarkdownExport.format(note, entry, java.time.ZoneId.of("UTC"));
        var la = MarkdownExport.format(note, entry,
            java.time.ZoneId.of("America/Los_Angeles"));

        // 上海 2026-10-26 00:30:00 / UTC 2026-10-25 16:30:00 / 洛杉矶 2026-10-25 09:30:00
        org.assertj.core.api.Assertions.assertThat(shanghai.content())
            .contains("2026-10-26 00:30:00");
        org.assertj.core.api.Assertions.assertThat(utc.content())
            .contains("2026-10-25 16:30:00");
        org.assertj.core.api.Assertions.assertThat(la.content())
            .contains("2026-10-25 09:30:00");
        // 不传时区时保持原有默认（Asia/Shanghai）行为
        org.assertj.core.api.Assertions.assertThat(MarkdownExport.format(note, entry).content())
            .isEqualTo(shanghai.content());
    }
}
