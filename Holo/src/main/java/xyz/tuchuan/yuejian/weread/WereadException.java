package xyz.tuchuan.yuejian.weread;

import java.time.Duration;
import java.util.Optional;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.support.ApiErrorCode;

/**
 * 上游调用失败的类型化异常（DEVELOPMENT_PLAN.md §7.3、§5.5）。
 *
 * <p>设计要点：
 * <ul>
 *   <li>只有<b>可确认</b>的失败才分类。上游数字错误码的具体含义没有已验证资料，
 *       除 0 以外的 errcode 一律记为 {@link Kind#UPSTREAM_REJECTED}，带上原始数值供排查，
 *       不编排猜测性的错误码表。</li>
 *   <li>异常消息不携带认证头、Key、完整上游 body 或私人正文；上游给出的文本作为
 *       <b>不可信数据</b>保存，已去除控制字符并截断。</li>
 *   <li>{@link #gatewayState()} 只在需要改变网关状态时返回值：瞬时失败
 *       （限速/超时/网络/5xx/坏响应）不改状态，避免把可恢复故障写成终止状态。</li>
 * </ul>
 */
public class WereadException extends RuntimeException {

    /** 失败类别。 */
    public enum Kind {
        /** 没配置 Secret 或 Secret 里没有可用的 API Key。 */
        NOT_CONFIGURED,
        /** 鉴权失败（HTTP 401/403）。 */
        AUTH_REQUIRED,
        /** 上游要求升级技能协议（响应里出现 upgrade_info）。 */
        UPGRADE_REQUIRED,
        /** 被上游限速（HTTP 429）。 */
        RATE_LIMITED,
        /** 响应超时。 */
        TIMEOUT,
        /** 网络层失败（连接被拒、TLS、DNS 等）。 */
        NETWORK,
        /** 上游 5xx。 */
        SERVER,
        /** 响应不是可用 JSON（而非鉴权/限速问题）。 */
        BAD_RESPONSE,
        /** 响应体超过允许大小。 */
        TOO_LARGE,
        /** 上游业务错误（errcode != 0）或上游 4xx 拒绝。 */
        UPSTREAM_REJECTED,
        /** 本地参数非法（我们自己拦下来的，不出站）。 */
        INVALID_INPUT,
        /** 安全模式：出站被本插件主动关闭（§10.3），与上游状态无关。 */
        SAFE_MODE
    }

    /** 上游文本最多保留的字符数。 */
    private static final int MAX_DETAIL_LENGTH = 200;

    private final Kind kind;

    /** 上游 errcode，仅在 {@link Kind#UPSTREAM_REJECTED} 且上游确实给了数值时非空。 */
    private final Integer upstreamCode;

    /** 仅 {@link Kind#RATE_LIMITED}：多久之后可以再试。 */
    private final Duration retryAfter;

    private final boolean transportRetryable;

    private WereadException(Kind kind, String message, Integer upstreamCode, Duration retryAfter,
        boolean transportRetryable) {
        super(message);
        this.kind = kind;
        this.upstreamCode = upstreamCode;
        this.retryAfter = retryAfter;
        this.transportRetryable = transportRetryable;
    }

    public Kind kind() {
        return kind;
    }

