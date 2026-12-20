package xyz.tuchuan.yuejian.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebSession;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 写请求三道防线：Content-Type、Origin、CSRF token。
 *
 * <p>这里的"token 一致必须放行"是回归用例：第一版实现把
 * {@code switchIfEmpty}（判断会话里有没有 token）挂在 {@code flatMap}（比对）之后，
 * 成功路径本身返回 {@code Mono.empty()}，于是比对成功也被当成"会话中没有 token"。
 * 单元测试看不出来时，是在隔离实例上真实 PUT /settings 时暴露的。
 */
class CsrfGuardTest {

    private static final String TOKEN = "a".repeat(64);

    private static final String OTHER_TOKEN = "b".repeat(64);

    private static final String ORIGIN = "http://127.0.0.1:18090";

    private HttpHeaders headers;

    private ServerWebExchange exchange;

    private Map<String, Object> attributes;

    private CsrfGuard guard;

    @BeforeEach
    void setUp() {
        OriginPolicy originPolicy = mock(OriginPolicy.class);
        when(originPolicy.expectedOrigin()).thenReturn(Mono.just(ORIGIN));
        guard = new CsrfGuard(originPolicy);

        headers = new HttpHeaders();
        attributes = new LinkedHashMap<>();
        WebSession session = mock(WebSession.class);
        when(session.getAttribute(anyString())).thenAnswer(inv -> attributes.get(inv.getArgument(0)));
        when(session.getAttributes()).thenReturn(attributes);

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getHeaders()).thenReturn(headers);
        exchange = mock(ServerWebExchange.class);
        when(exchange.getRequest()).thenReturn(request);
        when(exchange.getSession()).thenReturn(Mono.just(session));
    }

    @Test
    void jsonWriteWithCookieOriginAndMatchingTokenPasses() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        jsonWrite("SESSION=abc", ORIGIN, TOKEN);
        assertNull(guard.verify(exchange).block());
    }

    @Test
    void tokenIsIssuedOnceAndReused() {
        String first = CsrfTokens.issueOrReuse(exchange).block();
        String second = CsrfTokens.issueOrReuse(exchange).block();
        assertEquals(TOKEN.length(), first.length());
        assertEquals(first, second);
    }

    @Test
    void missingSessionTokenIsRejected() {
        jsonWrite("SESSION=abc", ORIGIN, TOKEN);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, error.code());
        assertTrue(error.getMessage().contains("会话中没有 CSRF token"), error.getMessage());
    }

    @Test
    void mismatchedTokenIsRejected() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, OTHER_TOKEN);
        jsonWrite("SESSION=abc", ORIGIN, TOKEN);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, error.code());
        assertTrue(error.getMessage().contains("不匹配"), error.getMessage());
    }

    @Test
    void missingHeaderIsRejected() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        jsonWrite("SESSION=abc", ORIGIN, null);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, error.code());
        assertTrue(error.getMessage().contains("缺少"), error.getMessage());
    }

    @Test
    void wrongOriginIsRejected() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        jsonWrite("SESSION=abc", "https://evil.example", TOKEN);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, error.code());
        assertTrue(error.getMessage().contains("Origin 与配置"), error.getMessage());
    }

    @Test
    void missingOriginWithCookieIsRejected() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        jsonWrite("SESSION=abc", null, TOKEN);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, error.code());
        assertTrue(error.getMessage().contains("必须携带 Origin"), error.getMessage());
    }

    @Test
    void nonJsonBodyIsRejected() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        headers.setContentType(MediaType.TEXT_PLAIN);
        headers.setContentLength(10);
        headers.add(HttpHeaders.COOKIE, "SESSION=abc");
        headers.add(HttpHeaders.ORIGIN, ORIGIN);
        headers.add(YuejianConstants.CSRF_HEADER, TOKEN);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, error.code());
    }

    @Test
    void multipartUploadWithMatchingBoundaryCookieOriginAndTokenPasses() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        headers.setContentType(MediaType.parseMediaType("multipart/form-data; boundary=abc123"));
        headers.setContentLength(64);
        headers.add(HttpHeaders.COOKIE, "SESSION=abc");
        headers.add(HttpHeaders.ORIGIN, ORIGIN);
        headers.add(YuejianConstants.CSRF_HEADER, TOKEN);

        assertNull(guard.verifyMultipart(exchange).block());
    }

    @Test
    void multipartRejectsJsonAndMissingContentType() {
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentLength(16);
        YuejianApiException json = assertThrows(YuejianApiException.class,
            () -> guard.verifyMultipart(exchange).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, json.code());
        assertTrue(json.getMessage().contains("multipart/form-data"), json.getMessage());

        headers = new HttpHeaders();
        when(exchange.getRequest().getHeaders()).thenReturn(headers);
        YuejianApiException none = assertThrows(YuejianApiException.class,
            () -> guard.verifyMultipart(exchange).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, none.code());
    }

    @Test
    void multipartStillRequiresOriginAndToken() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        headers.setContentType(MediaType.parseMediaType("multipart/form-data; boundary=abc123"));
        headers.setContentLength(64);
        headers.add(HttpHeaders.COOKIE, "SESSION=abc");
        YuejianApiException noOrigin = assertThrows(YuejianApiException.class,
            () -> guard.verifyMultipart(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, noOrigin.code());
        assertTrue(noOrigin.getMessage().contains("Origin"), noOrigin.getMessage());

        headers.add(HttpHeaders.ORIGIN, "https://evil.example");
        headers.add(YuejianConstants.CSRF_HEADER, TOKEN);
        YuejianApiException wrongOrigin = assertThrows(YuejianApiException.class,
            () -> guard.verifyMultipart(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, wrongOrigin.code());

        headers.set(HttpHeaders.ORIGIN, ORIGIN);
        headers.set(YuejianConstants.CSRF_HEADER, OTHER_TOKEN);
        YuejianApiException wrongToken = assertThrows(YuejianApiException.class,
            () -> guard.verifyMultipart(exchange).block());
        assertEquals(ApiErrorCode.CSRF_REJECTED, wrongToken.code());
    }

    @Test
    void jsonEndpointStillRejectsMultipart() {
        headers.setContentType(MediaType.parseMediaType("multipart/form-data; boundary=abc123"));
        headers.setContentLength(16);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> guard.verify(exchange).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, error.code());
        assertTrue(error.getMessage().contains("application/json"), error.getMessage());
    }

    @Test
    void originIsNotCheckedWithoutCookie() {
        attributes.put(YuejianConstants.CSRF_SESSION_ATTRIBUTE, TOKEN);
        jsonWrite(null, null, TOKEN);
        assertNull(guard.verify(exchange).block());
    }

    /** 构造一个 JSON 写请求（带 body、可带 Cookie/Origin/token）。 */
    private void jsonWrite(String cookie, String origin, String token) {
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentLength(16);
        if (cookie != null) {
            headers.add(HttpHeaders.COOKIE, cookie);
        }
        if (origin != null) {
            headers.add(HttpHeaders.ORIGIN, origin);
        }
        if (token != null) {
            headers.add(YuejianConstants.CSRF_HEADER, token);
        }
    }
}
