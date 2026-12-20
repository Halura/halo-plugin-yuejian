package xyz.tuchuan.yuejian.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 写请求防线。
 *
 * <p>DEVELOPMENT_PLAN.md §5.6：Halo 2.26.1 的 {@code CsrfConfigurer} 把 {@code /apis/**}
 * 排除在默认 CSRF 之外，所以插件必须自建三道检查：
 * <ol>
 *   <li>带 body 的写请求只接受 {@code application/json}（不启用跨域凭据 CORS）；</li>
 *   <li>带 Cookie 的写请求 {@code Origin} 必须精确等于配置的 publicOrigin
 *       （隔离环境用启动配置的 loopback external-url；<strong>不从 Host/转发头/请求参数推导</strong>）；</li>
 *   <li>必须携带 {@code X-Yuejian-CSRF}，与会话内 token 做恒定时间比较。</li>
 * </ol>
 */
@Component
public class CsrfGuard {

    private final OriginPolicy originPolicy;

    public CsrfGuard(OriginPolicy originPolicy) {
        this.originPolicy = originPolicy;
    }

    /** 依次执行三道检查，任一不过即抛错。 */
    public Mono<Void> verify(ServerWebExchange exchange) {
        return verifyJsonBody(exchange)
            .then(verifyOrigin(exchange))
            .then(verifyToken(exchange));
    }

    /**
     * 图片上传写请求：只接受 multipart/form-data，但仍执行 Cookie+Origin 与 CSRF token 检查。
     * 与 {@link #verify} 分开，绝不放宽既有 JSON 写端点的校验。
     */
    public Mono<Void> verifyMultipart(ServerWebExchange exchange) {
        return verifyMultipartContentType(exchange)
            .then(verifyOrigin(exchange))
            .then(verifyToken(exchange));
    }

    Mono<Void> verifyMultipartContentType(ServerWebExchange exchange) {
        return Mono.fromRunnable(() -> {
            MediaType contentType = exchange.getRequest().getHeaders().getContentType();
            if (contentType == null
                || !MediaType.MULTIPART_FORM_DATA.isCompatibleWith(contentType)) {
                throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                    "上传请求的 Content-Type 必须是 multipart/form-data");
            }
        });
    }

    /** 有 body 的写请求必须是 application/json。 */
    Mono<Void> verifyJsonBody(ServerWebExchange exchange) {
        return Mono.fromRunnable(() -> {
            HttpHeaders headers = exchange.getRequest().getHeaders();
            boolean hasBody = headers.getContentLength() > 0
                || headers.containsHeader(HttpHeaders.TRANSFER_ENCODING);
            if (!hasBody) {
                return;
            }
            MediaType contentType = headers.getContentType();
            if (contentType == null
                || !MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
                throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                    "写请求的 Content-Type 必须是 application/json");
            }
        });
    }

    /** 带 Cookie 的写请求 Origin 必须精确匹配。 */
    Mono<Void> verifyOrigin(ServerWebExchange exchange) {
        HttpHeaders headers = exchange.getRequest().getHeaders();
        boolean hasCookie = headers.containsHeader(HttpHeaders.COOKIE)
            && !headers.getOrDefault(HttpHeaders.COOKIE, List.of()).isEmpty();
        if (!hasCookie) {
            return Mono.empty();
        }
        return originPolicy.expectedOrigin().flatMap(expected -> {
            String raw = headers.getFirst(HttpHeaders.ORIGIN);
            if (raw == null || raw.isBlank()) {
                return Mono.error(YuejianApiException.csrfRejected(
                    "带 Cookie 的写请求必须携带 Origin"));
            }
            String actual;
            try {
                actual = OriginPolicy.normalize(raw);
            } catch (YuejianApiException e) {
                return Mono.error(YuejianApiException.csrfRejected("Origin 不合法"));
            }
            if (!expected.equals(actual)) {
                return Mono.error(YuejianApiException.csrfRejected("Origin 与配置的站点地址不一致"));
            }
            return Mono.empty();
        });
    }

    /** 头部 token 与会话 token 恒定时间比较。 */
    Mono<Void> verifyToken(ServerWebExchange exchange) {
        String provided = exchange.getRequest().getHeaders()
            .getFirst(YuejianConstants.CSRF_HEADER);
        if (provided == null || provided.isBlank()) {
            return Mono.error(YuejianApiException.csrfRejected(
                "缺少 " + YuejianConstants.CSRF_HEADER + " 请求头"));
        }
        // 注意：成功路径本身返回 Mono.empty()，所以"有没有 token"的判断必须紧贴 peek，
        // 不能放在 flatMap 之后——否则比对成功也会被 switchIfEmpty 当成失败
        // （这一条是 2026-10-08 在隔离实例上跑真实写入时暴露的：GET session 拿到的
        //  token 与提交值完全一致，却始终报"会话中没有 CSRF token"）。
        return CsrfTokens.peek(exchange)
            .switchIfEmpty(Mono.error(YuejianApiException.csrfRejected(
                "会话中没有 CSRF token，请先读取 session 接口")))
            .flatMap(expected -> constantTimeEquals(expected, provided)
                ? Mono.empty()
                : Mono.error(YuejianApiException.csrfRejected("CSRF token 不匹配")))
            .then();
    }

    static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
            provided.getBytes(StandardCharsets.UTF_8));
    }
}
