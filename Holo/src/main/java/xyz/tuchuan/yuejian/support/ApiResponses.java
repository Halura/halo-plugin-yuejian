package xyz.tuchuan.yuejian.support;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import org.springframework.web.server.UnsupportedMediaTypeStatusException;
import reactor.core.publisher.Mono;

/**
 * 统一响应封装与错误处理。
 *
 * <p>所有业务响应都必须经过这里，以保证：
 * <ul>
 *   <li>{@code Cache-Control: no-store}（DEVELOPMENT_PLAN.md §5.1）</li>
 *   <li>成功与失败两套固定信封</li>
 *   <li>未预期异常不会把堆栈、类名、数据库路径写进响应体</li>
 * </ul>
 *
 * <p>注意：插件应用上下文里的 WebFilter 是否生效不由本插件决定，
 * 因此不依赖全局过滤器打缓存头，而是逐个响应显式设置。
 */
public final class ApiResponses {

    private static final Logger log = LoggerFactory.getLogger(ApiResponses.class);

    /** requestId 允许原样回显的字符集与长度（避免把任意头写回响应体）。 */
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private static final String REQUEST_ID_HEADER = "X-Request-Id";

    private ApiResponses() {
    }

    /** 成功响应。 */
    public static Mono<ServerResponse> ok(ServerWebExchange exchange, Object data) {
        var envelope = new ApiEnvelope.Ok<>(data, meta(exchange, false));
        return ServerResponse.status(HttpStatus.OK)
            .contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore())
            .bodyValue(envelope);
    }

    /** 列表响应。 */
    public static Mono<ServerResponse> okList(ServerWebExchange exchange,
        List<?> items, int page, int size, long total, boolean stale) {
        var data = new ApiEnvelope.ListData<>(items, page, size, total);
        return ServerResponse.status(HttpStatus.OK)
            .contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore())
            .bodyValue(new ApiEnvelope.OkList<>(data, meta(exchange, stale)));
    }

    /** 指定的成功状态码（例如 201），仍使用统一信封。 */
    public static Mono<ServerResponse> okStatus(ServerWebExchange exchange, HttpStatus status, Object data) {
        return ServerResponse.status(status)
            .contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore())
            .bodyValue(new ApiEnvelope.Ok<>(data, meta(exchange, false)));
    }

    /** 失败响应。 */
    public static Mono<ServerResponse> failure(ServerWebExchange exchange, ApiErrorCode code, String message) {
        var body = new ApiEnvelope.ErrorBody(code.name(), message, code.retryable(), requestId(exchange));
        return ServerResponse.status(HttpStatus.valueOf(code.status()))
            .contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore())
            .bodyValue(new ApiEnvelope.Failure(body));
    }

    /**
     * 把业务执行链包成固定响应：业务异常按错误码返回，未预期异常统一为 INTERNAL_ERROR。
     *
     * <p>未预期异常只在服务端日志留下类名与消息，响应体只给通用文案。
     *
     * <p>请求体解码类异常（非法 JSON、媒体类型不支持）属于客户端输入问题，
     * 统一映射成 400 VALIDATION_FAILED；否则真实实例上畸形请求体会得到 500，
     * 既误导调用方、也会让日志噪音掩盖真正的服务端故障。
     */
    public static Mono<ServerResponse> wrap(ServerWebExchange exchange, Mono<ServerResponse> body) {
        return body.onErrorResume(error -> {
            if (error instanceof YuejianApiException apiException) {
                return failure(exchange, apiException.code(), apiException.getMessage());
            }
            // F06-4：WereadException 携带 apiErrorCode() 映射（NOT_CONFIGURED→503、
            // AUTH_REQUIRED→503 等），不得落入 INTERNAL_ERROR 500 兜底。
            if (error instanceof xyz.tuchuan.yuejian.weread.WereadException wereadException) {
                return failure(exchange, wereadException.apiErrorCode(), wereadException.getMessage());
            }
            if (isClientInputError(error)) {
                log.warn("yuejian api rejected malformed request: path={} error={}",
                    exchange.getRequest().getPath(), error.toString());
                return failure(exchange, ApiErrorCode.VALIDATION_FAILED, "请求体不是合法的 JSON");
            }
            log.error("yuejian api failed: path={} error={}", exchange.getRequest().getPath(), error.toString(), error);
            return failure(exchange, ApiErrorCode.INTERNAL_ERROR, "服务内部错误，请稍后重试或查看服务端日志");
        });
    }

    private static boolean isClientInputError(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof DecodingException
                || current instanceof ServerWebInputException
                || current instanceof UnsupportedMediaTypeStatusException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static ApiEnvelope.Meta meta(ServerWebExchange exchange, boolean stale) {
        return new ApiEnvelope.Meta(requestId(exchange), DateTimeFormatter.ISO_INSTANT.format(Instant.now()), stale);
    }

    private static String requestId(ServerWebExchange exchange) {
        String candidate = exchange.getRequest().getHeaders().getFirst(REQUEST_ID_HEADER);
        if (candidate != null && SAFE_REQUEST_ID.matcher(candidate).matches()) {
            return candidate;
        }
        return UUID.randomUUID().toString();
    }
}
