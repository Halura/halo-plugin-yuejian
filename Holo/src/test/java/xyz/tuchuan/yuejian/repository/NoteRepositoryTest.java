package xyz.tuchuan.yuejian.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * NoteRepository 单元测试：创建/更新/删除的版本语义与 F05-1 超限 413。
 *
 * <p>F05-1 超限路径为 private validateBody，经 put 入口验证（内存超限字符串）。
 */
class NoteRepositoryTest {

    private static final String ENTRY_ID = "e-" + "a".repeat(64);
    private static final int HTML_MAX_BYTES =
        xyz.tuchuan.yuejian.YuejianConstants.NOTE_HTML_MAX_BYTES;
    private static final String OVER_LIMIT_BODY = "x".repeat(HTML_MAX_BYTES + 1);

    private ReactiveExtensionClient client;
    private NoteRepository repo;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        repo = new NoteRepository(client, new TombstoneAwareWriter(client));
    }

    private static YuejianPrivateNote note(String entryId, long version, String owner) {
        YuejianPrivateNote n = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        metadata.setVersion(version);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec =
            new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(entryId);
        spec.setOwnerUsername(owner);
        n.setMetadata(metadata);
        n.setSpec(spec);
        return n;
    }

    private void stubFetch(YuejianPrivateNote existing) {
        if (existing == null) {
            when(client.fetch(YuejianPrivateNote.class, ENTRY_ID)).thenReturn(Mono.empty());
        } else {
            when(client.fetch(YuejianPrivateNote.class, ENTRY_ID)).thenReturn(Mono.just(existing));
        }
    }

    @Test
    void fetchReturnsEmptyWhenAbsent() {
        stubFetch(null);
        assertThat(repo.fetch(ENTRY_ID).block()).isNull();
    }

    @Test
    void putCreateWhenRevisionNullAndNoteAbsent() {
        stubFetch(null);
        YuejianPrivateNote created = note(ENTRY_ID, 1, "owner");
        when(client.create(any(YuejianPrivateNote.class))).thenReturn(Mono.just(created));

        YuejianPrivateNote result = repo.putHtml(ENTRY_ID, "owner", "标题", "<p>正文</p>", null).block();

        assertThat(result).isNotNull();
        ArgumentCaptor<YuejianPrivateNote> captor =
            ArgumentCaptor.forClass(YuejianPrivateNote.class);
        verify(client).create(captor.capture());
        assertThat(captor.getValue().getSpec().getTitle()).isEqualTo("标题");
        assertThat(captor.getValue().getSpec().getBodyHtml()).isEqualTo("<p>正文</p>");
        assertThat(captor.getValue().getSpec().getBodyFormat()).isEqualTo("HTML");
        assertThat(captor.getValue().getSpec().getOwnerUsername()).isEqualTo("owner");
        verify(client, never()).update(any(YuejianPrivateNote.class));
    }

    @Test
    void putCreateConflictWhenNoteAlreadyExists() {
        stubFetch(note(ENTRY_ID, 5, "owner"));
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "标题", "<p>正文</p>", null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VERSION_CONFLICT);
    }

    @Test
    void putUpdateMissingNoteRejected() {
        stubFetch(null);
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "标题", "<p>正文</p>", "3").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VERSION_CONFLICT);
    }

    @Test
    void putUpdateVersionMismatchRejected() {
        stubFetch(note(ENTRY_ID, 5, "owner"));
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "标题", "<p>正文</p>", "4").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VERSION_CONFLICT);
    }

    @Test
    void putOwnerMismatchRejected() {
        stubFetch(note(ENTRY_ID, 5, "other-owner"));
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "标题", "<p>正文</p>", "5").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.OWNER_REQUIRED);
    }

    @Test
    void putMissingRevisionOnExistingNoteRejected() {
        // §4.1：已有记录传 null 版本必须 409（避免 Halo 初始版本 0 与「尚不存在」混淆）
        stubFetch(note(ENTRY_ID, 5, "owner"));
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "标题", "<p>正文</p>", null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VERSION_CONFLICT);
    }

    @Test
    void putSuccessfulUpdateWritesFieldsAndVersion() {
        YuejianPrivateNote existing = note(ENTRY_ID, 5, "owner");
        stubFetch(existing);
        when(client.update(any(YuejianPrivateNote.class))).thenReturn(Mono.just(existing));

        YuejianPrivateNote result = repo.putHtml(ENTRY_ID, "owner", "新标题", "<p>新正文</p>", "5").block();

        assertThat(result).isNotNull();
        ArgumentCaptor<YuejianPrivateNote> captor =
            ArgumentCaptor.forClass(YuejianPrivateNote.class);
        verify(client).update(captor.capture());
        assertThat(captor.getValue().getSpec().getTitle()).isEqualTo("新标题");
        assertThat(captor.getValue().getSpec().getBodyHtml()).isEqualTo("<p>新正文</p>");
        assertThat(captor.getValue().getSpec().getBodyFormat()).isEqualTo("HTML");
        assertThat(captor.getValue().getSpec().getUpdatedAt()).isNotNull();
    }

    @Test
    void bodyOverLimitRejectedWith413() {
        // F05-1：超限按 §5.5 返回 413 CONTENT_TOO_LARGE（不是 400），且不落库
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "标题", OVER_LIMIT_BODY, null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.CONTENT_TOO_LARGE);
        verify(client, never()).create(any(YuejianPrivateNote.class));
        verify(client, never()).update(any(YuejianPrivateNote.class));
    }

    @Test
    void bodyAtLimitAccepted() {
        stubFetch(null);
        String atLimit = "x".repeat(HTML_MAX_BYTES);
        YuejianPrivateNote created = note(ENTRY_ID, 1, "owner");
        when(client.create(any(YuejianPrivateNote.class))).thenReturn(Mono.just(created));
        assertThat(repo.putHtml(ENTRY_ID, "owner", "", atLimit, null).block()).isNotNull();
    }

    @Test
    void titleCountsUnicodeCodePointsAndBodyCountsUtf8Bytes() {
        stubFetch(null);
        when(client.create(any(YuejianPrivateNote.class))).thenReturn(Mono.just(note(ENTRY_ID, 0, "owner")));
        assertThat(repo.putHtml(ENTRY_ID, "owner", "🎉".repeat(120), "🎉".repeat(131072), null).block())
            .isNotNull();
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "🎉".repeat(121), "x", null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "x", "🎉".repeat(131073), null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code()).isEqualTo(ApiErrorCode.CONTENT_TOO_LARGE);
    }

    @Test
    void updateDatabaseRaceMapsToConflictWithoutRetry() {
        stubFetch(note(ENTRY_ID, 5, "owner"));
        when(client.update(any(YuejianPrivateNote.class)))
            .thenReturn(Mono.error(new org.springframework.dao.OptimisticLockingFailureException("race")));
        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "x", "y", "5").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code()).isEqualTo(ApiErrorCode.VERSION_CONFLICT);
        verify(client).update(any(YuejianPrivateNote.class));
    }

    @Test
    void deleteMissingNoteNotFound() {
        stubFetch(null);
        assertThatThrownBy(() -> repo.delete(ENTRY_ID, "1").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.NOT_FOUND);
    }

    @Test
    void deleteVersionMismatchRejected() {
        stubFetch(note(ENTRY_ID, 5, "owner"));
        when(client.delete(any(YuejianPrivateNote.class))).thenReturn(Mono.just(note(ENTRY_ID, 5, "owner")));
        assertThatThrownBy(() -> repo.delete(ENTRY_ID, "4").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VERSION_CONFLICT);
    }

    @Test
    void deleteMissingRevisionRejected() {
        stubFetch(note(ENTRY_ID, 5, "owner"));
        assertThatThrownBy(() -> repo.delete(ENTRY_ID, null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VERSION_REQUIRED);
    }

    @Test
    void deleteNonDecimalRevisionRejected() {
        stubFetch(note(ENTRY_ID, 5, "owner"));
        assertThatThrownBy(() -> repo.delete(ENTRY_ID, "abc").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void deleteSuccessDeletesClientEntry() {
        YuejianPrivateNote existing = note(ENTRY_ID, 5, "owner");
        stubFetch(existing);
        when(client.delete(any(YuejianPrivateNote.class))).thenReturn(Mono.just(existing));
        assertThat(repo.delete(ENTRY_ID, "5").block()).isNotNull();
        verify(client).delete(existing);
    }
}
