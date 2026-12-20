package xyz.tuchuan.yuejian.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPrivateNote;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.NoteMessages;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * F05-3：**保存路径**必须过同一套白名单（{@code NoteRepository.putHtml}）。
 *
 * <p>与 {@code put} 共享墓碑/版本语义：这里只验「HTML 被净化」与「超限 413」「墓碑 409」，
 * 版本冲突的完整矩阵仍由 {@code NoteRepositoryTest} / {@code WritePathTombstoneTest} 覆盖。
 */
@DisplayName("F05-3 保存路径：HTML 净化 + 上限 + 墓碑语义")
class NoteRepositoryHtmlTest {

    private static final String ENTRY_ID = "e-" + "b".repeat(64);

    private ReactiveExtensionClient client;
    private NoteRepository repo;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        repo = new NoteRepository(client, new TombstoneAwareWriter(client));
    }

    private void captureCreate() {
        when(client.fetch(eq(YuejianPrivateNote.class), anyString())).thenReturn(Mono.empty());
        when(client.create(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
    }

    @Test
    @DisplayName("创建：落库的 bodyHtml 已净化（脚本/事件/危险协议剥掉，安全图片保留），bodyFormat 写成 HTML")
    void createSanitizesHtml() {
        captureCreate();
        String dirty = "<h1>标题</h1><script>alert(1)</script>"
            + "<p onclick=\"alert(2)\">正文</p><img src=\"https://evil.example/x.png\">"
            + "<a href=\"javascript:alert(3)\">坏链接</a>"
            + "<a href=\"https://example.com\">好链接</a>";

        repo.putHtml(ENTRY_ID, "owner", "标题", dirty, null).block();

        ArgumentCaptor<YuejianPrivateNote> captor = ArgumentCaptor.forClass(YuejianPrivateNote.class);
        org.mockito.Mockito.verify(client).create(captor.capture());
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = captor.getValue().getSpec();

        assertThat(spec.getBodyHtml())
            .contains("<h1>标题</h1>", "正文", "https://example.com",
                "<img src=\"https://evil.example/x.png\">")
            .doesNotContain("<script", "onclick", "javascript:");
        assertThat(spec.getBodyFormat()).isEqualTo(YuejianPrivateNote.BODY_FORMAT_HTML);
    }

    @Test
    @DisplayName("更新：净化正文并更新标题与时间")
    void updateSanitizesHtmlAndUpdatesTimestamp() {
        YuejianPrivateNote existing = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName(ENTRY_ID);
        metadata.setVersion(3L);
        existing.setMetadata(metadata);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(ENTRY_ID);
        spec.setOwnerUsername("owner");
        existing.setSpec(spec);
        when(client.fetch(eq(YuejianPrivateNote.class), anyString())).thenReturn(Mono.just(existing));
        when(client.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        repo.putHtml(ENTRY_ID, "owner", "新标题", "<p>新正文</p><script>x()</script>", "3").block();

        ArgumentCaptor<YuejianPrivateNote> captor = ArgumentCaptor.forClass(YuejianPrivateNote.class);
        org.mockito.Mockito.verify(client).update(captor.capture());
        assertThat(captor.getValue().getSpec().getTitle()).isEqualTo("新标题");
        assertThat(captor.getValue().getSpec().getBodyHtml())
            .isEqualTo("<p>新正文</p>").doesNotContain("<script");
        assertThat(captor.getValue().getSpec().getUpdatedAt()).isNotNull();
    }

    @Test
    @DisplayName("超限：净化后仍超过 NOTE_HTML_MAX_BYTES → 413 CONTENT_TOO_LARGE")
    void oversizedHtmlRejected() {
        captureCreate();
        String tooBig = "<p>" + "x".repeat(YuejianConstants.NOTE_HTML_MAX_BYTES) + "</p>";

        assertThatThrownBy(() -> repo.putHtml(ENTRY_ID, "owner", "t", tooBig, null).block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(error -> assertThat(((YuejianApiException) error).code())
                .isEqualTo(ApiErrorCode.CONTENT_TOO_LARGE));
    }

    @Test
    @DisplayName("墓碑：与 put 共享同一套 409 VERSION_CONFLICT（retryable）+ 原文案")
    void tombstoneStillConflicts() {
        TombstoneAwareWriter writer = mock(TombstoneAwareWriter.class);
        when(writer.upsert(any(), anyString(), any(), any(), any()))
            .thenReturn(Mono.just(new TombstoneAwareWriter.Result.Skipped<>(ENTRY_ID, "墓碑未释放")));
        NoteRepository htmlRepo = new NoteRepository(client, writer);

        assertThatThrownBy(() -> htmlRepo.putHtml(ENTRY_ID, "owner", "t", "<p>x</p>", null).block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(error -> {
                YuejianApiException api = (YuejianApiException) error;
                assertThat(api.code()).isEqualTo(ApiErrorCode.VERSION_CONFLICT);
                assertThat(api.getMessage()).isEqualTo(NoteRepository.TOMBSTONE_MESSAGE);
                assertThat(api.getMessage()).isEqualTo(NoteMessages.TOMBSTONE_MESSAGE);
            });
    }

    @Test
    @DisplayName("契约测试：墓碑 409 响应的 message 精确等于 NoteMessages.TOMBSTONE_MESSAGE 且 retryable=true")
    void tombstoneConflictResponseContract() {
        TombstoneAwareWriter writer = mock(TombstoneAwareWriter.class);
        when(writer.upsert(any(), anyString(), any(), any(), any()))
            .thenReturn(Mono.just(new TombstoneAwareWriter.Result.Skipped<>(ENTRY_ID, "墓碑未释放")));
        NoteRepository htmlRepo = new NoteRepository(client, writer);

        assertThatThrownBy(() -> htmlRepo.putHtml(ENTRY_ID, "owner", "t", "<p>x</p>", null).block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(error -> {
                YuejianApiException api = (YuejianApiException) error;
                assertThat(api.code()).isEqualTo(ApiErrorCode.VERSION_CONFLICT);
                assertThat(api.code().retryable()).as("409 VERSION_CONFLICT retryable 恒为 true").isTrue();
                assertThat(api.getMessage())
                    .as("墓碑 409 响应 message 必须精确等于常量契约")
                    .isEqualTo(NoteMessages.TOMBSTONE_MESSAGE);
                assertThat(NoteRepository.TOMBSTONE_MESSAGE).isEqualTo(NoteMessages.TOMBSTONE_MESSAGE);
            });
    }

    @Test
    @DisplayName("契约测试：普通 VERSION_CONFLICT 也是 retryable=true（固定现状：retryable 不能区分两者，必须依靠文案常量）")
    void normalVersionConflictIsAlsoRetryable() {
        // 普通版本冲突示例：并发修改、版本号过期等
        YuejianApiException normalConflict = YuejianApiException.versionConflict("笔记已被其他请求更新，请重新读取");
        assertThat(normalConflict.code()).isEqualTo(ApiErrorCode.VERSION_CONFLICT);
        assertThat(normalConflict.code().retryable())
            .as("普通 VERSION_CONFLICT 的 retryable 也是 true，因此 retryable 不能用作区分墓碑冲突的条件")
            .isTrue();
        assertThat(normalConflict.getMessage())
            .as("普通冲突文案与墓碑文案严格不同")
            .isNotEqualTo(NoteMessages.TOMBSTONE_MESSAGE);
    }
}
