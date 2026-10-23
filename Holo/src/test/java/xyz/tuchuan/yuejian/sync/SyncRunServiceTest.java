package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.SyncRunRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T04 作业生命周期（§4.3-①、§5.3）：实例互斥、同请求复用 runId、异请求 409、
 * 终态落库与锁释放、单书组件白名单。
 */
class SyncRunServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");

    private SyncRunRepository runs;
    private SafeMode safeMode;
    private Map<String, YuejianSyncRun> store;
    private SyncRunService service;

    @BeforeEach
    void setUp() {
        runs = mock(SyncRunRepository.class);
        store = new ConcurrentHashMap<>();
        // 内存版仓库：create/fetch/update 走同一张 map，行为真实
        when(runs.create(any())).thenAnswer(invocation -> {
            YuejianSyncRun run = invocation.getArgument(0);
            store.put(run.getMetadata().getName(), run);
            return Mono.just(run);
        });
        when(runs.fetch(anyString())).thenAnswer(
            invocation -> Mono.justOrEmpty(store.get(invocation.getArgument(0))));
        // T3：finish() 属"写前读"，走 fetchIncludingDeleted（同一张 map，行为等价）。
        when(runs.fetchIncludingDeleted(anyString())).thenAnswer(
            invocation -> Mono.justOrEmpty(store.get(invocation.getArgument(0))));
        when(runs.update(any())).thenAnswer(invocation -> {
            YuejianSyncRun run = invocation.getArgument(0);
            store.put(run.getMetadata().getName(), run);
            return Mono.just(run);
        });
        when(runs.listRecent(any(Integer.class))).thenReturn(reactor.core.publisher.Flux.empty());
        when(runs.delete(any())).thenReturn(Mono.empty());

        LibrarySyncService librarySync = mock(LibrarySyncService.class);
        BookSyncService bookSync = mock(BookSyncService.class);
        safeMode = mock(SafeMode.class);
        service = new SyncRunService(runs, new SyncMutex(), safeMode, librarySync, bookSync,
            Clock.fixed(NOW, ZoneOffset.UTC));
        this.librarySync = librarySync;
        this.bookSync = bookSync;
    }

    private LibrarySyncService librarySync;
    private BookSyncService bookSync;

    @Test
    @DisplayName("重复同步不产生第二个同类作业：同请求复用 runId")
    void duplicateSameRequestReusesRunId() {
        when(librarySync.run(anyString(), any(Instant.class))).thenReturn(Mono.never());

        SyncRunService.Handle first =
            service.start(SyncRunService.Request.library("MANUAL")).block();
        SyncRunService.Handle second =
            service.start(SyncRunService.Request.library("MANUAL")).block();

        assertThat(first.created()).isTrue();
        assertThat(second.created()).isFalse();
        assertThat(second.runId()).isEqualTo(first.runId());
        verify(runs, times(1)).create(any());
    }

    @Test
    @DisplayName("不同作业忙碌 → 409 SYNC_BUSY")
    void differentRequestWhileBusyIs409() {
        when(librarySync.run(anyString(), any(Instant.class))).thenReturn(Mono.never());
        service.start(SyncRunService.Request.library("MANUAL")).block();

        YuejianApiException error = (YuejianApiException) org.junit.jupiter.api.Assertions
            .assertThrows(YuejianApiException.class, () -> service
                .start(SyncRunService.Request.book("e-1", List.of("DETAIL"), "MANUAL")).block())
            .fillInStackTrace();

        assertThat(error.code()).isEqualTo(ApiErrorCode.SYNC_BUSY);
    }

    @Test
    @DisplayName("作业完成后写终态并释放锁：可再次提交新作业")
    void lockReleasedAfterCompletion() throws InterruptedException {
        when(librarySync.run(anyString(), any(Instant.class))).thenReturn(Mono.just(
            RunResult.of(List.of(ComponentOutcome.succeeded(SyncComponent.SHELF, 14, "完成")),
                null)));

        SyncRunService.Handle first =
            service.start(SyncRunService.Request.library("MANUAL")).block();
        assertThat(first.created()).isTrue();

        // 异步执行在 boundedElastic 上，轮询等待收尾
        long deadline = System.currentTimeMillis() + 10_000;
        while (service.busy() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(service.busy()).isFalse();
        assertThat(store.get(first.runId()).getSpec().getState())
            .isEqualTo(YuejianSyncRun.STATE_SUCCEEDED);

        SyncRunService.Handle again =
            service.start(SyncRunService.Request.library("MANUAL")).block();
        assertThat(again.created()).isTrue();
        assertThat(again.runId()).isNotEqualTo(first.runId());
    }

    @Test
    @DisplayName("单书请求校验：缺 entryId / 空 components / 非法组件全部拒绝")
    void bookRequestValidation() {
        assertValidation(SyncRunService.Request.book(null, List.of("DETAIL"), "MANUAL"));
        assertValidation(SyncRunService.Request.book("e-1", List.of(), "MANUAL"));
        assertValidation(SyncRunService.Request.book("e-1", List.of("SHELF"), "MANUAL"));
        assertValidation(new SyncRunService.Request("OTHER", null, null, "MANUAL"));
    }

    @Test
    @DisplayName("创建作业即持久化 QUEUED 并预置组件列表（LIBRARY 顺序）")
    void createRunPersistsQueued() {
        when(librarySync.run(anyString(), any(Instant.class))).thenReturn(Mono.never());

        SyncRunService.Handle handle =
            service.start(SyncRunService.Request.library("SCHEDULED")).block();

        ArgumentCaptor<YuejianSyncRun> captor = ArgumentCaptor.forClass(YuejianSyncRun.class);
        verify(runs).create(captor.capture());
        YuejianSyncRun run = captor.getValue();
        assertThat(run.getMetadata().getName()).isEqualTo(handle.runId());
        assertThat(run.getSpec().getState()).isEqualTo(YuejianSyncRun.STATE_QUEUED);
        assertThat(run.getSpec().getTrigger()).isEqualTo(YuejianSyncRun.TRIGGER_SCHEDULED);
        assertThat(run.getSpec().getComponents())
            .extracting(YuejianSyncRun.Component::getName)
            .containsExactlyElementsOf(SyncComponent.LIBRARY_ORDER);
    }

    @Test
    @DisplayName("安全模式：start 直接 503 SAFE_MODE，连作业记录都不建")
    void safeModeRejectsStartAndCreatesNoRun() {
        when(safeMode.enabled()).thenReturn(true);

        YuejianApiException error = org.junit.jupiter.api.Assertions.assertThrows(
            YuejianApiException.class,
            () -> service.start(SyncRunService.Request.library("MANUAL")).block());

        assertThat(error.code()).isEqualTo(ApiErrorCode.SAFE_MODE);
        verify(runs, never()).create(any());
        assertThat(service.busy()).isFalse();
    }

    @Test
    @DisplayName("停用清理：取消在途作业不写任何作业记录、不删记录，并释放互斥")
    void cancelInFlightWritesNothingAndReleasesMutex() {
        when(librarySync.run(anyString(), any(Instant.class))).thenReturn(Mono.never());
        service.start(SyncRunService.Request.library("MANUAL")).block();
        assertThat(service.busy()).isTrue();
        clearInvocations(runs);

        service.cancelInFlight();

        verify(runs, never()).delete(any());
        verify(runs, never()).update(any());
        assertThat(service.busy()).isFalse();

        // 互斥已放掉 → 重新启用后第一次提交不会被 409 卡住
        when(librarySync.run(anyString(), any(Instant.class))).thenReturn(Mono.just(
            RunResult.of(List.of(ComponentOutcome.succeeded(SyncComponent.SHELF, 1, "完成")), null)));
        assertThat(service.start(SyncRunService.Request.library("MANUAL")).block().created()).isTrue();
    }

    private void assertValidation(SyncRunService.Request request) {
        YuejianApiException error = org.junit.jupiter.api.Assertions.assertThrows(
            YuejianApiException.class, () -> service.start(request).block());
        assertThat(error.code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }
}