    public Optional<Integer> upstreamCode() {
        return Optional.ofNullable(upstreamCode);
    }

    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }

    /** 传输层是否可以原样重试（网络错误、5xx、超时）。 */
    public boolean transportRetryable() {
        return transportRetryable;
    }

    /** 对外错误码（§5.5）。 */
    public ApiErrorCode apiErrorCode() {
        return switch (kind) {
            case NOT_CONFIGURED -> ApiErrorCode.NOT_CONFIGURED;
            case AUTH_REQUIRED -> ApiErrorCode.UPSTREAM_AUTH_REQUIRED;
            case UPGRADE_REQUIRED -> ApiErrorCode.SKILL_UPGRADE_REQUIRED;
            case RATE_LIMITED -> ApiErrorCode.RATE_LIMITED;
            case TIMEOUT -> ApiErrorCode.UPSTREAM_TIMEOUT;
            case NETWORK, SERVER -> ApiErrorCode.UPSTREAM_FAILED;
            case BAD_RESPONSE, UPSTREAM_REJECTED -> ApiErrorCode.UPSTREAM_BAD_RESPONSE;
            case TOO_LARGE -> ApiErrorCode.CONTENT_TOO_LARGE;
            case INVALID_INPUT -> ApiErrorCode.VALIDATION_FAILED;
            case SAFE_MODE -> ApiErrorCode.SAFE_MODE;
        };
    }

    /** 需要写入 {@code YuejianState.spec.gatewayState} 时的目标值；瞬时失败返回空。 */
    public Optional<String> gatewayState() {
        return switch (kind) {
            case NOT_CONFIGURED -> Optional.of(YuejianState.GATEWAY_UNCONFIGURED);
            case AUTH_REQUIRED -> Optional.of(YuejianState.GATEWAY_AUTH_REQUIRED);
            case UPGRADE_REQUIRED -> Optional.of(YuejianState.GATEWAY_UPGRADE_REQUIRED);
            default -> Optional.empty();
        };
    }

    // ---- 工厂方法 ----

    public static WereadException notConfigured() {
        return new WereadException(Kind.NOT_CONFIGURED,
            "未配置微信读书 API Key（请在插件设置里指定 yuejian- 前缀的 Secret）", null, null, false);
    }

    public static WereadException authRequired(Integer status) {
        return new WereadException(Kind.AUTH_REQUIRED,
            "微信读书鉴权失败" + (status == null ? "" : "（HTTP " + status + "）")
                + "，请检查 API Key 是否有效", null, null, false);
    }

    public static WereadException upgradeRequired(String upstreamMessage) {
        return new WereadException(Kind.UPGRADE_REQUIRED,
            "微信读书要求升级技能协议，已停止后续上游请求："
                + sanitize(upstreamMessage, "未提供原因"), null, null, false);
    }

    public static WereadException rateLimited(Duration retryAfter) {
        return new WereadException(Kind.RATE_LIMITED, "微信读书限速，暂停所有出站请求 "
            + retryAfter.toSeconds() + " 秒", null, retryAfter, false);
    }

    public static WereadException timeout(Duration timeout) {
        return new WereadException(Kind.TIMEOUT,
            "微信读书响应超过 " + timeout.toSeconds() + " 秒", null, null, true);
    }

    public static WereadException network(String detail) {
        return new WereadException(Kind.NETWORK,
            "访问微信读书网络失败：" + sanitize(detail, "无详情"), null, null, true);
    }

    public static WereadException server(int status) {
        return new WereadException(Kind.SERVER, "微信读书服务端错误（HTTP " + status + "）",
            null, null, true);
    }

    public static WereadException badResponse(String detail) {
        return new WereadException(Kind.BAD_RESPONSE,
            "微信读书响应不是可用的 JSON：" + sanitize(detail, "无详情"), null, null, false);
    }

    public static WereadException tooLarge(long limit) {
        return new WereadException(Kind.TOO_LARGE,
            "微信读书响应超过允许大小 " + limit + " 字节", null, null, false);
    }

    public static WereadException upstreamRejected(Integer errcode, String upstreamMessage) {
        String code = errcode == null ? "未知" : String.valueOf(errcode);
        return new WereadException(Kind.UPSTREAM_REJECTED,
            "微信读书拒绝该请求（errcode=" + code + "）："
                + sanitize(upstreamMessage, "上游未提供文本"), errcode, null, false);
    }

    public static WereadException invalidInput(String detail) {
        return new WereadException(Kind.INVALID_INPUT, sanitize(detail, "参数非法"), null, null,
            false);
    }

    /**
     * 安全模式：本插件主动阻断出站，不是上游故障，因此<strong>不可重试</strong>、
     * 也不写 {@code gatewayState}（网关状态描述的是上游关系，不该被本地开关污染）。
     */
    public static WereadException safeMode(String message) {
        return new WereadException(Kind.SAFE_MODE, sanitize(message, "安全模式已开启"), null, null,
            false);
    }

    /**
     * 把上游文本当作不可信数据清洗：去掉控制字符、折叠空白、截断。
     *
     * <p>只做清洗，不做任何解释或执行；展示层仍需按文本转义（React 文本节点）。
     */
    public static String sanitize(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        StringBuilder builder = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && builder.length() < MAX_DETAIL_LENGTH; i++) {
            char c = raw.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') {
                builder.append(' ');
            } else if (!Character.isISOControl(c)) {
                builder.append(c);
            }
        }
        String cleaned = builder.toString().trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }
}
