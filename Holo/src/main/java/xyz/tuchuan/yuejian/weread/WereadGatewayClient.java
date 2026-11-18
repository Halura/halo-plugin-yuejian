package xyz.tuchuan.yuejian.weread;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import run.halo.app.infra.utils.HttpSecurityUtils;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.model.YuejianState;

/**
 * 固定的微信读书网关客户端（DEVELOPMENT_PLAN.md §7.1、§4.4）。
 *
 * <p>职责边界：本类只负责"把一次 {@code api_name} 调用安全地送出去并拿回 JSON 对象"，
 * 不做 DTO 映射（在 {@code dto/}），不做业务缓存（T04/T06）。它保证：
 * <ul>
 *   <li>URL 只能是 {@link WereadGateway#GATEWAY_URL}；生产构造器不接受外部传入的地址。</li>
 *   <li>业务参数平铺在顶层，{@code skill_version} 固定 1.0.6，认证头从 Halo Secret 取。</li>
 *   <li>连接/响应超时、8 MiB 响应上限、网络与 5xx 最多 2 次有限重试（1s、3s + 抖动），
 *       单次操作总预算 40 秒。</li>
 *   <li>401/403、429、业务 errcode 一律不重试；429 交给全局限速器；{@code upgrade_info}
 *       带可用业务数据时只记告警（继续使用本回包），无可用数据或 {@code errcode≠0} 时
 *       触发升级闩锁并<b>停止后续所有上游请求</b>（2026-11-19 用户拍板，CCP-SK106-02）。</li>
 *   <li>出站使用 Halo 官方的 {@link HttpSecurityUtils#secureHttpClient()}（拒绝回环/私网
 *       等地址）与 {@link HttpSecurityUtils#maxResponseSizeFilter(long)}。</li>
 * </ul>
 */
@Component
public class WereadGatewayClient {

    private static final Logger log = LoggerFactory.getLogger(WereadGatewayClient.class);

    private final SafeMode safeMode;

    private final WereadCredentials credentials;

    private final WereadRateLimiter rateLimiter;

    private final WebClient webClient;

    private final String url;

    private final Duration responseTimeout;

    private final Duration budget;

    private final List<Duration> backoffs;

    private final Scheduler delayScheduler;

    private final Clock clock;

    private final ObjectMapper mapper = new ObjectMapper();

    /** 升级闩锁：非空表示上游已要求升级协议，此后不再发起任何出站请求。 */
    private final AtomicReference<String> upgradeMessage = new AtomicReference<>();

    /** 升级告警：非空表示上游提示升级，但本次回包带可用业务数据（不拦截）。 */
    private final AtomicReference<String> upgradeWarning = new AtomicReference<>();

    @Autowired
    public WereadGatewayClient(SafeMode safeMode, WereadCredentials credentials,
        WereadRateLimiter rateLimiter) {
        this(safeMode, credentials, rateLimiter, secureWebClient(WereadGateway.RESPONSE_TIMEOUT),
            WereadGateway.GATEWAY_URL, WereadGateway.RESPONSE_TIMEOUT,
            WereadGateway.OPERATION_BUDGET,
            List.of(WereadGateway.RETRY_BACKOFF_FIRST, WereadGateway.RETRY_BACKOFF_SECOND),
            Schedulers.parallel(), Clock.systemUTC());
    }

    /** 测试用构造器：可换地址、超时、退避与时钟。 */
    WereadGatewayClient(SafeMode safeMode, WereadCredentials credentials,
        WereadRateLimiter rateLimiter,
        WebClient webClient, String url, Duration responseTimeout, Duration budget,
        List<Duration> backoffs, Scheduler delayScheduler, Clock clock) {
        this.safeMode = safeMode;
        this.credentials = credentials;
        this.rateLimiter = rateLimiter;
        this.webClient = webClient;
        this.url = url;
        this.responseTimeout = responseTimeout;
        this.budget = budget;
        this.backoffs = List.copyOf(backoffs);
        this.delayScheduler = delayScheduler;
        this.clock = clock;
    }

    /**
     * 生产出站客户端：Halo 官方安全连接器 + 响应体上限过滤器。
     *
     * <p>注意 {@code secureHttpClient()} 会拒绝回环/私网/链路本地地址，
     * 所以它<b>连不上</b>本地假上游——假上游只能在测试里用普通连接器，
     * 这也顺带保证了生产路径不会被配置指向本机（§7.1 固定目标的要求）。
     */
    static WebClient secureWebClient(Duration responseTimeout) {
        var httpClient = HttpSecurityUtils.secureHttpClient().responseTimeout(responseTimeout);
        return WebClient.builder()
            .clientConnector(new ReactorClientHttpConnector(httpClient))
            .filter(HttpSecurityUtils.maxResponseSizeFilter(WereadGateway.MAX_RESPONSE_BYTES))
            .build();
    }

