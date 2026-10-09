package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.ChapterCache;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.ChapterCatalog;

/**
 * T06 §5.3 条目详情：能力标记按来源类型、components 用本地证据
 * （有 lastSeenRun→FRESH、无→UNFETCHED，不伪造 STALE/ERROR）；
 * 章节仅 BOOK 且按需出站+缓存命中不出站。
 */
class EntryDetailServiceTest {

    private final EntryRepository entries = Mockito.mock(EntryRepository.class);
    private final ChapterCache chapters = new ChapterCache();
    private final WereadApi api = Mockito.mock(WereadApi.class);
    private final EntryDetailService service = new EntryDetailService(entries, chapters, api);

    private static YuejianEntry entry(String entryId, String type, String sourceId,
                                      String lastSeenRun, Instant fetchedAt) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(type);
        spec.setSourceId(sourceId);
        spec.setLastSeenRun(lastSeenRun);
        spec.setFetchedAt(fetchedAt);
        e.setSpec(spec);
        return e;
    }

    @Test
    @DisplayName("BOOK 详情：chapters/similar 能力 true，同步过的组件 FRESH")
    void bookDetailCapabilitiesAndComponents() {
        Mockito.when(entries.require("e-1")).thenReturn(Mono.just(
            entry("e-1", "BOOK", "bid-1", "r-1", Instant.parse("2026-10-08T00:00:00Z"))));
        var detail = service.detail("e-1").block();
        assertThat(detail).isNotNull();
        assertThat(detail.capabilities().get("chapters")).isTrue();
        assertThat(detail.capabilities().get("similar")).isTrue();
        assertThat(detail.capabilities().get("privateNote")).isTrue();
        assertThat(detail.components().get("detail").state()).isEqualTo("FRESH");
        assertThat(detail.components().get("detail").fetchedAt())
            .isEqualTo(Instant.parse("2026-10-08T00:00:00Z"));
        assertThat(detail.components().get("chapters").state()).isEqualTo("UNFETCHED");
        assertThat(detail.components().get("annotations").state()).isEqualTo("FRESH");
    }

    @Test
    @DisplayName("ALBUM/MP 详情：chapters/similar 能力 false；组件不伪造 FRESH")
    void nonBookCapabilitiesFalse() {
        Mockito.when(entries.require("e-a")).thenReturn(Mono.just(
            entry("e-a", "ALBUM", "aid-1", null, null)));
        var detail = service.detail("e-a").block();
        assertThat(detail).isNotNull();
        assertThat(detail.capabilities().get("chapters")).isFalse();
        assertThat(detail.capabilities().get("similar")).isFalse();
        assertThat(detail.capabilities().get("detail")).isTrue();
        assertThat(detail.components().get("detail").state()).isEqualTo("UNFETCHED");
        assertThat(detail.components().get("chapters").state()).isEqualTo("UNFETCHED");
    }

    @Test
    @DisplayName("ALBUM 章节目录 → CAPABILITY_UNAVAILABLE，零出站")
    void albumChaptersRejected() {
        Mockito.when(entries.require("e-a")).thenReturn(Mono.just(
            entry("e-a", "ALBUM", "aid-1", null, null)));
        assertThatThrownBy(() -> service.chapters("e-a").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.CAPABILITY_UNAVAILABLE);
        Mockito.verifyNoInteractions(api);
    }

    @Test
    @DisplayName("BOOK 章节：未缓存→出站一次并写入缓存；再取→命中不出站")
    void chaptersFetchedOnceThenCached() {
        Mockito.when(entries.require("e-1")).thenReturn(Mono.just(
            entry("e-1", "BOOK", "bid-9", null, null)));
        ChapterCatalog catalog = new ChapterCatalog("bid-9", 1L, 2L, java.util.List.of(
            new ChapterCatalog.Chapter(1L, 1, "第一章", 1000, 1, null, null, null, null)));
        Mockito.when(api.chapterInfo("bid-9")).thenReturn(Mono.just(catalog));
        var first = service.chapters("e-1").block();
        assertThat(first).isNotNull();
        assertThat(first.cacheHit()).isFalse();
        assertThat(first.catalog().chapters()).hasSize(1);
        var second = service.chapters("e-1").block();
        assertThat(second).isNotNull();
        assertThat(second.cacheHit()).isTrue();
        Mockito.verify(api, Mockito.times(1)).chapterInfo("bid-9");
    }
}
