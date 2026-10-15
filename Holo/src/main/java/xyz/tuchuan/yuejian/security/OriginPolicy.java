package xyz.tuchuan.yuejian.security;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 写请求必须匹配的期望 Origin。
 *
 * <p>DEVELOPMENT_PLAN.md §5.6：带 Cookie 的写请求其 {@code Origin} 必须<strong>精确等于</strong>
 * 配置的 {@code publicOrigin}；不把局域网地址、任意子域、{@code null} 或请求参数列入白名单。
 */
public interface OriginPolicy {

    /** 当前配置下唯一允许的 Origin（已归一化，形如 {@code https://blog.example.com}）。 */
    Mono<String> expectedOrigin();

    /** 把 Origin / external-url 归一化成 {@code scheme://host[:port]}。非法输入抛 400。 */
    static String normalize(String raw) {
        if (raw == null || raw.isBlank() || "null".equalsIgnoreCase(raw.trim())) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, "Origin 不合法");
        }
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException e) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, "Origin 不是合法 URL");
        }
        String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme == null || !(scheme.equals("http") || scheme.equals("https"))) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, "Origin 只支持 http/https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, "Origin 缺少主机名");
        }
        if (uri.getUserInfo() != null) {
            // Origin 头里不可能出现 userinfo；配置里出现说明填错了，静默丢弃会掩盖配置事故
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED, "Origin 不能包含用户信息");
        }
        String path = uri.getPath();
        if (path != null && !path.isEmpty() && !"/".equals(path)) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                "Origin 不能包含路径，只允许 scheme://host[:port]");
        }
        if (uri.getQuery() != null || uri.getFragment() != null) {
            throw new YuejianApiException(ApiErrorCode.VALIDATION_FAILED,
                "Origin 不能包含查询串或锚点");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        boolean defaultPort = (scheme.equals("http") && port == 80)
            || (scheme.equals("https") && port == 443) || port == -1;
        return defaultPort ? scheme + "://" + host : scheme + "://" + host + ":" + port;
    }
}
