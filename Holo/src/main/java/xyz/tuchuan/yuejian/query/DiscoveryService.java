package xyz.tuchuan.yuejian.query;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.sync.ShelfItem;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.BookDetail;
import xyz.tuchuan.yuejian.weread.dto.BookSummary;
import xyz.tuchuan.yuejian.weread.dto.Recommendations;
import xyz.tuchuan.yuejian.weread.dto.SearchResults;
import xyz.tuchuan.yuejian.weread.dto.SimilarBooks;

/**
 * 发现（§5.3 GET O/search / O/recommendations / O/similar/{entryId}）
 * 与本地目录建立（POST O/catalog-entries）。
 *
 * <p>发现动作绝不改上游书架——只读端点。翻页 token 由 {@link PageTokenService}
 * 签发/校验：不透明、绑定主人+查询种类+参数、10 分钟过期；过期/篡改 →
 * PAGE_TOKEN_INVALID 从第一页重试。结果按 bookId 去重但保留上游顺序；
 * 「complete」只在来源确认终点（search 的 hasMore=false 或游标耗尽）才为 true，
 * 不把「拿到一页」冒充终点。
 */
@Component
public class DiscoveryService {

    public static final String KIND_SEARCH = "SEARCH";
    public static final String KIND_RECOMMEND = "RECOMMEND";
    public static final String KIND_SIMILAR = "SIMILAR";

    private static final int KEYWORD_MAX = 100;

    private final WereadApi api;
    private final EntryRepository entries;
    private final PageTokenService tokens;
    private final Clock clock;

    public DiscoveryService(WereadApi api, EntryRepository entries,
                            PageTokenService tokens, Clock clock) {
        this.api = api;
        this.entries = entries;
        this.tokens = tokens;
        this.clock = clock;
    }

    /** 电子书搜索。q 必填 1—100 字；pageToken 可选（翻页）。 */
    public Mono<DiscoveryPage> search(String owner, String q, String pageToken) {
        String keyword = requireKeyword(q);
        String hash = paramsHashSearch(keyword);
        Mono<PageTokenService.PageToken> parsed = pageToken == null || pageToken.isBlank()
            ? Mono.just(new PageTokenService.PageToken("0", null))
            : parse(owner, pageToken, KIND_SEARCH, hash);
        return parsed.flatMap(token -> api.searchEbooks(keyword, token.cursor())
            .flatMap(results -> assemble(owner, KIND_SEARCH, hash,
                results.allHits().stream()
                    .map(hit -> new DiscoveryItem(
                        hit.bookInfo() == null ? null : hit.bookInfo().bookId(),
                        hit.bookInfo() == null ? null : hit.bookInfo().title(),
                        hit.bookInfo() == null ? null : hit.bookInfo().author(),
                        hit.bookInfo() == null ? null : hit.bookInfo().cover(),
                        hit.bookInfo() == null ? null : hit.bookInfo().newRating(),
                        null, false))
                    .toList(),
                results.hasNextPage() ? results.nextCursor() : null,
                null)));
    }

    /** 个性化推荐（主人接口；普通用户不可见由端点门禁保证）。 */
    public Mono<DiscoveryPage> recommendations(String owner, String pageToken) {
        String hash = PageTokenService.paramsHash(KIND_RECOMMEND);
        Mono<PageTokenService.PageToken> parsed = pageToken == null || pageToken.isBlank()
            ? Mono.just(new PageTokenService.PageToken("0", null))
            : parse(owner, pageToken, KIND_RECOMMEND, hash);
        return parsed.flatMap(token -> api.recommend(token.cursor())
            .flatMap(results -> assemble(owner, KIND_RECOMMEND, hash,
                results.books().stream()
                    .map(book -> new DiscoveryItem(book.bookId(), book.title(), book.author(),
                        book.cover(), book.newRating(), null, false))
                    .toList(),
                results.isEmpty() || results.nextCursor() == null ? null : results.nextCursor(),
                null)));
    }

    /** 与书架某本书相似（仅 BOOK；sessionId 经 token 原样带回）。 */
    public Mono<DiscoveryPage> similar(String owner, String entryId, String pageToken) {
        String hash = PageTokenService.paramsHash(KIND_SIMILAR, entryId);
        return entries.require(entryId).flatMap(entry -> {
            if (!ShelfItem.TYPE_BOOK.equalsIgnoreCase(entry.getSpec().getSourceType())) {
                return Mono.error(new YuejianApiException(ApiErrorCode.CAPABILITY_UNAVAILABLE,
                    "相似推荐仅对电子书（BOOK）提供"));
            }
            String bookId = entry.getSpec().getSourceId();
            Mono<PageTokenService.PageToken> parsed = Mono.just(
                new PageTokenService.PageToken("0", null));
            if (pageToken != null && !pageToken.isBlank()) {
                parsed = parse(owner, pageToken, KIND_SIMILAR, hash);
            }
            return parsed.flatMap(token -> api.similar(bookId, token.cursor(),
                    blankToNull(token.state()))
                .flatMap(results -> assemble(owner, KIND_SIMILAR, hash,
                    results.books().stream()
                        .map(item -> item.bookInfo() == null ? null
                            : new DiscoveryItem(item.bookInfo().bookId(),
                                item.bookInfo().title(), item.bookInfo().author(),
                                item.bookInfo().cover(), item.bookInfo().newRating(),
                                null, false))
                        .filter(Objects::nonNull)
                        .toList(),
                    results.nextCursor() == null ? null : results.nextCursor(),
                    // F06-3：把本页回包的 sessionId 存进下一页 token（旧状态只在本页请求用）
                    results.sessionId())));
        });
    }

