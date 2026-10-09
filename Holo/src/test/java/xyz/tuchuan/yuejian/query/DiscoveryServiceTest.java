package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.BookDetail;
import xyz.tuchuan.yuejian.weread.dto.BookSummary;
import xyz.tuchuan.yuejian.weread.dto.Recommendations;
import xyz.tuchuan.yuejian.weread.dto.SearchResults;
import xyz.tuchuan.yuejian.weread.dto.SimilarBooks;

/**
 * T06 §5.3 发现动作：q 校验、token 绑定与状态回传、去重保序、条目绑定
 * （entryId/inShelf）、nextPageToken 语义（有游标才发 token；complete=true 表示
 * 来源确认的终点）、catalog-entries 不写上游、不写 lastSeenRun。
 */
class DiscoveryServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T02:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final WereadApi api = Mockito.mock(WereadApi.class);
    private final EntryRepository mocks_entries = Mockito.mock(EntryRepository.class);
    private final EntryRepository entries = mocks_entries;
    private final PageTokenService tokens = new PageTokenService(CLOCK);
    private DiscoveryService service;

    private static BookSummary summary(String bookId, String title, String searchIdx) {
        return new BookSummary(bookId, null, title, "作者", null, null, null, null,
            null, null, null, null, null, null, null, null, searchIdx, null);
    }

    private static YuejianEntry entry(String entryId, String sourceId, String type,
                                      Boolean inShelf) {
        YuejianEntry e = new YuejianEntry();
        Metadata metadata = new Metadata();
        metadata.setName(entryId);
        e.setMetadata(metadata);
        YuejianEntry.YuejianEntrySpec spec = new YuejianEntry.YuejianEntrySpec();
        spec.setSourceType(type);
        spec.setSourceId(sourceId);
        spec.setInShelf(inShelf);
        e.setSpec(spec);
        return e;
    }

    @BeforeEach
    void setUp() {
        service = new DiscoveryService(api, entries, tokens, CLOCK);
        Mockito.when(entries.listAll()).thenReturn(Flux.empty());
    }

    @Test
    @DisplayName("q 必填 1—100 字；空白与超长拒绝")
    void keywordValidation() {
        assertThatThrownBy(() -> service.search("owner", null, null))
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.search("owner", "   ", null))
            .isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.search("owner", "a".repeat(101), null))
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("搜索首页：条目绑定回本地（entryId/inShelf）；有下一页→发 token")
    void searchFirstPageBinding() {
        Mockito.when(api.searchEbooks("机器", "0")).thenReturn(Mono.just(
            new SearchResults("sid-1", true, List.of(
                new SearchResults.Group("全部", 17, 2, 2, List.of(
                    new SearchResults.Hit("100", summary("b-1", "机器学习", "100"), null,
                        null, null, null),
                    new SearchResults.Hit("200", summary("b-2", "深度学习", "200"), null,
                        null, null, null)))))));
        Mockito.when(entries.listAll()).thenReturn(Flux.just(
            entry("e-1", "b-1", "BOOK", true)));
        var page = service.search("owner", "  机器  ", null).block();
        assertThat(page).isNotNull();
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).entryId()).isEqualTo("e-1");
        assertThat(page.items().get(0).inShelf()).isTrue();
        assertThat(page.items().get(1).entryId()).isNull();
        assertThat(page.items().get(1).inShelf()).isFalse();
        assertThat(page.nextPageToken()).isNotNull();
        assertThat(page.complete()).isFalse();
        Mockito.verify(api).searchEbooks("机器", "0");
    }

    @Test
    @DisplayName("token 翻页：游标与 state 正确带回；keyword 不同→PAGE_TOKEN_INVALID")
    void tokenRoundTripAndCrossKeyword() {
        Mockito.when(api.searchEbooks("机器", "0")).thenReturn(Mono.just(
            new SearchResults("sid-1", true, List.of(
                new SearchResults.Group("g", 17, 1, 1, List.of(
                    new SearchResults.Hit("100", summary("b-1", "机器学习", "100"),
                        null, null, null, null)))))));
        var first = service.search("owner", "机器", null).block();
        String token = first.nextPageToken();

        Mockito.when(api.searchEbooks("机器", "100")).thenReturn(Mono.just(
            new SearchResults("sid-2", false, List.of(
                new SearchResults.Group("g", 17, 1, 1, List.of(
                    new SearchResults.Hit(null, summary("b-2", "续", null),
                        null, null, null, null)))))));
        var second = service.search("owner", "机器", token).block();
        assertThat(second.items()).extracting(x -> x.bookId()).containsExactly("b-2");
        assertThat(second.nextPageToken()).isNull();
        assertThat(second.complete()).isTrue();

        Mockito.when(api.searchEbooks("其他", "0")).thenReturn(Mono.just(
            new SearchResults("sid-3", false, List.of())));
        assertThatThrownBy(() -> service.search("owner", "其他", token).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.PAGE_TOKEN_INVALID);
    }

    @Test
    @DisplayName("去重保序：同 bookId 只留首次出现；空结果→(空列表, null, true)")
    void dedupeKeepsOrderAndEmptyResult() {
        Mockito.when(api.searchEbooks("机器", "0")).thenReturn(Mono.just(
            new SearchResults("sid-1", false, List.of(
                new SearchResults.Group("g", 17, 2, 2, List.of(
                    new SearchResults.Hit("1", summary("b-1", "第一", "1"), null, null, null, null),
                    new SearchResults.Hit("2", summary("b-1", "重复", "2"), null, null, null, null)))))));
        var page = service.search("owner", "机器", null).block();
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).title()).isEqualTo("第一");
        assertThat(page.complete()).isTrue();

        Mockito.when(api.searchEbooks("空", "0")).thenReturn(Mono.just(
            new SearchResults("sid-2", false, List.of())));
        var empty = service.search("owner", "空", null).block();
        assertThat(empty.items()).isEmpty();
        assertThat(empty.nextPageToken()).isNull();
        assertThat(empty.complete()).isTrue();
    }

    @Test
    @DisplayName("推荐翻页：searchIdx 游标；空推荐 complete=true")
    void recommendationsPaging() {
        Mockito.when(api.recommend("0")).thenReturn(Mono.just(new Recommendations(List.of(
            summary("b-1", "推荐书一", "77"),
            summary("b-2", "推荐书二", null)))));
        var page = service.recommendations("owner", null).block();
        assertThat(page.items()).hasSize(2);
        assertThat(page.nextPageToken()).isNotNull();

        Mockito.when(api.recommend("77")).thenReturn(Mono.just(new Recommendations(List.of())));
        var second = service.recommendations("owner", page.nextPageToken()).block();
        assertThat(second.items()).isEmpty();
        assertThat(second.complete()).isTrue();
    }

    @Test
    @DisplayName("相似推荐：仅 BOOK；ALBUM→CAPABILITY_UNAVAILABLE；state 经 token 原样带回")
    void similarOnlyBookAndStateRoundTrip() {
        Mockito.when(entries.require("e-album")).thenReturn(Mono.just(
            entry("e-album", "bid-a", "ALBUM", true)));
        assertThatThrownBy(() -> service.similar("owner", "e-album", null).block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.CAPABILITY_UNAVAILABLE);

        Mockito.when(entries.require("e-1")).thenReturn(Mono.just(
            entry("e-1", "bid-1", "BOOK", true)));
        Mockito.when(api.similar("bid-1", "0", null)).thenReturn(Mono.just(
            new SimilarBooks("sess-9", List.of(
                new SimilarBooks.Item("10", summary("b-s", "相似书", null))))));
        var page = service.similar("owner", "e-1", null).block();
        assertThat(page.items()).hasSize(1);
        String token = page.nextPageToken();
        assertThat(token).isNotNull();

        Mockito.when(api.similar("bid-1", "10", "sess-9")).thenReturn(Mono.just(
            new SimilarBooks("sess-9", List.of())));
        var second = service.similar("owner", "e-1", token).block();
        assertThat(second.complete()).isTrue();
        Mockito.verify(api).similar("bid-1", "10", "sess-9");
    }

    @Test
    @DisplayName("catalog-entries：建条目不写 lastSeenRun（不伪造新鲜）")
    void catalogEntryDoesNotFakeFresh() {
        Mockito.when(api.bookInfo("bid-9")).thenReturn(Mono.just(new BookDetail(
            "bid-9", null, "目录书", "作者", null, "简介", "分类", "出版社",
            null, null, null, "isbn-1", 1000, 80, 5, null)));
        Mockito.when(entries.upsertFromSource(Mockito.anyString(), Mockito.any()))
            .thenAnswer(inv -> {
                java.util.function.Consumer<YuejianEntry.YuejianEntrySpec> c =
                    inv.getArgument(1);
                YuejianEntry e = entry("e-new", "bid-9", "BOOK", false);
                c.accept(e.getSpec());
                return Mono.just(e);
            });

        var created = service.catalogEntry(" bid-9 ").block();
        assertThat(created.getSpec().getTitle()).isEqualTo("目录书");
        assertThat(created.getSpec().getLastSeenRun()).isNull();
        assertThat(created.getSpec().getFetchedAt()).isEqualTo(NOW);

        Mockito.verify(entries).upsertFromSource(
            Mockito.eq(StableIds.entryId("BOOK", "bid-9")), Mockito.any());
    }
}
