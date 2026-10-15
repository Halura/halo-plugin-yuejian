package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.WereadException;
import xyz.tuchuan.yuejian.weread.dto.BookProgress;

/**
 * 进度刷新的"只回查上游条目"口径（t24）。
 *
 * <p>背景（2026-10-15 实测，脱敏）：真实数字型 bookId 与 {@code CB_} 开头的 bookId 回查
 * `/book/getprogress` 都是 **HTTP 200**；而我们自造的 id（{@code b08-verify-book}、{@code collection}）
 * 都是 **HTTP 499 {"errcode":-2003,"errmsg":"参数格式错误"}** —— 线上那次
 * 「有 1 本进度刷新失败」就是它。修法不是放宽校验，而是**不发没有上游身份的 id**：
 * 只有某次同步见过（{@code lastSeenRun} 非空）的 BOOK 条目才回查，跳过数如实披露在组件消息里。
 */
class ProgressRefreshServiceTest {

    private final WereadApi api = mock(WereadApi.class);

    private final EntryRepository entries = mock(EntryRepository.class);

    private final ProgressRefreshService service = new ProgressRefreshService(api, entries);

    private static final Instant NOW = Instant.parse("2026-10-15T05:19:14Z");

    @Test
    @DisplayName("没有上游身份（lastSeenRun 为空）的条目不发请求，并如实披露跳过数")
    void syntheticEntryIsNeverSentUpstream() {
        when(entries.require("e-synthetic")).thenReturn(Mono.just(entry("e-synthetic", "BOOK",
            "b08-verify-book", null)));

        ComponentOutcome outcome =
            service.refresh(List.of("e-synthetic"), "r-1", NOW).block();

        verify(api, never()).bookProgress(anyString());
        verify(entries, never()).mergeFromSource(anyString(), any(), any());
        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SUCCEEDED);
        assertThat(outcome.message()).contains("跳过 1 条").contains("已刷新 0 本");
        assertThat(outcome.itemCount()).isZero();
    }

    @Test
    @DisplayName("来自同步的条目照常回查并写入（lastSeenRun 非空）")
    void syncedEntryIsRefreshed() {
        when(entries.require("e-synced")).thenReturn(Mono.just(entry("e-synced", "BOOK",
            "25631272", "r-previous")));
        when(api.bookProgress("25631272")).thenReturn(Mono.just(progress(45)));
        when(entries.mergeFromSource(eq("e-synced"), any(), any()))
            .thenReturn(Mono.just(java.util.List.of("progressPercent")));

        ComponentOutcome outcome = service.refresh(List.of("e-synced"), "r-1", NOW).block();

        verify(api).bookProgress("25631272");
        verify(entries).mergeFromSource(eq("e-synced"), any(),
            eq(ProgressRefreshService.FIELDS));
        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SUCCEEDED);
        assertThat(outcome.itemCount()).isEqualTo(1);
        assertThat(outcome.message()).isEqualTo("已刷新 1 本书进度");
    }

    @Test
    @DisplayName("上游条目被拒（-2003）仍然是组件失败：跳过规则没有放宽任何校验")
    void upstreamRejectionOnSyncedEntryStillFailsTheComponent() {
        when(entries.require("e-synced")).thenReturn(Mono.just(entry("e-synced", "BOOK",
            "25631272", "r-previous")));
        when(api.bookProgress("25631272")).thenReturn(Mono.error(
            WereadException.upstreamRejected(-2003, "参数格式错误")));

        ComponentOutcome outcome = service.refresh(List.of("e-synced"), "r-1", NOW).block();

        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_FAILED);
        assertThat(outcome.message()).contains("有 1 本进度刷新失败")
            .contains("UPSTREAM_REJECTED");
    }

    @Test
    @DisplayName("非 BOOK 条目（私人笔记来源）不发请求，且不改任何字段")
    void nonBookEntryIsSkipped() {
        when(entries.require("e-note")).thenReturn(Mono.just(entry("e-note", "WEREAD",
            "t05-note-acceptance", null)));

        ComponentOutcome outcome = service.refresh(List.of("e-note"), "r-1", NOW).block();

        verify(api, never()).bookProgress(anyString());
        assertThat(outcome.state()).isEqualTo(SyncComponent.COMPONENT_SUCCEEDED);
        assertThat(outcome.message()).contains("跳过 1 条");
    }

    @Test
    @DisplayName("单书批次（refreshOne）对无上游身份的条目同样不发请求")
    void refreshOneAlsoSkipsSyntheticEntry() {
        when(entries.require("e-synthetic")).thenReturn(Mono.just(entry("e-synthetic", "BOOK",
            "b08-verify-book", null)));

        service.refreshOne("e-synthetic", "r-1", NOW).block();

        verify(api, never()).bookProgress(anyString());
    }

    private static YuejianEntry entry(String name, String sourceType, String sourceId,
        String lastSeenRun) {
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(sourceType);
        spec.setSourceId(sourceId);
        spec.setTitle("测试条目");
        spec.setLastSeenRun(lastSeenRun);
        YuejianEntry entry = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        entry.setMetadata(metadata);
        entry.setSpec(spec);
        return entry;
    }

    private static BookProgress progress(Integer percent) {
        return new BookProgress("25631272", 3L, 120, percent, 1792042628L, 60L, null, Boolean.TRUE,
            1792042628L);
    }
}