    /** 建立本地条目：读上游详情 → 本地落库（不加入上游书架）；重复调用返回既有条目。 */
    public Mono<YuejianEntry> catalogEntry(String bookId) {
        if (bookId == null || bookId.isBlank()) {
            throw YuejianApiException.validationFailed("bookId 不能为空");
        }
        return api.bookInfo(bookId.trim())
            .flatMap(detail -> {
                String entryId = StableIds.entryId(ShelfItem.TYPE_BOOK, detail.bookId());
                return entries.upsertFromSource(entryId, spec -> {
                    spec.setSourceType(ShelfItem.TYPE_BOOK);
                    spec.setSourceId(detail.bookId());
                    spec.setTitle(detail.title());
                    spec.setAuthor(detail.author());
                    spec.setCoverUrl(detail.cover());
                    spec.setCategory(detail.category());
                    spec.setIntro(detail.intro());
                    spec.setPublisher(detail.publisher());
                    spec.setIsbn(detail.isbn());
                    spec.setRating(detail.newRating());
                    spec.setFetchedAt(clock.instant());
                    // 不写 lastSeenRun：目录建立不是书架/详情同步，
                    // detail 组件保持 UNFETCHED，不伪造新鲜。
                });
            });
    }

    /** 组装结果页：去重（保留上游顺序）、绑定回原条目、决定 complete 与下一页 token。 */
    private Mono<DiscoveryPage> assemble(String owner, String kind, String hash,
                                         java.util.List<DiscoveryItem> raw,
                                         String nextCursor, String state) {
        Map<String, DiscoveryItem> seen = new LinkedHashMap<>();
        for (DiscoveryItem item : raw) {
            if (item != null && item.bookId() != null) {
                seen.putIfAbsent(item.bookId(), item);
            }
        }
        if (seen.isEmpty()) {
            return Mono.just(new DiscoveryPage(java.util.List.of(), null, true));
        }
        return entries.listAll()
            .map(entry -> Map.entry(entry.getSpec().getSourceId(), entry))
            .collectMap(java.util.Map.Entry::getKey, java.util.Map.Entry::getValue)
            .map(existing -> {
                java.util.List<DiscoveryItem> items = new java.util.ArrayList<>();
                for (DiscoveryItem item : seen.values()) {
                    YuejianEntry found = existing.get(item.bookId());
                    items.add(found == null ? item : new DiscoveryItem(
                        item.bookId(), item.title(), item.author(), item.coverUrl(),
                        item.ratingPercent(), found.getMetadata().getName(),
                        Boolean.TRUE.equals(found.getSpec().getInShelf())));
                }
                String token = nextCursor == null ? null
                    : tokens.mint(owner, kind, hash, nextCursor, state);
                return new DiscoveryPage(items, token, nextCursor == null);
            });
    }

    /** token 里的 state 为空串时按 null 传上游（sessionId 缺失≠空字符串参数）。 */
    private static String blankToNull(String state) {
        return state == null || state.isBlank() ? null : state;
    }

    private Mono<PageTokenService.PageToken> parse(String owner, String token, String kind,
                                                   String hash) {
        return tokens.parse(token, owner, kind, hash)
            .onErrorResume(e -> e instanceof YuejianApiException ? Mono.error(e)
                : Mono.error(new YuejianApiException(ApiErrorCode.PAGE_TOKEN_INVALID,
                    "分页 token 无效或已过期，请从第一页重新开始")));
    }

    private static String requireKeyword(String q) {
        if (q == null || q.isBlank()) {
            throw YuejianApiException.validationFailed("q 不能为空");
        }
        String keyword = q.trim();
        if (keyword.length() > KEYWORD_MAX) {
            throw YuejianApiException.validationFailed(
                "q 过长（最多 " + KEYWORD_MAX + " 字）");
        }
        return keyword;
    }

    private static String paramsHashSearch(String keyword) {
        return PageTokenService.paramsHash(KIND_SEARCH, keyword);
    }

    /** 发现列表项（§5.3：entryId 未建记录为 null）。 */
    public record DiscoveryItem(String bookId, String title, String author, String coverUrl,
                                Integer ratingPercent, String entryId, boolean inShelf) {
    }

    /** 发现结果页。 */
    public record DiscoveryPage(java.util.List<DiscoveryItem> items, String nextPageToken,
                                boolean complete) {
    }
}
