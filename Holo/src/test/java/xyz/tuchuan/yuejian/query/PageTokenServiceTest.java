package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T06 发现分页 token（§5.3）：签名防篡改、绑定主人/种类/参数、10 分钟过期、
 * 附加状态原样带回、超长游标拒绝。
 */
class PageTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T00:00:00Z");
    private static final Instant NOW_10M = NOW.plus(Duration.ofMinutes(10));

    private PageTokenService mintService() {
        return new PageTokenService(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private PageTokenService parseService(Instant at) {
        return new PageTokenService(Clock.fixed(at, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("签发后解析回同一游标与状态")
    void mintParseRoundTrip() {
        PageTokenService service = mintService();
        String token = service.mint("owner", "SEARCH", PageTokenService.paramsHash("q", "abc"),
            "cursor-1", "session-x");
        var parsed = service.parse(token, "owner", "SEARCH", PageTokenService.paramsHash("q", "abc")).block();
        assertThat(parsed).isNotNull();
        assertThat(parsed.cursor()).isEqualTo("cursor-1");
        assertThat(parsed.state()).isEqualTo("session-x");
    }

    @Test
    @DisplayName("10 分钟后过期：PAGE_TOKEN_INVALID")
    void expiry() {
        PageTokenService service = mintService();
        String token = service.mint("owner", "SEARCH", PageTokenService.paramsHash("q"), "c1");
        PageTokenService later = parseService(NOW_10M.plusSeconds(1));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> later.parse(token, "owner", "SEARCH", PageTokenService.paramsHash("q")).block())
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("篡改 payload 拒绝")
    void tampered() {
        PageTokenService service = mintService();
        String token = service.mint("owner", "SEARCH", PageTokenService.paramsHash("q"), "c1");
        int dot = token.indexOf('.');
        String payload = new String(java.util.Base64.getUrlDecoder().decode(token.substring(0, dot)));
        String tampered = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.replace("c1", "c9").getBytes())
            + "." + token.substring(dot + 1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.parse(tampered, "owner", "SEARCH", PageTokenService.paramsHash("q")).block())
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("跨主人/跨查询/跨参数拒绝")
    void crossBinding() {
        PageTokenService service = mintService();
        String token = service.mint("owner", "SEARCH", PageTokenService.paramsHash("q"), "c1");
        assertThatThrownBy(() -> service.parse(token, "other", "SEARCH",
            PageTokenService.paramsHash("q")).block()).isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.parse(token, "owner", "SIMILAR",
            PageTokenService.paramsHash("q")).block()).isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.parse(token, "owner", "SEARCH",
            PageTokenService.paramsHash("other")).block()).isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("超长游标 mint 即拒绝（VALIDATION_FAILED）")
    void oversizedCursorMintRejected() {
        PageTokenService service = mintService();
        assertThatThrownBy(() -> service.mint("owner", "SEARCH",
            PageTokenService.paramsHash("q"), "x".repeat(200)))
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("重启后（新密钥）旧 token 全部失效")
    void restartInvalidatesAll() {
        PageTokenService service = mintService();
        String token = service.mint("owner", "SEARCH", PageTokenService.paramsHash("q"), "c1");
        var parsed = service.parse(token, "owner", "SEARCH", PageTokenService.paramsHash("q")).block();
        assertThat(parsed).isNotNull();
        // 新实例=新随机密钥（同一时钟，仅密钥不同）
        assertThatThrownBy(() -> parseService(NOW)
            .parse(token, "owner", "SEARCH", PageTokenService.paramsHash("q")).block())
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("缺 s 字段或格式损坏拒绝")
    void malformedRejected() {
        PageTokenService service = mintService();
        assertThatThrownBy(() -> service.parse("not-a-token", "owner", "SEARCH",
            PageTokenService.paramsHash("q")).block()).isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.parse("", "owner", "SEARCH",
            PageTokenService.paramsHash("q")).block()).isInstanceOf(YuejianApiException.class);
    }
}
