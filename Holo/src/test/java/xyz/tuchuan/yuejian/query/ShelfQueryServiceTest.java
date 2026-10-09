package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import run.halo.app.extension.Metadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T06 §5.1 书架查询：筛选/稳定排序/总数=筛选后可见集合大小；非法 type/status
 * 拒绝；分页切片安全；同步时间来自 YuejianState（无成功同步→null）。
 */
class ShelfQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");

    private final EntryRepository entries = Mockito.mock(EntryRepository.class);
    private final StateRepository states = Mockito.mock(StateRepository.class);
    private final ShelfQueryService service = new ShelfQueryService(entries, states);

    private static YuejianEntry entry(String name, String title, String type,
                                      String state, Instant readAt) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(type);
        spec.setTitle(title);
        spec.setReadingState(state);
        spec.setReadUpdatedAt(readAt);
        e.setSpec(spec);
        return e;
    }

    private void stubAll(List<YuejianEntry> all, Instant shelfAt) {
        Mockito.when(entries.listAll()).thenReturn(Flux.fromIterable(all));
        Mockito.when(states.fetch()).thenReturn(shelfAt == null
            ? Mono.empty()
            : Mono.just(ShelfQueryStateStub.stateWith(shelfAt)));
    }

    @Test
    @DisplayName("非法 type/status 立即 VALIDATION_FAILED")
    void invalidTypeStatusRejected() {
        assertThatThrownBy(() -> service.list("NOVEL", null, null, null, 1, 20).block())
            .isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.list(null, "DONE", null, null, 1, 20).block())
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("总数=筛选后集合大小，分页切片正确")
    void totalEqualsFilteredSizeAndSlice() {
        List<YuejianEntry> all = new java.util.ArrayList<>();
        for (int i = 0; i < 7; i++) {
            all.add(entry("e-b" + i, "书" + i, "BOOK", "READING", null));
        }
        all.add(entry("e-a1", "专辑甲", "ALBUM", null, null));
        all.add(entry("e-m1", "广播剧", "MP", null, null));
        stubAll(all, NOW);
        var page = service.list("BOOK", null, null, "title", 2, 3).block();
        assertThat(page).isNotNull();
        assertThat(page.total()).isEqualTo(7);
        assertThat(page.items()).hasSize(3);
        assertThat(page.lastSuccessfulShelfAt()).isEqualTo(NOW);
        // 第二页内容不与第一页重复
        var page1 = service.list("BOOK", null, null, "title", 1, 3).block();
        var ids1 = page1.items().stream().map(e -> e.getMetadata().getName()).toList();
        var ids2 = page.items().stream().map(e -> e.getMetadata().getName()).toList();
        assertThat(ids1).isNotEmpty();
        assertThat(ids1).doesNotContainAnyElementsOf(ids2);
    }

    @Test
    @DisplayName("title 排序稳定：双键（titleKey→entryId）无漂移")
    void titleOrderStableAcrossPages() {
        // alpha 两本同名标题 → 决胜键 entryId；beta 在后
        List<YuejianEntry> all = List.of(
            entry("e-3", "beta", "BOOK", null, null),
            entry("e-2", "alpha", "BOOK", null, null),
            entry("e-1", "alpha", "BOOK", null, null));
        stubAll(all, NOW);
        var page = service.list(null, null, null, "title", 1, 20).block();
        assertThat(page.items().stream().map(e -> e.getMetadata().getName()).toList())
            .containsExactly("e-1", "e-2", "e-3");
    }

    @Test
    @DisplayName("recent 排序：readUpdatedAt 逆序，null 最后")
    void recentOrderNullsLast() {
        List<YuejianEntry> all = List.of(
            entry("e-none", "无时间", "BOOK", null, null),
            entry("e-old", "旧书", "BOOK", null, NOW.minusSeconds(7200)),
            entry("e-new", "新书", "BOOK", null, NOW.minusSeconds(60)));
        stubAll(all, NOW);
        var page = service.list(null, null, null, "recent", 1, 20).block();
        assertThat(page.items().stream().map(e -> e.getMetadata().getName()).toList())
            .containsExactly("e-new", "e-old", "e-none");
    }

    @Test
    @DisplayName("状态与关键词筛选命中边界（UNKNOWN/null 状态归 UNKNOWN）")
    void statusAndKeywordFilters() {
        List<YuejianEntry> all = List.of(
            entry("e-1", "Alpha 书", "BOOK", "READING", null),
            entry("e-2", "beta 书", "BOOK", null, null),
            entry("e-3", "其他", "BOOK", "FINISHED", null));
        stubAll(all, NOW);
        var reading = service.list("BOOK", "READING", null, null, 1, 20).block();
        assertThat(reading.total()).isEqualTo(1);
        var unknown = service.list(null, "UNKNOWN", null, null, 1, 20).block();
        assertThat(unknown.total()).isEqualTo(1);
        var keyword = service.list(null, null, "ALPHA", null, 1, 20).block();
        assertThat(keyword.total()).isEqualTo(1);
        assertThat(keyword.items().get(0).getMetadata().getName()).isEqualTo("e-1");
    }

    @Test
    @DisplayName("无成功同步：lastSuccessfulShelfAt=null 仍可查询")
    void noShelfSyncYet() {
        stubAll(List.of(entry("e-1", "书", "BOOK", null, null)), null);
        var page = service.list(null, null, null, null, 1, 20).block();
        assertThat(page).isNotNull();
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.lastSuccessfulShelfAt()).isNull();
    }

    @Test
    @DisplayName("越界页码安全：返回空列表而非异常")
    void beyondLastPageSafe() {
        stubAll(List.of(entry("e-1", "书", "BOOK", null, null)), NOW);
        var page = service.list(null, null, null, null, 9, 20).block();
        assertThat(page).isNotNull();
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).isEmpty();
    }
}
