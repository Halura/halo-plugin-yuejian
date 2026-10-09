package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T06 §5.3 笔记本列表：仅 BOOK（含书架外）、标题/作者过滤、稳定排序与分页。
 */
class NotebooksQueryServiceTest {

    private final EntryRepository entries = Mockito.mock(EntryRepository.class);
    private final NotebooksQueryService service = new NotebooksQueryService(entries);

    private static YuejianEntry entry(String entryId, String type, String title, String author) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(type);
        spec.setSourceId("sid-" + entryId);
        spec.setTitle(title);
        spec.setAuthor(author);
        e.setSpec(spec);
        return e;
    }

    @Test
    @DisplayName("page/size 非法直接拒绝（同步抛出）")
    void invalidPageOrSizeRejected() {
        assertThatThrownBy(() -> service.list(0, 10, null))
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.list(1, 101, null))
            .isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.list(1, 0, null))
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("只含 BOOK；关键词命中标题或作者（大小写不敏感）；计数=过滤后总数")
    void bookOnlyAndKeywordFilter() {
        Mockito.when(entries.listAll()).thenReturn(Flux.just(
            entry("e-1", "BOOK", "机器学习", "李航"),
            entry("e-2", "ALBUM", "机器学习专辑", "某人"),
            entry("e-3", "BOOK", "Java 并发", "Joshua"),
            entry("e-4", "MP", "机器学习电台", "某人")));
        var page = service.list(1, 10, "机器").block();
        assertThat(page).isNotNull();
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).getMetadata().getName()).isEqualTo("e-1");

        var byAuthor = service.list(1, 10, "JOSHUA").block();
        assertThat(byAuthor).isNotNull();
        assertThat(byAuthor.total()).isEqualTo(1);
        assertThat(byAuthor.items().get(0).getMetadata().getName()).isEqualTo("e-3");
    }

    @Test
    @DisplayName("排序稳定：titleNormalized 缺失回退 title，同名按 entryId 决胜")
    void titleOrderStable() {
        Mockito.when(entries.listAll()).thenReturn(Flux.just(
            entry("e-b", "BOOK", "Same", "a"),
            entry("e-a", "BOOK", "Same", "b"),
            entry("e-c", "BOOK", "Aaa", "c")));
        var page = service.list(1, 10, null).block();
        assertThat(page).isNotNull();
        List<String> ids = page.items().stream()
            .map(e -> e.getMetadata().getName()).toList();
        assertThat(ids).containsExactly("e-c", "e-a", "e-b");
    }

    @Test
    @DisplayName("分页不重复、越界页为空；空关键词=null 全量")
    void paginationAndBeyond() {
        Mockito.when(entries.listAll()).thenReturn(Flux.just(
            entry("e-1", "BOOK", "b1", "a"),
            entry("e-2", "BOOK", "b2", "a"),
            entry("e-3", "BOOK", "b3", "a")));
        var first = service.list(1, 2, null).block();
        var second = service.list(2, 2, null).block();
        assertThat(first.items()).extracting(e -> e.getMetadata().getName())
            .containsExactly("e-1", "e-2");
        assertThat(second.items()).extracting(e -> e.getMetadata().getName())
            .containsExactly("e-3");
        assertThat(service.list(3, 2, null).block().items()).isEmpty();
    }

    @Test
    @DisplayName("summary 计数口径：划线/想法/书签原样透传（缺失≠0）")
    void summaryCountsPassThrough() {
        YuejianEntry e = entry("e-1", "BOOK", "机器学习", "李航");
        e.getSpec().setHighlightCount(7);
        e.getSpec().setThoughtCount(2);
        e.getSpec().setBookmarkCount(11);
        Mockito.when(entries.listAll()).thenReturn(Flux.just(e));
        var page = service.list(1, 10, null).block();
        var summary = page.summaries().get(0);
        assertThat(summary.entryId()).isEqualTo("e-1");
        assertThat(summary.highlightCount()).isEqualTo(7);
        assertThat(summary.thoughtCount()).isEqualTo(2);
        assertThat(summary.bookmarkCount()).isEqualTo(11);

        YuejianEntry empty = entry("e-2", "BOOK", "第二本", "a");
        Mockito.when(entries.listAll()).thenReturn(Flux.just(empty));
        var blank = service.list(1, 10, null).block().summaries().get(0);
        assertThat(blank.highlightCount()).isNull();
        assertThat(blank.thoughtCount()).isNull();
        assertThat(blank.bookmarkCount()).isNull();
    }
}
