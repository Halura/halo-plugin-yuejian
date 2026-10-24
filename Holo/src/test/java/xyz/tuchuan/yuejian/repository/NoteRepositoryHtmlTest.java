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
    @DisplayName("创建：落库的 bodyHtml 已净化（脚本/事件/图片都不在），bodyFormat 写成 HTML")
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
            .contains("<h1>标题</h1>", "正文", "https://example.com")
            .doesNotContain("<script", "onclick", "javascript:", "<img");
        assertThat(spec.getBodyFormat()).isEqualTo(YuejianPrivateNote.BODY_FORMAT_HTML);
        // markdown 不被写入：迁移前源字段保持 null，清空/改名由 F05-4 处理
        assertThat(spec.getMarkdown()).isNull();
    }

    @Test
    @DisplayName("更新：只改 bodyHtml/时间，不动 markdown（迁移前源字段）")
    void updateSanitizesAndKeepsMarkdown() {
        YuejianPrivateNote existing = new YuejianPrivateNote();
        Metadata metadata = new Metadata();
        metadata.setName(ENTRY_ID);
        metadata.setVersion(3L);
        existing.setMetadata(metadata);
        YuejianPrivateNote.YuejianPrivateNoteSpec spec = new YuejianPrivateNote.YuejianPrivateNoteSpec();
        spec.setEntryId(ENTRY_ID);
        spec.setOwnerUsername("owner");
        spec.setMarkdown("旧 Markdown 原文");
        existing.setSpec(spec);
        when(client.fetch(eq(YuejianPrivateNote.class), anyString())).thenReturn(Mono.just(existing));
        when(client.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        repo.putHtml(ENTRY_ID, "owner", "新标题", "<p>新正文</p><script>x()</script>", "3").block();

        ArgumentCaptor<YuejianPrivateNote> captor = ArgumentCaptor.forClass(YuejianPrivateNote.class);
        org.mockito.Mockito.verify(client).update(captor.capture());
        assertThat(captor.getValue().getSpec().getBodyHtml())
            .isEqualTo("<p>新正文</p>").doesNotContain("<script");
        assertThat(captor.getValue().getSpec().getMarkdown())
            .describedAs("F05-4 迁移前，markdown 源字段不能被 HTML 保存路径清掉")
            .isEqualTo("旧 Markdown 原文");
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
            });
    }
}
