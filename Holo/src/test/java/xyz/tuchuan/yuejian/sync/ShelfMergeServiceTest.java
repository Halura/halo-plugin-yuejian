package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.FieldMerge;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;
import run.halo.app.extension.Metadata;

/**
 * 书架合并核心验收（DEVELOPMENT_PLAN.md T04）：
 * 10 书 + 3 专辑 + mp = 14 条目；隐私先行；中途 DB 失败不清空；未知形态不写入。
 */
class ShelfMergeServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");

    private EntryRepository entries;
    private ShelfMergeService service;

    @BeforeEach
    void setUp() {
        entries = mock(EntryRepository.class);
        service = new ShelfMergeService(entries);
        when(entries.mergeFromShelfSync(anyString(), any(), any()))
            .thenReturn(Mono.just(Set.of()));
    }

    /** 验收场景 C01：10 本电子书 + 3 个专辑 + mp 入口 = 14 条。 */
    static ShelfSnapshot snapshot14() {
        List<ShelfSnapshot.Book> books = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            books.add(new ShelfSnapshot.Book("wxb%03d".formatted(i), "书" + i, "作者" + i,
                "https://cdn/cover" + i, "文学", null, 1700000000L + i, null,
                i % 3 == 0, null, i == 5));
        }
        List<ShelfSnapshot.Album> albums = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            albums.add(new ShelfSnapshot.Album("alb%03d".formatted(i), "专辑" + i, "主播" + i,
                "https://cdn/alb" + i, 20, null, null, null, "简介" + i, null,
                i == 2, null, 1700000000L + i, null));
        }
        return new ShelfSnapshot(books, albums, true, 10, List.of());
    }

    @Test
    @DisplayName("10 书 + 3 专辑 + mp = 14 条，隐私阶段先于基础阶段")
    void merge14EntriesPrivacyFirst() {
        ShelfMergeService.ShelfMergeResult result =
            service.merge(snapshot14(), "run-14", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.complete()).isTrue();
        assertThat(result.written()).isEqualTo(14);
        assertThat(result.total()).isEqualTo(14);
        assertThat(result.items()).hasSize(14);
        assertThat(ShelfMergeService.entryIds(result.items()))
            .contains(StableIds.entryId("BOOK", "wxb001"),
                StableIds.entryId("ALBUM", "alb001"),
                StableIds.entryId("MP", StableIds.MP_COLLECTION_SOURCE_ID));

        // 每条两阶段 = 28 次写入；前 14 次只写隐私三字段，后 14 次只写基础字段。
        ArgumentCaptor<String> ids = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Collection<String>> fields =
            ArgumentCaptor.forClass(Collection.class);
        verify(entries, times(28)).mergeFromShelfSync(ids.capture(), any(), fields.capture());
        List<Collection<String>> all = fields.getAllValues();
        for (int i = 0; i < 14; i++) {
            assertThat(all.get(i)).isEqualTo(ShelfMergeService.PRIVACY_FIELDS);
        }
        for (int i = 14; i < 28; i++) {
            assertThat(all.get(i)).isEqualTo(ShelfMergeService.BASE_FIELDS);
        }
        // 隐私阶段写 inShelf=true + sourceSecret（书 5 是私密的）。
        assertThat(ids.getAllValues().subList(0, 14))
            .allSatisfy(id -> assertThat(id).startsWith("e-"));
    }

    @Test
    @DisplayName("隐私补丁：inShelf=true、sourceSecret 按 secret、privacyCheckedAt=now")
    void privacyPatchContent() {
        service.merge(snapshot14(), "run-pp", NOW).block();

        ArgumentCaptor<YuejianEntry.YuejianEntrySpec> patches =
            ArgumentCaptor.forClass(YuejianEntry.YuejianEntrySpec.class);
        verify(entries, times(28)).mergeFromShelfSync(anyString(), patches.capture(), any());
        List<YuejianEntry.YuejianEntrySpec> first = patches.getAllValues().subList(0, 14);
        for (YuejianEntry.YuejianEntrySpec patch : first) {
            assertThat(patch.getInShelf()).isTrue();
            assertThat(patch.getPrivacyCheckedAt()).isEqualTo(NOW);
        }
        // 书 5 secret=true → true；书 10 secret=false（明确判断）；专辑 2（index 11）true；mp null。
        int book5 = 4;
        assertThat(first.get(book5).getSourceSecret()).isTrue();
        assertThat(first.get(9).getSourceSecret()).isFalse(); // 书 10：secret=false，明确判断
        assertThat(first.get(13).getSourceSecret()).isNull(); // mp 条目（10 书 + 3 专辑之后）
    }

    @Test
    @DisplayName("基础补丁：title/author/cover + lastSeenRun，且不写 fetchedAt；私密与否不进基础阶段")
    void basePatchContent() {
        service.merge(snapshot14(), "run-base", NOW).block();

        ArgumentCaptor<YuejianEntry.YuejianEntrySpec> patches =
            ArgumentCaptor.forClass(YuejianEntry.YuejianEntrySpec.class);
        ArgumentCaptor<String> ids = ArgumentCaptor.forClass(String.class);
        verify(entries, times(28)).mergeFromShelfSync(ids.capture(), patches.capture(), any());
        List<YuejianEntry.YuejianEntrySpec> second = patches.getAllValues().subList(14, 28);
        for (YuejianEntry.YuejianEntrySpec patch : second) {
            assertThat(patch.getTitle()).isNotBlank();
            assertThat(patch.getFetchedAt()).as("Q5：书架阶段绝不写 fetchedAt").isNull();
            assertThat(patch.getLastSeenRun()).isEqualTo("run-base");
            assertThat(patch.getInShelf()).as("基础阶段不写隐私字段").isNull();
            assertThat(patch.getPrivacyCheckedAt()).isNull();
            assertThat(patch.getSourceSecret()).isNull();
        }
    }

    @Test
    @DisplayName("Q5：书架同步不刷新 fetchedAt，故过期进度仍被判为需要刷新（不被跳过）")
    void shelfSyncKeepsStaleProgressRefreshable() {
        Instant staleFetchedAt = Instant.parse("2026-10-07T23:00:00Z"); // NOW 前 25h > 24h
        YuejianEntry.YuejianEntrySpec entry = new YuejianEntry.YuejianEntrySpec();
        entry.setSourceType(ShelfItem.TYPE_BOOK);
        entry.setSourceId("wxb001");
        entry.setProgressPercent(50);
        entry.setFetchedAt(staleFetchedAt);
        assertThat(ProgressRefreshService.needsRefresh(entry, NOW))
            .as("前置：该条目进度已过期").isTrue();

        service.merge(snapshot14(), "run-stale", NOW).block();

        ArgumentCaptor<YuejianEntry.YuejianEntrySpec> patches =
            ArgumentCaptor.forClass(YuejianEntry.YuejianEntrySpec.class);
        verify(entries, times(28)).mergeFromShelfSync(anyString(), patches.capture(), any());
        // 用生产同一条合并函数（EntryRepository 走的就是 FieldMerge.mergeNonNull）落库基础补丁
        Set<String> written = FieldMerge.mergeNonNull(entry,
            patches.getAllValues().get(14), ShelfMergeService.BASE_FIELDS);

        assertThat(ShelfMergeService.BASE_FIELDS).doesNotContain("fetchedAt");
        assertThat(written).contains("title", "lastSeenRun");
        assertThat(entry.getFetchedAt()).as("书架同步不刷新 fetchedAt").isEqualTo(staleFetchedAt);
        assertThat(ProgressRefreshService.needsRefresh(entry, NOW))
            .as("过期进度必须仍需要刷新，整库同步不得跳过 PROGRESS")
            .isTrue();

        // 对照：若书架阶段仍旧写 fetchedAt=now（修复前行为），该条目会被判为新鲜而跳过刷新。
        entry.setFetchedAt(NOW);
        assertThat(ProgressRefreshService.needsRefresh(entry, NOW)).isFalse();
    }

    @Test
    @DisplayName("DB 写失败：complete=false 且不清空——不抛异常、不中断整轮")
    void dbFailureKeepsPartialResult() {
        when(entries.mergeFromShelfSync(anyString(), any(),
            argThat(fields -> fields != null && fields.contains("title"))))
            .thenReturn(Mono.error(new IllegalStateException("db down")));

        ShelfMergeService.ShelfMergeResult result =
            service.merge(snapshot14(), "run-dbfail", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.complete()).isFalse();
        assertThat(result.failed()).isEqualTo(14);
        assertThat(result.message()).contains("db down");
        // 28 次调用仍然逐条尝试（组件式提交，不伪装事务），但没有缺失标记发生在这里。
        verify(entries, times(28)).mergeFromShelfSync(anyString(), any(), any());
        verify(entries, never()).listAll();
    }

    @Test
    @DisplayName("未知形态（缺所有结构标识）→ 协议错误，一次都不写")
    void unrecognizedStructureWritesNothing() {
        ShelfSnapshot empty = new ShelfSnapshot(List.of(), List.of(), false, null, List.of());
        org.junit.jupiter.api.Assertions.assertThrows(SyncProtocolException.class,
            () -> service.merge(empty, "run-x", NOW).block());
        verify(entries, never()).mergeFromShelfSync(anyString(), any(), any());
        verify(entries, never()).listAll();
    }

    @Test
    @DisplayName("重复 sourceId → 协议错误（绝不当成部分书架）")
    void duplicateIdsRejected() {
        ShelfSnapshot.Book book = new ShelfSnapshot.Book("dup", "重复书", "作者", null, null, null,
            null, null, null, null, false);
        ShelfSnapshot snapshot = new ShelfSnapshot(List.of(book, book), List.of(), false, null,
            List.of());
        org.junit.jupiter.api.Assertions.assertThrows(SyncProtocolException.class,
            () -> service.merge(snapshot, "run-dup", NOW).block());
        verify(entries, never()).mergeFromShelfSync(anyString(), any(), any());
    }

    @Test
    @DisplayName("缺失标记：只在 inShelf=true 且不在本次列表时标记，只写成员+核查时间")
    void markMissingOnlyOutOfShelf() {
        YuejianEntry inShelfGone = entry("e-gone", true);
        YuejianEntry inShelfKept = entry("e-kept", true);
        YuejianEntry outOfShelf = entry("e-out", false);
        when(entries.listAll()).thenReturn(Flux.just(inShelfGone, inShelfKept, outOfShelf));

        Integer marked = service.markMissing(Set.of("e-kept"), NOW).block();

        assertThat(marked).isEqualTo(1);
        ArgumentCaptor<YuejianEntry.YuejianEntrySpec> patch =
            ArgumentCaptor.forClass(YuejianEntry.YuejianEntrySpec.class);
        verify(entries, times(1)).mergeFromShelfSync(org.mockito.ArgumentMatchers.eq("e-gone"),
            patch.capture(), any());
        assertThat(patch.getValue().getInShelf()).isFalse();
        assertThat(patch.getValue().getPrivacyCheckedAt()).isEqualTo(NOW);
        verify(entries, never()).mergeFromShelfSync(org.mockito.ArgumentMatchers.eq("e-kept"),
            any(), any());
        verify(entries, never()).mergeFromShelfSync(org.mockito.ArgumentMatchers.eq("e-out"),
            any(), any());
    }

    private static YuejianEntry entry(String name, boolean inShelf) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setInShelf(inShelf);
        e.setSpec(spec);
        return e;
    }
}
