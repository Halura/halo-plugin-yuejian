package xyz.tuchuan.yuejian.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Extension;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;

/**
 * T3：7 个仓储的读路径统一过滤墓碑（{@code deletionTimestamp != null}），
 * 写前读 / 删除前读保留墓碑（{@code fetchIncludingDeleted}）。
 *
 * <p>过滤点收敛在仓储层，所以公开接口（books / annotations / summaries / stats）与备份导出
 * 只要走默认读方法，就自动不再返回已删除对象。
 */
class RepositoryLivenessTest {

    private static final Instant DELETED_AT = Instant.parse("2026-10-22T14:13:04Z");
    private static final String NAME = "same-name";

    @Test
    @DisplayName("listAll/fetch 排除墓碑；listAllIncludingDeleted/fetchIncludingDeleted 保留墓碑（6 个集合型仓储）")
    void collectionRepositoriesSeparateReadAndWriteReads() {
        var client = mock(ReactiveExtensionClient.class);
        var publications = mock(PublicationRepository.class);

        var entryLive = entry(null);
        var entryGone = entry(DELETED_AT);
        var annotationLive = annotation(null);
        var annotationGone = annotation(DELETED_AT);
        var noteLive = note(null);
        var noteGone = note(DELETED_AT);
        var publicationLive = publication(null);
        var publicationGone = publication(DELETED_AT);
        var statsLive = stats(null);
        var statsGone = stats(DELETED_AT);
        var runLive = run(null);
        var runGone = run(DELETED_AT);

        stubList(client, YuejianEntry.class, entryLive, entryGone);
        stubList(client, YuejianAnnotation.class, annotationLive, annotationGone);
        stubList(client, YuejianPrivateNote.class, noteLive, noteGone);
        stubList(client, YuejianPublication.class, publicationLive, publicationGone);
        stubList(client, YuejianReadingStats.class, statsLive, statsGone);
        stubList(client, YuejianSyncRun.class, runLive, runGone);
        stubFetchTombstone(client, YuejianEntry.class, entryGone);
        stubFetchTombstone(client, YuejianAnnotation.class, annotationGone);
        stubFetchTombstone(client, YuejianPrivateNote.class, noteGone);
        stubFetchTombstone(client, YuejianPublication.class, publicationGone);
        stubFetchTombstone(client, YuejianReadingStats.class, statsGone);
        stubFetchTombstone(client, YuejianSyncRun.class, runGone);

        var entryRepository = new EntryRepository(client, new TombstoneAwareWriter(client));
        var annotationRepository = new AnnotationRepository(client, new TombstoneAwareWriter(client));
        var noteRepository = new NoteRepository(client, new TombstoneAwareWriter(client));
        var publicationRepository = new PublicationRepository(client);
        var statsRepository = new StatsRepository(client, publications, new TombstoneAwareWriter(client));
        var runRepository = new SyncRunRepository(client);

        assertThat(entryRepository.listAll().collectList().block())
            .as("YuejianEntry.listAll").containsExactly(entryLive);
        assertThat(entryRepository.listAllIncludingDeleted().collectList().block())
            .as("YuejianEntry.listAllIncludingDeleted").containsExactly(entryLive, entryGone);
        assertThat(entryRepository.fetch(NAME).block()).as("YuejianEntry.fetch 墓碑=不存在").isNull();
        assertThat(entryRepository.fetchIncludingDeleted(NAME).block())
            .as("YuejianEntry.fetchIncludingDeleted").isSameAs(entryGone);

        assertThat(annotationRepository.listAll().collectList().block())
            .as("YuejianAnnotation.listAll").containsExactly(annotationLive);
        assertThat(annotationRepository.listByEntry("e-1").collectList().block())
            .as("YuejianAnnotation.listByEntry").containsExactly(annotationLive);
        assertThat(annotationRepository.listAllIncludingDeleted().collectList().block())
            .as("YuejianAnnotation.listAllIncludingDeleted").containsExactly(annotationLive, annotationGone);
        assertThat(annotationRepository.fetch(NAME).block()).isNull();
        assertThat(annotationRepository.fetchIncludingDeleted(NAME).block()).isSameAs(annotationGone);

        assertThat(noteRepository.listAll().collectList().block())
            .as("YuejianPrivateNote.listAll").containsExactly(noteLive);
        assertThat(noteRepository.fetch(NAME).block()).isNull();
        assertThat(noteRepository.fetchIncludingDeleted(NAME).block()).isSameAs(noteGone);

        assertThat(publicationRepository.listAll().collectList().block())
            .as("YuejianPublication.listAll").containsExactly(publicationLive);
        assertThat(publicationRepository.fetch(NAME).block()).isNull();
        assertThat(publicationRepository.fetchIncludingDeleted(NAME).block()).isSameAs(publicationGone);

        assertThat(statsRepository.listAll().collectList().block())
            .as("YuejianReadingStats.listAll").containsExactly(statsLive);
        assertThat(statsRepository.listByMode("weekly").collectList().block())
            .as("YuejianReadingStats.listByMode").containsExactly(statsLive);
        assertThat(statsRepository.listAllIncludingDeleted().collectList().block())
            .as("YuejianReadingStats.listAllIncludingDeleted").containsExactly(statsLive, statsGone);
        assertThat(statsRepository.fetch(NAME).block()).isNull();
        assertThat(statsRepository.fetchIncludingDeleted(NAME).block()).isSameAs(statsGone);

        assertThat(runRepository.listAll().collectList().block())
            .as("YuejianSyncRun.listAll").containsExactly(runLive);
        assertThat(runRepository.listAllIncludingDeleted().collectList().block())
            .as("YuejianSyncRun.listAllIncludingDeleted").containsExactly(runLive, runGone);
        assertThat(runRepository.fetch(NAME).block()).isNull();
        assertThat(runRepository.fetchIncludingDeleted(NAME).block()).isSameAs(runGone);
    }

