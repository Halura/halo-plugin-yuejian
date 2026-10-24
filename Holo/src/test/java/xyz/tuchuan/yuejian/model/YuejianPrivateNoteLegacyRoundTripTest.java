package xyz.tuchuan.yuejian.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.note.HtmlSafety;

/**
 * F05-2 / F05-5b-1：**旧格式（含 markdown 键）记录在导入路径与模型路径的行为区分**。
 *
 * <p>【核心改动与纪律】
 * 1. 模型路径：markdown 已从模型删除，在严格 mapper（FAIL_ON_UNKNOWN_PROPERTIES=true）下
 *    直接反序列化含 markdown 的旧 JSON 抛错（预期行为）；
 * 2. 导入路径：旧 JSON 经原始 JsonNode 读取 markdown 键，走迁移（HtmlSafety.fromMarkdown）
 *    转换为 HTML，正文与元数据完全保留；
 * 3. 迁移后记录再序列化：旧 markdown 键不再出现，bodyHtml / legacyMarkdown 往返无损。
 */
@DisplayName("F05-2 旧格式笔记：导入路径迁移 + 迁移后模型往返无损")
class YuejianPrivateNoteLegacyRoundTripTest {

    /** 旧格式记录：只有 markdown，没有 bodyHtml / bodyFormat / legacyMarkdown / legacyMarkdownMigratedAt。 */
    private static final String LEGACY_JSON = """
        {
          "entryId": "e-482a7c08",
          "ownerUsername": "yuejian-admin",
          "title": "旧笔记标题",
          "markdown": "# 第一章\\n\\n- 列表项\\n- 第二项\\n\\n```java\\nint a = 1;\\n```",
          "updatedAt": "2026-10-01T12:34:56Z"
        }
        """;

    /** 与 Halo 扩展序列化等价的最小配置：JavaTimeModule 负责 Instant ↔ ISO-8601。 */
    private static final ObjectMapper JSON = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build();

    @Test
    @DisplayName("模型路径：FAIL_ON_UNKNOWN_PROPERTIES=true 下直接反序列化含 markdown 的旧 JSON 抛错")
    void legacyRecordRejectedOnStrictModelPath() throws Exception {
        assertThatThrownBy(() -> JSON.convertValue(JSON.readTree(LEGACY_JSON),
            YuejianPrivateNote.YuejianPrivateNoteSpec.class))
            .describedAs("模型已删除 markdown 字段，严格反序列化时应视其为未知键拒收")
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("markdown");
    }

    @Test
    @DisplayName("导入路径：旧 JSON 经原始读取提取 markdown 并走迁移，正文与字段保全")
    void legacyRecordMigratesThroughImportPath() throws Exception {
        JsonNode raw = JSON.readTree(LEGACY_JSON);
        assertThat(raw.hasNonNull("markdown")).isTrue();
        String markdown = raw.get("markdown").asText();
        String html = HtmlSafety.fromMarkdown(markdown);

        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(raw.get("entryId").asText());
        spec.setOwnerUsername(raw.get("ownerUsername").asText());
        spec.setTitle(raw.get("title").asText());
        spec.setBodyHtml(html);
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setLegacyMarkdown(markdown);
        spec.setLegacyMarkdownMigratedAt(Instant.parse("2026-10-24T00:00:00Z"));
        spec.setUpdatedAt(Instant.parse(raw.get("updatedAt").asText()));

        assertThat(spec.getEntryId()).isEqualTo("e-482a7c08");
        assertThat(spec.getOwnerUsername()).isEqualTo("yuejian-admin");
        assertThat(spec.getTitle()).isEqualTo("旧笔记标题");
        assertThat(spec.getBodyHtml()).contains("<h1>第一章</h1>", "<li>列表项</li>", "int a = 1;");
        assertThat(spec.getBodyFormat()).isEqualTo("HTML");
        assertThat(spec.getLegacyMarkdown()).isEqualTo("# 第一章\n\n- 列表项\n- 第二项\n\n```java\nint a = 1;\n```");
        assertThat(spec.getUpdatedAt()).isEqualTo(Instant.parse("2026-10-01T12:34:56Z"));
    }

    @Test
    @DisplayName("再序列化回去：迁移后模型往返无损，不输出过渡 markdown 键，新字段齐全")
    void roundTripKeepsMigratedFieldsWithoutTransitionalMarkdown() throws Exception {
        JsonNode raw = JSON.readTree(LEGACY_JSON);
        String markdown = raw.get("markdown").asText();
        String html = HtmlSafety.fromMarkdown(markdown);

        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(raw.get("entryId").asText());
        spec.setOwnerUsername(raw.get("ownerUsername").asText());
        spec.setTitle(raw.get("title").asText());
        spec.setBodyHtml(html);
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setLegacyMarkdown(markdown);
        spec.setLegacyMarkdownMigratedAt(Instant.parse("2026-10-24T00:00:00Z"));
        spec.setUpdatedAt(Instant.parse(raw.get("updatedAt").asText()));

        JsonNode back = JSON.readTree(JSON.writeValueAsString(spec));

        assertThat(back.has("markdown")).describedAs("过渡 markdown 键绝不再序列化").isFalse();
        assertThat(back.get("entryId").asText()).isEqualTo("e-482a7c08");
        assertThat(back.get("ownerUsername").asText()).isEqualTo("yuejian-admin");
        assertThat(back.get("title").asText()).isEqualTo("旧笔记标题");
        assertThat(back.get("bodyHtml").asText()).isEqualTo(html);
        assertThat(back.get("bodyFormat").asText()).isEqualTo("HTML");
        assertThat(back.get("legacyMarkdown").asText()).isEqualTo(markdown);
        assertThat(Instant.parse(back.get("updatedAt").asText()))
            .isEqualTo(Instant.parse("2026-10-01T12:34:56Z"));

        // 重新反序列化为模型对象无损
        var backSpec = JSON.convertValue(back, YuejianPrivateNote.YuejianPrivateNoteSpec.class);
        assertThat(backSpec.getBodyHtml()).isEqualTo(html);
        assertThat(backSpec.getLegacyMarkdown()).isEqualTo(markdown);
    }

    @Test
    @DisplayName("未知键的配置策略：本 mapper 直接报错（绝不静默丢键）")
    void unknownKeyPolicyIsExplicit() throws Exception {
        String jsonWithUnknownKey = """
            {
              "entryId": "e-482a7c08",
              "ownerUsername": "yuejian-admin",
              "title": "旧笔记标题",
              "bodyHtml": "<p>正文</p>",
              "obsoleteField": "x",
              "updatedAt": "2026-10-01T12:34:56Z"
            }
            """;

        assertThatThrownBy(() -> JSON.convertValue(JSON.readTree(jsonWithUnknownKey),
            YuejianPrivateNote.YuejianPrivateNoteSpec.class))
            .describedAs("未知键必须大声报错，而不是被静默忽略")
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("obsoleteField");
    }
}
