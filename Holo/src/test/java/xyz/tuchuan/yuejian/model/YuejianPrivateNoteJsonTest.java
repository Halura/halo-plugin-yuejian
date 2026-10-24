package xyz.tuchuan.yuejian.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.note.HtmlSafety;

/**
 * F05-2 / F05-5b-1：私人笔记模型删除过渡 markdown 字段后的**落库与序列化表现**。
 *
 * <p>【核心断言】
 * 1. 严格模型路径：由于 markdown 字段已从模型删除，默认 FAIL_ON_UNKNOWN_PROPERTIES=true 的 mapper
 *    直接反序列化含 markdown 的旧 JSON 会报错（未知属性）；
 * 2. 原始读取路径：从原始 JsonNode 可直接读取 markdown 键并由 HtmlSafety.fromMarkdown 迁移为 HTML；
 * 3. 迁移后模型仅序列化 bodyHtml/bodyFormat/legacyMarkdown，不再输出过渡 markdown 键。
 */
@DisplayName("F05-2 私人笔记模型：HTML 字段的落库兼容性")
class YuejianPrivateNoteJsonTest {

    private static final ObjectMapper JSON = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .build();

    @Test
    @DisplayName("旧记录（含 markdown）在模型路径拒收，在原始 JSON 导入路径可直接读出并迁移")
    void legacyRecordWithoutHtmlReadableViaRawJson() throws Exception {
        String legacy = """
            {
              "entryId": "e-legacy",
              "ownerUsername": "owner",
              "title": "旧笔记",
              "markdown": "# 标题\\n\\n正文",
              "updatedAt": "2026-10-01T00:00:00Z"
            }
            """;

        // 模型路径：FAIL_ON_UNKNOWN_PROPERTIES=true 下拒收 markdown
        assertThatThrownBy(() -> JSON.readValue(legacy, YuejianPrivateNote.YuejianPrivateNoteSpec.class))
            .isInstanceOf(UnrecognizedPropertyException.class)
            .hasMessageContaining("markdown");

        // 原始 JSON 导入路径：能读出 markdown 并走迁移
        JsonNode raw = JSON.readTree(legacy);
        assertThat(raw.hasNonNull("markdown")).isTrue();
        String markdown = raw.get("markdown").asText();
        assertThat(markdown).isEqualTo("# 标题\n\n正文");
        String html = HtmlSafety.fromMarkdown(markdown);
        assertThat(html).contains("<h1>标题</h1>", "<p>正文</p>");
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
    @DisplayName("序列化：仅输出 bodyHtml 与 legacyMarkdown，过渡 markdown 键已从模型删除")
    void serializationOmitsTransitionalMarkdownKey() throws Exception {
        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-1");
        spec.setOwnerUsername("owner");
        spec.setTitle("标题");
        spec.setBodyHtml("<p>新正文</p>");
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setLegacyMarkdown("旧正文");                // Q1 的只读回滚字段
        spec.setLegacyMarkdownMigratedAt(Instant.parse("2026-10-24T03:00:00Z"));
        spec.setUpdatedAt(Instant.parse("2026-10-24T03:00:00Z"));

        JsonNode node = JSON.readTree(JSON.writeValueAsString(spec));

        assertThat(node.has("markdown")).describedAs("过渡 markdown 键已从模型中删除").isFalse();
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
    @DisplayName("空 HTML 与空 legacyMarkdown 都不触发「非空」假设（由调用方决定是否必填）")
    void nullBodiesDoNotThrow() throws Exception {
        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-2");

        String json = JSON.writeValueAsString(spec);
        var parsed = JSON.readValue(json, YuejianPrivateNote.YuejianPrivateNoteSpec.class);

        assertThat(parsed.getBodyHtml()).isNull();
        assertThat(parsed.getLegacyMarkdown()).isNull();
    }
}
