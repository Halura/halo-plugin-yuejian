package xyz.tuchuan.yuejian.endpoint;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.query.AnnotationQueryService;
import xyz.tuchuan.yuejian.query.DiscoveryService;
import xyz.tuchuan.yuejian.query.EntryDetailService;
import xyz.tuchuan.yuejian.query.EntryDetailService.EntryDetail;
import xyz.tuchuan.yuejian.query.EntryDetailService.ChapterCatalogView;
import xyz.tuchuan.yuejian.query.NotebooksQueryService;
import xyz.tuchuan.yuejian.query.NotebooksQueryService.NotebookSummary;
import xyz.tuchuan.yuejian.query.NotebooksQueryService.NotebooksPage;
import xyz.tuchuan.yuejian.query.PageTokenService;
import xyz.tuchuan.yuejian.query.ShelfQueryService;
import xyz.tuchuan.yuejian.query.ShelfQueryService.ShelfPage;
import xyz.tuchuan.yuejian.query.StatsQueryService;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 主人数据查询端点（DEVELOPMENT_PLAN.md §5.3；O = /apis/ + OWNER_API_GROUP + /v1alpha1）。
 *
 * <p>全部读端点仅要求主人身份（与 Console GET /status 一致，不强制 CSRF）；
 * POST /catalog-entries 是写端点：CSRF + 主人。
 * 发现动作绝不写上游书架；列表一律 {items,page,size,total}，发现列表 {items,nextPageToken,complete}；
 * 空页/总数/分页语义统一，no-store 由 ApiResponses 统一加。
 */
@Component
public class QueryEndpoint implements CustomEndpoint {

    private final OwnerGuard ownerGuard;
    private final CsrfGuard csrfGuard;
    private final ShelfQueryService shelfQuery;
    private final EntryDetailService entryDetail;
    private final NotebooksQueryService notebooksQuery;
    private final AnnotationQueryService annotationsQuery;
    private final StatsQueryService statsQuery;
    private final DiscoveryService discovery;
    private final PageTokenService pageTokens;

    public QueryEndpoint(OwnerGuard ownerGuard, CsrfGuard csrfGuard,
                         ShelfQueryService shelfQuery, EntryDetailService entryDetail,
                         NotebooksQueryService notebooksQuery,
                         AnnotationQueryService annotationsQuery,
                         StatsQueryService statsQuery, DiscoveryService discovery,
                         PageTokenService pageTokens) {
        this.ownerGuard = ownerGuard;
        this.csrfGuard = csrfGuard;
        this.shelfQuery = shelfQuery;
        this.entryDetail = entryDetail;
        this.notebooksQuery = notebooksQuery;
        this.annotationsQuery = annotationsQuery;
        this.statsQuery = statsQuery;
        this.discovery = discovery;
        this.pageTokens = pageTokens;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.OWNER_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .GET("/shelf", this::shelfList)
            .GET("/entries/{entryId}", this::entryDetailHandler)
            .GET("/entries/{entryId}/chapters", this::entryChapters)
            .GET("/entries/{entryId}/annotations", this::entryAnnotations)
            .GET("/notebooks", this::notebookList)
            .GET("/stats", this::statsCurrent)
            .GET("/search", this::search)
            .GET("/recommendations", this::recommendations)
            .GET("/similar/{entryId}", this::similar)
            .POST("/catalog-entries", this::catalogEntry)
            .build();
    }

