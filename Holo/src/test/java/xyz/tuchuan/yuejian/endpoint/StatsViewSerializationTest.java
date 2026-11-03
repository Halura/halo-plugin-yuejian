package xyz.tuchuan.yuejian.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.EncoderHttpMessageWriter;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.result.view.ViewResolver;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.query.AnnotationQueryService;
import xyz.tuchuan.yuejian.query.DiscoveryService;
import xyz.tuchuan.yuejian.query.EntryDetailService;
import xyz.tuchuan.yuejian.query.NotebooksQueryService;
import xyz.tuchuan.yuejian.query.PageTokenService;
import xyz.tuchuan.yuejian.query.ShelfQueryService;
import xyz.tuchuan.yuejian.query.StatsQueryService;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * F02：{@code GET O/stats} 端点级 HTTP 序列化测试。
 *
 * <p>【为什么需要它】F02 的缺陷是**响应结构**违约：端点曾把 {@link YuejianReadingStats} 这个
 * Halo CR 模型直接交给 {@code ApiResponses.ok}，于是 {@code data} 变成
 * {@code {apiVersion,kind,metadata,spec}}，前端读 {@code data.periodKey} 得到 {@code undefined}，
 * 发布时 {@code sourceRef} 被 JSON.stringify 丢弃 → 400 {@code sourceRef 不合法}。
 * 只测 {@link StatsQueryService}（它本来就返回模型，周期语义正确）永远发现不了这个缺陷。
 *
 * <p>【本测试走真实链路】真实的 {@link QueryEndpoint#endpoint() RouterFunction} 路由 → 真实
 * handler → 真实 {@code ApiResponses} 信封 → 真实 JSON 编码器（{@code JacksonJsonEncoder}）
 * 写出 {@code MockServerWebExchange} 响应体，再解析响应 JSON 断言形状。不是 mock 返回值自测。
 *
 * <p>【能证明什么】四模式的 {@code data} 都是契约要求的平铺字段，{@code periodKey} 非空、
 * 不含 {@code metadata/spec/requestBaseTime}；旧实现（直出模型）在**同一组断言**下必然失败
 * （{@link #legacyModelPassthroughFailsSameAssertions()}）。
 *
 * <p>【不能证明什么】没跑真实 Halo 实例，因此不覆盖认证、数据库与真实上游数据；
 * 这部分需在授权后由隔离实例（127.0.0.1:18090）验收。
 */
class StatsViewSerializationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** OkStats.data 允许出现的全部字段（docs/openapi.yaml:2224-2264）。 */
    private static final Set<String> ALLOWED_DATA_FIELDS = Set.of(
        "mode", "periodKey", "periodStart", "periodEnd", "totalReadSeconds", "readDays",
        "dayAverageReadSeconds", "fetchedAt", "buckets", "readSummary", "categories");

    private final StatsQueryService statsQuery = mock(StatsQueryService.class);
    private RouterFunction<ServerResponse> routes;
    private MockServerWebExchange exchange;

    @BeforeEach
    void setUp() {
        OwnerGuard ownerGuard = mock(OwnerGuard.class);
        when(ownerGuard.requireOwner(any())).thenReturn(Mono.just("owner"));
        routes = endpointWith(ownerGuard);
    }

    /** 用指定 OwnerGuard 组装真实端点的 RouterFunction（用于鉴权顺序测试）。 */
    private RouterFunction<ServerResponse> endpointWith(OwnerGuard ownerGuard) {
        return new QueryEndpoint(ownerGuard, mock(CsrfGuard.class),
            mock(ShelfQueryService.class), mock(EntryDetailService.class),
            mock(NotebooksQueryService.class), mock(AnnotationQueryService.class),
            statsQuery, mock(DiscoveryService.class), mock(PageTokenService.class)).endpoint();
    }

    @ParameterizedTest(name = "mode={0}：data 平铺、periodKey 非空、无 CR 内部字段")
    @ValueSource(strings = {"weekly", "monthly", "annually", "overall"})
    void statsDataIsFlatForEveryMode(String mode) throws Exception {
        String periodKey = switch (mode) {
            case "weekly" -> "2026-W42";
            case "monthly" -> "2026-10";
            case "annually" -> "2026";
            default -> YuejianReadingStats.OVERALL_PERIOD_KEY;
        };
        when(statsQuery.current(mode)).thenReturn(Mono.just(model(mode, periodKey)));

        JsonNode root = readJson(bodyOf(handle("/stats?mode=" + mode)));

        // 与回归断言共用同一方法：旧实现（data.spec）在这里会直接失败。
        assertContractShape(root, mode, periodKey);
        // 内部记录名不得泄漏。
        assertThat(root.toString()).doesNotContain("s-0123456789abcdef");
    }

    @Test
    @DisplayName("字段逐项投影：时间 ISO、时长/天数、分桶、摘要、分类都来自 spec 而不是原样嵌套")
    void mapsEveryContractField() throws Exception {
        when(statsQuery.current("weekly")).thenReturn(Mono.just(model("weekly", "2026-W42")));

        JsonNode data = readJson(bodyOf(handle("/stats?mode=weekly"))).path("data");

        assertThat(data.path("periodStart").asText()).isEqualTo("2026-10-12T00:00:00Z");
        assertThat(data.path("periodEnd").asText()).isEqualTo("2026-10-18T15:59:59Z");
        assertThat(data.path("totalReadSeconds").asLong()).isEqualTo(3725L);
        assertThat(data.path("readDays").asInt()).isEqualTo(3);
        assertThat(data.path("dayAverageReadSeconds").asLong()).isEqualTo(1241L);
        assertThat(data.path("fetchedAt").asText()).isEqualTo("2026-10-19T01:02:03Z");

        JsonNode bucket = data.path("buckets").path(0);
        assertThat(fieldNames(bucket)).containsExactlyInAnyOrder("key", "readSeconds", "readCount");
        assertThat(bucket.path("key").asText()).isEqualTo("2026-10-12");
        assertThat(bucket.path("readSeconds").asLong()).isEqualTo(1800L);
        assertThat(bucket.path("readCount").asInt()).isEqualTo(2);

        JsonNode summary = data.path("readSummary").path(0);
        assertThat(fieldNames(summary)).containsExactlyInAnyOrder("entryId", "title", "author",
            "coverUrl", "readSeconds", "progressPercent");
        assertThat(summary.path("entryId").asText()).isEqualTo("e-" + "a".repeat(64));
        assertThat(summary.path("progressPercent").asInt()).isEqualTo(66);

        JsonNode category = data.path("categories").path(0);
        assertThat(fieldNames(category)).containsExactlyInAnyOrder("category", "readSeconds",
            "readCount");
        assertThat(category.path("category").asText()).isEqualTo("文学");
    }

    @Test
    @DisplayName("overall：契约允许 periodStart/periodEnd 为 null，保持 null 不编造")
    void overallKeepsNullPeriodBounds() throws Exception {
        when(statsQuery.current("overall"))
            .thenReturn(Mono.just(model("overall", YuejianReadingStats.OVERALL_PERIOD_KEY)));

        JsonNode data = readJson(bodyOf(handle("/stats?mode=overall"))).path("data");

        assertThat(data.path("periodKey").asText()).isEqualTo("overall-current");
        assertThat(data.path("periodStart").isNull()).isTrue();
        assertThat(data.path("periodEnd").isNull()).isTrue();
    }

    @Test
    @DisplayName("防回退：旧实现直出 CR 模型时，同一组契约断言必然失败")
    void legacyModelPassthroughFailsSameAssertions() throws Exception {
        YuejianReadingStats model = model("weekly", "2026-W42");
        JsonNode legacyRoot = readJson(legacyBodyOf(model));

        // 先确认旧形状确实就是缺陷现场：data 里是 metadata/spec，而不是 periodKey。
        assertThat(legacyRoot.path("data").has("spec")).as("旧实现 data 带 spec")
            .isTrue();
        assertThat(legacyRoot.path("data").has("metadata")).as("旧实现 data 带 metadata")
            .isTrue();
        assertThat(legacyRoot.path("data").path("periodKey").isMissingNode())
            .as("旧实现 data 没有 periodKey")
            .isTrue();
        assertThat(legacyRoot.path("data").path("requestBaseTime").isMissingNode())
            .as("旧实现把 requestBaseTime 藏在 spec 里")
            .isTrue();

        // 同一组契约断言会失败 → 若有人把端点改回直出模型，本类测试立刻红。
        assertThatThrownBy(() -> assertContractShape(legacyRoot, "weekly", "2026-W42"))
            .as("旧实现必须被契约断言拒绝")
            .isInstanceOf(AssertionError.class);
    }

    @Test
    @DisplayName("回归：该周期未同步仍为 404 + NOT_FOUND，message 保留 UNFETCHED 语义")
    void unfetchedStill404() throws Exception {
        when(statsQuery.current("weekly")).thenReturn(Mono.error(YuejianApiException.notFound(
            "UNFETCHED：统计周期 2026-W42 尚未同步")));

        ServerResponse response = handle("/stats?mode=weekly");
        JsonNode root = readJson(bodyOf(response));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(root.path("error").path("code").asText()).isEqualTo("NOT_FOUND");
        assertThat(root.path("error").path("message").asText()).contains("UNFETCHED");
    }

    @Test
    @DisplayName("回归：缺 mode → 400 VALIDATION_FAILED（端点必填校验不变）")
    void missingModeStill400() throws Exception {
        ServerResponse response = handle("/stats");
        JsonNode root = readJson(bodyOf(response));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(root.path("error").path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(root.path("error").path("message").asText()).contains("mode");
    }

    @Test
    @DisplayName("回归：不支持的 mode 由 StatsQueryService 抛出并如实变成 400，端点不吞错")
    void unsupportedModeStill400() throws Exception {
        when(statsQuery.current("daily")).thenThrow(
            YuejianApiException.validationFailed("不支持的统计周期：daily"));

        ServerResponse response = handle("/stats?mode=daily");
        JsonNode root = readJson(bodyOf(response));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(root.path("error").path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(root.path("error").path("message").asText()).contains("不支持");
    }

    // ------------------------------------------- BL-07：from/to 显式拒绝（D1=A）

    @ParameterizedTest(name = "拒绝 from/to：{0}")
    @ValueSource(strings = {
        // 只给其一
        "/stats?mode=weekly&from=2026-01-01",
        "/stats?mode=weekly&to=2026-01-31",
        // 两者都给
        "/stats?mode=weekly&from=2026-01-01&to=2026-01-31",
        // 空值（queryParam 只看第一个值会漏判，必须用 queryParams().containsKey）
        "/stats?mode=weekly&from=",
        "/stats?mode=weekly&to=",
        "/stats?mode=weekly&from=&to=",
        // 重复参数
        "/stats?mode=weekly&from=a&from=b",
        "/stats?mode=weekly&from=x&to=y&from=z",
        // 连 mode 都没有：from/to 的拒绝仍然优先，文案不变
        "/stats?from=2026-01-01",
    })
    @DisplayName("BL-07：任何 from/to 都显式 400 VALIDATION_FAILED，文案固定且不提具体取值")
    void rejectsAnyFromOrToWithStable400(String pathWithQuery) throws Exception {
        ServerResponse response = handle(pathWithQuery);
        JsonNode root = readJson(bodyOf(response));

        assertThat(response.statusCode()).as("from/to 必须 400").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(root.path("error").path("code").asText()).isEqualTo("VALIDATION_FAILED");
        String message = root.path("error").path("message").asText();
        // 逐字稳定：四种周期名与「不支持自定义起止日期」都在，且不回显用户传的值
        assertThat(message).isEqualTo(QueryEndpoint.STATS_RANGE_UNSUPPORTED_MESSAGE);
        assertThat(message).contains("weekly", "monthly", "annually", "overall",
            "不支持自定义起止日期");
        assertThat(message).doesNotContain("2026-01-01", "2026-01-31");
        // 不静默忽略、也不解释成任意区间：根本没有调用统计服务
        verify(statsQuery, never()).current(any());
    }

    @Test
    @DisplayName("BL-07 对照组：同一 mode 不带 from/to 仍 200 且 data 形状不变")
    void withoutFromToStillReturnsFlatData() throws Exception {
        when(statsQuery.current("weekly")).thenReturn(Mono.just(model("weekly", "2026-W42")));

        ServerResponse ok = handle("/stats?mode=weekly");
        assertContractShape(readJson(bodyOf(ok)), "weekly", "2026-W42");
        verify(statsQuery).current("weekly");

        ServerResponse rejected = handle("/stats?mode=weekly&from=2026-01-01");
        assertThat(rejected.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(readJson(bodyOf(rejected)).path("error").path("code").asText())
            .isEqualTo("VALIDATION_FAILED");
    }

    @Test
    @DisplayName("BL-07：带 from/to 且该周期未同步时仍是 400，不会掉成 404（拒绝在取数之前）")
    void fromToRejectionPrecedesUnfetched404() throws Exception {
        when(statsQuery.current(any())).thenReturn(Mono.error(
            YuejianApiException.notFound("UNFETCHED：统计周期 2026-W42 尚未同步")));

        ServerResponse response = handle("/stats?mode=weekly&to=2026-01-31");
        JsonNode root = readJson(bodyOf(response));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(root.path("error").path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(root.path("error").path("message").asText())
            .isEqualTo(QueryEndpoint.STATS_RANGE_UNSUPPORTED_MESSAGE);
        verify(statsQuery, never()).current(any());
    }

    @Test
    @DisplayName("BL-07：鉴权先于参数校验——非主人带 from/to 仍是既有 OWNER_REQUIRED，不暴露参数错误")
    void authPrecedesFromToRejection() throws Exception {
        OwnerGuard denying = mock(OwnerGuard.class);
        when(denying.requireOwner(any())).thenReturn(Mono.error(
            YuejianApiException.ownerRequired("需要主人权限")));
        routes = endpointWith(denying);

        ServerResponse response = handle("/stats?mode=weekly&from=2026-01-01");
        JsonNode root = readJson(bodyOf(response));

        assertThat(response.statusCode()).as("鉴权失败先返回 403").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(root.path("error").path("code").asText()).isEqualTo("OWNER_REQUIRED");
        assertThat(root.path("error").path("message").asText())
            .as("不得把参数错误暴露给未鉴权调用方")
            .doesNotContain("from/to", "自定义起止日期");
        verify(statsQuery, never()).current(any());
    }

    // ---------------------------------------------------------------- helpers

    /** 四模式共用的契约断言：旧实现（data={metadata,spec}）在这里必然失败。 */
    private static void assertContractShape(JsonNode root, String mode, String periodKey) {
        JsonNode data = root.path("data");
        assertThat(data.isObject()).as("data 必须是对象").isTrue();
        assertThat(data.path("mode").asText()).as("data.mode").isEqualTo(mode);
        String actualPeriodKey = data.path("periodKey").asText("");
        assertThat(actualPeriodKey).as("data.periodKey 必须是非空字符串").isNotBlank();
        assertThat(actualPeriodKey).isEqualTo(periodKey);

        List<String> names = fieldNames(data);
        assertThat(names).contains("mode", "periodKey");
        assertThat(names).as("不得泄漏 CR 内部字段")
            .doesNotContain("metadata", "spec", "apiVersion", "kind", "requestBaseTime");
        assertThat(names).as("只允许 OkStats 声明的字段")
            .allSatisfy(name -> assertThat(ALLOWED_DATA_FIELDS).contains(name));
        assertThat(root.has("metadata") || root.has("spec")).as("顶层不得出现 CR 字段").isFalse();
    }

    /** 走真实路由 → 真实 handler → 真实 JSON 编码器。 */
    private ServerResponse handle(String pathWithQuery) {
        exchange = MockServerWebExchange.from(MockServerHttpRequest.get(pathWithQuery));
        ServerRequest request = ServerRequest.create(exchange, List.of());
        var matched = routes.route(request).block();
        assertThat(matched).as("路由应匹配 GET " + pathWithQuery).isNotNull();
        ServerResponse response = matched.handle(request).block();
        writeTo(response);
        return response;
    }

    /** F02 修复前的实现：直接把 CR 模型交给 ApiResponses.ok（用于证明旧行为会被拒绝）。 */
    private String legacyBodyOf(YuejianReadingStats model) {
        MockServerWebExchange legacyExchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/stats"));
        ServerResponse response = ApiResponses.ok(legacyExchange, model).block();
        assertThat(response).isNotNull();
        response.writeTo(legacyExchange, serverResponseContext()).block();
        return legacyExchange.getResponse().getBodyAsString().block();
    }

    private void writeTo(ServerResponse response) {
        if (response != null) {
            response.writeTo(exchange, serverResponseContext()).block();
        }
    }

    private String bodyOf(ServerResponse response) {
        assertThat(response).as("handler 必须产出响应").isNotNull();
        String body = exchange.getResponse().getBodyAsString().block();
        return body == null ? "" : body;
    }

    private static ServerResponse.Context serverResponseContext() {
        return new ServerResponse.Context() {
            @Override
            public List<HttpMessageWriter<?>> messageWriters() {
                return List.of(new EncoderHttpMessageWriter<>(new JacksonJsonEncoder()));
            }

            @Override
            public List<ViewResolver> viewResolvers() {
                return List.of();
            }
        };
    }

    private static JsonNode readJson(String body) throws Exception {
        return JSON.readTree(body);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static YuejianReadingStats model(String mode, String periodKey) {
        var stats = new YuejianReadingStats();
        var metadata = new Metadata();
        metadata.setName("s-0123456789abcdef");
        metadata.setLabels(Map.of("owner", "test"));
        stats.setMetadata(metadata);

        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode(mode);
        spec.setRequestBaseTime(0L);
        spec.setPeriodKey(periodKey);
        if (!YuejianReadingStats.MODE_OVERALL.equals(mode)) {
            spec.setPeriodStart(Instant.parse("2026-10-12T00:00:00Z"));
            spec.setPeriodEnd(Instant.parse("2026-10-18T15:59:59Z"));
        }
        spec.setTotalReadSeconds(3725L);
        spec.setReadDays(3);
        spec.setDayAverageReadSeconds(1241L);
        spec.setFetchedAt(Instant.parse("2026-10-19T01:02:03Z"));

        var bucket = new YuejianReadingStats.YuejianReadingStatsSpec.StatBucket();
        bucket.setKey("2026-10-12");
        bucket.setReadSeconds(1800L);
        bucket.setReadCount(2);
        spec.setBuckets(List.of(bucket));

        var summary = new YuejianReadingStats.YuejianReadingStatsSpec.ReadSummary();
        summary.setEntryId("e-" + "a".repeat(64));
        summary.setTitle("测试书");
        summary.setAuthor("作者");
        summary.setCoverUrl("https://example.com/c.jpg");
        summary.setReadSeconds(1800L);
        summary.setProgressPercent(66);
        spec.setReadSummary(List.of(summary));

        var category = new YuejianReadingStats.YuejianReadingStatsSpec.CategoryShare();
        category.setCategory("文学");
        category.setReadSeconds(1800L);
        category.setReadCount(2);
        spec.setCategories(List.of(category));

        stats.setSpec(spec);
        return stats;
    }
}
