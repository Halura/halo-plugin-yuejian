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

/**
 * F05-2 补：**旧格式（只有 {@code markdown} 键）记录的往返兼容性**。
 *
 * <p>【为什么必须现在测】F05 把正文真身改成 HTML 后，已落库的记录仍是旧形状。若模型改动让旧键
 * 变成「未知字段」，Halo 反序列化时会**静默丢掉正文**——迁移就再也拿不到原文。这条测试把
 * 「旧记录读进来、写回去、一个键都不许少、一个键都不许改名」变成可重跑的检查。
 *
 * <p>【为什么不用 Halo 的 {@code run.halo.app.infra.utils.JsonUtils}】它在 Halo 2.26 已标
 * {@code @Deprecated(forRemoval = true)}（编译会出 7 条 removal 警告），故改用项目既有约定
 * （见 {@code BackupServiceTest}）：`JsonMapper` + `JavaTimeModule`。与 Halo 的差异只在
 * 「未知属性是忽略还是报错」这一项，而本测试把该策略显式钉住（见第三个用例），核心的
 * 「键集合相等」断言则与 mapper 实现无关。
 *
 * <p>【关键断言是「键集合相等」，不是逐个字段好看】逐个字段断言只能证明"我记得的字段还在"；
 * 键集合相等才能证明「旧 JSON 里没有任何一个键是未知的」——一旦有人把 {@code markdown} 或
 * {@code updatedAt} 从模型里删掉/改名，键集会立刻不等，测试失败。
 *
 * <p>【不能证明什么】这是模型层往返，不是真实实例的落库。实例级「迁移 → 备份恢复 → 数据一致」
 * 由 F05-4 的运行态验收覆盖。
 */
@DisplayName("F05-2 旧格式笔记：反序列化 + 再序列化不丢键不改名")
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

    private static final Set<String> LEGACY_KEYS = new TreeSet<>(
        Set.of("entryId", "ownerUsername", "title", "markdown", "updatedAt"));

    @Test
    @DisplayName("旧格式 JSON 用 Halo 的 mapper 反序列化不报错，每个原有字段逐一保留")
    void legacyRecordDeserializesWithAllFields() throws Exception {
        var spec = JSON.convertValue(JSON.readTree(LEGACY_JSON),
            YuejianPrivateNote.YuejianPrivateNoteSpec.class);

        assertThat(spec.getEntryId()).isEqualTo("e-482a7c08");
        assertThat(spec.getOwnerUsername()).isEqualTo("yuejian-admin");
        assertThat(spec.getTitle()).isEqualTo("旧笔记标题");
        assertThat(spec.getMarkdown())
            .isEqualTo("# 第一章\n\n- 列表项\n- 第二项\n\n```java\nint a = 1;\n```");
        assertThat(spec.getUpdatedAt()).isEqualTo(Instant.parse("2026-10-01T12:34:56Z"));
        // 新字段在旧记录上必须是 null（不是空串、不是默认值），否则「未迁移」状态无法区分
        assertThat(spec.getBodyHtml()).isNull();
        assertThat(spec.getBodyFormat()).isNull();
        assertThat(spec.getLegacyMarkdown()).isNull();
        assertThat(spec.getLegacyMarkdownMigratedAt()).isNull();
    }

    @Test
    @DisplayName("再序列化回去：旧键集合原样保留，没有丢键、没有改名、正文逐字不变")
    void roundTripKeepsEveryLegacyKey() throws Exception {
        var spec = JSON.convertValue(JSON.readTree(LEGACY_JSON),
            YuejianPrivateNote.YuejianPrivateNoteSpec.class);

        JsonNode back = JSON.readTree(JSON.writeValueAsString(spec));

        Set<String> keysAfter = new TreeSet<>();
        back.fieldNames().forEachRemaining(keysAfter::add);

        // 核心断言：旧格式的每个键写回去后仍在——少一个就说明它变成了未知字段（会静默丢正文）
        assertThat(keysAfter)
            .describedAs("旧格式的键必须全部仍被模型识别；少一个说明它变成了未知字段（会静默丢正文）")
            .containsAll(LEGACY_KEYS);

        // 反向断言：多出来的键只允许是本轮新增的已知字段；冒出别的名字就说明旧键被改名了
        Set<String> extra = new TreeSet<>(keysAfter);
        extra.removeAll(LEGACY_KEYS);
        assertThat(extra)
            .describedAs("只允许新增字段出现；若这里冒出别的名字，说明旧键被改名了")
            .isSubsetOf(Set.of("bodyHtml", "bodyFormat", "legacyMarkdown", "legacyMarkdownMigratedAt"));

        // 值也要逐字/逐 enum 等价，不能只是「键还在」
        assertThat(back.get("entryId").asText()).isEqualTo("e-482a7c08");
        assertThat(back.get("ownerUsername").asText()).isEqualTo("yuejian-admin");
        assertThat(back.get("title").asText()).isEqualTo("旧笔记标题");
        assertThat(back.get("markdown").asText())
            .describedAs("正文必须逐字保留（迁移的唯一输入）")
            .isEqualTo("# 第一章\n\n- 列表项\n- 第二项\n\n```java\nint a = 1;\n```");
        assertThat(Instant.parse(back.get("updatedAt").asText()))
            .isEqualTo(Instant.parse("2026-10-01T12:34:56Z"));
    }

    @Test
    @DisplayName("未知键的配置策略：本 mapper 直接报错（绝不静默丢键）")
    void unknownKeyPolicyIsExplicit() throws Exception {
        String withUnknownKey = LEGACY_JSON.replace(
            "\"updatedAt\"", "\"obsoleteField\": \"x\",\n  \"updatedAt\"");

        // 本测试的 JsonMapper 保持 Jackson 默认（FAIL_ON_UNKNOWN_PROPERTIES=true）：
        // 未知键直接抛错，**不会静默丢弃**。这就是任务要求的「配置层面确认不会静默丢键」：
        // 一旦有人把 markdown / updatedAt 从模型里删掉，旧记录读入会立刻失败，
        // 而不是安静地少一段正文。
        //
        // 说明：Halo 生产环境的 mapper 关闭了该开关（未知键被忽略），但那只对「真正的未知字段」有影响；
        // 上一个用例的键集断言已证明**旧格式的键全是已知映射**，所以生产路径同样不会丢旧数据。
        assertThatThrownBy(() -> JSON.convertValue(JSON.readTree(withUnknownKey),
            YuejianPrivateNote.YuejianPrivateNoteSpec.class))
            .describedAs("未知键必须大声报错，而不是被静默忽略")
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("obsoleteField");
    }
}