    private Mono<ServerResponse> shelfList(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            int page = intParam(request, "page", 1);
            int size = sizeParam(request);
            String type = request.queryParam("type").orElse(null);
            String status = request.queryParam("status").orElse(null);
            String q = request.queryParam("q").orElse(null);
            String sort = request.queryParam("sort").orElse(ShelfQueryService.SORT_TITLE);
            return shelfQuery.list(type, status, q, sort, page, size)
                .flatMap(shelfPage -> {
                    List<ShelfItemView> items = shelfPage.items().stream()
                        .map(ShelfItemView::of)
                        .toList();
                    return ApiResponses.ok(exchange, new ShelfView(items, page, size,
                        shelfPage.total(), shelfPage.lastCompleteShelfCounts(),
                        shelfPage.lastSuccessfulShelfAt()));
                });
        }));
    }

    private Mono<ServerResponse> entryDetailHandler(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        String entryId = request.pathVariable("entryId");
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner ->
            entryDetail.detail(entryId)
                .flatMap(d -> ApiResponses.ok(exchange, EntryDetailView.of(d)))));
    }

    private Mono<ServerResponse> entryChapters(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        String entryId = request.pathVariable("entryId");
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner ->
            entryDetail.chapters(entryId)
                .flatMap((ChapterCatalogView view) ->
                    ApiResponses.ok(exchange, view.catalog()))));
    }

    private Mono<ServerResponse> entryAnnotations(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        String entryId = request.pathVariable("entryId");
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            int page = intParam(request, "page", 1);
            int size = sizeParam(request);
            String kind = request.queryParam("kind")
                .orElse(AnnotationQueryService.KIND_HIGHLIGHT);
            return annotationsQuery.list(entryId, kind, page, size)
                .flatMap(annoPage -> ApiResponses.ok(exchange, AnnotationPageView.of(annoPage)));
        }));
    }

    private Mono<ServerResponse> notebookList(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            int page = intParam(request, "page", 1);
            int size = sizeParam(request);
            String q = request.queryParam("q").orElse(null);
            return notebooksQuery.list(page, size, q)
                .flatMap(notebooksPage -> {
                    List<NotebookSummary> items = notebooksPage.summaries();
                    return ApiResponses.okList(exchange, items, page, size,
                        notebooksPage.total(), false);
                });
        }));
    }

    /**
     * from/to 被拒绝时的固定文案（BL-07 / D1=A）。
     *
     * <p>「稳定、可测试」指：无论只给 from、只给 to、两者都给、给空值或重复参数，message 都是这一条，
     * 不拼入具体取值，方便前端/测试逐字断言，也避免把用户输入回显进错误体。
     */
    static final String STATS_RANGE_UNSUPPORTED_MESSAGE =
        "统计接口只支持既定统计周期（weekly/monthly/annually/overall），不支持自定义起止日期参数 from/to";

    private Mono<ServerResponse> statsCurrent(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            // BL-07 / D1=A：from/to 一律显式拒绝——不静默忽略，也不解释成任意日期区间。
            // 用 queryParams().containsKey 而不是 queryParam()：前者对 `?from=`（空值）与
            // `?from=a&from=b`（重复参数）都会成立，后者只取第一个值、会漏判空值语义。
            // 顺序上放在 ownerGuard 之后：鉴权先于参数校验，匿名/非主人不会因参数错误而提前暴露。
            if (request.queryParams().containsKey("from")
                || request.queryParams().containsKey("to")) {
                throw YuejianApiException.validationFailed(STATS_RANGE_UNSUPPORTED_MESSAGE);
            }
            String mode = request.queryParam("mode")
                .orElseThrow(() -> YuejianApiException.validationFailed(
                    "缺少必填参数 mode（weekly/monthly/annually/overall）"));
            return statsQuery.current(mode)
                .flatMap(stats -> ApiResponses.ok(exchange, StatsView.of(stats)));
        }));
    }

    private Mono<ServerResponse> search(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            String q = request.queryParam("q").orElseThrow(() ->
                YuejianApiException.validationFailed("缺少必填参数 q"));
            String token = request.queryParam("nextPageToken").orElse(null);
            return discovery.search(owner, q, token)
                .flatMap(page -> ApiResponses.ok(exchange, DiscoveryPageView.of(page)));
        }));
    }

    private Mono<ServerResponse> recommendations(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            String token = request.queryParam("nextPageToken").orElse(null);
            return discovery.recommendations(owner, token)
                .flatMap(page -> ApiResponses.ok(exchange, DiscoveryPageView.of(page)));
        }));
    }

    private Mono<ServerResponse> similar(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        String entryId = request.pathVariable("entryId");
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange).flatMap(owner -> {
            String token = request.queryParam("nextPageToken").orElse(null);
            return discovery.similar(owner, entryId, token)
                .flatMap(page -> ApiResponses.ok(exchange, DiscoveryPageView.of(page)));
        }));
    }

    private Mono<ServerResponse> catalogEntry(ServerRequest request) {
        ServerWebExchange exchange = request.exchange();
        return ApiResponses.wrap(exchange,
            csrfGuard.verify(exchange)
                .then(ownerGuard.requireOwner(exchange))
                .flatMap(owner -> request.bodyToMono(
                        new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
                        })
                    .switchIfEmpty(Mono.error(() ->
                        YuejianApiException.validationFailed("请求体不能为空")))
                    .flatMap(body -> {
                        Object bookIdValue = body.get("bookId");
                        if (!(bookIdValue instanceof String bookId)
                            || bookId.isBlank()) {
                            return Mono.error(YuejianApiException.validationFailed(
                                "bookId 必须是非空字符串"));
                        }
                        return discovery.catalogEntry(bookId)
                            .flatMap(entry -> ApiResponses.okStatus(exchange,
                                HttpStatus.CREATED, EntryDetailView.brief(entry)));
                    })));
    }

    private static int intParam(ServerRequest request, String name, int defaultValue) {
        String raw = request.queryParam(name).orElse(null);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException bad) {
            throw YuejianApiException.validationFailed("参数 " + name + " 必须是整数");
        }
    }

    private static int sizeParam(ServerRequest request) {
        int size = intParam(request, "size", 20);
        if (size < 1 || size > 100) {
            throw YuejianApiException.validationFailed("size 必须在 1—100 之间");
        }
        return size;
    }

    /** 书架条目视图（§5.3 列表项）。 */
    public record ShelfItemView(String entryId, String sourceId, String type, String title,
                                String author, String coverUrl, String readingState,
                                Integer progressPercent, Boolean inShelf, Boolean sourceSecret,
                                Integer rating) {

        public static ShelfItemView of(YuejianEntry entry) {
            var spec = entry.getSpec();
            return new ShelfItemView(
                entry.getMetadata().getName(),
                spec.getSourceId(),
                spec.getSourceType(),
                spec.getTitle(),
                spec.getAuthor(),
                spec.getCoverUrl(),
                spec.getReadingState(),
                spec.getProgressPercent(),
                spec.getInShelf(),
                spec.getSourceSecret(),
                spec.getRating());
        }
    }

    /** 书架列表视图（§5.3：+三类计数与同步时间由 state 提供）。 */
    public record ShelfView(List<ShelfItemView> items, int page, int size, long total,
                            xyz.tuchuan.yuejian.model.YuejianState.ShelfCounts lastCompleteShelfCounts,
                             java.time.Instant lastSuccessfulShelfAt) {
    }

    /** 详情视图。 */
    public record EntryDetailView(Object entry, Map<String, Boolean> capabilities,
                                  Map<String, Object> components) {

        public static EntryDetailView of(EntryDetail d) {
            Map<String, Object> components = new LinkedHashMap<>();
            d.components().forEach((name, state) -> components.put(name, Map.of(
                "state", state.state(),
                "fetchedAt", state.fetchedAt() == null ? "" : state.fetchedAt().toString(),
                "completeness", state.completeness() == null ? "" : state.completeness(),
                "lastError", state.lastError() == null ? "" : state.lastError())));
            return new EntryDetailView(d.entry(), d.capabilities(), components);
        }

        /** catalog-entries 创建/命中后的简要视图（仅确认本地条目身份）。 */
        public static EntryDetailView brief(YuejianEntry entry) {
            Map<String, Boolean> capabilities = Map.of("detail", true);
            Map<String, Object> components = Map.of("detail", Map.of(
                "state", "FRESH"));
            return new EntryDetailView(entry, capabilities, components);
        }
    }

    /** 源笔记页视图（kind/state/completeness/remoteTotal 与 §5.3 对齐）。 */
    public record AnnotationPageView(String kind, String state, String completeness,
                                     Integer remoteTotal, List<AnnotationItemView> items,
                                     int page, int size, long total) {

        public static AnnotationPageView of(
            xyz.tuchuan.yuejian.query.AnnotationQueryService.AnnotationPage page) {
            List<AnnotationItemView> items = page.items().stream().map(a -> new AnnotationItemView(
                a.getMetadata().getName(),
                a.getSpec().getSourceKind(),
                a.getSpec().getChapterUid(),
                a.getSpec().getChapterTitle(),
                a.getSpec().getRange(),
                a.getSpec().getText(),
                a.getSpec().getAbstractText(),
                a.getSpec().getCreatedAt() == null ? null : a.getSpec().getCreatedAt().toString()))
                .toList();
            return new AnnotationPageView(page.kind(), page.state(), page.completeness(),
                page.remoteTotal(), items, page.page(), page.size(), page.total());
        }
    }

    /** 单条划线/想法视图。 */
    public record AnnotationItemView(String annotationId, String kind, String chapterUid,
                                     String chapterTitle, String range, String text,
                                     String abstractText, String createdAt) {
    }

    /** 发现列表页视图（§5.3：{items,nextPageToken,complete}）。 */
    public record DiscoveryPageView(List<DiscoveryItemView> items, String nextPageToken,
                                    boolean complete) {

        public static DiscoveryPageView of(
            xyz.tuchuan.yuejian.query.DiscoveryService.DiscoveryPage page) {
            List<DiscoveryItemView> items = page.items().stream()
                .map(DiscoveryItemView::of)
                .toList();
            return new DiscoveryPageView(items, page.nextPageToken(), page.complete());
        }
    }

    /** 发现列表项（只暴露 §5.3 允许字段；entryId 未建记录为 null）。 */
    public record DiscoveryItemView(String bookId, String title, String author, String coverUrl,
                                    Integer ratingPercent, String entryId, boolean inShelf) {

        public static DiscoveryItemView of(
            xyz.tuchuan.yuejian.query.DiscoveryService.DiscoveryItem item) {
            return new DiscoveryItemView(item.bookId(), item.title(), item.author(),
                item.coverUrl(), item.ratingPercent(), item.entryId(), item.inShelf());
        }
    }

    /**
     * 阅读统计视图（F02）：{@code GET O/stats} 的 {@code OkStats.data}。
     *
     * <p>冻结契约要求 data 是**平铺**对象，而 {@link YuejianReadingStats} 是 Halo CR 模型
     * （{@code metadata}/{@code spec} 嵌套）。这里做局部显式投影：只输出 OkStats 声明过的
     * 字段，不把 metadata、apiVersion、kind、requestBaseTime 等内部字段序列化给前端。
     * 不改 {@link StatsQueryService} 的返回类型与周期语义。
     */
    public record StatsView(String mode, String periodKey, String periodStart, String periodEnd,
                            Long totalReadSeconds, Integer readDays, Long dayAverageReadSeconds,
                            String fetchedAt, List<StatsBucketView> buckets,
                            List<StatsReadSummaryView> readSummary,
                            List<StatsCategoryView> categories) {

        public static StatsView of(YuejianReadingStats stats) {
            var spec = stats.getSpec();
            if (spec == null) {
                throw new IllegalStateException("统计记录缺少 spec");
            }
            return new StatsView(
                spec.getMode(),
                spec.getPeriodKey(),
                iso(spec.getPeriodStart()),
                iso(spec.getPeriodEnd()),
                spec.getTotalReadSeconds(),
                spec.getReadDays(),
                spec.getDayAverageReadSeconds(),
                iso(spec.getFetchedAt()),
                mapOrNull(spec.getBuckets(), bucket -> new StatsBucketView(bucket.getKey(),
                    bucket.getReadSeconds(), bucket.getReadCount())),
                mapOrNull(spec.getReadSummary(), summary -> new StatsReadSummaryView(
                    summary.getEntryId(), summary.getTitle(), summary.getAuthor(),
                    summary.getCoverUrl(), summary.getReadSeconds(), summary.getProgressPercent())),
                mapOrNull(spec.getCategories(), category -> new StatsCategoryView(
                    category.getCategory(), category.getReadSeconds(), category.getReadCount())));
        }

        private static String iso(java.time.Instant value) {
            return value == null ? null : value.toString();
        }

        private static <T, R> List<R> mapOrNull(List<T> source,
                                                java.util.function.Function<T, R> mapper) {
            return source == null ? null : source.stream().map(mapper).toList();
        }
    }

    /** 统计分桶（OkStats.data.buckets[]；只保留契约声明的三个字段）。 */
    public record StatsBucketView(String key, Long readSeconds, Integer readCount) {
    }

    /** 阅读摘要（OkStats.data.readSummary[]；白名单字段，不含正文与私人笔记）。 */
    public record StatsReadSummaryView(String entryId, String title, String author, String coverUrl,
                                       Long readSeconds, Integer progressPercent) {
    }

    /** 分类占比（OkStats.data.categories[]）。 */
    public record StatsCategoryView(String category, Long readSeconds, Integer readCount) {
    }
}
