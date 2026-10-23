package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.config.YuejianZoneResolver;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.WereadCredentials;
import xyz.tuchuan.yuejian.weread.WereadException;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;
import run.halo.app.extension.Metadata;

/**
 * 完整书架作业验收（DEVELOPMENT_PLAN.md T04 / §4.3 十步）：
 * 门禁先关后开、未配置跳过、上游失败不清空旧书架、完整成功才更新成功时间、fatal/预算跳过。
 */
class LibrarySyncServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");

    private WereadApi api;
    private WereadCredentials credentials;
    private StateRepository states;
    private SourceVisibilityGate gate;
    private ShelfMergeService shelfMerge;
    private ProgressRefreshService progressRefresh;
    private NotebooksSyncService notebooks;
    private StatsSyncService stats;
    private EntryRepository entries;
    private YuejianConfigService config;
    private Clock clock;

    @BeforeEach
    void setUp() {
        api = mock(WereadApi.class);
        credentials = mock(WereadCredentials.class);
        states = mock(StateRepository.class);
        gate = mock(SourceVisibilityGate.class);
        shelfMerge = mock(ShelfMergeService.class);
        progressRefresh = mock(ProgressRefreshService.class);
        notebooks = mock(NotebooksSyncService.class);
        stats = mock(StatsSyncService.class);
        entries = mock(EntryRepository.class);
        config = mock(YuejianConfigService.class);
        clock = Clock.fixed(NOW, ZoneId.of("UTC"));

        when(credentials.configured()).thenReturn(Mono.just(true));
        when(states.mutate(any())).thenAnswer(inv -> {
            Consumer<YuejianState.YuejianStateSpec> mutator = inv.getArgument(0);
            mutator.accept(new YuejianState.YuejianStateSpec());
            return Mono.just(new YuejianState());
        });
        when(shelfMerge.merge(any(), anyString(), any()))
            .thenReturn(Mono.just(new ShelfMergeService.ShelfMergeResult(true, 14, 0, 14,
                ShelfMergeService.validate(ShelfMergeServiceTest.snapshot14()),
                "书架已完整合并")));
        when(api.shelfSync()).thenReturn(Mono.just(ShelfMergeServiceTest.snapshot14()));
        when(shelfMerge.markMissing(any(), any())).thenReturn(Mono.just(0));
        when(config.load()).thenReturn(Mono.just(new PublicSettings()));
        when(entries.listAll()).thenReturn(Flux.empty());
        when(progressRefresh.refresh(anyCollection(), anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.PROGRESS, 0, "")));
        when(notebooks.sync(anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.NOTEBOOKS, 0, "")));
        when(stats.sync(anyString(), any(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.STATS, 0, "")));
    }

    private LibrarySyncService service() {
        return new LibrarySyncService(api, credentials, states, gate, shelfMerge, progressRefresh,
            notebooks, stats, entries, new YuejianZoneResolver(config), clock);
    }

    @Test
    @DisplayName("完整成功：门禁先关后开，成功时间与三类计数都更新")
    void fullSuccessOpensGateAndPersistsSuccess() {
        RunResult result = service().run("run-ok", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.state()).isEqualTo("SUCCEEDED");
        var inOrder = org.mockito.Mockito.inOrder(gate, shelfMerge, states);
        inOrder.verify(gate).close();
        inOrder.verify(shelfMerge).merge(any(), eq("run-ok"), eq(NOW));
        inOrder.verify(shelfMerge).markMissing(any(), eq(NOW));
        inOrder.verify(gate).open();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<YuejianState.YuejianStateSpec>> mutator =
            ArgumentCaptor.forClass(Consumer.class);
        verify(states, org.mockito.Mockito.times(2)).mutate(mutator.capture());
        YuejianState.YuejianStateSpec success = new YuejianState.YuejianStateSpec();
        mutator.getAllValues().get(1).accept(success);
        assertThat(success.getLastSuccessfulShelfAt()).isEqualTo(NOW);
        assertThat(success.getSourceVisibilityReady()).isTrue();
        assertThat(success.getGatewayState()).isEqualTo(YuejianState.GATEWAY_READY);
        assertThat(success.getLastCompleteShelfCounts()).isNotNull();
        assertThat(success.getLastCompleteShelfCounts().getTotal()).isEqualTo(14);
    }

    @Test
    @DisplayName("未配置凭据：SHELF failed + 其余 SKIPPED，不开门禁不更新成功时间")
    void notConfiguredSkipsEverything() {
        when(credentials.configured()).thenReturn(Mono.just(false));

        RunResult result = service().run("run-nocred", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.state()).isEqualTo("FAILED");
        assertThat(result.components()).hasSize(4);
        assertThat(result.components().get(0).name()).isEqualTo(SyncComponent.SHELF);
        assertThat(result.components().get(0).state()).isEqualTo("FAILED");
        assertThat(result.components().get(0).message()).contains("未配置微信读书凭据");
        for (int i = 1; i < 4; i++) {
            assertThat(result.components().get(i).state()).isEqualTo("SKIPPED");
        }
        verify(api, never()).shelfSync();
        verify(gate, org.mockito.Mockito.times(1)).close();
        verify(gate, never()).open();
        verify(states, org.mockito.Mockito.times(1)).mutate(any());
    }

    @Test
    @DisplayName("上游 401：SHELF failed，fatal 跳过其余，旧书架不清空")
    void authFailureSkipsRest() {
        when(api.shelfSync()).thenReturn(Mono.error(WereadException.authRequired(401)));

        RunResult result = service().run("run-auth", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.state()).isEqualTo("FAILED");
        assertThat(result.components().get(0).state()).isEqualTo("FAILED");
        for (int i = 1; i < 4; i++) {
            assertThat(result.components().get(i).state()).isEqualTo("SKIPPED");
        }
        verify(shelfMerge, never()).merge(any(), anyString(), any());
        verify(gate, never()).open();
        // 2 次 mutate：closeVisibility + 网关状态；绝无成功时间写入。
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<YuejianState.YuejianStateSpec>> mutator =
            ArgumentCaptor.forClass(Consumer.class);
        verify(states, org.mockito.Mockito.times(2)).mutate(mutator.capture());
        for (Consumer<YuejianState.YuejianStateSpec> consumer : mutator.getAllValues()) {
            YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
            consumer.accept(spec);
            assertThat(spec.getLastSuccessfulShelfAt()).isNull();
        }
    }

    @Test
    @DisplayName("合并不完整：不清空旧书架（无缺失标记、无成功时间、门禁不开）")
    void incompleteMergeDoesNotClearShelf() {
        when(shelfMerge.merge(any(), anyString(), any()))
            .thenReturn(Mono.just(new ShelfMergeService.ShelfMergeResult(false, 13, 1, 14,
                List.of(), "db down")));
        when(entries.listAll()).thenReturn(Flux.empty());

        RunResult result = service().run("run-part", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.components().get(0).state()).isEqualTo("FAILED");
        assertThat(result.components().get(0).message()).contains("书架合并未完整成功");
        verify(shelfMerge, never()).markMissing(any(), any());
        verify(gate, never()).open();
        verify(states, org.mockito.Mockito.times(1)).mutate(any());
    }

    @Test
    @DisplayName("BOOK 条目按 24h 新鲜度过滤，只交 stale 的给 ProgressRefreshService")
    void progressFiltersBookEntriesAndStale() {
        YuejianEntry staleBook = entry("e-book-a", "BOOK", Instant.parse("2026-10-07T23:00:00Z"),
            50);
        YuejianEntry freshBook = entry("e-book-b", "BOOK", NOW, 50);
        YuejianEntry album = entry("e-alb", "ALBUM", Instant.parse("2026-10-08T00:00:00Z"), 50);
        when(entries.listAll()).thenReturn(Flux.just(staleBook, freshBook, album));
        when(progressRefresh.refresh(anyCollection(), anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.PROGRESS, 1, "1")));

        RunResult result = service().run("run-prog", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.state()).isEqualTo("SUCCEEDED");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(progressRefresh).refresh(ids.capture(), eq("run-prog"), eq(NOW));
        assertThat(ids.getValue()).containsExactly("e-book-a");
    }

    @Test
    @DisplayName("预算用尽：剩余组件 SKIPPED，一次出站都没有")
    void budgetExhaustedSkipsRemaining() {
        AtomicReference<Instant> tick = new AtomicReference<>(
            NOW.plusSeconds(YuejianConstants.LIBRARY_SYNC_BUDGET.toSeconds() + 1));
        Clock lateClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return tick.get(); }
        };
        LibrarySyncService svc = new LibrarySyncService(api, credentials, states, gate, shelfMerge,
            progressRefresh, notebooks, stats, entries, new YuejianZoneResolver(config), lateClock);

        RunResult result = svc.run("run-budget", NOW).block();

        assertThat(result).isNotNull();
        List<ComponentOutcome> outcomes = result.components();
        assertThat(outcomes.get(0).name()).isEqualTo(SyncComponent.SHELF);
        assertThat(outcomes.get(0).state()).isEqualTo("SUCCEEDED");
        for (int i = 1; i < 4; i++) {
            assertThat(outcomes.get(i).state()).isEqualTo("SKIPPED");
            assertThat(outcomes.get(i).message()).contains("预算");
        }
        verify(progressRefresh, never()).refresh(anyCollection(), anyString(), any());
        verify(notebooks, never()).sync(anyString(), any());
        verify(stats, never()).sync(anyString(), any(), any());
    }

    @Test
    @DisplayName("网络错误（非 fatal）：SHELF failed，后续组件照常执行")
    void networkErrorDoesNotSkipRest() {
        when(api.shelfSync())
            .thenReturn(Mono.error(WereadException.timeout(java.time.Duration.ofSeconds(40))));
        when(entries.listAll())
            .thenReturn(Flux.just(entry("e-book-a", "BOOK", Instant.parse("2026-10-07T23:00:00Z"),
                50)));
        when(progressRefresh.refresh(anyCollection(), anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.PROGRESS, 0, "")));
        when(notebooks.sync(anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.NOTEBOOKS, 0, "")));
        when(stats.sync(anyString(), any(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.STATS, 0, "")));

        RunResult result = service().run("run-net", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.components().get(0).state()).isEqualTo("FAILED");
        assertThat(result.state()).as("SHELF 失败+其余成功=部分成功").isEqualTo("PARTIAL");
        verify(progressRefresh).refresh(anyCollection(), anyString(), any());
        verify(notebooks).sync(anyString(), any());
        verify(stats).sync(anyString(), any(), any());
    }

    @Test
    @DisplayName("隐私变化：snapshot 原样传给合并层，隐私判断不丢")
    void privacyChangeSnapshotPassedThrough() {
        ShelfSnapshot snapshot = ShelfMergeServiceTest.snapshot14();
        List<ShelfSnapshot.Book> secretBooks = new java.util.ArrayList<>();
        for (ShelfSnapshot.Book book : snapshot.books()) {
            secretBooks.add(new ShelfSnapshot.Book(book.bookId(), book.title(), book.author(),
                book.cover(), book.category(), book.deepLink(), book.readUpdateTime(),
                book.updateTime(), book.finishReading(), book.isTop(), true));
        }
        ShelfSnapshot allSecret = new ShelfSnapshot(secretBooks, snapshot.albums(),
            snapshot.mpPresent(), snapshot.bookCount(), snapshot.archive());
        when(api.shelfSync()).thenReturn(Mono.just(allSecret));
        when(entries.listAll()).thenReturn(Flux.empty());
        when(progressRefresh.refresh(anyCollection(), anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.PROGRESS, 0, "")));
        when(notebooks.sync(anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.NOTEBOOKS, 0, "")));
        when(stats.sync(anyString(), any(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.STATS, 0, "")));

        RunResult result = service().run("run-priv", NOW).block();

        assertThat(result).isNotNull();
        assertThat(result.state()).isEqualTo("SUCCEEDED");
        verify(shelfMerge).merge(org.mockito.ArgumentMatchers.argThat(arg -> {
            ShelfSnapshot s = (ShelfSnapshot) arg;
            return s.books().size() == 10
                && s.books().stream().allMatch(b -> Boolean.TRUE.equals(b.secret()));
        }), anyString(), any());
    }

    @Test
    @DisplayName("成功时间只在真实成功时更新：失败轮不写 lastSuccessfulShelfAt")
    void successTimeOnlyOnRealSuccess() {
        when(api.shelfSync()).thenReturn(Mono.error(WereadException.network("connection reset")));
        when(entries.listAll()).thenReturn(Flux.empty());
        when(progressRefresh.refresh(anyCollection(), anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.PROGRESS, 0, "")));
        when(notebooks.sync(anyString(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.NOTEBOOKS, 0, "")));
        when(stats.sync(anyString(), any(), any()))
            .thenReturn(Mono.just(ComponentOutcome.succeeded(SyncComponent.STATS, 0, "")));

        RunResult result = service().run("run-time", NOW).block();

        assertThat(result).isNotNull();
        // 网络错误无网关状态可落库 → 只有 closeVisibility 一次 mutate，绝无成功时间。
        verify(states, org.mockito.Mockito.times(1)).mutate(any());
        verify(gate, never()).open();
    }

    private static YuejianEntry entry(String name, String sourceType, Instant fetchedAt,
        Integer progressPercent) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(sourceType);
        spec.setFetchedAt(fetchedAt);
        spec.setProgressPercent(progressPercent);
        e.setSpec(spec);
        return e;
    }
}
