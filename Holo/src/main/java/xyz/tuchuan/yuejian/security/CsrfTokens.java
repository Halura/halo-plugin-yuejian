package xyz.tuchuan.yuejian.security;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Objects;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebSession;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 插件局部 CSRF token 的签发与读取。
 *
 * <p>DEVELOPMENT_PLAN.md §5.6：token 存在 WebSession 里，已有有效 token 就复用
 * （多标签页不互相失效），只对自己的写接口做校验——Halo 自身把 {@code /apis/**}
 * 从默认 CSRF 保护中排除了（见 Halo 2.26.1 {@code CsrfConfigurer}），所以必须自建。
 */
public final class CsrfTokens {

    /** 256 bit = 32 字节 = 64 个十六进制字符。 */
    private static final int TOKEN_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private CsrfTokens() {
    }

    /** 读取已有 token，没有就签发一个并写入会话。 */
    public static Mono<String> issueOrReuse(ServerWebExchange exchange) {
        Objects.requireNonNull(exchange, "exchange");
        return exchange.getSession().map(CsrfTokens::issueOrReuse);
    }

    static String issueOrReuse(WebSession session) {
        Object existing = session.getAttribute(YuejianConstants.CSRF_SESSION_ATTRIBUTE);
        if (existing instanceof String token && token.length() == TOKEN_BYTES * 2) {
            return token;
        }
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        session.getAttributes().put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, token);
        return token;
    }

    /**
     * 只读取，不签发；没有 token 时返回空 Mono。
     *
     * <p>注意：WebFlux 没有"不创建会话地读取会话"的 API，调用本方法可能创建一个空会话；
     * 只在已确认请求带会话 cookie 的场景下使用。
     */
    public static Mono<String> peek(ServerWebExchange exchange) {
        Objects.requireNonNull(exchange, "exchange");
        return exchange.getSession()
            .flatMap(session -> {
                Object value = session.getAttribute(YuejianConstants.CSRF_SESSION_ATTRIBUTE);
                if (value instanceof String token && token.length() == TOKEN_BYTES * 2) {
                    return Mono.just(token);
                }
                return Mono.empty();
            });
    }
}
