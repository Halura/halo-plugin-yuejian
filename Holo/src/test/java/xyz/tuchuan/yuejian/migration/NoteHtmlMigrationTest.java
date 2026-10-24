package xyz.tuchuan.yuejian.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;

/**
 * F05-4a：Markdown→HTML 迁移骨架的行为钉死（**不连真实实例**）。
 *
 * <p>重点覆盖用户约束：a) 先写再核对后清空；b) 幂等；c) 超限不截断不丢弃。
 */
@DisplayName("F05-4a 笔记 Markdown→HTML 迁移（mock client）")
class NoteHtmlMigrationTest {

    private final Map<String, YuejianPrivateNote> store = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        store.clear();
    }

    /** 用内存 store 模拟 ReactiveExtensionClient 的 listAll/fetch/update。 */
    private NoteHtmlMigration migration() {
        ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
        when(client.listAll(eq(YuejianPrivateNote.class), any(), any()))
            .thenAnswer(invocation -> Flux.fromIterable(new ArrayList<>(store.values())));
        when(client.fetch(eq(YuejianPrivateNote.class), anyString()))
            .thenAnswer(invocation -> {
                YuejianPrivateNote found = store.get(invocation.getArgument(1, String.class));
                return found == null ? Mono.empty() : Mono.just(found);
            });
        when(client.update(any())).thenAnswer(invocation -> {
            YuejianPrivateNote note = invocation.getArgument(0);
            store.put(note.getMetadata().getName(), note);
            return Mono.just(note);
        });
        return new NoteHtmlMigration(client);
    }

    private YuejianPrivateNote note(String name, String markdown) {
        YuejianPrivateNote note = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        note.setMetadata(metadata);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(name);
        spec.setOwnerUsername("owner");
        spec.setTitle("标题");
        spec.setMarkdown(markdown);
        spec.setUpdatedAt(Instant.parse("2026-10-01T00:00:00Z"));
        note.setSpec(spec);
        store.put(name, note);
        return note;
    }

    @Test
    @DisplayName("正常迁移：写 bodyHtml + legacyMarkdown，核对通过后清空 markdown")
    void migratesAndClearsMarkdown() {
        note("e-1", "# 标题\n\n- 一\n\n| a | b |\n|---|---|\n| 1 | 2 |");

        var report = migration().migrate().block();

        assertThat(report).isNotNull();
        assertThat(report.migrated()).isEqualTo(1);
        assertThat(report.unmigrated()).describedAs("F05-4b 要求未迁移 0 条").isZero();
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = store.get("e-1").getSpec();
        assertThat(spec.getBodyHtml()).contains("<h1>标题</h1>", "<table>");
        assertThat(spec.getBodyFormat()).isEqualTo(YuejianPrivateNote.BODY_FORMAT_HTML);
        assertThat(spec.getLegacyMarkdown()).isEqualTo("# 标题\n\n- 一\n\n| a | b |\n|---|---|\n| 1 | 2 |");
        assertThat(spec.getLegacyMarkdownMigratedAt()).isNotNull();
        assertThat(spec.getMarkdown()).describedAs("核对通过才清空").isNull();
    }

    @Test
    @DisplayName("幂等：重跑第二次全部跳过，数据不再变化")
    void rerunIsIdempotent() {
        note("e-1", "# 标题");
        NoteHtmlMigration migration = migration();
        migration.migrate().block();
        YuejianPrivateNote.YuejianPrivateNoteSpec afterFirst = store.get("e-1").getSpec();
        String htmlAfterFirst = afterFirst.getBodyHtml();
        Instant migratedAtAfterFirst = afterFirst.getLegacyMarkdownMigratedAt();

        var second = migration().migrate().block();

        assertThat(second).isNotNull();
        assertThat(second.migrated()).isZero();
        assertThat(second.skippedAlreadyMigrated()).isEqualTo(1);
        assertThat(second.unmigrated()).isZero();
        assertThat(store.get("e-1").getSpec().getBodyHtml()).isEqualTo(htmlAfterFirst);
        assertThat(store.get("e-1").getSpec().getLegacyMarkdownMigratedAt())
            .isEqualTo(migratedAtAfterFirst);
    }

    @Test
    @DisplayName("已迁移记录直接跳过（不重复渲染）")
    void skipsAlreadyMigrated() {
        YuejianPrivateNote note = note("e-1", null);
        note.getSpec().setBodyHtml("<p>已有</p>");
        note.getSpec().setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        note.getSpec().setLegacyMarkdown("原文");
        note.getSpec().setLegacyMarkdownMigratedAt(Instant.parse("2026-10-20T00:00:00Z"));

        var report = migration().migrate().block();

        assertThat(report.skippedAlreadyMigrated()).isEqualTo(1);
        assertThat(report.migrated()).isZero();
    }

    @Test
    @DisplayName("读回核对失败：保持原样（markdown 不清空），记进报告，不中断整批")
    void verifyMismatchKeepsMarkdown() {
        note("e-bad", "# 会被篡改");
        note("e-good", "# 正常");
        ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
        when(client.listAll(eq(YuejianPrivateNote.class), any(), any()))
            .thenAnswer(invocation -> Flux.fromIterable(new ArrayList<>(store.values())));
        when(client.update(any())).thenAnswer(invocation -> {
            YuejianPrivateNote note = invocation.getArgument(0);
            store.put(note.getMetadata().getName(), note);
            return Mono.just(note);
        });
        // e-bad 读回时把 bodyHtml 换掉，模拟「写进去的不是我们期待的」
        when(client.fetch(eq(YuejianPrivateNote.class), anyString())).thenAnswer(invocation -> {
            String name = invocation.getArgument(1, String.class);
            YuejianPrivateNote stored = store.get(name);
            if ("e-bad".equals(name)) {
                stored.getSpec().setBodyHtml("<p>被改过</p>");
            }
            return Mono.just(stored);
        });

        var report = new NoteHtmlMigration(client).migrate().block();

        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.failedDetails()).singleElement().asString().contains("e-bad", "verify_mismatch");
        assertThat(store.get("e-bad").getSpec().getMarkdown())
            .describedAs("核对失败必须保持原样，markdown 不得清空")
            .isEqualTo("# 会被篡改");
        assertThat(store.get("e-good").getSpec().getMarkdown())
            .describedAs("单条失败不能中断整批").isNull();
    }

    @Test
    @DisplayName("超限：不截断不丢弃，保留原 markdown，记条数与 entryId")
    void overLimitKeepsMarkdown() {
        String huge = "# 超长\n\n" + "x".repeat(YuejianConstants.NOTE_HTML_MAX_BYTES + 1024);
        note("e-huge", huge);
        note("e-small", "# 小");

        var report = migration().migrate().block();

        assertThat(report.overLimit()).isEqualTo(1);
        assertThat(report.overLimitNames()).containsExactly("e-huge");
        assertThat(store.get("e-huge").getSpec().getMarkdown()).isEqualTo(huge);
        assertThat(store.get("e-huge").getSpec().getBodyHtml()).isNull();
        assertThat(store.get("e-small").getSpec().getMarkdown()).isNull();
        assertThat(report.migrated()).isEqualTo(1);
    }

    @Test
    @DisplayName("空记录跳过；墓碑不参与迁移")
    void skipsEmptyAndTombstone() {
        note("e-empty", "   ");
        YuejianPrivateNote tombstone = note("e-dead", "# 已删除");
        tombstone.getMetadata().setDeletionTimestamp(Instant.parse("2026-10-01T00:00:00Z"));

        var report = migration().migrate().block();

        assertThat(report.skippedEmpty()).isEqualTo(1);
        assertThat(report.migrated()).isZero();
        assertThat(store.get("e-dead").getSpec().getMarkdown())
            .describedAs("墓碑不迁移，内容原样保留").isEqualTo("# 已删除");
    }

    @Test
    @DisplayName("中断续做：上次写完 HTML 但没清空 markdown → 只核对并清空，不重新渲染")
    void resumesAfterInterruptedRun() {
        YuejianPrivateNote note = note("e-1", "旧原文");
        note.getSpec().setBodyHtml("<p>旧原文</p>");
        note.getSpec().setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        note.getSpec().setLegacyMarkdown("旧原文");

        var report = migration().migrate().block();

        assertThat(report.migrated()).isEqualTo(1);
        assertThat(store.get("e-1").getSpec().getMarkdown()).isNull();
        assertThat(report.maxHtmlBytes()).isGreaterThan(0);
    }

    @Test
    @DisplayName("报告字段齐全：总数/成功/跳过/失败/超限/最大 HTML/最大放大倍数")
    void reportCarriesLimitStatistics() {
        note("e-1", "# 标题");

        var report = migration().migrate().block();

        assertThat(report.total()).isEqualTo(1);
        assertThat(report.maxHtmlBytes()).isGreaterThan(0);
        assertThat(report.maxExpansionRatio()).isGreaterThan(0d);
        assertThat(NoteHtmlMigration.describe(report))
            .contains("total=1", "migrated=1", "unmigrated=0", "maxHtmlBytes=");
    }
}