    @Test
    @DisplayName("单例仓储 YuejianState：fetch 把墓碑当不存在，fetchIncludingDeleted 保留墓碑")
    void singletonStateRepository() {
        var client = mock(ReactiveExtensionClient.class);
        var tombstone = state(DELETED_AT);
        when(client.fetch(eq(YuejianState.class), anyString()))
            .thenAnswer(invocation -> Mono.just(tombstone));
        var repository = new StateRepository(client, new TombstoneAwareWriter(client));

        assertThat(repository.fetch().block()).as("fetch 读到墓碑时返回空").isNull();
        assertThat(repository.fetchIncludingDeleted().block()).isSameAs(tombstone);
    }

    @Test
    @DisplayName("公开列表路径（books / annotations / stats / entries）不返回墓碑")
    void publicListPathsExcludeTombstones() {
        var client = mock(ReactiveExtensionClient.class);
        var publications = mock(PublicationRepository.class);
        var publicationRepository = new PublicationRepository(client);
        var annotationRepository = new AnnotationRepository(client, new TombstoneAwareWriter(client));
        var entryRepository = new EntryRepository(client, new TombstoneAwareWriter(client));
        var statsRepository = new StatsRepository(client, publications, new TombstoneAwareWriter(client));

        stubList(client, YuejianPublication.class, publication(null), publication(DELETED_AT));
        stubList(client, YuejianAnnotation.class, annotation(null), annotation(DELETED_AT));
        stubList(client, YuejianEntry.class, entry(null), entry(DELETED_AT));
        stubList(client, YuejianReadingStats.class, stats(null), stats(DELETED_AT));

        assertThat(publicationRepository.listFiltered(YuejianPublication.KIND_BOOK, null)
            .collectList().block()).as("公开 books/summaries").hasSize(1);
        assertThat(annotationRepository.listByEntry("e-1").collectList().block())
            .as("公开 annotations").hasSize(1);
        assertThat(entryRepository.listAll().collectList().block())
            .as("公开 entries").hasSize(1);
        assertThat(statsRepository.listByMode("weekly").collectList().block())
            .as("公开 stats").hasSize(1);
    }

    // ---------------------------------------------------------------- 夹具

    private static <E extends Extension> void stubList(ReactiveExtensionClient client,
        Class<E> type, E live, E tombstone) {
        when(client.listAll(eq(type), any(ListOptions.class), any(Sort.class)))
            .thenReturn(Flux.just(live, tombstone));
    }

    private static <E extends Extension> void stubFetchTombstone(ReactiveExtensionClient client,
        Class<E> type, E tombstone) {
        when(client.fetch(eq(type), anyString())).thenAnswer(invocation -> Mono.just(tombstone));
    }

    private static Metadata metadata(Instant deletedAt) {
        Metadata metadata = new Metadata();
        metadata.setName(NAME);
        metadata.setDeletionTimestamp(deletedAt);
        return metadata;
    }

    private static YuejianEntry entry(Instant deletedAt) {
        var entry = new YuejianEntry();
        entry.setMetadata(metadata(deletedAt));
        var spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceId("e-1");
        entry.setSpec(spec);
        return entry;
    }

    private static YuejianAnnotation annotation(Instant deletedAt) {
        var annotation = new YuejianAnnotation();
        annotation.setMetadata(metadata(deletedAt));
        var spec = new YuejianAnnotation.YuejianAnnotationSpec();
        spec.setEntryId("e-1");
        annotation.setSpec(spec);
        return annotation;
    }

    private static YuejianPrivateNote note(Instant deletedAt) {
        var note = new YuejianPrivateNote();
        note.setMetadata(metadata(deletedAt));
        var spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId("e-1");
        note.setSpec(spec);
        return note;
    }

    private static YuejianPublication publication(Instant deletedAt) {
        var publication = new YuejianPublication();
        publication.setMetadata(metadata(deletedAt));
        var spec = new YuejianPublication.YuejianPublicationSpec();
        spec.setKind(YuejianPublication.KIND_BOOK);
        publication.setSpec(spec);
        return publication;
    }

    private static YuejianReadingStats stats(Instant deletedAt) {
        var stats = new YuejianReadingStats();
        stats.setMetadata(metadata(deletedAt));
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode("weekly");
        stats.setSpec(spec);
        return stats;
    }

    private static YuejianSyncRun run(Instant deletedAt) {
        var run = new YuejianSyncRun();
        run.setMetadata(metadata(deletedAt));
        run.setSpec(new YuejianSyncRun.YuejianSyncRunSpec());
        return run;
    }

    private static YuejianState state(Instant deletedAt) {
        var state = new YuejianState();
        var metadata = metadata(deletedAt);
        metadata.setName(YuejianState.SINGLETON_NAME);
        state.setMetadata(metadata);
        state.setSpec(new YuejianState.YuejianStateSpec());
        return state;
    }
}
