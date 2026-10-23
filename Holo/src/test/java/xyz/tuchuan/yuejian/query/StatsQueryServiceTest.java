package xyz.tuchuan.yuejian.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.config.YuejianZoneResolver;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * T06 §5.3 周期统计：mode 归一、当前周期 periodKey 过滤、同周期多份取最新、
 * 未同步 → NOT_FOUND（UNFETCHED）不冒充 0。
 */
class StatsQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T02:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final StatsRepository stats = Mockito.mock(StatsRepository.class);
    private final StatsQueryService service = service(CLOCK, "Asia/Shanghai");

    private StatsQueryService service(Clock clock, String timeZone) {
        var config = Mockito.mock(YuejianConfigService.class);
        var settings = new PublicSettings();
        settings.setTimeZone(timeZone);
        Mockito.when(config.load()).thenReturn(reactor.core.publisher.Mono.just(settings));
        return new StatsQueryService(stats, new YuejianZoneResolver(config), clock);
    }

    private static YuejianReadingStats stat(String mode, String periodKey, Instant fetchedAt,
                                            Long totalReadSeconds) {
        YuejianReadingStats s = new YuejianReadingStats();
        Metadata metadata = new Metadata();
        metadata.setName("stats-" + mode + "-" + periodKey + "-" + fetchedAt.toEpochMilli());
        s.setMetadata(metadata);
        YuejianReadingStats.YuejianReadingStatsSpec spec =
            new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode(mode);
        spec.setPeriodKey(periodKey);
        spec.setFetchedAt(fetchedAt);
        spec.setTotalReadSeconds(totalReadSeconds);
        s.setSpec(spec);
        return s;
    }

    @Test
    @DisplayName("mode 大小写不敏感；命中当前周期 periodKey")
    void modeNormalizationAndCurrentPeriod() {
        Mockito.when(stats.listByMode("weekly")).thenReturn(Flux.just(
            stat("weekly", "2026-W41", Instant.parse("2026-10-08T00:00:00Z"), 3600L)));
        var result = service.current("WEEKLY").block();
        assertThat(result).isNotNull();
        assertThat(result.getSpec().getPeriodKey()).isEqualTo("2026-W41");
        assertThat(result.getSpec().getTotalReadSeconds()).isEqualTo(3600L);
    }

    @Test
    @DisplayName("过期的旧周期记录不返回；未同步 → NOT_FOUND 带周期键")
    void oldPeriodIgnoredAndUnfetched404() {
        Mockito.when(stats.listByMode("weekly")).thenReturn(Flux.just(
            stat("weekly", "2026-W40", Instant.parse("2026-10-02T00:00:00Z"), 999L)));
        assertThatThrownBy(() -> service.current("weekly").block())
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.NOT_FOUND);
        try {
            service.current("weekly").block();
        } catch (YuejianApiException e) {
            assertThat(e.getMessage()).contains("2026-W41");
        }
    }

    @Test
    @DisplayName("同周期多份记录：取 fetchedAt 最新一份")
    void latestOfSamePeriod() {
        Mockito.when(stats.listByMode("weekly")).thenReturn(Flux.just(
            stat("weekly", "2026-W41", Instant.parse("2026-10-08T00:00:00Z"), 100L),
            stat("weekly", "2026-W41", Instant.parse("2026-10-09T00:00:00Z"), 200L)));
        var result = service.current("weekly").block();
        assertThat(result.getSpec().getTotalReadSeconds()).isEqualTo(200L);
    }

    @Test
    @DisplayName("mode 列表互不污染（monthly 不借 weekly 记录）")
    void modeIsolation() {
        Mockito.when(stats.listByMode("monthly")).thenReturn(Flux.just(
            stat("weekly", "2026-W41", Instant.parse("2026-10-08T00:00:00Z"), 1L)));
        assertThatThrownBy(() -> service.current("monthly").block())
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("不支持的统计周期（daily）与空 mode 拒绝")
    void unsupportedModeRejected() {
        assertThatThrownBy(() -> service.current("daily"))
            .isInstanceOf(YuejianApiException.class)
            .extracting(e -> ((YuejianApiException) e).code())
            .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.current(null))
            .isInstanceOf(YuejianApiException.class);
        assertThatThrownBy(() -> service.current("  "))
            .isInstanceOf(YuejianApiException.class);
    }

    @Test
    @DisplayName("T3：同一 periodKey 下同时有墓碑和存活对象 → 返回存活对象")
    void tombstoneAndLiveSameperiodKeyReturnsLive() {
        var live = stat("weekly", "2026-W41", Instant.parse("2026-10-08T00:00:00Z"), 3600L);
        var tombstone = stat("weekly", "2026-W41", Instant.parse("2026-10-09T00:00:00Z"), 9999L);
        tombstone.getMetadata().setDeletionTimestamp(Instant.parse("2026-10-22T14:13:04Z"));
        Mockito.when(stats.listByMode("weekly")).thenReturn(Flux.just(tombstone, live));

        var result = service.current("weekly").block();

        assertThat(result).isNotNull();
        assertThat(result.getMetadata().getDeletionTimestamp()).isNull();
        assertThat(result.getSpec().getTotalReadSeconds()).isEqualTo(3600L);
    }

    @Test
    @DisplayName("T3：同周期全是墓碑 → 仍为 NOT_FOUND（UNFETCHED），文案不变")
    void onlyTombstonesStillUnfetched404() {
        var tombstone = stat("weekly", "2026-W41", Instant.parse("2026-10-08T00:00:00Z"), 3600L);
        tombstone.getMetadata().setDeletionTimestamp(Instant.parse("2026-10-22T14:13:04Z"));
        Mockito.when(stats.listByMode("weekly")).thenReturn(Flux.just(tombstone));

        assertThatThrownBy(() -> service.current("weekly").block())
            .isInstanceOf(YuejianApiException.class)
            .satisfies(error -> {
                var api = (YuejianApiException) error;
                assertThat(api.code()).isEqualTo(ApiErrorCode.NOT_FOUND);
                assertThat(api.getMessage()).startsWith("UNFETCHED：统计周期 ");
                assertThat(api.getMessage()).endsWith(" 尚未同步");
            });
    }

    @Test
    @DisplayName("overall 周期键固定为 overall-current")
    void overallPeriodKey() {
        Mockito.when(stats.listByMode("overall")).thenReturn(Flux.just(
            stat("overall", "overall-current",
                Instant.parse("2026-10-08T00:00:00Z"), 42L)));
        var result = service.current("overall").block();
        assertThat(result.getSpec().getPeriodKey()).isEqualTo("overall-current");
    }
}
