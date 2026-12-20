package xyz.tuchuan.yuejian.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Extension;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.migration.BaselineSchemaV1Step;
import xyz.tuchuan.yuejian.migration.YuejianMigrator;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.SourceVisibilityGate;

/**
 * T10-③：版本化备份导出/恢复。
 *
 * <p>重点钉住四条：
 * <ol>
 *   <li>导出包<strong>绝不含凭据</strong>（连存着 Key 的 Secret 都不去读）；</li>
 *   <li>导出 → 校验和 → 解析 → 恢复形成闭环，记录数与内容一致、schemaVersion 重新盖章；</li>
 *   <li>恢复<strong>只补缺不覆盖</strong>，本地已有笔记（无论新旧）一律保留；</li>
 *   <li>恢复后强制回到私密：公开与自动同步关闭、可见门禁关闭。</li>
 * </ol>
 *
 * <p>用内存版 {@link ReactiveExtensionClient} 替身：{@code listAll/fetch/create/update} 都落在同一张
 * per-type map 上，行为接近真实仓库。
 */
class BackupServiceTest {

    private static final String OWNER = "yuejian-admin";
    private static final Instant NOTE_TIME = Instant.parse("2026-10-01T00:00:00Z");
    private static final String SECRET_VALUE = "sk-weread-super-secret-do-not-leak";

    /** 测试侧序列化器：与线上一样把 Instant 写成 ISO-8601 文本。 */
    private static final ObjectMapper JSON = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build();

    private final Map<Class<?>, Map<String, Extension>> store = new ConcurrentHashMap<>();
    private final AtomicReference<PublicSettings> lastPatch = new AtomicReference<>();
    private final AtomicReference<Collection<String>> lastExplicit = new AtomicReference<>();

    private ReactiveExtensionClient client;
    private YuejianConfigService configService;
    private SourceVisibilityGate gate;
    private BackupService service;
    private PublicSettings settings;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        configService = mock(YuejianConfigService.class);
        StateRepository states = mock(StateRepository.class);
        gate = new SourceVisibilityGate();

        PluginContext pluginContext = mock(PluginContext.class);
        when(pluginContext.getVersion()).thenReturn("1.0.0-alpha.1");

        settings = PublicSettings.defaults();
        settings.setSecretName("yuejian-weread");
        when(configService.load()).thenReturn(Mono.just(settings));
        when(configService.revision()).thenReturn(Mono.just("7"));
        when(configService.update(any(), any(), any())).thenAnswer(invocation -> {
            lastPatch.set(invocation.getArgument(0));
            lastExplicit.set(invocation.getArgument(1));
            return Mono.just(invocation.getArgument(0));
        });

        stubClient();
        when(states.ensureExists()).thenAnswer(invocation -> Mono.just(state()));
        when(states.mutate(any())).thenAnswer(invocation -> {
            Consumer<YuejianState.YuejianStateSpec> mutator = invocation.getArgument(0);
            YuejianState state = state();
            mutator.accept(state.getSpec());
            return Mono.just(state);
        });

