package xyz.tuchuan.yuejian.weread;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import xyz.tuchuan.yuejian.config.SafeMode;

/**
 * 十一个接口的入参形状（DEVELOPMENT_PLAN.md §7.2）。
 *
 * <p>断言读的是"假服务器实际收到的 JSON"，包括参数名大小写、参数是否平铺、
 * 数字型参数是否真的发成 JSON 数字（技能快照把 count/maxIdx/lastSort/synckey 声明为 int）。
 * 上游协议要求参数名逐字正确，这里逐条钉死。
 */
class WereadApiTest {

    private static final String FAKE_KEY = "FAKE-API-KEY-FOR-TESTS";

    private FakeGateway gateway;

    private WereadApi api;

    @BeforeEach
    void setUp() throws IOException {
        gateway = FakeGateway.start();
        WereadCredentials credentials = mock(WereadCredentials.class);
        when(credentials.apiKey()).thenReturn(Mono.just(FAKE_KEY));
        WereadGatewayClient client = new WereadGatewayClient(safeMode(false), credentials,
            new WereadRateLimiter(), WebClient.create(), gateway.url(),
            Duration.ofSeconds(2), Duration.ofSeconds(5),
            List.of(Duration.ofMillis(10), Duration.ofMillis(20)),
            Schedulers.parallel(), Clock.systemUTC());
        api = new WereadApi(client);
    }

    @AfterEach
    void tearDown() {
        gateway.close();
    }

    // ---- 1. 书架 ----

    @Test
    @DisplayName("/shelf/sync 只带协议字段，业务数据映射成 ShelfSnapshot")
    void shelfSync() throws IOException {
        gateway.enqueueJson(fixture("shelf-sync.json"));

        var shelf = api.shelfSync().block();

        assertThat(shelf).isNotNull();
        assertThat(shelf.totalCount()).isEqualTo(4);
        assertThat(gateway.lastBody()).containsOnlyKeys("api_name", "skill_version");
        assertThat(gateway.lastBody()).containsEntry("api_name", "/shelf/sync");
    }

    // ---- 2. 书籍详情 ----

    @Test
    @DisplayName("/book/info 参数名是 bookId")
    void bookInfo() throws IOException {
        gateway.enqueueJson(fixture("book-info.json"));

        var book = api.bookInfo("b-0001").block();

        assertThat(book.title()).isEqualTo("脱敏样例书一");
        assertThat(gateway.lastBody()).containsEntry("api_name", "/book/info");
        assertThat(gateway.lastBody()).containsEntry("bookId", "b-0001");
    }

    @Test
    @DisplayName("空白 bookId 在出站前就失败，不浪费上游额度")
    void blankBookIdFailsLocally() {
        expectError(api.bookInfo("  "), WereadException.Kind.INVALID_INPUT);
        expectError(api.bookInfo(null), WereadException.Kind.INVALID_INPUT);
        expectError(api.chapterInfo(""), WereadException.Kind.INVALID_INPUT);
        expectError(api.bookProgress(null), WereadException.Kind.INVALID_INPUT);
        expectError(api.bookmarkList(" "), WereadException.Kind.INVALID_INPUT);
        expectError(api.similar(null, null, null), WereadException.Kind.INVALID_INPUT);

        assertThat(gateway.requestCount()).isZero();
    }

    // ---- 3/4. 目录与进度 ----

    @Test
    @DisplayName("/book/chapterinfo 与 /book/getprogress 都只带 bookId")
    void chapterInfoAndProgress() throws IOException {
        gateway.enqueueJson(fixture("chapter-info.json"));
        api.chapterInfo("b-0001").block();
        assertThat(gateway.lastBody()).containsEntry("api_name", "/book/chapterinfo");
        assertThat(gateway.lastBody()).containsEntry("bookId", "b-0001");

        gateway.enqueueJson(fixture("book-progress.json"));
        api.bookProgress("b-0001").block();
        assertThat(gateway.lastBody()).containsEntry("api_name", "/book/getprogress");
        assertThat(gateway.lastBody()).containsEntry("bookId", "b-0001");
        assertThat(gateway.requestCount()).isEqualTo(2);
    }

    // ---- 5. 笔记本 ----

    @Test
    @DisplayName("/user/notebooks 首页只带 count=50，lastSort 是数字游标")
    void notebooks() throws IOException {
        gateway.enqueueJson(fixture("notebooks.json"));

        var overview = api.notebooks(null).block();

        assertThat(overview.hasNextPage()).isTrue();
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/user/notebooks");
        assertThat(body).doesNotContainKey("lastSort");
        assertThat(number(body, "count")).isEqualTo(50L);
    }

    @Test
    @DisplayName("/user/notebooks 翻页把 lastSort 发成 JSON 数字（notes.md 声明 int）")
    void notebooksNextPage() throws IOException {
        gateway.enqueueJson("{\"hasMore\":0,\"books\":[]}");

        api.notebooks("1700002000").block();

        Map<String, Object> body = gateway.lastBody();
        assertThat(number(body, "lastSort")).isEqualTo(1700002000L);
    }

