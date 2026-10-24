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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.GroupVersionKind;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Unstructured;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;

/**
 * F05-4a / F05-5b-1：Markdown→HTML 迁移骨架的行为钉死（**不连真实实例**）。
 *
 * <p>重点覆盖用户约束：a) 先写再核对后清空；b) 幂等；c) 超限不截断不丢弃。
 * 读旧正文与清空 spec.markdown 均通过 Unstructured 原始数据进行。
 */
@DisplayName("F05-4a 笔记 Markdown→HTML 迁移（mock client）")
class NoteHtmlMigrationTest {

    private final Map<String, YuejianPrivateNote> store = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> rawStore = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        store.clear();
        rawStore.clear();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> rawSpec(String name) {
        Map<String, Object> data = rawStore.get(name);
        return data == null ? null : (Map<String, Object>) data.get("spec");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copyData(Map<String, Object> orig) {
        if (orig == null) {
            return null;
        }
        Map<String, Object> copy = new LinkedHashMap<>(orig);
        if (orig.get("metadata") instanceof Map<?, ?> meta) {
            copy.put("metadata", new LinkedHashMap<>(meta));
        }
        if (orig.get("spec") instanceof Map<?, ?> spec) {
            copy.put("spec", new LinkedHashMap<>(spec));
        }
        return copy;
    }

    /** 用内存 store 模拟 ReactiveExtensionClient 的 listAll/fetch/update。 */
    private NoteHtmlMigration migration() {
        return new NoteHtmlMigration(createClient(null));
    }

    @SuppressWarnings("unchecked")
    private ReactiveExtensionClient createClient(
        BiFunction<GroupVersionKind, String, Mono<Unstructured>> customRawFetcher) {
        ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
        when(client.listAll(eq(YuejianPrivateNote.class), any(), any()))
            .thenAnswer(invocation -> Flux.fromIterable(new ArrayList<>(store.values())));
        when(client.fetch(eq(YuejianPrivateNote.class), anyString()))
            .thenAnswer(invocation -> {
                YuejianPrivateNote found = store.get(invocation.getArgument(1, String.class));
                return found == null ? Mono.empty() : Mono.just(found);
            });
        when(client.fetch(any(GroupVersionKind.class), anyString()))
            .thenAnswer(invocation -> {
                GroupVersionKind gvk = invocation.getArgument(0, GroupVersionKind.class);
                String name = invocation.getArgument(1, String.class);
                if (customRawFetcher != null) {
                    return customRawFetcher.apply(gvk, name);
                }
                Map<String, Object> data = rawStore.get(name);
                return data == null ? Mono.empty() : Mono.just(new Unstructured(copyData(data)));
            });
        when(client.update(any())).thenAnswer(invocation -> {
            Object arg = invocation.getArgument(0);
            if (arg instanceof YuejianPrivateNote note) {
                String name = note.getMetadata().getName();
                store.put(name, note);
                Map<String, Object> raw = rawStore.get(name);
                if (raw != null) {
                    Map<String, Object> specMap = (Map<String, Object>) raw.get("spec");
                    if (specMap != null && note.getSpec() != null) {
                        specMap.put("bodyHtml", note.getSpec().getBodyHtml());
                        specMap.put("bodyFormat", note.getSpec().getBodyFormat());
                        specMap.put("legacyMarkdown", note.getSpec().getLegacyMarkdown());
                        if (note.getSpec().getLegacyMarkdownMigratedAt() != null) {
                            specMap.put("legacyMarkdownMigratedAt",
                                note.getSpec().getLegacyMarkdownMigratedAt().toString());
                        }
                    }
                }
                return Mono.just(note);
            } else if (arg instanceof Unstructured unstructured) {
                String name = unstructured.getMetadata().getName();
                rawStore.put(name, copyData(unstructured.getData()));
                YuejianPrivateNote note = store.get(name);
                if (note != null && note.getSpec() != null) {
                    Map<String, Object> specMap =
                        (Map<String, Object>) unstructured.getData().get("spec");
                    if (specMap != null) {
                        Object migratedAt = specMap.get("legacyMarkdownMigratedAt");
                        if (migratedAt != null) {
                            note.getSpec().setLegacyMarkdownMigratedAt(
                                Instant.parse(migratedAt.toString()));
                        }
                    }
                }
                return Mono.just(unstructured);
            }
            return Mono.just(arg);
        });
        return client;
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
        spec.setUpdatedAt(Instant.parse("2026-10-01T00:00:00Z"));
        note.setSpec(spec);
        store.put(name, note);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("apiVersion", YuejianConstants.API_GROUP + "/" + YuejianConstants.API_VERSION);
        data.put("kind", YuejianPrivateNote.KIND);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("name", name);
        data.put("metadata", meta);
        Map<String, Object> rawSpec = new LinkedHashMap<>();
        rawSpec.put("entryId", name);
        rawSpec.put("ownerUsername", "owner");
        rawSpec.put("title", "标题");
        if (markdown != null) {
            rawSpec.put("markdown", markdown);
        }
        rawSpec.put("updatedAt", "2026-10-01T00:00:00Z");
        data.put("spec", rawSpec);
        rawStore.put(name, data);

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
        assertThat(rawSpec("e-1").get("markdown")).describedAs("核对通过才清空").isNull();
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

        var second = migration.migrate().block();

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

        // e-bad 读回核对（第 2 次 fetch）时把 bodyHtml 换掉，模拟「写进去的不是我们期待的」
        AtomicInteger eBadFetchCount = new AtomicInteger();
        ReactiveExtensionClient client = createClient((gvk, name) -> {
            if ("e-bad".equals(name) && eBadFetchCount.incrementAndGet() >= 2) {
                Map<String, Object> tampered = copyData(rawStore.get("e-bad"));
                @SuppressWarnings("unchecked")
                Map<String, Object> spec = (Map<String, Object>) tampered.get("spec");
                spec.put("bodyHtml", "<p>被改过</p>");
                return Mono.just(new Unstructured(tampered));
            }
            Map<String, Object> data = rawStore.get(name);
            return data == null ? Mono.empty() : Mono.just(new Unstructured(copyData(data)));
        });

        var report = new NoteHtmlMigration(client).migrate().block();

        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.failedDetails()).singleElement().asString().contains("e-bad", "verify_mismatch");
        assertThat(rawSpec("e-bad").get("markdown"))
            .describedAs("核对失败必须保持原样，markdown 不得清空")
            .isEqualTo("# 会被篡改");
        assertThat(rawSpec("e-good").get("markdown"))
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
        assertThat(rawSpec("e-huge").get("markdown")).isEqualTo(huge);
        assertThat(store.get("e-huge").getSpec().getBodyHtml()).isNull();
        assertThat(rawSpec("e-small").get("markdown")).isNull();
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
        assertThat(rawSpec("e-dead").get("markdown"))
            .describedAs("墓碑不迁移，内容原样保留").isEqualTo("# 已删除");
    }

    @Test
    @DisplayName("中断续做：上次写完 HTML 但没清空 markdown → 只核对并清空，不重新渲染")
    void resumesAfterInterruptedRun() {
        YuejianPrivateNote note = note("e-1", "旧原文");
        note.getSpec().setBodyHtml("<p>旧原文</p>");
        note.getSpec().setBodyFormat(YuejianPrivateNote.BODY_FORMAT_HTML);
        note.getSpec().setLegacyMarkdown("旧原文");

        rawSpec("e-1").put("bodyHtml", "<p>旧原文</p>");
        rawSpec("e-1").put("bodyFormat", YuejianPrivateNote.BODY_FORMAT_HTML);
        rawSpec("e-1").put("legacyMarkdown", "旧原文");

        var report = migration().migrate().block();

        assertThat(report.migrated()).isEqualTo(1);
        assertThat(rawSpec("e-1").get("markdown")).isNull();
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
