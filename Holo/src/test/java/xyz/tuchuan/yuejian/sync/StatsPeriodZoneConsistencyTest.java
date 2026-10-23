package xyz.tuchuan.yuejian.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.config.YuejianZoneResolver;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.query.StatsQueryService;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T6 核心回归：写入侧（{@link StatsPeriod#of}）与读取侧（{@link StatsQueryService#current}）
 * 在同一个时刻、同一个插件时区下必须算出**同一个 periodKey**。
 *
 * <p>修复前读取侧硬编码 Asia/Shanghai：主人把时区设成 UTC 或 America/Los_Angeles 时，
 * 写入侧算出的 key 与读取侧不同，表现为"同步成功但主人接口查不到"。
 *
 * <p>测试不修改 JVM 默认时区：时区一律显式传入，Clock 固定为 UTC。
 */
class StatsPeriodZoneConsistencyTest {

    private static final List<String> ZONES =
        List.of("Asia/Shanghai", "UTC", "America/Los_Angeles");

    @Test
    @DisplayName("方案列出的周/月/年边界：三个时区的写入侧 key 与方案一致")
    void writeSideKeysMatchPlan() {
        // weekly：上海已跨到周一，UTC / 洛杉矶仍在周日
        assertThat(writeKey("weekly", "2026-10-25T16:30:00Z", "Asia/Shanghai")).isEqualTo("2026-W44");
        assertThat(writeKey("weekly", "2026-10-25T16:30:00Z", "UTC")).isEqualTo("2026-W43");
        assertThat(writeKey("weekly", "2026-10-25T16:30:00Z", "America/Los_Angeles"))
            .isEqualTo("2026-W43");

        // monthly：上海已跨月
        assertThat(writeKey("monthly", "2026-10-31T16:30:00Z", "Asia/Shanghai")).isEqualTo("2026-11");
        assertThat(writeKey("monthly", "2026-10-31T16:30:00Z", "UTC")).isEqualTo("2026-10");

        // 年度 + ISO 周年：上海年度已跨到 2027，但 ISO 周仍属 2026（2026-W53），不得出现 2027-W53 / 2027-W00
        assertThat(writeKey("annually", "2026-12-31T16:30:00Z", "Asia/Shanghai")).isEqualTo("2027");
        assertThat(writeKey("weekly", "2026-12-31T16:30:00Z", "Asia/Shanghai"))
            .isEqualTo("2026-W53");
        assertThat(writeKey("annually", "2026-12-31T16:30:00Z", "UTC")).isEqualTo("2026");
        assertThat(writeKey("weekly", "2026-12-31T16:30:00Z", "UTC")).isEqualTo("2026-W53");
    }

    @Test
    @DisplayName("核心回归：三时区下写入侧与读取侧对每个边界时刻算出同一个 key")
    void writeAndReadAgreeOnEveryBoundary() {
        List<Instant> boundaries = List.of(
            Instant.parse("2026-10-25T16:30:00Z"),      // 周边界
            Instant.parse("2026-10-31T16:30:00Z"),      // 月边界
            Instant.parse("2026-12-31T16:30:00Z"),      // 年度 + ISO 周年
            Instant.parse("2026-10-25T23:59:59.999Z"),  // 本地 23:59:59.999
            Instant.parse("2026-10-26T00:00:00.000Z"),  // 本地 00:00:00.000
            Instant.parse("2026-03-08T10:30:00Z"),      // 洛杉矶春季前跳
            Instant.parse("2026-11-01T08:30:00Z"),      // 洛杉矶秋季回拨（第一次 01:30）
            Instant.parse("2026-11-01T09:30:00Z"),      // 洛杉矶秋季回拨（第二次 01:30）
            Instant.parse("2028-02-29T12:00:00Z")       // 闰日
        );
        for (String zoneName : ZONES) {
            ZoneId zone = ZoneId.of(zoneName);
            for (String mode : List.of("weekly", "monthly", "annually")) {
                for (Instant instant : boundaries) {
                    String writeKey = StatsPeriod.of(mode, instant, zone).periodKey();
                    assertThat(readBack(mode, instant, zoneName, writeKey))
                        .as("时区 %s / %s / %s：读写两侧 key 必须一致（写入侧 = %s）",
                            zoneName, mode, instant, writeKey)
                        .isTrue();
                }
            }
        }
    }

    @Test
    @DisplayName("读取侧确实用了插件时区：换一个时区的 key 就读不到（修复前的缺陷会在这里暴露）")
    void readSideIsZoneSensitive() {
        Instant instant = Instant.parse("2026-10-25T16:30:00Z");
        String shanghaiKey = writeKey("weekly", instant, "Asia/Shanghai");
        String utcKey = writeKey("weekly", instant, "UTC");
        assertThat(shanghaiKey).isNotEqualTo(utcKey);

        // 插件时区=UTC 时，仓库里放上海的 key → 必须查不到（UNFETCHED）
        assertThat(readBack("weekly", instant, "UTC", shanghaiKey)).isFalse();
        // 换成 UTC 的 key → 查得到
        assertThat(readBack("weekly", instant, "UTC", utcKey)).isTrue();
    }

    @Test
    @DisplayName("极端偏移：Pacific/Kiritimati(+14) 与 Pacific/Pago_Pago(-11) 读写一致且方向正确")
    void extremeOffsets() {
        Instant instant = Instant.parse("2026-10-25T12:00:00Z");
        // +14 已经是 10-26（周一，新的一周）；-11 还是 10-25（周日）
        assertThat(StatsPeriod.of("weekly", instant, ZoneId.of("Pacific/Kiritimati"))
            .periodKey()).isEqualTo("2026-W44");
        assertThat(StatsPeriod.of("weekly", instant, ZoneId.of("Pacific/Pago_Pago"))
            .periodKey()).isEqualTo("2026-W43");
        for (String zone : List.of("Pacific/Kiritimati", "Pacific/Pago_Pago")) {
            String key = StatsPeriod.of("weekly", instant, ZoneId.of(zone)).periodKey();
            assertThat(readBack("weekly", instant, zone, key)).isTrue();
        }
    }

    @Test
    @DisplayName("overall 在任何时区都是 overall-current（读写一致）")
    void overallIsZoneIndependent() {
        Instant instant = Instant.parse("2026-10-25T16:30:00Z");
        for (String zone : ZONES) {
            assertThat(StatsPeriod.of("overall", instant, ZoneId.of(zone)).periodKey())
                .isEqualTo(YuejianReadingStats.OVERALL_PERIOD_KEY);
            assertThat(readBack("overall", instant, zone, YuejianReadingStats.OVERALL_PERIOD_KEY))
                .isTrue();
        }
    }

    @Test
    @DisplayName("非法时区设置：读写两侧都回退 Asia/Shanghai（不会一侧上海一侧别的）")
    void invalidSettingFallsBackOnBothSides() {
        Instant instant = Instant.parse("2026-10-25T16:30:00Z");
        String shanghaiKey = StatsPeriod.of("weekly", instant, ZoneId.of("Asia/Shanghai"))
            .periodKey();
        // 写入侧：调用方拿到的是 resolver 解析后的 ZoneId（非法值已在 resolver 里回退）
        var config = mock(YuejianConfigService.class);
        var settings = new PublicSettings();
        settings.setTimeZone("Mars/Base");
        when(config.load()).thenReturn(Mono.just(settings));
        ZoneId resolved = new YuejianZoneResolver(config).resolve().block();
        assertThat(resolved).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(StatsPeriod.of("weekly", instant, resolved).periodKey()).isEqualTo(shanghaiKey);
        // 读取侧：同样回退
        assertThat(readBack("weekly", instant, "Mars/Base", shanghaiKey)).isTrue();
    }

    @Test
    @DisplayName("StatsPeriod.of 的 null 时区回退保持不变（Asia/Shanghai）")
    void nullZoneFallbackUnchanged() {
        Instant instant = Instant.parse("2026-10-25T16:30:00Z");
        assertThat(StatsPeriod.of("weekly", instant, null).periodKey())
            .isEqualTo(StatsPeriod.of("weekly", instant, ZoneId.of("Asia/Shanghai")).periodKey());
    }

    // ---------------------------------------------------------------- 工具

    private static String writeKey(String mode, String instant, String zone) {
        return writeKey(mode, Instant.parse(instant), zone);
    }

    private static String writeKey(String mode, Instant instant, String zone) {
        return StatsPeriod.of(mode, instant, ZoneId.of(zone)).periodKey();
    }

    /**
     * 读取侧：把给定 key 放进"仓储"，用同一个时刻与同一个插件时区查一次。
     * 查得到 = 读取侧算出了同一个 key。
     */
    private static boolean readBack(String mode, Instant instant, String timeZone, String key) {
        StatsRepository stats = mock(StatsRepository.class);
        when(stats.listByMode(anyString())).thenReturn(Flux.just(stats(mode, key, instant)));
        StatsQueryService service = new StatsQueryService(stats,
            resolver(timeZone), Clock.fixed(instant, ZoneOffset.UTC));
        try {
            return service.current(mode).block() != null;
        } catch (YuejianApiException error) {
            assertThat(error.code()).isEqualTo(ApiErrorCode.NOT_FOUND);
            return false;
        }
    }

    private static YuejianZoneResolver resolver(String timeZone) {
        var config = mock(YuejianConfigService.class);
        var settings = new PublicSettings();
        settings.setTimeZone(timeZone);
        when(config.load()).thenReturn(Mono.just(settings));
        return new YuejianZoneResolver(config);
    }

    private static YuejianReadingStats stats(String mode, String periodKey, Instant fetchedAt) {
        var stats = new YuejianReadingStats();
        var metadata = new Metadata();
        metadata.setName("s-" + periodKey);
        stats.setMetadata(metadata);
        var spec = new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode(mode);
        spec.setPeriodKey(periodKey);
        spec.setFetchedAt(fetchedAt);
        spec.setTotalReadSeconds(1L);
        stats.setSpec(spec);
        return stats;
    }
}
