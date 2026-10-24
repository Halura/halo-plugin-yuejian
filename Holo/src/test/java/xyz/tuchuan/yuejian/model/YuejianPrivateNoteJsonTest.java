package xyz.tuchuan.yuejian.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * F05-2：私人笔记模型新增 HTML 字段后的**落库兼容性**。
 *
 * <p>【为什么需要】已落库的记录 JSON 里只有 {@code markdown}，没有 {@code bodyHtml}。
 * 如果新模型读旧记录会崩、或把旧内容读丢，F05-4 的迁移就没有输入。这里用 Jackson 直接
 * 反序列化两种形状，把「旧记录可读」「新字段可落」「两个键过渡期共存」变成可重跑的检查。
 *
 * <p>【不能证明什么】这不是 Halo 的 {@code JSONExtensionConverter} 本体——
 * 真实实例上的读写仍要由 F05-4 的运行态验收覆盖（迁移 → 备份恢复 → 数据一致）。
 */
@DisplayName("F05-2 私人笔记模型：HTML 字段的落库兼容性")
class YuejianPrivateNoteJsonTest {

    private static final ObjectMapper JSON = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .build();

    @Test
    @DisplayName("旧记录（只有 markdown，无 bodyHtml）可反序列化，不崩也不丢内容")
    void legacyRecordWithoutHtmlStillReadable() throws Exception {
        String legacy = """
            {
              "entryId": "e-legacy",
              "ownerUsername": "owner",
              "title": "旧笔记",
              "markdown": "# 标题\\n\\n正文",
              "updatedAt": "2026-10-01T00:00:00Z"
            }
            """;

        var spec = JSON.readValue(legacy, YuejianPrivateNote.YuejianPrivateNoteSpec.class);

        assertThat(spec.getMarkdown()).isEqualTo("# 标题\n\n正文");
        assertThat(spec.getBodyHtml()).isNull();
        assertThat(spec.getBodyFormat()).isNull();
        assertThat(spec.getLegacyMarkdown()).isNull();
        assertThat(spec.getLegacyMarkdownMigratedAt()).isNull();
    }

    @Test
    @DisplayName("新记录（bodyHtml + legacyMarkdown + 迁移时间）可反序列化，字段齐全")
    void migratedRecordReadable() throws Exception {
        String migrated = """
            {
              "entryId": "e-migrated",
              "ownerUsername": "owner",
              "title": "迁移后",
              "bodyHtml": "<h1>标题</h1><p>正文</p>",
              "bodyFormat": "HTML",
              "legacyMarkdown": "# 标题\\n\\n正文",
              "legacyMarkdownMigratedAt": "2026-10-24T03:00:00Z",
              "updatedAt": "2026-10-24T03:00:00Z"
            }
            """;

        var spec = JSON.readValue(migrated, YuejianPrivateNote.YuejianPrivateNoteSpec.class);

        assertThat(spec.getBodyHtml()).isEqualTo("<h1>标题</h1><p>正文</p>");
        assertThat(spec.getBodyFormat()).isEqualTo(YuejianPrivateNote.BODY_FORMAT_HTML);
        assertThat(spec.getLegacyMarkdown()).isEqualTo("# 标题\n\n正文");
        assertThat(spec.getLegacyMarkdownMigratedAt()).isEqualTo(Instant.parse("2026-10-24T03:00:00Z"));
    }

    @Test
    @DisplayName("过渡期序列化：markdown 与 legacyMarkdown 两个键同时存在，bodyFormat 写 HTML")
    void transitionKeepsBothKeys() throws Exception {
        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-1");
        spec.setOwnerUsername("owner");
        spec.setTitle("标题");
        spec.setMarkdown("旧正文");                      // 过渡期源字段（F05-4 迁移后清空）
        spec.setBodyHtml("<p>新正文</p>");
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setLegacyMarkdown("旧正文");                // Q1 的只读回滚字段
        spec.setLegacyMarkdownMigratedAt(Instant.parse("2026-10-24T03:00:00Z"));
        spec.setUpdatedAt(Instant.parse("2026-10-24T03:00:00Z"));

        JsonNode node = JSON.readTree(JSON.writeValueAsString(spec));

        assertThat(node.has("markdown")).describedAs("F05-4 迁移的输入键必须还在").isTrue();
        assertThat(node.get("markdown").asText()).isEqualTo("旧正文");
        assertThat(node.get("legacyMarkdown").asText()).isEqualTo("旧正文");
        assertThat(node.get("bodyHtml").asText()).isEqualTo("<p>新正文</p>");
        assertThat(node.get("bodyFormat").asText()).isEqualTo("HTML");
        assertThat(node.has("legacyMarkdownMigratedAt")).isTrue();
    }

    @Test
    @DisplayName("HTML 上限 = 4 × Markdown 上限（512 KiB），并沿用 413 语义")
    void htmlLimitIsFourTimesMarkdownLimit() {
        assertThat(YuejianConstants.NOTE_HTML_MAX_BYTES)
            .describedAs("HTML 真身带标签会放大约 1.2–3 倍，取 4 倍留余量；改这个倍数要同步改常量 Javadoc 的理由")
            .isEqualTo(4 * YuejianConstants.NOTE_MARKDOWN_MAX_BYTES);
        assertThat(YuejianConstants.NOTE_HTML_MAX_BYTES).isEqualTo(512 * 1024);
    }

    @Test
    @DisplayName("空 HTML 与空 Markdown 都不触发「非空」假设（由调用方决定是否必填）")
    void nullBodiesDoNotThrow() throws Exception {
        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-2");

        String json = JSON.writeValueAsString(spec);
        var parsed = JSON.readValue(json, YuejianPrivateNote.YuejianPrivateNoteSpec.class);

        assertThat(parsed.getBodyHtml()).isNull();
        assertThat(parsed.getMarkdown()).isNull();
    }
}
