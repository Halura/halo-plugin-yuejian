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
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClient;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import reactor.core.scheduler.Schedulers;

/**
 * 网关客户端的协议与故障行为（DEVELOPMENT_PLAN.md §4.4、§7.1、§9.1-C15）。
 *
 * <p>全部请求都发往本地假服务器；断言方式读"服务器实际收到了什么"，而不是读代码意图。
 * 认证值使用固定假串，任何真实 Key 都不出现在测试里。
 */
class WereadGatewayClientTest {

    private static final String FAKE_KEY = "FAKE-API-KEY-FOR-TESTS";

    private FakeGateway gateway;

    private WereadRateLimiter rateLimiter;

    @BeforeEach
    void setUp() throws IOException {
        gateway = FakeGateway.start();
        rateLimiter = new WereadRateLimiter();
    }

    @AfterEach
    void tearDown() {
        gateway.close();
    }

    // ---- 请求形状 ----

    @Test
    @DisplayName("业务参数平铺顶层，带 Bearer 认证头与固定 skill_version")
    void sendsFlatParamsWithAuthHeader() throws IOException {
        gateway.enqueueJson("{\"errcode\":0,\"bookId\":\"b-0001\"}");

        client().call(WereadGateway.API_BOOK_INFO, Map.of("bookId", "b-0001")).block();

        assertThat(gateway.requestCount()).isEqualTo(1);
        var request = gateway.lastRequest();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/api/agent/gateway");
        assertThat(request.authorization()).isEqualTo("Bearer " + FAKE_KEY);
        assertThat(request.contentType()).contains("application/json");
        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/book/info");
        assertThat(body).containsEntry("skill_version", "1.0.6");
        assertThat(body).containsEntry("bookId", "b-0001");
        // 参数不得包进 params/body/data：那样上游不会转发参数。
        assertThat(body).doesNotContainKeys("params", "body", "data");
    }

    @Test
    @DisplayName("调用方不能覆盖 api_name 与 skill_version")
    void reservedFieldsCannotBeOverridden() throws IOException {
        gateway.enqueueJson("{\"errcode\":0}");

        client().call(WereadGateway.API_SHELF_SYNC,
            Map.of("api_name", "/evil", "skill_version", "9.9.9",
                "bookId", "b-0001")).block();

        Map<String, Object> body = gateway.lastBody();
        assertThat(body).containsEntry("api_name", "/shelf/sync");
        assertThat(body).containsEntry("skill_version", "1.0.6");
        assertThat(body).containsEntry("bookId", "b-0001");
    }

    // ---- 不该重试的错误 ----

