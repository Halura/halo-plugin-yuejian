package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianAnnotation;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.AnnotationRepository;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T06 §5.3 源笔记查询：kind 归一、BOOKMARK 只计数、UNFETCHED 不冒充空列表、
 * completeness 对比远端计数、稳定排序。
 */
class AnnotationQueryServiceTest {

    private final AnnotationRepository annotations = Mockito.mock(AnnotationRepository.class);
    private final EntryRepository entries = Mockito.mock(EntryRepository.class);
    private final AnnotationQueryService service =
        new AnnotationQueryService(annotations, entries);

    private static YuejianEntry entry(String entryId, String lastSeenRun, Integer highlight,
                                      Integer thought, Integer bookmark) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType("BOOK");
        spec.setSourceId("bid");
        spec.setLastSeenRun(lastSeenRun);
        spec.setHighlightCount(highlight);
        spec.setThoughtCount(thought);
        spec.setBookmarkCount(bookmark);
        e.setSpec(spec);
        return e;
    }

    private static YuejianAnnotation annotation(String name, String kind, String chapterUid,
                                                Instant createdAt) {
        YuejianAnnotation a = new YuejianAnnotation();
        Metadata metadata = new Metadata();
        metadata.setName(name);
        a.setMetadata(metadata);
        YuejianAnnotation.YuejianAnnotationSpec spec = new YuejianAnnotation.YuejianAnnotationSpec();
        spec.setSourceKind(kind);
        spec.setChapterUid(chapterUid);
        spec.setCreatedAt(createdAt);
        spec.setText("text-" + name);
        a.setSpec(spec);
        return a;
    }

    private void stubEntry(YuejianEntry entry) {
        Mockito.when(entries.require("e-1")).thenReturn(Mono.just(entry));
    }

    @Test
    @DisplayName("kind 缺省=HIGHLIGHT；按 sourceKind 过滤")
    void defaultKindAndFilter() {
        stubEntry(entry("e-1", "r-1", 1, 0, 0));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.just(
            annotation("a-1", "HIGHLIGHT", "c1", Instant.EPOCH),
            annotation("a-2", "THOUGHT", "c1", Instant.EPOCH)));
        var page = service.list("e-1", null, 1, 10).block();
        assertThat(page.kind()).isEqualTo("HIGHLIGHT");
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).getSpec().getSourceKind()).isEqualTo("HIGHLIGHT");

        var thoughts = service.list("e-1", "thought", 1, 10).block();
        assertThat(thoughts.kind()).isEqualTo("THOUGHT");
        assertThat(thoughts.items()).hasSize(1);
        assertThat(thoughts.items().get(0).getSpec().getSourceKind()).isEqualTo("THOUGHT");
    }

    @Test
    @DisplayName("非法 kind / page / size 拒绝")
    void invalidInputsRejected() {
        assertThatThrownBy(() -> service.list("e-1", "NOTE", 1, 10))
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.list("e-1", "HIGHLIGHT", 0, 10))
            .isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.list("e-1", "HIGHLIGHT", 1, 101))
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("BOOKMARK 只回计数，不读缓存内容（零注释仓库调用）")
    void bookmarkCountsOnly() {
        stubEntry(entry("e-1", "r-1", 3, 1, 9));
        var page = service.list("e-1", "BOOKMARK", 1, 10).block();
        assertThat(page.kind()).isEqualTo("BOOKMARK");
        assertThat(page.remoteTotal()).isEqualTo(9);
        assertThat(page.items()).isEmpty();
        assertThat(page.state()).isEqualTo("FRESH");
        Mockito.verifyNoInteractions(annotations);
    }

    @Test
    @DisplayName("从未同步（无 lastSeenRun 且无缓存）→ UNFETCHED，不冒充空列表")
    void unfetchedWhenNeverSynced() {
        stubEntry(entry("e-1", null, null, null, null));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.empty());
        var page = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(page.state()).isEqualTo("UNFETCHED");
        assertThat(page.completeness()).isNull();
        assertThat(page.remoteTotal()).isNull();
        assertThat(page.items()).isEmpty();
    }

    @Test
    @DisplayName("远端计数明确为 0（NOTebooks 已写 0）→ FRESH + COMPLETE：这是真空，不是未抓")
    void freshWhenCountsProveEmpty() {
        stubEntry(entry("e-1", "r-1", 0, 0, 0));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.empty());
        var page = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(page.state()).isEqualTo("FRESH");
        assertThat(page.completeness()).isEqualTo("COMPLETE");
        assertThat(page.remoteTotal()).isEqualTo(0);
    }

    @Test
    @DisplayName("F06：lastSeenRun 非空但正文未抓（计数>0、本地 0 条）→ UNFETCHED + PARTIAL，不假 FRESH")
    void shelfSyncAloneIsNotFresh() {
        // lastSeenRun 由整架 NOTEBOOKS 写入（只写计数，不抓正文）——不能据此声称正文 FRESH。
        stubEntry(entry("e-1", "r-1", 2, 0, 0));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.empty());
        var page = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(page.state()).isEqualTo("UNFETCHED");
        assertThat(page.completeness()).isEqualTo("PARTIAL");
        assertThat(page.remoteTotal()).isEqualTo(2);
        assertThat(page.items()).isEmpty();
    }

    @Test
    @DisplayName("F06：lastSeenRun 非空但计数未知且本地 0 条 → UNFETCHED、completeness=null（没证据就说不知道）")
    void unknownCountsWithoutCacheIsUnfetched() {
        stubEntry(entry("e-1", "r-1", null, null, null));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.empty());
        var page = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(page.state()).isEqualTo("UNFETCHED");
        assertThat(page.completeness()).isNull();
        assertThat(page.remoteTotal()).isNull();
    }

    @Test
    @DisplayName("F06：本地已有条目即 FRESH，即使远端计数未知——有内容就先显示，不重同步")
    void cachedItemsAlwaysFreshEvenWithoutCounts() {
        stubEntry(entry("e-1", null, null, null, null));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.just(
            annotation("a-1", "HIGHLIGHT", "c1", Instant.EPOCH)));
        var page = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(page.state()).isEqualTo("FRESH");
        assertThat(page.completeness()).isNull();
        assertThat(page.items()).hasSize(1);
    }

    @Test
    @DisplayName("F06：BOOKMARK 无计数 → UNFETCHED（不把“没有计数”说成 FRESH）")
    void bookmarkWithoutCountsIsUnfetched() {
        stubEntry(entry("e-1", "r-1", 0, 0, null));
        var page = service.list("e-1", "BOOKMARK", 1, 10).block();
        assertThat(page.state()).isEqualTo("UNFETCHED");
        assertThat(page.completeness()).isNull();
        Mockito.verifyNoInteractions(annotations);
    }

    @Test
    @DisplayName("completeness：本地<远端=PARTIAL；本地≥远端=COMPLETE")
    void completenessCompare() {
        stubEntry(entry("e-1", "r-1", 2, 0, 0));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.just(
            annotation("a-1", "HIGHLIGHT", "c1", Instant.EPOCH)));
        var partial = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(partial.completeness()).isEqualTo("PARTIAL");

        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.just(
            annotation("a-1", "HIGHLIGHT", "c1", Instant.EPOCH),
            annotation("a-2", "HIGHLIGHT", "c2", Instant.EPOCH)));
        var complete = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(complete.completeness()).isEqualTo("COMPLETE");
    }

    @Test
    @DisplayName("排序：chapterUid 字符串序（\"10\"<\"2\"）→ createdAt → metadata.name")
    void stableSort() {
        stubEntry(entry("e-1", "r-1", 3, 0, 0));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.just(
            annotation("a-z", "HIGHLIGHT", "2", Instant.parse("2026-01-01T00:00:00Z")),
            annotation("a-y", "HIGHLIGHT", "10", Instant.parse("2026-01-02T00:00:00Z")),
            annotation("a-x", "HIGHLIGHT", "2", Instant.parse("2025-01-01T00:00:00Z")),
            annotation("a-w", "HIGHLIGHT", "2", Instant.parse("2025-01-01T00:00:00Z"))));
        var page = service.list("e-1", "HIGHLIGHT", 1, 10).block();
        assertThat(page.items()).extracting(a -> a.getMetadata().getName())
            .containsExactly("a-y", "a-w", "a-x", "a-z");
    }

    @Test
    @DisplayName("分页作用于过滤后的列表")
    void pagination() {
        stubEntry(entry("e-1", "r-1", 3, 0, 0));
        Mockito.when(annotations.listByEntry("e-1")).thenReturn(Flux.just(
            annotation("a-1", "HIGHLIGHT", "c1", Instant.EPOCH),
            annotation("a-2", "HIGHLIGHT", "c2", Instant.EPOCH),
            annotation("a-3", "HIGHLIGHT", "c3", Instant.EPOCH)));
        var page = service.list("e-1", "HIGHLIGHT", 2, 2).block();
        assertThat(page.items()).hasSize(1);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.page()).isEqualTo(2);
    }
}
