package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.repository.TombstoneAwareWriter;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.ReadingStats;

/**
 * T4：统计写入遇墓碑（{@link TombstoneAwareWriter.Result.Skipped}）时的组件口径，
 * 以及 upsert → prune 的先后顺序。
 */
class StatsSyncServiceTombstoneTest {

    private static final Instant NOW = Instant.parse("2026-10-23T00:00:00Z");

    private final WereadApi api = mock(WereadApi.class);
    private final StatsRepository stats = mock(StatsRepository.class);
    private final StatsSyncService service = new StatsSyncService(api, stats);

    @Test
    @DisplayName("统计 name 仍是墓碑 → 组件记为未更新（SKIPPED），且不触发 prune")
    void skippedUpsertIsReportedAsNotUpdated() {
        var reading = reading();
        when(api.readData(anyString(), any())).thenReturn(Mono.just(reading));
        when(stats.upsert(anyString(), any()))
            .thenReturn(Mono.just(TombstoneAwareWriter.Result.skipped("s-x", "等待上限内墓碑未消失")));

        var outcome = service.sync("r-1", NOW, ZoneId.of("Asia/Shanghai")).block();

        assertThat(outcome).isNotNull();
        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SKIPPED);
        assertThat(outcome.message()).contains("未更新");
        verify(stats, never()).pruneToKeep(anyString(), anyInt());
    }

    @Test
    @DisplayName("正常写入：upsert 之后再 prune（顺序不可颠倒）")
    void pruneRunsAfterUpsert() {
        var reading = reading();
        var written = stats();
        when(api.readData(anyString(), any())).thenReturn(Mono.just(reading));
        when(stats.upsert(anyString(), any()))
            .thenReturn(Mono.just(TombstoneAwareWriter.Result.written(written)));
        when(stats.pruneToKeep(anyString(), anyInt())).thenReturn(Mono.just(0));

        var outcome = service.sync("r-1", NOW, ZoneId.of("Asia/Shanghai")).block();

        assertThat(outcome).isNotNull();
        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SUCCEEDED);
        var order = inOrder(stats);
        order.verify(stats, org.mockito.Mockito.atLeastOnce()).upsert(anyString(), any());
        order.verify(stats, org.mockito.Mockito.atLeastOnce())
            .pruneToKeep(anyString(), eq(xyz.tuchuan.yuejian.YuejianConstants
                .READING_STATS_KEEP_PER_MODE));
    }

    private static ReadingStats reading() {
        var reading = mock(ReadingStats.class);
        when(reading.totalReadTimeOrNull()).thenReturn(3600L);
        when(reading.readDaysOrNull()).thenReturn(3);
        when(reading.dayAverageReadTime()).thenReturn(1200L);
        when(reading.readTimes()).thenReturn(java.util.Map.of());
        return reading;
    }

    private static YuejianReadingStats stats() {
        var stats = new YuejianReadingStats();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName("s-x");
        stats.setMetadata(metadata);
        stats.setSpec(new YuejianReadingStats.YuejianReadingStatsSpec());
        return stats;
    }
}
