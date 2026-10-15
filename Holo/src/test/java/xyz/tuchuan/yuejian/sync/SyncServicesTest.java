package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.AnnotationRepository;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.BookmarkList;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;
import xyz.tuchuan.yuejian.weread.dto.MyReviews;
import xyz.tuchuan.yuejian.weread.dto.NotebookOverview;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;

/**
 * T04 单书作业与笔记本概览计数的核心规则（§4.3-⑥⑦、§2.4 口径）。
 */
class SyncServicesTest {

    private static final String RUN = "r-test";
    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");

    private WereadApi api;
    private EntryRepository entries;
    private AnnotationRepository annotations;

    private BookSyncService bookSync;
    private NotebooksSyncService notebooksSync;

    @BeforeEach
    void setUp() {
        api = mock(WereadApi.class);
        entries = mock(EntryRepository.class);
        annotations = mock(AnnotationRepository.class);
        bookSync = new BookSyncService(api, entries, new ProgressRefreshService(api, entries),
            new AnnotationSyncService(api, annotations), new ChapterCache());
        notebooksSync = new NotebooksSyncService(api, entries);
        // 仓库默认放行（返回落库成功）
        when(entries.upsertFromSource(anyString(), any())).thenReturn(Mono.just(newEntry()));
        when(entries.mergeFromSource(anyString(), any(), any())).thenReturn(Mono.just(Set.of()));
        when(entries.require(anyString())).thenReturn(Mono.just(bookEntry()));
        when(annotations.upsert(anyString(), any(), any())).thenReturn(Mono.just(Set.of()));
        when(annotations.markAbsent(anyString(), anyString(), any(), anyString(), any()))
            .thenReturn(Mono.just(0));
    }

    // ---- 笔记本概览：§2.4 计数口径 ----

