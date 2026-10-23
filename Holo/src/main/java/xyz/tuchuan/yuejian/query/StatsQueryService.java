package xyz.tuchuan.yuejian.query;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.config.YuejianZoneResolver;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.StatsPeriod;

/**
 * 四周期阅读统计（§5.3 GET O/stats）。
 *
 * <p>首版只查「当前周期」：mode ∈ weekly/monthly/annually/overall，按**插件设置里的时区**
 * 计算当前 periodKey，命中本地已同步记录即返回（缓存），否则 NOT_FOUND（UNFETCHED）。
 * 不接受任意起止日期；本服务零出站——统计只由同步作业落库（T04 口径）。
 */
@Component
public class StatsQueryService {

    private final StatsRepository stats;
    private final YuejianZoneResolver zones;
    private final Clock clock;

    public StatsQueryService(StatsRepository stats, YuejianZoneResolver zones, Clock clock) {
        this.stats = stats;
        this.zones = zones;
        this.clock = clock;
    }

    /** @param mode weekly / monthly / annually / overall（大小写不敏感） */
    public Mono<YuejianReadingStats> current(String mode) {
        String normalized = mode == null || mode.isBlank()
            ? null : mode.trim().toLowerCase(Locale.ROOT);
        if (normalized == null || !StatsPeriod.isSupported(normalized)) {
            throw YuejianApiException.validationFailed(
                "不支持的统计周期：" + mode + "（只允许 weekly/monthly/annually/overall）");
        }
        // T6：周期键必须用插件设置里的时区算，和写入侧（LibrarySyncService -> StatsSyncService）同源。
        // 修复前这里硬编码 Asia/Shanghai，主人改了时区就会出现"同步成功但查不到"。
        return zones.resolve().flatMap(zone -> {
            StatsPeriod period = StatsPeriod.of(normalized, clock.instant(), zone);
            // T3：仓储的 listByMode 已过滤墓碑；这里再挡一层，保证"全部是墓碑"时走 UNFETCHED 而不是返回已删数据。
            return ExtensionLiveness.liveOnly(stats.listByMode(normalized))
                .filter(stat -> Objects.equals(periodKeyOf(stat), period.periodKey()))
                .sort(Comparator.comparing(stat -> fetchedAtOf(stat),
                    Comparator.nullsLast(Comparator.reverseOrder())))
                .next()
                .switchIfEmpty(Mono.error(YuejianApiException.notFound(
                    "UNFETCHED：统计周期 " + period.periodKey() + " 尚未同步")));
        });
    }

    private static String periodKeyOf(YuejianReadingStats stat) {
        return stat.getSpec().getPeriodKey();
    }

    private static java.time.Instant fetchedAtOf(YuejianReadingStats stat) {
        return stat.getSpec().getFetchedAt();
    }
}