    /** 上游要求升级时的提示（不可信数据，已清洗）；未触发为空。 */
    public Optional<String> upgradeMessage() {
        return Optional.ofNullable(upgradeMessage.get());
    }

    /** 上游提示升级但未拦截时的告警文本（不可信数据，已清洗）；为空表示没有告警。 */
    public Optional<String> upgradeWarningMessage() {
        return Optional.ofNullable(upgradeWarning.get());
    }

    /**
     * 显式恢复：只有"按新官方文档更新适配并回归通过"之后才允许调用。
     *
     * <p>不接受任何来自上游的自动恢复信号（§7.1）。
     */
    public void clearUpgrade() {
        upgradeMessage.set(null);
        upgradeWarning.set(null);
    }

    /** 是否处于升级暂停状态。 */
    public boolean upgradeRequired() {
        return upgradeMessage.get() != null;
    }

    /**
     * 调用一个 {@code api_name}。
     *
     * @param apiName {@link WereadGateway} 里的 {@code API_*} 常量
     * @param params 业务参数（平铺到顶层；{@code api_name}/{@code skill_version} 由本类写入）
     */
    public Mono<ObjectNode> call(String apiName, Map<String, Object> params) {
        if (safeMode.enabled()) {
            // 安全模式：在 HTTP 边界上硬阻断，任何调用方都不可能发出请求（§10.3）。
            // 放在最前面而不是靠上层自觉，是为了让"出站请求数为 0"成为结构保证而非约定。
            return Mono.error(WereadException.safeMode(
                "安全模式已开启：禁止所有微信读书出站请求"));
        }
        if (apiName == null || apiName.isBlank()) {
            return Mono.error(WereadException.invalidInput("api_name 不能为空"));
        }
        return Mono.defer(() -> {
            String latched = upgradeMessage.get();
            if (latched != null) {
                return Mono.error(WereadException.upgradeRequired(latched));
            }
            ObjectNode payload = payload(apiName, params);
            long deadline = clock.millis() + budget.toMillis();
            return credentials.apiKey()
                // fail-closed：拿不到 Key 就是"未配置"，绝不能退化成"空成功"。
                .filter(key -> key != null && !key.isBlank())
                .switchIfEmpty(Mono.defer(() -> Mono.error(WereadException.notConfigured())))
                .flatMap(key -> rateLimiter.acquire()
                    .then(sendWithRetries(payload, key, deadline, 0)));
        });
    }

    private ObjectNode payload(String apiName, Map<String, Object> params) {
        ObjectNode node = mapper.createObjectNode();
        node.put(WereadGateway.FIELD_API_NAME, apiName);
        if (params != null) {
            params.forEach((key, value) -> {
                // 保留字段由本类写入，防止调用方覆盖协议字段。
                if (value == null || WereadGateway.FIELD_API_NAME.equals(key)
                    || WereadGateway.FIELD_SKILL_VERSION.equals(key)) {
                    return;
                }
                // 类型原样保留：技能快照里 count/maxIdx/lastSort/synckey 都声明为 int
                // （notes.md 的请求示例 lastSort 是不带引号的数字），所以数字必须发成
                // JSON 数字；一律 String.valueOf 会把它们变成字符串，属于协议偏差。
                putValue(node, key, value);
            });
        }
        node.put(WereadGateway.FIELD_SKILL_VERSION, WereadGateway.SKILL_VERSION);
        return node;
    }

    private static void putValue(ObjectNode node, String key, Object value) {
        if (value instanceof Boolean flag) {
            node.put(key, flag);
        } else if (value instanceof Integer number) {
            node.put(key, number);
        } else if (value instanceof Long number) {
            node.put(key, number);
        } else if (value instanceof Double number) {
            node.put(key, number);
        } else {
            node.put(key, String.valueOf(value));
        }
    }

    private Mono<ObjectNode> sendWithRetries(ObjectNode payload, String key, long deadline,
        int attempt) {
        return sendOnce(payload, key)
            .onErrorResume(WereadException.class, error -> {
                if (!error.transportRetryable() || attempt >= WereadGateway.MAX_RETRIES) {
                    return Mono.error(error);
                }
                Duration backoff = backoffFor(attempt);
                if (clock.millis() + backoff.toMillis() > deadline) {
                    // 预算不足：立即结束，不让调用方白等。
                    return Mono.error(error);
                }
                log.warn("微信读书调用失败（{}），{} 毫秒后重试第 {} 次", error.kind(),
                    backoff.toMillis(), attempt + 1);
                return Mono.delay(backoff, delayScheduler)
                    .then(sendWithRetries(payload, key, deadline, attempt + 1));
            });
    }