    // ---- 6. 划线 ----

    @Test
    @DisplayName("/book/bookmarklist 参数名是 bookId")
    void bookmarkList() throws IOException {
        gateway.enqueueJson(fixture("bookmarklist.json"));

        var list = api.bookmarkList("b-0001").block();

        assertThat(list.deduplicated()).hasSize(2);
        assertThat(gateway.lastBody()).containsEntry("api_name", "/book/bookmarklist");
        assertThat(gateway.lastBody()).containsEntry("bookId", "b-0001");
    }

    // ---- 7. 想法 ----

    @Test
    @DisplayName("/review/list/mine 的参数名是小写 bookid，synckey 首页为数字 0")
    void myReviews() throws IOException {
        gateway.enqueueJson(fixture("reviews.json"));

        var reviews = api.myReviews("b-0001", null).block();

        assertThat(reviews.hasNextPage()).isTrue();
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/review/list/mine");
        assertThat(body).containsEntry("bookid", "b-0001");
        assertThat(number(body, "synckey")).isZero();
        assertThat(body).containsEntry("count", 50);
        // 大写 bookId 上游不认：绝不能出现
        assertThat(body).doesNotContainKey("bookId");
    }

    @Test
    @DisplayName("/review/list/mine 翻页 synckey 用回包值且是数字")
    void myReviewsNextPage() throws IOException {
        gateway.enqueueJson("{\"hasMore\":0,\"reviews\":[]}");

        api.myReviews("b-0001", "1700003000").block();

        assertThat(number(gateway.lastBody(), "synckey")).isEqualTo(1700003000L);
    }

    // ---- 8. 阅读统计 ----

    @Test
    @DisplayName("/readdata/detail 默认 monthly，baseTime 首页为数字 0")
    void readDataDefaults() throws IOException {
        gateway.enqueueJson(fixture("readdata.json"));

        var stats = api.readData(null, null).block();

        assertThat(stats.buckets()).hasSize(3);
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/readdata/detail");
        assertThat(body).containsEntry("mode", "monthly");
        assertThat(number(body, "baseTime")).isZero();
    }

    @Test
    @DisplayName("/readdata/detail 明确指定 mode 与 baseTime")
    void readDataExplicit() throws IOException {
        gateway.enqueueJson("{}");

        api.readData("weekly", 1700000000L).block();

        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("mode", "weekly");
        assertThat(number(body, "baseTime")).isEqualTo(1700000000L);
    }

    @Test
    @DisplayName("/readdata/detail 未知 mode 在出站前拒绝")
    void readDataRejectsUnknownMode() {
        expectError(api.readData("yearly", null), WereadException.Kind.INVALID_INPUT);

        assertThat(gateway.requestCount()).isZero();
    }

    // ---- 9. 搜索 ----

    @Test
    @DisplayName("/store/search 固定 scope=10 且不传 count")
    void searchEbooks() throws IOException {
        gateway.enqueueJson(fixture("search.json"));

        var results = api.searchEbooks("样例关键词", null).block();

        assertThat(results.allHits()).hasSize(2);
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/store/search");
        assertThat(body).containsEntry("keyword", "样例关键词");
        assertThat(number(body, "scope")).isEqualTo(10L);
        assertThat(number(body, "maxIdx")).isZero();
        // 技能快照明确：用户没指定就别传 count
        assertThat(body).doesNotContainKey("count");
    }

    @Test
    @DisplayName("/store/search 翻页 maxIdx 用上一页最后一条 searchIdx")
    void searchEbooksNextPage() throws IOException {
        gateway.enqueueJson("{\"results\":[]}");

        api.searchEbooks("样例关键词", "12").block();

        assertThat(number(gateway.lastBody(), "maxIdx")).isEqualTo(12L);
    }

    @Test
    @DisplayName("/store/search 空白 keyword 在出站前拒绝")
    void searchRejectsBlankKeyword() {
        expectError(api.searchEbooks("   ", null), WereadException.Kind.INVALID_INPUT);

        assertThat(gateway.requestCount()).isZero();
    }

    // ---- 10. 推荐 ----

    @Test
    @DisplayName("/book/recommend 固定 count=12，maxIdx 是数字游标")
    void recommend() throws IOException {
        gateway.enqueueJson(fixture("recommend.json"));

        var recommendations = api.recommend(null).block();

        assertThat(recommendations.nextCursor()).isEqualTo("12");
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/book/recommend");
        assertThat(number(body, "count")).isEqualTo(12L);
        assertThat(number(body, "maxIdx")).isZero();
    }

