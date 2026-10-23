package xyz.tuchuan.yuejian.gc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Extension;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.ModelSchemes;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.repository.TombstoneAwareWriter;

/**
 * T4.5 启动清扫：只碰"墓碑 + 无 finalizer"，nudge 保留 deletionTimestamp，
 * 冲突/异常被吞，上限 500，复活立即熔断。
 */
class StartupTombstoneSweeperTest {

    private static final Instant DELETED_AT = Instant.parse("2026-10-22T14:13:04Z");

    private ReactiveExtensionClient client;
    private TombstoneAwareWriter writer;
    private StartupTombstoneSweeper sweeper;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        writer = new TombstoneAwareWriter(client);
        sweeper = new StartupTombstoneSweeper(client, writer);
        // 默认：所有模型的列表都为空（各用例只给目标模型塞数据）
        for (Class<? extends Extension> type : ModelSchemes.MODELS) {
            when(client.listAll(eq(type), any(ListOptions.class), any(Sort.class)))
                .thenReturn(Flux.empty());
        }
    }

    @Test
    @DisplayName("只 nudge「墓碑 + 无 finalizer」；存活对象与带 finalizer 的墓碑都不动")
    void sweepsOnlyTombstonesWithoutFinalizers() {
        var live = stats(null, null);
        var withFinalizer = stats(DELETED_AT, Set.of("yuejian.example/finalizer"));
        var sweepable = stats(DELETED_AT, null);
        stubStats(List.of(live, withFinalizer, sweepable));
        var captured = new AtomicReference<YuejianReadingStats>();
        when(client.update(any())).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return Mono.just(invocation.getArgument(0));
        });
        when(client.fetch(eq(YuejianReadingStats.class), anyString()))
            .thenAnswer(invocation -> Mono.just(sweepable));

        var summary = sweeper.sweep().block();

        assertThat(summary).isNotNull();
        assertThat(summary.scanned()).isEqualTo(3);
        assertThat(summary.nudged()).isEqualTo(1);
        assertThat(summary.skipped()).isEqualTo(1);   // 带 finalizer 的墓碑
        verify(client, times(1)).update(any());
        // nudge 保留 deletionTimestamp，只加令牌
        assertThat(captured.get().getMetadata().getDeletionTimestamp()).isEqualTo(DELETED_AT);
        assertThat(captured.get().getMetadata().getAnnotations())
            .containsKey(TombstoneAwareWriter.GC_PROBE_ANNOTATION);
    }

    @Test
    @DisplayName("版本冲突视为 GC 正在处理：跳过、不重试、不抛")
    void conflictsAreSwallowed() {
        stubStats(List.of(stats(DELETED_AT, null)));
        when(client.update(any()))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("conflict")));
        when(client.fetch(eq(YuejianReadingStats.class), anyString())).thenReturn(Mono.empty());

        var summary = sweeper.sweep().block();

        assertThat(summary.nudged()).isZero();
        assertThat(summary.skipped()).isEqualTo(1);
        assertThat(summary.failed()).isZero();
        verify(client, times(1)).update(any());
    }

    @Test
    @DisplayName("其它异常也吞掉：记失败并继续")
    void otherErrorsAreCountedAsFailed() {
        stubStats(List.of(stats(DELETED_AT, null)));
        when(client.update(any())).thenReturn(Mono.error(new IllegalStateException("boom")));
        when(client.fetch(eq(YuejianReadingStats.class), anyString())).thenReturn(Mono.empty());

        var summary = sweeper.sweep().block();

        assertThat(summary.failed()).isEqualTo(1);
        assertThat(summary.aborted()).isFalse();
    }

    @Test
    @DisplayName("每次启动最多处理 500 个：超出部分留待下次并标记 truncated")
    void capsAtMaxPerStart() {
        List<YuejianReadingStats> items = new ArrayList<>();
        for (int i = 0; i < StartupTombstoneSweeper.MAX_PER_START + 1; i++) {
            var stats = stats(DELETED_AT, null);
            stats.getMetadata().setName("s-cap-" + i);
            items.add(stats);
        }
        stubStats(items);
        when(client.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(client.fetch(eq(YuejianReadingStats.class), anyString()))
            .thenAnswer(invocation -> Mono.just(stats(DELETED_AT, null)));

        var summary = sweeper.sweep().block();

        assertThat(summary.nudged()).isEqualTo(StartupTombstoneSweeper.MAX_PER_START);
        assertThat(summary.truncated()).isTrue();
        verify(client, times(StartupTombstoneSweeper.MAX_PER_START)).update(any());
    }

    @Test
    @DisplayName("检测到复活：再 DELETE、熔断，剩余对象全部跳过")
    void revivalAbortsRemainingSweep() {
        var first = stats(DELETED_AT, null);
        first.getMetadata().setName("s-first");
        var second = stats(DELETED_AT, null);
        second.getMetadata().setName("s-second");
        stubStats(List.of(first, second));

        var token = new AtomicReference<String>();
        when(client.update(any())).thenAnswer(invocation -> {
            YuejianReadingStats updated = invocation.getArgument(0);
            token.set(updated.getMetadata().getAnnotations()
                .get(TombstoneAwareWriter.GC_PROBE_ANNOTATION));
            return Mono.just(updated);
        });
        // 第一次复核：deletionTimestamp 被清空但带本次令牌 = 复活
        var revived = stats(null, null);
        revived.getMetadata().setName("s-first");
        when(client.fetch(eq(YuejianReadingStats.class), eq("s-first")))
            .thenAnswer(invocation -> {
                revived.getMetadata().setAnnotations(
                    Map.of(TombstoneAwareWriter.GC_PROBE_ANNOTATION, token.get()));
                return Mono.just(revived);
            });
        when(client.delete(any())).thenReturn(Mono.just(revived));

        var summary = sweeper.sweep().block();

        assertThat(summary.revivedRedelivered()).isEqualTo(1);
        assertThat(summary.aborted()).isTrue();
        verify(client, times(1)).delete(any());
        // 第二个对象完全没被 nudge（update 只发生一次）
        var captor = ArgumentCaptor.forClass(YuejianReadingStats.class);
        verify(client, times(1)).update(captor.capture());
        assertThat(captor.getValue().getMetadata().getName()).isEqualTo("s-first");
        assertThat(writer.nudgeEnabled()).isFalse();
    }

    @Test
    @DisplayName("nudge 后对象已消失（404）→ 记为已 nudge，不报错")
    void goneAfterNudgeIsCountedAsNudged() {
        stubStats(List.of(stats(DELETED_AT, null)));
        when(client.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(client.fetch(eq(YuejianReadingStats.class), anyString())).thenReturn(Mono.empty());

        var summary = sweeper.sweep().block();

        assertThat(summary.nudged()).isEqualTo(1);
        assertThat(summary.failed()).isZero();
    }

    // ---------------------------------------------------------------- 夹具

    private void stubStats(List<YuejianReadingStats> items) {
        when(client.listAll(eq(YuejianReadingStats.class), any(ListOptions.class), any(Sort.class)))
            .thenReturn(Flux.fromIterable(items));
    }

    private static YuejianReadingStats stats(Instant deletedAt, Set<String> finalizers) {
        var stats = new YuejianReadingStats();
        var metadata = new Metadata();
        metadata.setName("s-" + UUID.randomUUID());
        metadata.setDeletionTimestamp(deletedAt);
        metadata.setFinalizers(finalizers);
        stats.setMetadata(metadata);
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode("weekly");
        spec.setPeriodKey("2026-W43");
        stats.setSpec(spec);
        return stats;
    }
}
