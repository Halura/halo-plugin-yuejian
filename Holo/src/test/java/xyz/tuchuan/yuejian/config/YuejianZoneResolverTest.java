package xyz.tuchuan.yuejian.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/**
 * T6：插件时区解析器 —— 合法值直接用，空值/非法值回退 Asia/Shanghai，
 * 同一个非法值只 WARN 一次。
 */
class YuejianZoneResolverTest {

    @Test
    @DisplayName("合法值 → 直接用该时区（UTC / America/Los_Angeles 各一个实例）")
    void validZoneIsUsed() {
        assertThat(resolver("UTC").resolve().block()).isEqualTo(ZoneId.of("UTC"));
        assertThat(resolver("America/Los_Angeles").resolve().block())
            .isEqualTo(ZoneId.of("America/Los_Angeles"));
        assertThat(resolver("Pacific/Kiritimati").resolve().block())
            .isEqualTo(ZoneId.of("Pacific/Kiritimati"));
    }

    @Test
    @DisplayName("空值 / 纯空白 → 回退 Asia/Shanghai")
    void blankFallsBackToDefault() {
        assertThat(resolver(null).resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(resolver("   ").resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));
    }

    @Test
    @DisplayName("非法值（Mars/Base）→ 回退 Asia/Shanghai，且同一个非法值只提示一次")
    void invalidFallsBackAndWarnsOncePerValue() {
        var resolver = resolver("Mars/Base");

        assertThat(resolver.resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(resolver.resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(resolver.resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));

        assertThat(resolver.lastWarnedInvalidValue()).isEqualTo("Mars/Base");
        assertThat(resolver.warnCount()).as("同一个非法值只 WARN 一次").isEqualTo(1);
    }

    @Test
    @DisplayName("读取配置失败 → 回退默认时区，不抛异常")
    void configFailureFallsBack() {
        var config = mock(YuejianConfigService.class);
        when(config.load()).thenReturn(Mono.error(new IllegalStateException("boom")));
        var resolver = new YuejianZoneResolver(config);

        assertThat(resolver.resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));
    }

    @Test
    @DisplayName("配置为空（Mono.empty）→ 回退默认时区")
    void emptyConfigFallsBack() {
        var config = mock(YuejianConfigService.class);
        when(config.load()).thenReturn(Mono.empty());
        var resolver = new YuejianZoneResolver(config);

        assertThat(resolver.resolve().block()).isEqualTo(ZoneId.of("Asia/Shanghai"));
    }

    private static YuejianZoneResolver resolver(String timeZone) {
        var config = mock(YuejianConfigService.class);
        var settings = new PublicSettings();
        settings.setTimeZone(timeZone);
        when(config.load()).thenReturn(Mono.just(settings));
        return new YuejianZoneResolver(config);
    }
}