    @Test
    @DisplayName("/book/recommend 翻页 maxIdx 用上一页最后一条 searchIdx，不自加")
    void recommendNextPage() throws IOException {
        gateway.enqueueJson("{\"books\":[]}");

        api.recommend("12").block();

        assertThat(number(gateway.lastBody(), "maxIdx")).isEqualTo(12L);
    }

    // ---- 11. 相似推荐 ----

    @Test
    @DisplayName("/book/similar 必须显式传 count 与 maxIdx，首页不带 sessionId")
    void similar() throws IOException {
        gateway.enqueueJson(fixture("similar.json"));

        var similar = api.similar("b-0001", null, null).block();

        assertThat(similar.sessionId()).isEqualTo("sess-0001");
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/book/similar");
        assertThat(body).containsEntry("bookId", "b-0001");
        assertThat(number(body, "count")).isEqualTo(12L);
        assertThat(number(body, "maxIdx")).isZero();
        assertThat(body).doesNotContainKey("sessionId");
    }

    @Test
    @DisplayName("/book/similar 翻页带 sessionId 与数字 maxIdx")
    void similarNextPage() throws IOException {
        gateway.enqueueJson("{\"booksimilar\":{\"books\":[]}}");

        api.similar("b-0001", "8", "sess-0001").block();

        Map<String, Object> body = gateway.lastBody();
        assertThat(number(body, "maxIdx")).isEqualTo(8L);
        assertThat(body).containsEntry("sessionId", "sess-0001");
    }

    // ---- 错误与闩锁 ----

    @Test
    @DisplayName("上游 errcode 非 0 时抛出并保留 errcode")
    void upstreamErrorCode() {
        gateway.enqueueJson("{\"errcode\":1001,\"errmsg\":\"参数错误\"}");

        WereadException error = expectError(api.bookInfo("b-0001"), WereadException.Kind
            .UPSTREAM_REJECTED);

        assertThat(error.upstreamCode()).hasValue(1001);
        assertThat(error.apiErrorCode().status()).isEqualTo(502);
        assertThat(error.apiErrorCode()).isEqualTo(
            xyz.tuchuan.yuejian.support.ApiErrorCode.UPSTREAM_BAD_RESPONSE);
    }

    @Test
    @DisplayName("upgrade_info 触发升级闩锁后不再出站，clearUpgrade 才恢复")
    void upgradeLatch() {
        gateway.enqueueJson("{\"upgrade_info\":{\"message\":\"请升级技能到 1.1.0\"}}");

        expectError(api.bookInfo("b-0001"), WereadException.Kind.UPGRADE_REQUIRED);
        assertThat(api.upgradeRequired()).isTrue();
        assertThat(api.upgradeMessage().block()).contains("请升级技能");
        assertThat(gateway.requestCount()).isEqualTo(1);

        // 闩锁期间任何接口都不再出站
        expectError(api.shelfSync(), WereadException.Kind.UPGRADE_REQUIRED);
        assertThat(gateway.requestCount()).isEqualTo(1);

        api.clearUpgrade();
        assertThat(api.upgradeRequired()).isFalse();
    }

    @Test
    @DisplayName("未配置 Secret 时不发请求")
    void notConfiguredDoesNotCallOut() {
        WereadCredentials credentials = mock(WereadCredentials.class);
        when(credentials.apiKey()).thenReturn(Mono.empty());
        WereadGatewayClient client = new WereadGatewayClient(safeMode(false), credentials,
            new WereadRateLimiter(), WebClient.create(), gateway.url(),
            Duration.ofSeconds(2), Duration.ofSeconds(5),
            List.of(Duration.ofMillis(10)), Schedulers.parallel(), Clock.systemUTC());

        expectError(new WereadApi(client).shelfSync(), WereadException.Kind.NOT_CONFIGURED);

        assertThat(gateway.requestCount()).isZero();
    }

    private static String fixture(String name) throws IOException {
        try (var in = WereadApiTest.class.getResourceAsStream("/weread/" + name)) {
            assertThat(in).as("夹具 %s 必须存在", name).isNotNull();
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /**
     * 数字型参数必须真的是 JSON 数字（技能快照把 count/maxIdx/lastSort/synckey 声明为 int）。
     */
    private static long number(Map<String, Object> body, String key) {
        Object value = body.get(key);
        assertThat(value).as("参数 %s 必须是 JSON 数字", key).isInstanceOf(Number.class);
        return ((Number) value).longValue();
    }

    private static WereadException expectError(Mono<?> mono, WereadException.Kind kind) {
        try {
            Object value = mono.block();
            throw new AssertionError("期望失败（" + kind + "），但成功返回：" + value);
        } catch (WereadException error) {
            assertThat(error.kind()).as("错误类型").isEqualTo(kind);
            return error;
        }
    }

    /** 安全模式替身：本组用例默认关闭出站阻断。 */
    private static SafeMode safeMode(boolean enabled) {
        SafeMode safe = mock(SafeMode.class);
        when(safe.enabled()).thenReturn(enabled);
        return safe;
    }

}
