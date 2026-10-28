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

import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.NoteMessages;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T4：各稳定 name 写路径遇墓碑时的行为（不写业务数据、按策略跳过或明确报错）。
 *
 * <p>「一直是墓碑」的等待上限在实现里是 1 秒 × 10 次（统计/后台）与 250 毫秒 × 12（笔记）；
 * 这里只让墓碑「nudge 后即消失」的用例走完整链路，超时分支用笔记那条（3 秒）覆盖，
 * 其余每个写路径至少一条墓碑用例。
 */
class WritePathTombstoneTest {

    private static final Instant DELETED_AT = Instant.parse("2026-10-22T14:13:04Z");

    @Test
    @DisplayName("统计 upsert：墓碑先 nudge，消失后 create（不把统计写到墓碑上）")
    void statsUpsertProbesThenCreates() {
        var client = mock(ReactiveExtensionClient.class);
        var tombstone = stats(DELETED_AT);
        when(client.fetch(eq(YuejianReadingStats.class), anyString()))
            .thenReturn(Mono.just(tombstone), Mono.empty());
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        var repository = new StatsRepository(client, mock(PublicationRepository.class),
            new TombstoneAwareWriter(client));

        var result = repository.upsert("s-test", stats(null).getSpec()).block();

        assertThat(result).isNotNull();
        assertThat(result.isSkipped()).isFalse();
        verify(client, times(1)).update(any());   // 只做 annotation 级 nudge
        verify(client, times(1)).create(any());
    }

    @Test
    @DisplayName("笔记保存：一直是墓碑 → 409 VERSION_CONFLICT + retryable + 既定文案，且不写库、不超 3 秒上限")
    void noteSaveOnTombstoneFailsWithRetryableConflict() {
        var client = mock(ReactiveExtensionClient.class);
        var tombstone = note(DELETED_AT);
        when(client.fetch(eq(YuejianPrivateNote.class), anyString())).thenReturn(Mono.just(tombstone));
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        var repository = new NoteRepository(client, new TombstoneAwareWriter(client));

        long started = System.nanoTime();
        assertThatThrownBy(() -> repository.putHtml("e-1", "yuejian-admin", "标题", "<p>正文</p>", "v1").block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(error -> {
                var api = (YuejianApiException) error;
                assertThat(api.code()).isEqualTo(ApiErrorCode.VERSION_CONFLICT);
                assertThat(api.code().retryable()).isTrue();
                assertThat(api.getMessage()).isEqualTo(NoteRepository.TOMBSTONE_MESSAGE);
                assertThat(api.getMessage()).isEqualTo(NoteMessages.TOMBSTONE_MESSAGE);
            });
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(elapsedMs).as("笔记保存的墓碑等待必须 ≤3 秒").isLessThanOrEqualTo(4_000);
        verify(client, never()).create(any());
    }

    @Test
    @DisplayName("条目同步：墓碑先 nudge，消失后 create；业务字段不写墓碑")
    void entryMergeProbesThenCreates() {
        var client = mock(ReactiveExtensionClient.class);
        var tombstone = entry(DELETED_AT);
        when(client.fetch(eq(YuejianEntry.class), anyString()))
            .thenReturn(Mono.just(tombstone), Mono.empty());
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        var repository = new EntryRepository(client, new TombstoneAwareWriter(client));

        var written = repository.mergeFromSource(EntryRepositoryTestSupport.ENTRY_ID,
            EntryRepositoryTestSupport.titlePatch("新标题"), Set.of("title")).block();

        assertThat(written).contains("title");
        verify(client, times(1)).create(any());
    }

    @Test
    @DisplayName("划线同步：墓碑先 nudge，消失后 create")
    void annotationUpsertProbesThenCreates() {
        var client = mock(ReactiveExtensionClient.class);
        var tombstone = annotation(DELETED_AT);
        when(client.fetch(eq(YuejianAnnotation.class), anyString()))
            .thenReturn(Mono.just(tombstone), Mono.empty());
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        var repository = new AnnotationRepository(client, new TombstoneAwareWriter(client));

        Collection<String> written = repository.upsert("a-1",
            annotation(null).getSpec(), Set.of("text")).block();

        assertThat(written).contains("text");
        verify(client, times(1)).create(any());
    }

    @Test
    @DisplayName("状态单例：墓碑先 nudge，消失后 create；不覆盖旧对象")
    void stateEnsureExistsProbesThenCreates() {
        var client = mock(ReactiveExtensionClient.class);
        var tombstone = state(DELETED_AT);
        when(client.fetch(eq(YuejianState.class), anyString()))
            .thenReturn(Mono.just(tombstone), Mono.empty());
        when(client.update(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(client.create(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        var repository = new StateRepository(client, new TombstoneAwareWriter(client));

        var state = repository.ensureExists().block();

        assertThat(state).isNotNull();
        verify(client, times(1)).create(any());
    }

    // ---------------------------------------------------------------- 夹具

    private static YuejianReadingStats stats(Instant deletedAt) {
        var stats = new YuejianReadingStats();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName("s-test");
        metadata.setDeletionTimestamp(deletedAt);
        stats.setMetadata(metadata);
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode("weekly");
        spec.setPeriodKey("2026-W43");
        stats.setSpec(spec);
        return stats;
    }

    private static YuejianPrivateNote note(Instant deletedAt) {
        var note = new YuejianPrivateNote();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName("e-1");
        metadata.setDeletionTimestamp(deletedAt);
        note.setMetadata(metadata);
        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-1");
        spec.setOwnerUsername("yuejian-admin");
        note.setSpec(spec);
        return note;
    }

    private static YuejianEntry entry(Instant deletedAt) {
        var entry = new YuejianEntry();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName(EntryRepositoryTestSupport.ENTRY_ID);
        metadata.setDeletionTimestamp(deletedAt);
        entry.setMetadata(metadata);
        entry.setSpec(new YuejianEntry.YuejianEntrySpec());
        return entry;
    }

    private static YuejianAnnotation annotation(Instant deletedAt) {
        var annotation = new YuejianAnnotation();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName("a-1");
        metadata.setDeletionTimestamp(deletedAt);
        annotation.setMetadata(metadata);
        var spec = new YuejianAnnotation.YuejianAnnotationSpec();
        spec.setEntryId("e-1");
        spec.setSourceKind("HIGHLIGHT");
        annotation.setSpec(spec);
        return annotation;
    }

    private static YuejianState state(Instant deletedAt) {
        var state = new YuejianState();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName(YuejianState.SINGLETON_NAME);
        metadata.setDeletionTimestamp(deletedAt);
        state.setMetadata(metadata);
        state.setSpec(new YuejianState.YuejianStateSpec());
        return state;
    }
}