    private Duration backoffFor(int attempt) {
        Duration base = attempt < backoffs.size() ? backoffs.get(attempt)
            : backoffs.get(backoffs.size() - 1);
        // 抖动只用于避免多实例同时重打上游，不改变"有限重试"的性质。
        double jitter = 1 + WereadGateway.RETRY_JITTER_RATIO * (Math.random() * 2 - 1);
        return Duration.ofMillis(Math.max(1L, (long) (base.toMillis() * jitter)));
    }

    private Mono<ObjectNode> sendOnce(ObjectNode payload, String key) {
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException impossible) {
            // 参数都是本类自己拼的字符串，序列化失败只可能是代码缺陷。
            return Mono.error(WereadException.invalidInput("请求参数无法序列化"));
        }
        return webClient.post()
            .uri(url)
            .header(HttpHeaders.AUTHORIZATION, WereadGateway.BEARER_PREFIX + key)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            // 必须发 String：Spring 7 的 WebClient JSON 编码器是 Jackson 3
            // （tools.jackson），它不认识 Jackson 2 的 ObjectNode，会把它当普通 POJO
            // 序列化成 {"array":false,...,"nodeType":"OBJECT"} 这种垃圾请求体。
            // 实测证据见 docs/weread-contract.md 的"Spring 7 编码器陷阱"。
            .bodyValue(json)
            .exchangeToMono(this::handleResponse)
            .timeout(responseTimeout,
                Mono.defer(() -> Mono.error(WereadException.timeout(responseTimeout))))
            .onErrorMap(this::mapTransportError);
    }

    private Mono<ObjectNode> handleResponse(ClientResponse response) {
        int status = response.statusCode().value();
        if (status == 401 || status == 403) {
            return response.releaseBody().then(Mono.error(WereadException.authRequired(status)));
        }
        if (status == 429) {
            Duration retryAfter = retryAfter(response);
            rateLimiter.pauseFor(retryAfter);
            Duration effective = retryAfter != null && !retryAfter.isNegative()
                && !retryAfter.isZero() ? retryAfter : WereadGateway.DEFAULT_RATE_LIMIT_COOLDOWN;
            return response.releaseBody()
                .then(Mono.error(WereadException.rateLimited(effective)));
        }
        if (status >= 500) {
            return response.releaseBody().then(Mono.error(WereadException.server(status)));
        }
        return response.bodyToMono(String.class)
            // 零长度响应体在 WebClient 里表现为空 Mono：必须显式转成坏响应，
            // 否则调用方会拿到"空成功"，那是比报错更危险的结果。
            .switchIfEmpty(Mono.defer(() -> Mono.error(WereadException.badResponse("空响应体"))))
            .flatMap(body -> {
                if (status != 200) {
                    return Mono.error(WereadException.upstreamRejected(null,
                        "HTTP " + status + "：" + body));
                }
                return parse(apiResponse(body));
            });
    }

    /** Retry-After 可能是秒数或 HTTP 日期；只接受非负秒数，其它情况交给默认冷却。 */
    private static Duration retryAfter(ClientResponse response) {
        String raw = response.headers().asHttpHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long seconds = Long.parseLong(raw.trim());
            return seconds < 0 ? null : Duration.ofSeconds(seconds);
        } catch (NumberFormatException notSeconds) {
            return null;
        }
    }

    private String apiResponse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        if (body.length() > WereadGateway.MAX_RESPONSE_BYTES) {
            throw WereadException.tooLarge(WereadGateway.MAX_RESPONSE_BYTES);
        }
        return body;
    }

    private Mono<ObjectNode> parse(String body) {
        if (body == null) {
            return Mono.error(WereadException.badResponse("空响应体"));
        }
        JsonNode node;
        try {
            node = mapper.readTree(body);
        } catch (JsonProcessingException invalidJson) {
            return Mono.error(WereadException.badResponse(invalidJson.getOriginalMessage()));
        }
        if (node == null || !node.isObject()) {
            return Mono.error(WereadException.badResponse("顶层不是 JSON 对象"));
        }
        ObjectNode object = (ObjectNode) node;
        if (WereadJson.child(object, WereadGateway.FIELD_UPGRADE_INFO) != null) {
            String message = upgradeText(object);
            Integer upgradeErrcode = WereadJson.integer(object, WereadGateway.FIELD_ERRCODE);
            // 用户拍板（2026-11-19，CCP-SK106-02）：带可用业务数据的 upgrade_info 只是告警，不拦截；
            // 拿不到可用业务数据（或 errcode≠0）才是硬错误，保留 fail-closed 闩锁。
            if (!hasUsableData(object) || (upgradeErrcode != null && upgradeErrcode != 0)) {
                upgradeMessage.compareAndSet(null, message);
                log.warn("微信读书要求升级技能协议且本次调用没有可用数据，已停止后续出站请求");
                return Mono.error(WereadException.upgradeRequired(message));
            }
            String previous = upgradeWarning.getAndSet(message);
            if (!java.util.Objects.equals(previous, message)) {
                log.warn("微信读书提示升级技能协议（告警不拦截，本次回包带可用数据）：{}", message);
            }
            return Mono.just(object);
        }
        Integer errcode = WereadJson.integer(object, WereadGateway.FIELD_ERRCODE);
        if (errcode != null && errcode != 0) {
            // errcode 的具体含义没有已验证资料：只记录数值与上游文本，不猜分类。
            return Mono.error(WereadException.upstreamRejected(errcode,
                WereadJson.text(object, "errmsg") != null ? WereadJson.text(object, "errmsg")
                    : WereadJson.text(object, "message")));
        }
        return Mono.just(object);
    }

    /** {@code upgrade_info} 可能是对象或字符串，两种都当不可信文本处理。 */
    private static String upgradeText(ObjectNode node) {
        JsonNode info = WereadJson.child(node, WereadGateway.FIELD_UPGRADE_INFO);
        if (info == null) {
            return null;
        }
        if (info.isObject()) {
            String message = WereadJson.text(info, "message");
            if (message == null) {
                message = WereadJson.text(info, "msg");
            }
            return message != null ? message : info.toString();
        }
        return info.isTextual() ? info.textValue() : info.toString();
    }

    /**
     * 回包是否带业务数据：除升级通知与通用错误元数据外的任何顶层字段都算业务数据。
     *
     * <p>2026-11-19 用户拍板：只有拿不到可用数据的 {@code upgrade_info} 才是硬错误；
     * 带业务数据的升级提示只记告警，避免上游通知导致整站停摆。
     */
    private static boolean hasUsableData(ObjectNode object) {
        Iterator<String> names = object.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (WereadGateway.FIELD_UPGRADE_INFO.equals(name)
                || WereadGateway.FIELD_ERRCODE.equals(name)
                || "errmsg".equals(name) || "errlog".equals(name) || "message".equals(name)) {
                continue;
            }
            return true;
        }
        return false;
    }

    /** 把 Reactor/Netty 的传输层异常收敛成 {@link WereadException}。 */
    private Throwable mapTransportError(Throwable throwable) {
        if (throwable instanceof WereadException) {
            return throwable;
        }
        if (throwable instanceof DataBufferLimitException) {
            return WereadException.tooLarge(WereadGateway.MAX_RESPONSE_BYTES);
        }
        if (throwable instanceof WebClientRequestException) {
            return WereadException.network(throwable.getMessage());
        }
        if (throwable instanceof java.util.concurrent.TimeoutException) {
            return WereadException.timeout(responseTimeout);
        }
        return throwable;
    }

    /** 便于 T04/T06 记录网关状态的映射：异常 → 需要写入的状态（无则保留原状态）。 */
    public static Optional<String> gatewayStateOf(Throwable throwable) {
        if (throwable instanceof WereadException weread) {
            return weread.gatewayState();
        }
        return Optional.empty();
    }

    /** 正常调用的成功状态；由 T04 在真实成功后写入（不在这里改状态，避免越权）。 */
    public static String readyState() {
        return YuejianState.GATEWAY_READY;
    }

    /** 便于诊断：本次调用用的超时设置（不含任何凭据）。 */
    public Map<String, Object> diagnostics() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("gatewayUrl", url);
        map.put("skillVersion", WereadGateway.SKILL_VERSION);
        map.put("responseTimeoutSeconds", responseTimeout.toSeconds());
        map.put("budgetSeconds", budget.toSeconds());
        map.put("maxRetries", WereadGateway.MAX_RETRIES);
        map.put("upgradeRequired", upgradeRequired());
        map.put("pausedUntil", rateLimiter.pausedUntil().toString());
        return map;
    }
}