    @Test
    @DisplayName("401 不重试，映射为需要鉴权")
    void unauthorizedIsNotRetried() {
        gateway.enqueue(401, "");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.AUTH_REQUIRED);
        assertThat(error.apiErrorCode()).isEqualTo(ApiErrorCode.UPSTREAM_AUTH_REQUIRED);
        assertThat(error.gatewayState()).contains("AUTH_REQUIRED");
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("403 不重试")
    void forbiddenIsNotRetried() {
        gateway.enqueue(403, "");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.AUTH_REQUIRED);
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("429 按 Retry-After 暂停全局出站，不重试")
    void rateLimitHonoursRetryAfter() {
        gateway.enqueue(429, "", Map.of(HttpHeaders.RETRY_AFTER, "30"));

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.RATE_LIMITED);
        assertThat(error.retryAfter()).contains(Duration.ofSeconds(30));
        assertThat(gateway.requestCount()).isEqualTo(1);
        // 限速器被真正写入：冷却窗口约 30 秒。
        assertThat(rateLimiter.remaining()).isBetween(Duration.ofSeconds(25),
            Duration.ofSeconds(31));
    }

    @Test
    @DisplayName("429 没有有效 Retry-After 时用 60 秒默认冷却")
    void rateLimitWithoutHeaderUsesDefaultCooldown() {
        gateway.enqueue(429, "");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.retryAfter()).contains(WereadGateway.DEFAULT_RATE_LIMIT_COOLDOWN);
        assertThat(rateLimiter.remaining()).isBetween(Duration.ofSeconds(55),
            Duration.ofSeconds(61));
    }

    @Test
    @DisplayName("429 的非数字 Retry-After 不被当成秒数")
    void rateLimitWithDateRetryAfterUsesDefault() {
        gateway.enqueue(429, "", Map.of(HttpHeaders.RETRY_AFTER,
            "Wed, 21 Oct 2026 07:28:00 GMT"));

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.retryAfter()).contains(WereadGateway.DEFAULT_RATE_LIMIT_COOLDOWN);
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("业务 errcode 不重试，errmsg 按不可信文本清洗后上报")
    void businessErrcodeIsReportedVerbatim() {
        gateway.enqueueJson("{\"errcode\":1001,\"errmsg\":\"bad\\nthing\\u0007\"}");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.UPSTREAM_REJECTED);
        assertThat(error.upstreamCode()).contains(1001);
        assertThat(error.getMessage()).doesNotContain("\n").doesNotContain("\u0007");
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("非 JSON 响应不重试")
    void nonJsonIsNotRetried() {
        gateway.enqueue(200, "<html>not json</html>");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.BAD_RESPONSE);
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("顶层不是对象的 JSON 视为坏响应")
    void jsonArrayIsBadResponse() {
        gateway.enqueue(200, "[1,2,3]");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.BAD_RESPONSE);
    }

    @Test
    @DisplayName("200 空响应体视为坏响应，不假装成功")
    void emptyBodyIsBadResponse() {
        gateway.enqueue(200, "");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.BAD_RESPONSE);
    }

    @Test
    @DisplayName("其它 4xx 归类为上游拒绝且不重试")
    void otherClientErrorIsRejectedWithoutRetry() {
        gateway.enqueue(404, "not found");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.UPSTREAM_REJECTED);
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    // ---- 有限重试 ----

    @Test
    @DisplayName("5xx 最多重试 2 次（共 3 次请求）")
    void serverErrorIsRetriedThenFails() {
        gateway.enqueue(500, "boom").enqueue(502, "boom").enqueue(503, "boom");

        WereadException error = expectError(
            client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.SERVER);
        assertThat(gateway.requestCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("超时同样有限重试，最终报超时")
    void timeoutIsRetriedThenFails() {
        Duration delay = Duration.ofMillis(600);
        gateway.enqueueDelayed(200, "{\"errcode\":0}", delay)
            .enqueueDelayed(200, "{\"errcode\":0}", delay)
            .enqueueDelayed(200, "{\"errcode\":0}", delay);

        WereadException error = expectError(client(Duration.ofMillis(150), Duration.ofSeconds(20))
            .call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.TIMEOUT);
        assertThat(gateway.requestCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("预算不足时不重试，立即结束")
    void budgetExhaustionSkipsRetry() {
        gateway.enqueue(500, "boom").enqueue(500, "boom").enqueue(500, "boom");

        // 退避 10 秒而总预算只有 500 毫秒：第一次失败后必须直接结束。
        WereadException error = expectError(clientWithBackoffs(Duration.ofMillis(500),
            List.of(Duration.ofSeconds(10), Duration.ofSeconds(10)))
            .call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.SERVER);
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    // ---- 升级闩锁 ----

    @Test
    @DisplayName("upgrade_info 触发升级暂停，之后不再发起任何出站请求")
    void upgradeInfoStopsFurtherRequests() {
        gateway.enqueueJson("{\"upgrade_info\":{\"message\":\"请升级 skill\"}}");
        WereadGatewayClient client = client();

        WereadException first = expectError(client.call(WereadGateway.API_SHELF_SYNC, Map.of()));
        assertThat(first.kind()).isEqualTo(WereadException.Kind.UPGRADE_REQUIRED);
        assertThat(client.upgradeRequired()).isTrue();
        assertThat(client.upgradeMessage()).contains("请升级 skill");

        // 闩锁生效：第二次调用必须在上游之前失败，服务器不应再收到请求。
        WereadException second = expectError(
            client.call(WereadGateway.API_BOOK_INFO, Map.of("bookId", "b-0001")));
        assertThat(second.kind()).isEqualTo(WereadException.Kind.UPGRADE_REQUIRED);
        assertThat(second.apiErrorCode()).isEqualTo(ApiErrorCode.SKILL_UPGRADE_REQUIRED);
        assertThat(gateway.requestCount()).isEqualTo(1);

        // 只有显式恢复才允许继续。
        gateway.enqueueJson("{\"errcode\":0}");
        client.clearUpgrade();
        assertThat(client.upgradeRequired()).isFalse();
        client.call(WereadGateway.API_SHELF_SYNC, Map.of()).block();
        assertThat(gateway.requestCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("upgrade_info 作为字符串同样触发暂停")
    void upgradeInfoAsStringAlsoLatches() {
        gateway.enqueueJson("{\"upgrade_info\":\"换新版本\"}");

        WereadException error = expectError(client().call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.UPGRADE_REQUIRED);
    }

    @Test
    @DisplayName("带业务数据的 upgrade_info 只告警不拦截，后续调用照常出站")
    void upgradeInfoWithDataWarnsWithoutLatch() {
        gateway.enqueueJson("{\"errcode\":0,\"bookId\":\"b-0001\",\"upgrade_info\":{\"message\":\"请升级 skill\"}}");
        WereadGatewayClient client = client();

        var first = client.call(WereadGateway.API_BOOK_INFO, Map.of("bookId", "b-0001")).block();
        assertThat(first).isNotNull();
        assertThat(first.get("bookId").asText()).isEqualTo("b-0001");
        assertThat(client.upgradeRequired()).isFalse();
        assertThat(client.upgradeWarningMessage()).contains("请升级 skill");

        gateway.enqueueJson("{\"errcode\":0}");
        client.call(WereadGateway.API_SHELF_SYNC, Map.of()).block();
        assertThat(gateway.requestCount()).isEqualTo(2);

        client.clearUpgrade();
        assertThat(client.upgradeWarningMessage()).isEmpty();
    }

    @Test
    @DisplayName("upgrade_info 且 errcode 非 0 时仍是硬错误，闩锁生效")
    void upgradeInfoWithErrcodeLatches() {
        gateway.enqueueJson("{\"upgrade_info\":{\"message\":\"请升级\"},\"errcode\":1001,\"errmsg\":\"参数错误\"}");
        WereadGatewayClient client = client();

        WereadException error = expectError(client.call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.UPGRADE_REQUIRED);
        assertThat(client.upgradeRequired()).isTrue();
        assertThat(gateway.requestCount()).isEqualTo(1);
    }

    // ---- 凭据与安全 ----

    @Test
    @DisplayName("没有可用 Key 时不发出任何请求")
    void missingKeyMeansNotConfigured() {
        WereadCredentials credentials = mock(WereadCredentials.class);
        when(credentials.apiKey()).thenReturn(reactor.core.publisher.Mono.empty());
        WereadGatewayClient client = new WereadGatewayClient(safeMode(false), credentials, rateLimiter,
            WebClient.create(), gateway.url(), Duration.ofSeconds(2), Duration.ofSeconds(5),
            List.of(Duration.ofMillis(5), Duration.ofMillis(5)), Schedulers.parallel(),
            Clock.systemUTC());

        WereadException error = expectError(client.call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.NOT_CONFIGURED);
        assertThat(error.apiErrorCode()).isEqualTo(ApiErrorCode.NOT_CONFIGURED);
        assertThat(gateway.requestCount()).isZero();
    }

    @Test
    @DisplayName("生产安全连接器拒绝回环地址，本地假服务器收不到请求")
    void secureClientRefusesLoopback() {
        WereadCredentials credentials = mock(WereadCredentials.class);
        when(credentials.apiKey()).thenReturn(reactor.core.publisher.Mono.just(FAKE_KEY));
        WereadGatewayClient client = new WereadGatewayClient(safeMode(false), credentials, rateLimiter,
            WereadGatewayClient.secureWebClient(Duration.ofMillis(300)), gateway.url(),
            Duration.ofMillis(300), Duration.ofSeconds(2),
            List.of(Duration.ofMillis(5), Duration.ofMillis(5)), Schedulers.parallel(),
            Clock.systemUTC());

        WereadException error = expectError(client.call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isIn(WereadException.Kind.NETWORK, WereadException.Kind.TIMEOUT);
        assertThat(error.apiErrorCode())
            .isIn(ApiErrorCode.UPSTREAM_FAILED, ApiErrorCode.UPSTREAM_TIMEOUT);
        assertThat(gateway.requestCount()).isZero();
    }

    @Test
    @DisplayName("诊断信息不含凭据")
    void diagnosticsNeverContainKey() {
        Map<String, Object> diagnostics = client().diagnostics();

        assertThat(diagnostics).containsKeys("gatewayUrl", "skillVersion", "maxRetries");
        assertThat(diagnostics.toString()).doesNotContain(FAKE_KEY).doesNotContain("Bearer");
    }

    // ---- 工具 ----

    private WereadGatewayClient client() {
        return client(Duration.ofSeconds(2), Duration.ofSeconds(5));
    }

    private WereadGatewayClient client(Duration responseTimeout, Duration budget) {
        return clientWithBackoffs(budget,
            List.of(Duration.ofMillis(10), Duration.ofMillis(20)), responseTimeout);
    }

    private WereadGatewayClient clientWithBackoffs(Duration budget, List<Duration> backoffs) {
        return clientWithBackoffs(budget, backoffs, Duration.ofSeconds(2));
    }

    private WereadGatewayClient clientWithBackoffs(Duration budget, List<Duration> backoffs,
        Duration responseTimeout) {
        WereadCredentials credentials = mock(WereadCredentials.class);
        when(credentials.apiKey()).thenReturn(reactor.core.publisher.Mono.just(FAKE_KEY));
        return new WereadGatewayClient(safeMode(false), credentials, rateLimiter, WebClient.create(), gateway.url(),
            responseTimeout, budget, backoffs, Schedulers.parallel(), Clock.systemUTC());
    }

    @Test
    @DisplayName("安全模式：出站被硬阻断，本地假网关一条请求都收不到")
    void safeModeBlocksOutboundAtHttpBoundary() {
        WereadCredentials credentials = mock(WereadCredentials.class);
        when(credentials.apiKey()).thenReturn(reactor.core.publisher.Mono.just(FAKE_KEY));
        WereadGatewayClient client = new WereadGatewayClient(safeMode(true), credentials, rateLimiter,
            WebClient.create(), gateway.url(), Duration.ofSeconds(2), Duration.ofSeconds(5),
            List.of(Duration.ofMillis(5), Duration.ofMillis(5)), Schedulers.parallel(),
            Clock.systemUTC());

        WereadException error = expectError(client.call(WereadGateway.API_SHELF_SYNC, Map.of()));

        assertThat(error.kind()).isEqualTo(WereadException.Kind.SAFE_MODE);
        assertThat(error.apiErrorCode()).isEqualTo(ApiErrorCode.SAFE_MODE);
        assertThat(error.transportRetryable()).isFalse();
        assertThat(gateway.requestCount()).isZero();
    }

    /** 安全模式替身：本组用例默认关闭出站阻断。 */
    private static SafeMode safeMode(boolean enabled) {
        SafeMode safe = mock(SafeMode.class);
        when(safe.enabled()).thenReturn(enabled);
        return safe;
    }

    /** 直接执行并断言失败，返回异常本体（避免测试静默通过）。 */
    private static WereadException expectError(reactor.core.publisher.Mono<?> mono) {
        try {
            Object value = mono.block();
            throw new AssertionError("期望调用失败，但成功返回：" + value);
        } catch (WereadException error) {
            return error;
        }
    }
}