        YuejianMigrator migrator = new YuejianMigrator(states, List.of(new BaselineSchemaV1Step()));
        service = new BackupService(client, configService, states, migrator, gate, pluginContext);
    }

    // ------------------------------------------------------------------ 红线 1：不含凭据

    @Test
    @DisplayName("红线 1：导出包绝不含凭据——连 Secret 都不读，报文里搜不到 Key")
    void exportNeverContainsCredentials() throws Exception {
        seedState();
        seedEntry("e-1", "被引用的书");
        seedNote("e-1", "我的笔记", "正文", NOTE_TIME);
        // 库里真的存着凭据：实现若去读 Secret，下面的断言就会红
        seedSecret("yuejian-weread", SECRET_VALUE);

        BackupPackage pkg = service.export().block();
        String json = JSON.writeValueAsString(pkg);

        assertThat(json).doesNotContain(SECRET_VALUE);
        assertThat(json).doesNotContain("apiKey");
        assertThat(json).doesNotContain("cookie");
        assertThat(json).doesNotContain("Cookie");
        assertThat(json).doesNotContain("Authorization");
        assertThat(json).doesNotContain("stringData");
        // 配置段只有白名单键：secretName 是"引用哪个 Secret 的名字"，不是 Key 本身
        JsonNode config = JSON.valueToTree(pkg.getData().getConfig());
        assertThat(config.properties().stream().map(Map.Entry::getKey))
            .containsExactlyInAnyOrderElementsOf(PublicSettings.WHITELIST_KEYS);
        assertThat(config.get("secretName").textValue()).isEqualTo("yuejian-weread");
    }

    @Test
    @DisplayName("导出包含七类模型，计数与库内一致，且不带实例本地字段")
    void exportCoversSevenModelsWithCounts() {
        seedAll();

        BackupPackage pkg = service.export().block();

        assertThat(pkg.getFormat()).isEqualTo(BackupPackage.FORMAT);
        assertThat(pkg.getSchemaVersion()).isEqualTo(BackupPackage.SCHEMA_VERSION);
        assertThat(pkg.getDataSchemaVersion()).isEqualTo(1);
        assertThat(pkg.getCounts()).containsOnlyKeys("entry", "privateNote", "annotation",
            "readingStats", "publication", "syncRun", "state");
        assertThat(pkg.getCounts().get("entry")).isEqualTo(1);
        assertThat(pkg.getCounts().get("state")).isEqualTo(1);
        assertThat(pkg.getData().getPrivateNote().get(0).getName()).isEqualTo("e-1");
        // 只导出 name + spec：不带 metadata.version 之类的实例本地字段
        assertThat(pkg.getData().getPrivateNote().get(0).getSpec().has("metadata")).isFalse();
    }

    // ------------------------------------------------------------------ 闭环


    @Test
    @DisplayName("F05-3：导入包里的 HTML 正文也必须净化（三条路径同一入口）")
    void restoreSanitizesImportedBodyHtml() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "标题", "正文", NOTE_TIME);
        BackupPackage pkg = service.export().block();

        // 模拟「包里的 bodyHtml 被人动过手脚」：脚本、事件属性、图片、危险协议各来一个
        com.fasterxml.jackson.databind.node.ObjectNode spec =
            (com.fasterxml.jackson.databind.node.ObjectNode) pkg.getData().getPrivateNote().get(0)
                .getSpec();
        spec.put("bodyHtml", "<p>正文</p><script>alert(1)</script>"
            + "<p onclick=\"x()\">点</p><img src=\"https://evil.example/t.png\">"
            + "<a href=\"javascript:alert(2)\">坏</a>"
            + "<a href=\"https://example.com\">好</a>");

        store.clear();
        gate.open();

        service.restore(pkg).block();

        String stored = note("e-1").getSpec().getBodyHtml();
        assertThat(stored)
            .describedAs("导入路径不得跳过白名单")
            .contains("正文", "https://example.com",
                "<img src=\"https://evil.example/t.png\">")
            .doesNotContain("<script", "onclick", "javascript:", "data:");
        assertThat(note("e-1").getSpec().getBodyFormat())
            .describedAs("缺失的 bodyFormat 按 HTML 补")
            .isEqualTo(YuejianPrivateNote.BODY_FORMAT_HTML);
    }

    @Test
    @DisplayName("旧 v1 备份包导入：从原始 JSON 读 markdown 键并走迁移转 HTML，正文不丢")
    void restoreMigratesLegacyV1PackageWithMarkdown() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "旧标题", "临时正文", NOTE_TIME);
        BackupPackage pkg = service.export().block();

        // 模拟旧 v1 备份包：spec 只有 markdown 键，无 bodyHtml
        com.fasterxml.jackson.databind.node.ObjectNode spec =
            (com.fasterxml.jackson.databind.node.ObjectNode) pkg.getData().getPrivateNote().get(0).getSpec();
        spec.remove("bodyHtml");
        spec.remove("bodyFormat");
        spec.remove("legacyMarkdown");
        spec.remove("legacyMarkdownMigratedAt");
        spec.put("markdown", "# 旧标题\n\n正文");
        service.seal(pkg);

        store.clear();
        gate.open();

        service.restore(pkg).block();

        YuejianPrivateNote.YuejianPrivateNoteSpec imported = note("e-1").getSpec();
        assertThat(imported.getBodyHtml()).contains("<h1>旧标题</h1>", "<p>正文</p>");
        assertThat(imported.getBodyFormat()).isEqualTo(YuejianPrivateNote.BODY_FORMAT_HTML);
        assertThat(imported.getLegacyMarkdown()).isEqualTo("# 旧标题\n\n正文");
        assertThat(imported.getLegacyMarkdownMigratedAt()).isNotNull();
    }

    @Test
    @DisplayName("闭环：导出后清空实例，恢复能把记录补回来并把 schemaVersion 重新盖章")
    void exportThenRestoreIntoEmptyInstance() {
        seedAll();
        BackupPackage pkg = service.export().block();
        JsonNode wire = JSON.valueToTree(pkg);

        store.clear();
        gate.open();

        RestoreReport report = service.restore(service.parse(wire)).block();

        assertThat(count(YuejianEntry.class)).isEqualTo(1);
        assertThat(count(YuejianPrivateNote.class)).isEqualTo(1);
        assertThat(count(YuejianAnnotation.class)).isEqualTo(1);
        assertThat(count(YuejianReadingStats.class)).isEqualTo(1);
        assertThat(count(YuejianPublication.class)).isEqualTo(1);
        assertThat(count(YuejianSyncRun.class)).isEqualTo(1);
        assertThat(count(YuejianState.class)).isEqualTo(1);
        assertThat(report.getModels()).allSatisfy(model -> {
            assertThat(model.created()).isEqualTo(1);
            assertThat(model.keptLocal()).isZero();
        });
        assertThat(report.isStateRestored()).isTrue();
        // 迁移器重新盖章：不接受备份包里的版本号
        assertThat(report.getSchemaVersionAfter()).isEqualTo(1);
        assertThat(state().getSpec().getMigrationState()).isEqualTo(YuejianState.MIGRATION_COMPLETED);
        // 正文逐字一致
        assertThat(note("e-1").getSpec().getBodyHtml()).isEqualTo("正文");
        assertThat(note("e-1").getSpec().getUpdatedAt()).isEqualTo(NOTE_TIME);
    }

    @Test
    @DisplayName("校验和能穿过换个键序重新编码的报文，不把合法包误判为损坏")
    void checksumSurvivesForeignSerializer() throws Exception {
        seedAll();
        BackupPackage pkg = service.export().block();
        // 模拟 HTTP 容器用自己的序列化器重新编码报文：经 JSON 字符串往返
        ObjectMapper plain = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();
        JsonNode wire = JSON.readTree(plain.writeValueAsString(pkg));

        BackupPackage parsed = service.parse(wire);

        assertThat(parsed.getData().getEntry()).hasSize(1);
    }

    // ------------------------------------------------------------------ 红线 2：只补缺不覆盖

    @Test
    @DisplayName("红线 2：本地已有笔记时，即使备份副本更新也不覆盖")
    void restoreNeverOverwritesExistingNoteEvenWhenBackupIsNewer() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "本地标题", "本地正文", NOTE_TIME);
        BackupPackage pkg = service.export().block();
        // 模拟目标实例上的笔记比备份更旧（例如副本落后）
        note("e-1").getSpec().setUpdatedAt(NOTE_TIME.minusSeconds(3600));
        gate.open();

        RestoreReport report = service.restore(pkg).block();

        assertThat(note("e-1").getSpec().getTitle()).isEqualTo("本地标题");
        assertThat(note("e-1").getSpec().getBodyHtml()).isEqualTo("本地正文");
        RestoreReport.ModelCount notes = modelCount(report, "privateNote");
        assertThat(notes.keptLocal()).isEqualTo(1);
        assertThat(notes.created()).isZero();
        assertThat(report.getNoteConflicts()).singleElement().satisfies(conflict -> {
            assertThat(conflict.entryId()).isEqualTo("e-1");
            assertThat(conflict.decision()).isEqualTo(RestoreReport.NoteConflict.KEPT_LOCAL);
            assertThat(conflict.reason()).isEqualTo(RestoreReport.NoteConflict.BACKUP_NEWER);
        });
    }

    @Test
    @DisplayName("红线 2：本地更新时同样保留本地，只把判定原因报出来")
    void restoreKeepsLocalWhenLocalIsNewer() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "本地标题", "本地正文", NOTE_TIME);
        BackupPackage pkg = service.export().block();
        // 备份之后本地又编辑过 —— 最常见的场景
        note("e-1").getSpec().setUpdatedAt(NOTE_TIME.plusSeconds(7200));
        gate.open();

        RestoreReport report = service.restore(pkg).block();

        assertThat(note("e-1").getSpec().getBodyHtml()).isEqualTo("本地正文");
        assertThat(report.getNoteConflicts()).singleElement().satisfies(conflict ->
            assertThat(conflict.reason())
                .isEqualTo(RestoreReport.NoteConflict.LOCAL_NEWER_OR_SAME));
    }

    @Test
    @DisplayName("恢复只补缺：本地已存在时除了状态单例，不对任何记录执行 update")
    void restoreOnlyCreatesMissingRecords() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "本地标题", "本地正文", NOTE_TIME);
        BackupPackage pkg = service.export().block();
        gate.open();

        service.restore(pkg).block();

        // 唯一允许覆盖的是状态单例
        verify(client, times(1)).update(any());
    }

    // ------------------------------------------------------------------ 恢复后的安全姿态

    @Test
    @DisplayName("恢复后强制回到私密：公开/自动同步关闭、可见门禁关闭、网关状态不假装 READY")
    void restoreForcesPrivateState() {
        seedAll();
        // 让备份包里的配置是"全开"的
        settings.setPublicEnabled(true);
        settings.setSyncEnabled(true);
        // 故意把状态里的版本号写成一个离谱的值：恢复后必须被迁移器重新盖章，而不是沿用包里的值
        state().getSpec().setSchemaVersion(99);
        BackupPackage pkg = service.export().block();
        assertThat(pkg.getData().getConfig().getPublicEnabled()).isTrue();
        gate.open();

        RestoreReport report = service.restore(pkg).block();

        assertThat(lastPatch.get().getPublicEnabled()).isFalse();
        assertThat(lastPatch.get().getSyncEnabled()).isFalse();
        // 只写包里出现过的键 + 两个强制开关，不顺手清掉别的配置
        assertThat(lastExplicit.get()).containsExactlyInAnyOrder("timeZone", "secretName",
            "syncIntervalHours", "syncEnabled", "publicEnabled");
        assertThat(gate.isOpen()).isFalse();
        assertThat(state().getSpec().getSourceVisibilityReady()).isFalse();
        assertThat(state().getSpec().getGatewayState()).isEqualTo(YuejianState.GATEWAY_UNCONFIGURED);
        assertThat(state().getSpec().getSchemaVersion()).isEqualTo(1);
        assertThat(report.getSchemaVersionAfter()).isEqualTo(1);
        assertThat(report.isPublicDisabled()).isTrue();
        assertThat(report.isSyncDisabled()).isTrue();
        assertThat(report.isVisibilityGateClosed()).isTrue();
    }

    // ------------------------------------------------------------------ 损坏包校验

    @Test
    @DisplayName("损坏包：内容被改而校验和未更新时拒绝恢复，且一条都不写")
    void tamperedPackageIsRejectedWithoutWrites() {
        seedState();
        seedEntry("e-1", "书");
        BackupPackage pkg = service.export().block();
        JsonNode wire = JSON.valueToTree(pkg);
        ((ObjectNode) wire.get("data").get("entry").get(0).get("spec")).put("title", "被篡改的标题");

        assertThatThrownBy(() -> service.parse(wire))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("校验和不匹配");

        assertThat(((YuejianEntry) bucket(YuejianEntry.class).get("e-1"))
            .getSpec().getTitle()).isEqualTo("书");
    }

    @Test
    @DisplayName("损坏包：格式标识不对、缺 data 段、schemaVersion 超版、缺 checksum、非对象，全部拒绝")
    void malformedPackagesAreRejected() {
        seedState();
        seedEntry("e-1", "书");
        BackupPackage pkg = service.export().block();

        ObjectNode wrongFormat = (ObjectNode) JSON.valueToTree(pkg);
        wrongFormat.put("format", "halo-backup");
        assertThatThrownBy(() -> service.parse(wrongFormat))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("不是阅间备份包");

        ObjectNode noData = (ObjectNode) JSON.valueToTree(pkg);
        noData.remove("data");
        assertThatThrownBy(() -> service.parse(noData))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("缺少 data 段");

        ObjectNode futureVersion = (ObjectNode) JSON.valueToTree(pkg);
        futureVersion.put("schemaVersion", BackupPackage.SCHEMA_VERSION + 1);
        assertThatThrownBy(() -> service.parse(futureVersion))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("高于当前插件支持的");

        ObjectNode noChecksum = (ObjectNode) JSON.valueToTree(pkg);
        noChecksum.remove("checksum");
        assertThatThrownBy(() -> service.parse(noChecksum))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("缺少 checksum");

        assertThatThrownBy(() -> service.parse(null))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("必须是 JSON 对象");
    }

    @Test
    @DisplayName("损坏包：校验和自洽但记录缺 name 时按 400 拒绝")
    void recordWithoutNameIsRejected() {
        seedState();
        seedEntry("e-1", "书");
        BackupPackage pkg = service.export().block();
        pkg.getData().getEntry().get(0).setName("  ");
        service.seal(pkg);

        assertThatThrownBy(() -> service.parse(JSON.valueToTree(pkg)))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("缺少 name");
    }

    @Test
    @DisplayName("损坏包：校验和自洽但 spec 与目标模型结构不符时按 400 拒绝，不落半条数据")
    void structurallyInvalidSpecIsRejected() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "标题", "正文", NOTE_TIME);
        BackupPackage pkg = service.export().block();
        // updatedAt 写成非时间文本：Jackson 无法映射成 Instant
        ((ObjectNode) pkg.getData().getPrivateNote().get(0).getSpec()).put("updatedAt", "昨天");
        service.seal(pkg);

        // 目标实例上不存在这条笔记，恢复本来会去建它
        bucket(YuejianPrivateNote.class).remove("e-1");

        // 结构校验在 parse 阶段完成：字段写坏的包连一条都不会写进去
        assertThatThrownBy(() -> service.parse(JSON.valueToTree(pkg)))
            .isInstanceOf(YuejianApiException.class)
            .hasMessageContaining("结构无法解析");
        assertThat(bucket(YuejianPrivateNote.class)).isEmpty();
    }

    // ------------------------------------------------------------------ 状态查询

    @Test
    @DisplayName("status 报告实时记录数并声明已排除凭据；未导出时不得编造时间")
    void statusReportsLiveCounts() {
        seedAll();

        BackupStatus before = service.status().block();

        assertThat(before.isSecretsExcluded()).isTrue();
        assertThat(before.getFormat()).isEqualTo(BackupPackage.FORMAT);
        assertThat(before.getBackupSchemaVersion()).isEqualTo(BackupPackage.SCHEMA_VERSION);
        assertThat(before.getModelCounts().get("entry")).isEqualTo(1);
        assertThat(before.getLastExport()).isNull();
        assertThat(before.getLastRestore()).isNull();

        service.export().block();
        BackupStatus after = service.status().block();
        assertThat(after.getLastExport()).isNotNull();
        assertThat(after.getLastExport().pluginVersion()).isEqualTo("1.0.0-alpha.1");
    }

    // ------------------------------------------------- T3：墓碑与备份（读侧过滤）

    @Test
    @DisplayName("T3：导出与状态计数都排除墓碑（deletionTimestamp 非空）")
    void exportExcludesTombstones() {
        seedState();
        seedEntry("e-live", "在架书");
        seedEntry("e-gone", "已删书");
        bucket(YuejianEntry.class).get("e-gone").getMetadata()
            .setDeletionTimestamp(Instant.parse("2026-10-22T14:13:04Z"));

        BackupPackage pkg = service.export().block();

        assertThat(pkg.getCounts().get("entry")).isEqualTo(1);
        assertThat(pkg.getData().getEntry()).hasSize(1);
        assertThat(pkg.getData().getEntry().get(0).getName()).isEqualTo("e-live");
        // 状态页同一口径
        assertThat(service.status().block().getModelCounts().get("entry")).isEqualTo(1);
    }

    @Test
    @DisplayName("T3：本地对象已删（墓碑）时导入按'本地已存在'保留、不重建（不会 409）")
    void restoreKeepsLocalTombstoneInsteadOfRecreating() {
        seedState();
        seedEntry("e-1", "书");
        BackupPackage pkg = service.export().block();

        // 导出后本地被删：对象还在库里，但带上 deletionTimestamp（墓碑）
        bucket(YuejianEntry.class).get("e-1").getMetadata()
            .setDeletionTimestamp(Instant.parse("2026-10-22T14:13:04Z"));

        RestoreReport report = service.restore(pkg).block();

        RestoreReport.ModelCount entries = modelCount(report, "entry");
        assertThat(entries.created()).isZero();
        assertThat(entries.keptLocal()).isEqualTo(1);
        // 墓碑未被重建/覆盖：仍是同一个带删除标记的对象
        assertThat(bucket(YuejianEntry.class).get("e-1").getMetadata().getDeletionTimestamp())
            .isEqualTo(Instant.parse("2026-10-22T14:13:04Z"));
        assertThat(count(YuejianEntry.class)).isEqualTo(1);
        verify(client, org.mockito.Mockito.never()).create(any(YuejianEntry.class));
    }

    // ------------------------------------------------------------------ 夹具

    @SuppressWarnings("unchecked")
    private void stubClient() {
        doAnswer(invocation -> {
            Class<?> type = invocation.getArgument(0);
            return Flux.fromIterable(new ArrayList<>(bucket(type).values()));
        }).when(client).listAll(any(), any(), any());
        doAnswer(invocation -> {
            Class<?> type = invocation.getArgument(0);
            String name = invocation.getArgument(1);
            return Mono.justOrEmpty(bucket(type).get(name));
        }).when(client).<Extension>fetch(org.mockito.ArgumentMatchers.<Class<Extension>>any(), anyString());
        doAnswer(invocation -> {
            Extension entity = invocation.getArgument(0);
            bucket(entity.getClass()).put(entity.getMetadata().getName(), entity);
            return Mono.just(entity);
        }).when(client).create(any());
        doAnswer(invocation -> {
            Extension entity = invocation.getArgument(0);
            bucket(entity.getClass()).put(entity.getMetadata().getName(), entity);
            return Mono.just(entity);
        }).when(client).update(any());
    }

    private Map<String, Extension> bucket(Class<?> type) {
        return store.computeIfAbsent(type, key -> new ConcurrentHashMap<>());
    }

    private <E extends Extension> void put(E entity) {
        bucket(entity.getClass()).put(entity.getMetadata().getName(), entity);
    }

    private long count(Class<?> type) {
        return bucket(type).size();
    }

    private void seedAll() {
        seedState();
        seedEntry("e-1", "书");
        seedNote("e-1", "标题", "正文", NOTE_TIME);
        seedAnnotation("a-1");
        seedStats("s-1");
        seedPublication("p-1");
        seedSyncRun("r-1");
    }

    private void seedState() {
        YuejianState state = new YuejianState();
        state.setMetadata(metadata(YuejianState.SINGLETON_NAME));
        YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
        spec.setSchemaVersion(1);
        spec.setMigrationState(YuejianState.MIGRATION_COMPLETED);
        spec.setGatewayState(YuejianState.GATEWAY_READY);
        spec.setSourceVisibilityReady(true);
        spec.setBoundOwnerUsername(OWNER);
        state.setSpec(spec);
        put(state);
    }

    private YuejianState state() {
        return (YuejianState) bucket(YuejianState.class).computeIfAbsent(
            YuejianState.SINGLETON_NAME, name -> {
                YuejianState created = new YuejianState();
                created.setMetadata(metadata(name));
                created.setSpec(new YuejianState.YuejianStateSpec());
                return created;
            });
    }

    private void seedEntry(String id, String title) {
        YuejianEntry entry = new YuejianEntry();
        entry.setMetadata(metadata(id));
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType("BOOK");
        spec.setSourceId(id);
        spec.setTitle(title);
        spec.setAuthor("作者");
        entry.setSpec(spec);
        put(entry);
    }

    private void seedNote(String entryId, String title, String bodyHtml, Instant updatedAt) {
        YuejianPrivateNote note = new YuejianPrivateNote();
        note.setMetadata(metadata(entryId));
        YuejianPrivateNote.YuejianPrivateNoteSpec spec =
            new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(entryId);
        spec.setOwnerUsername(OWNER);
        spec.setTitle(title);
        spec.setBodyHtml(bodyHtml);
        spec.setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        spec.setUpdatedAt(updatedAt);
        note.setSpec(spec);
        put(note);
    }

    private void seedAnnotation(String id) {
        YuejianAnnotation annotation = new YuejianAnnotation();
        annotation.setMetadata(metadata(id));
        YuejianAnnotation.YuejianAnnotationSpec spec = new YuejianAnnotation.YuejianAnnotationSpec();
        spec.setEntryId("e-1");
        spec.setSourceKind("HIGHLIGHT");
        spec.setSourceId(id);
        spec.setText("划线");
        spec.setCreatedAt(NOTE_TIME);
        annotation.setSpec(spec);
        put(annotation);
    }

    private void seedStats(String id) {
        YuejianReadingStats stats = new YuejianReadingStats();
        stats.setMetadata(metadata(id));
        YuejianReadingStats.YuejianReadingStatsSpec spec =
            new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode("WEEKLY");
        spec.setPeriodKey("2026-W40");
        spec.setFetchedAt(NOTE_TIME);
        stats.setSpec(spec);
        put(stats);
    }

    private void seedPublication(String id) {
        YuejianPublication publication = new YuejianPublication();
        publication.setMetadata(metadata(id));
        YuejianPublication.YuejianPublicationSpec spec =
            new YuejianPublication.YuejianPublicationSpec();
        spec.setKind(YuejianPublication.KIND_BOOK);
        spec.setEntryId("e-1");
        spec.setStatus("ACTIVE");
        spec.setPublishedAt(NOTE_TIME);
        spec.setUpdatedAt(NOTE_TIME);
        publication.setSpec(spec);
        put(publication);
    }

    private void seedSyncRun(String id) {
        YuejianSyncRun run = new YuejianSyncRun();
        run.setMetadata(metadata(id));
        YuejianSyncRun.YuejianSyncRunSpec spec = new YuejianSyncRun.YuejianSyncRunSpec();
        spec.setKind("SHELF");
        spec.setState("SUCCEEDED");
        spec.setStartedAt(NOTE_TIME);
        run.setSpec(spec);
        put(run);
    }

    private void seedSecret(String name, String apiKey) {
        Secret secret = new Secret();
        secret.setMetadata(metadata(name));
        secret.setStringData(Map.of("apiKey", apiKey));
        put(secret);
    }

    private YuejianPrivateNote note(String entryId) {
        return (YuejianPrivateNote) bucket(YuejianPrivateNote.class).get(entryId);
    }

    private static RestoreReport.ModelCount modelCount(RestoreReport report, String model) {
        return report.getModels().stream()
            .filter(count -> count.model().equals(model))
            .findFirst()
            .orElseThrow();
    }

    private static Metadata metadata(String name) {
        Metadata metadata = new Metadata();
        metadata.setName(name);
        return metadata;
    }
}