    @Test
    @DisplayName("笔记本计数映射：highlight←noteCount、thought←reviewCount、bookmark←bookmarkCount")
    void notebookCountMapping() {
        when(api.notebooks("0")).thenReturn(Mono.just(new NotebookOverview(1, 0, false, List.of(
            new NotebookOverview.Notebook("bk1", null, 7, 12, 3, null, null, "100")))));

        ComponentOutcome outcome = notebooksSync.sync(RUN, NOW).block();

        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SUCCEEDED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.function.Consumer<YuejianEntry.YuejianEntrySpec>> captor =
            ArgumentCaptor.forClass(java.util.function.Consumer.class);
        verify(entries).upsertFromSource(eq(StableIds.entryId("BOOK", "bk1")), captor.capture());
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        captor.getValue().accept(spec);
        assertThat(spec.getHighlightCount()).isEqualTo(12);
        assertThat(spec.getThoughtCount()).isEqualTo(7);
        assertThat(spec.getBookmarkCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("笔记本计数的 null 传播：上游缺失的字段落库仍为 null，不补 0")
    void notebookNullPropagation() {
        when(api.notebooks("0")).thenReturn(Mono.just(new NotebookOverview(1, 0, false, List.of(
            new NotebookOverview.Notebook("bk2", null, null, null, null, null, null, "101")))));

        ComponentOutcome outcome = notebooksSync.sync(RUN, NOW).block();

        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SUCCEEDED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.function.Consumer<YuejianEntry.YuejianEntrySpec>> captor =
            ArgumentCaptor.forClass(java.util.function.Consumer.class);
        verify(entries).upsertFromSource(anyString(), captor.capture());
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        captor.getValue().accept(spec);
        assertThat(spec.getHighlightCount()).isNull();
        assertThat(spec.getThoughtCount()).isNull();
        assertThat(spec.getBookmarkCount()).isNull();
    }

    @Test
    @DisplayName("笔记本翻页协议错误：hasMore=1 但游标不前进 → 组件失败，不假成功")
    void notebooksStuckCursorFails() {
        // sort 与初始游标 "0" 相同：翻页游标不前进，第一页即协议错误
        when(api.notebooks("0")).thenReturn(Mono.just(new NotebookOverview(1, 0, true,
            List.of(new NotebookOverview.Notebook("bk3", null, 1, 1, 1, null, null, "0")))));

        ComponentOutcome outcome = notebooksSync.sync(RUN, NOW).block();

        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_FAILED);
        assertThat(outcome.message()).contains("游标未前进");
        verify(api, org.mockito.Mockito.times(1)).notebooks(anyString());
    }

    // ---- 单书作业 ----

    @Test
    @DisplayName("单书作业：非法条目（不存在）→ 400 校验错误，0 出站")
    void bookSyncMissingEntry() {
        when(entries.require(anyString())).thenReturn(Mono.error(
            YuejianApiException.notFound("条目不存在")));

        assertThrows(YuejianApiException.class,
            () -> bookSync.sync("missing", List.of("DETAIL"), RUN, NOW).block());
        verify(api, never()).bookInfo(anyString());
        verify(api, never()).chapterInfo(anyString());
    }

    @Test
    @DisplayName("单书作业：ALBUM/MP 拒绝书籍接口")
    void bookSyncRejectsNonBook() {
        YuejianEntry entry = bookEntry();
        entry.getSpec().setSourceType("ALBUM");
        when(entries.require(anyString())).thenReturn(Mono.just(entry));

        assertThrows(YuejianApiException.class,
            () -> bookSync.sync("entry", List.of("DETAIL"), RUN, NOW).block());
        verify(api, never()).bookInfo(anyString());
    }

    @Test
    @DisplayName("单书 DETAIL：详情与目录分别调用且只写各自字段")
    void bookDetailSeparateCalls() {
        YuejianEntry existing = bookEntry();
        existing.getSpec().setTitle("旧标题");
        when(entries.require(anyString())).thenReturn(Mono.just(existing));
        when(api.bookInfo("bk1")).thenReturn(Mono.just(new BookDetailFixture().build()));
        ChapterCatalog catalog = new ChapterCatalog("bk1", 1L, 1L, List.of(
            new ChapterCatalog.Chapter(1L, 1, "第一章", null, null, null, null, null, null)));
        when(api.chapterInfo("bk1")).thenReturn(Mono.just(catalog));

        RunResult result = bookSync.sync("entry", List.of("DETAIL"), RUN, NOW).block();

        assertThat(result.state()).isEqualTo(YuejianSyncRun.STATE_SUCCEEDED);
        verify(api).bookInfo("bk1");
        verify(api).chapterInfo("bk1");
        ArgumentCaptor<YuejianEntry.YuejianEntrySpec> captor =
            ArgumentCaptor.forClass(YuejianEntry.YuejianEntrySpec.class);
        verify(entries).mergeFromSource(anyString(), captor.capture(), any());
        assertThat(captor.getValue().getTitle()).isEqualTo("测试书名");
        // 隐私字段绝不出现在详情补丁里
        assertThat(captor.getValue().getInShelf()).isNull();
        assertThat(captor.getValue().getSourceSecret()).isNull();
        assertThat(captor.getValue().getPrivacyCheckedAt()).isNull();
    }

    @Test
    @DisplayName("单书 PROGRESS：只写进度字段，UNKNOWN 传播（进度缺失不补 0）")
    void bookProgressUnknownPropagation() {
        when(api.bookProgress("bk1")).thenReturn(Mono.just(new xyz.tuchuan.yuejian.weread.dto.BookProgress(
            "bk1", null, null, null, null, null, null, null, null)));

        RunResult result = bookSync.sync("entry", List.of("PROGRESS"), RUN, NOW).block();

        assertThat(result.state()).isEqualTo(YuejianSyncRun.STATE_SUCCEEDED);
        ArgumentCaptor<YuejianEntry.YuejianEntrySpec> captor =
            ArgumentCaptor.forClass(YuejianEntry.YuejianEntrySpec.class);
        verify(entries).mergeFromSource(anyString(), captor.capture(), any());
        assertThat(captor.getValue().getProgressPercent()).isNull();
        assertThat(captor.getValue().getReadingState()).isEqualTo("UNKNOWN");
    }

    @Test
    @DisplayName("单书 ANNOTATIONS：划线与想法分别 upsert；来源正文哈希落库")
    void bookAnnotationsUpsert() {
        when(api.bookmarkList("bk1")).thenReturn(Mono.just(new BookmarkList(
            List.of(new BookmarkList.Bookmark("bm1", "bk1", 1L, "划线内容", 1700000000L, null,
                null, null)),
            List.of(new BookmarkList.ChapterRef(1L, 1, "第一章")), null, "bk1")));
        when(api.myReviews(anyString(), anyString())).thenReturn(Mono.just(new MyReviews(
            List.of(), null, false, "0")));

        RunResult result = bookSync.sync("entry", List.of("ANNOTATIONS"), RUN, NOW).block();

        assertThat(result.state()).isEqualTo(YuejianSyncRun.STATE_SUCCEEDED);
        ArgumentCaptor<String> nameCaptor = ArgumentCaptor.forClass(String.class);
        verify(annotations, org.mockito.Mockito.times(1)).upsert(nameCaptor.capture(), any(),
            any());
        // 划线 ID 以条目 metadata.name（而非请求参数 entryId）拼接
        assertThat(nameCaptor.getValue())
            .isEqualTo(StableIds.annotationId("HIGHLIGHT", "e-test", "bm1"));
    }

    // ---- ANNOTATIONS 组件：UPSERT_ONLY（F04-R1-F01 修复回归）----

    @Test
    @DisplayName("ANNOTATIONS 成功路径：upsert 照常，markAbsent 绝不被调用（不推断删除）")
    void annotationsUpsertOnlyNeverMarksAbsent() {
        when(api.bookmarkList("bk1")).thenReturn(Mono.just(new BookmarkList(
            List.of(new BookmarkList.Bookmark("bm1", "bk1", 1L, "划线内容", 1700000000L, null,
                null, null)),
            List.of(new BookmarkList.ChapterRef(1L, 1, "第一章")), null, "bk1")));
        when(api.myReviews(anyString(), anyString())).thenReturn(Mono.just(new MyReviews(
            List.of(new MyReviews.Review("rv1", "想法正文", null, null, null, null,
                1700000001L, null, null, null)),
            null, false, "0")));

        RunResult result = bookSync.sync("entry", List.of("ANNOTATIONS"), RUN, NOW).block();

        assertThat(result.state()).isEqualTo(YuejianSyncRun.STATE_SUCCEEDED);
        verify(annotations, org.mockito.Mockito.times(2)).upsert(anyString(), any(), any());
        verify(annotations, never()).markAbsent(anyString(), anyString(), any(), anyString(),
            any());
        // done 文案明确删除状态未核实
        assertThat(outcome(result, SyncComponent.ANNOTATIONS).message())
            .contains("UPSERT_ONLY").contains("未核实");
    }

    @Test
    @DisplayName("ANNOTATIONS 空回包（上游一本划线/想法都没有）：旧记录保持，markAbsent never")
    void annotationsEmptyPageKeepsOldRecords() {
        when(api.bookmarkList("bk1")).thenReturn(Mono.just(new BookmarkList(
            List.of(), List.of(), null, "bk1")));
        when(api.myReviews(anyString(), anyString())).thenReturn(Mono.just(new MyReviews(
            List.of(), null, false, "0")));

        RunResult result = bookSync.sync("entry", List.of("ANNOTATIONS"), RUN, NOW).block();

        // 空回包≠上游删除：组件成功但零写入，不清理任何旧记录
        assertThat(result.state()).isEqualTo(YuejianSyncRun.STATE_SUCCEEDED);
        verify(annotations, never()).upsert(anyString(), any(), any());
        verify(annotations, never()).markAbsent(anyString(), anyString(), any(), anyString(),
            any());
    }

    @Test
    @DisplayName("ANNOTATIONS 分页中途失败：旧记录保持，markAbsent never，不因失败推断删除")
    void annotationsPaginationFailureKeepsOldRecords() {
        when(api.bookmarkList("bk1")).thenReturn(Mono.just(new BookmarkList(
            List.of(new BookmarkList.Bookmark("bm1", "bk1", 1L, "划线内容", 1700000000L, null,
                null, null)),
            List.of(new BookmarkList.ChapterRef(1L, 1, "第一章")), null, "bk1")));
        // 第一页成功（有 hasMore）→ 第二页失败：全链路中途失败路径
        when(api.myReviews(anyString(), anyString())).thenReturn(
            Mono.just(new MyReviews(
                List.of(new MyReviews.Review("rv1", "想法正文", null, null, null, null,
                    1700000001L, null, null, null)),
                null, true, "1")),
            Mono.error(new RuntimeException("upstream page 2 failed")));

        RunResult result = bookSync.sync("entry", List.of("ANNOTATIONS"), RUN, NOW).block();

        assertThat(result.state()).isEqualTo(YuejianSyncRun.STATE_FAILED);
        // 失败前已 upsert 的记录存在，但绝不允许 markAbsent
        verify(annotations, org.mockito.Mockito.atLeastOnce()).upsert(anyString(), any(), any());
        verify(annotations, never()).markAbsent(anyString(), anyString(), any(), anyString(),
            any());
    }

    // ---- 帮手 ----

    private static YuejianEntry newEntry() {
        YuejianEntry entry = new YuejianEntry();
        run.halo.app.extension.Metadata metadata = new run.halo.app.extension.Metadata();
        metadata.setName("e-test");
        entry.setMetadata(metadata);
        entry.setSpec(new YuejianEntry.YuejianEntrySpec());
        return entry;
    }

    private static YuejianEntry bookEntry() {
        YuejianEntry entry = newEntry();
        entry.getSpec().setSourceType("BOOK");
        entry.getSpec().setSourceId("bk1");
        entry.getSpec().setTitle("旧标题");
        // t24：真实的书架条目都带 lastSeenRun（来源于某次同步）；进度刷新只回查这类条目，
        // 夹具与线上保持一致，否则会被"非上游条目"规则正确跳过。
        entry.getSpec().setLastSeenRun("r-previous");
        return entry;
    }

    /** BookDetail 16 个字段的测试夹具。 */
    private static final class BookDetailFixture {
        private xyz.tuchuan.yuejian.weread.dto.BookDetail build() {
            return new xyz.tuchuan.yuejian.weread.dto.BookDetail("bk1", null, "测试书名", "作者",
                null, null, null, null, null, null, null, null, null, null, null, null);
        }
    }
    /** 取 RunResult 中指定组件的结果（SyncComponent 为 String 常量）。 */
    private static ComponentOutcome outcome(RunResult result, String componentName) {
        return result.components().stream()
            .filter(outcome -> componentName.equals(outcome.name()))
            .findFirst()
            .orElseThrow();
    }
}