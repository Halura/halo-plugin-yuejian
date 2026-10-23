package xyz.tuchuan.yuejian.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.repository.TombstoneAwareWriter.Result;
import org.springframework.dao.OptimisticLockingFailureException;

/**
 * T4 共用写入助手：存活 / 不存在 / 409 竞态 / 墓碑（nudge + 轮询）/ 复活熔断 / 新建对象不被误删。
 *
 * <p>用极短策略（1 毫秒 × 5 次）跑轮询分支，不拖慢测试。
 */
class TombstoneAwareWriterTest {

    private static final Instant DELETED_AT = Instant.parse("2026-10-22T14:13:04Z");
    private static final String NAME = "s-test";
    private static final TombstoneAwareWriter.Policy FAST =
        new TombstoneAwareWriter.Policy("test", Duration.ofMillis(1), Duration.ofMillis(5));

    private ReactiveExtensionClient client;
    private TombstoneAwareWriter writer;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        writer = new TombstoneAwareWriter(client);
    }

    @Test
    @DisplayName("存活对象 → 只走调用方的 updater（没有 create）")
    void liveObjectGoesToUpdater() {
        var live = stats(null);
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME))).thenReturn(Mono.just(live));
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Written.class);
        verify(client, never()).create(any());
        verify(client, never()).delete(any());
    }

    @Test
    @DisplayName("不存在 → create（不复制旧对象 annotation）")
    void missingObjectIsCreatedWithoutOldAnnotations() {
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME))).thenReturn(Mono.empty());
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Written.class);
        var captor = ArgumentCaptor.forClass(YuejianReadingStats.class);
        verify(client).create(captor.capture());
        assertThat(captor.getValue().getMetadata().getAnnotations()).isNull();
    }

    @Test
    @DisplayName("create 撞 409 → 重读后走 update（竞态）")
    void createConflictReReadsAndUpdates() {
        var live = stats(null);
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME)))
            .thenReturn(Mono.empty(), Mono.just(live));
        when(client.create(any())).thenReturn(Mono.error(new OptimisticLockingFailureException("conflict")));
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Written.class);
        // 首次 create 撞 409 后重读发现已是存活对象 → 交给 updater（本用例的 updater 不再写库）
        verify(client, times(1)).create(any());
        verify(client, times(2)).fetch(eq(YuejianReadingStats.class), eq(NAME));
    }

    @Test
    @DisplayName("墓碑 → 只做 annotation 级 nudge，绝不把业务数据写到墓碑上")
    void tombstoneGetsProbeOnly() {
        var tombstone = stats(DELETED_AT);
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME)))
            .thenReturn(Mono.just(tombstone), Mono.empty());
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> {
                throw new AssertionError("墓碑上不得调用 updater");
            },
            () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Written.class);
        var captor = ArgumentCaptor.forClass(YuejianReadingStats.class);
        verify(client).update(captor.capture());
        Metadata metadata = (Metadata) captor.getValue().getMetadata();
        // nudge 只加令牌，deletionTimestamp 原样保留
        assertThat(metadata.getDeletionTimestamp()).isEqualTo(DELETED_AT);
        assertThat(metadata.getAnnotations())
            .containsKey(TombstoneAwareWriter.GC_PROBE_ANNOTATION);
    }

    @Test
    @DisplayName("nudge 后墓碑消失 → 走 create（不等满上限）")
    void tombstoneGoneAfterProbeLeadsToCreate() {
        var tombstone = stats(DELETED_AT);
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME)))
            .thenReturn(Mono.just(tombstone), Mono.empty());
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Written.class);
        verify(client, times(1)).create(any());
    }

    @Test
    @DisplayName("一直是墓碑 → 返回 Skipped（有 WARN，不抛未处理异常），不写业务数据")
    void alwaysTombstoneIsSkipped() {
        var tombstone = stats(DELETED_AT);
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME))).thenReturn(Mono.just(tombstone));
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> {
                throw new AssertionError("墓碑上不得调用 updater");
            },
            () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Skipped.class);
        assertThat(result.isSkipped()).isTrue();
        verify(client, never()).create(any());
        verify(client, never()).delete(any());
    }

    @Test
    @DisplayName("nudge 触发复活（带本次令牌）→ 再 DELETE、熔断 nudge，之后只轮询/跳过")
    void revivedObjectIsDeletedAndNudgeTripped() {
        var tombstone = stats(DELETED_AT);
        var revived = stats(null);   // deletionTimestamp 被清空
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME)))
            .thenReturn(Mono.just(tombstone), Mono.just(revived));
        when(client.update(any())).thenAnswer(inv -> {
            // nudge 把令牌写进对象，模拟 Halo 清空 deletionTimestamp 的复活
            YuejianReadingStats updated = inv.getArgument(0);
            revived.getMetadata().setAnnotations(updated.getMetadata().getAnnotations());
            return Mono.just(updated);
        });
        when(client.delete(any())).thenReturn(Mono.just(revived));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Skipped.class);
        verify(client, times(1)).delete(any());
        assertThat(writer.nudgeEnabled()).as("观察到复活后熔断 nudge").isFalse();
    }

    @Test
    @DisplayName("nudge 后读到不带本次令牌的同名新建对象 → 不删除，按存活对象写入")
    void freshObjectWithDifferentTokenIsNotDeleted() {
        var tombstone = stats(DELETED_AT);
        var fresh = stats(null);
        fresh.getMetadata().setAnnotations(Map.of(TombstoneAwareWriter.GC_PROBE_ANNOTATION,
            UUID.randomUUID().toString()));
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME)))
            .thenReturn(Mono.just(tombstone), Mono.just(fresh));
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST).block();

        assertThat(result).isInstanceOf(Result.Written.class);
        verify(client, never()).delete(any());
        assertThat(writer.nudgeEnabled()).isTrue();
    }

    @Test
    @DisplayName("非冲突异常照常抛出（不被当成墓碑吞掉）")
    void otherErrorsPropagate() {
        when(client.fetch(eq(YuejianReadingStats.class), eq(NAME))).thenReturn(Mono.empty());
        when(client.create(any())).thenReturn(Mono.error(new IllegalStateException("boom")));

        var result = writer.upsert(YuejianReadingStats.class, NAME,
            existing -> Mono.just(existing), () -> stats(null), FAST);

        assertThatThrownBy(result::block)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("boom");
    }

    private static YuejianReadingStats stats(Instant deletedAt) {
        var stats = new YuejianReadingStats();
        var metadata = new Metadata();
        metadata.setName(NAME);
        metadata.setDeletionTimestamp(deletedAt);
        stats.setMetadata(metadata);
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode("weekly");
        spec.setPeriodKey("2026-W43");
        stats.setSpec(spec);
        return stats;
    }
}
