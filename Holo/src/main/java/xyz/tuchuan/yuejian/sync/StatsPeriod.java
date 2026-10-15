package xyz.tuchuan.yuejian.sync;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.WeekFields;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;

/**
 * 统计周期推导（DEVELOPMENT_PLAN.md §2.4 第 6/7 条）。
 *
 * <p>只支持四种固定周期，不接受任意起止日期：weekly 用 ISO 周（周一起）、monthly 用自然月、
 * annually 用自然年、overall 是累计（没有周期边界）。周期键同时决定本地记录名
 * {@code s-<sha256(periodKey)>}，同一周期重复同步是覆盖同一条记录，不会堆出多份。
 */
public record StatsPeriod(String mode, String periodKey, Instant start, Instant end) {

    public static final String MODE_WEEKLY = YuejianReadingStats.MODE_WEEKLY;
    public static final String MODE_MONTHLY = YuejianReadingStats.MODE_MONTHLY;
    public static final String MODE_ANNUALLY = YuejianReadingStats.MODE_ANNUALLY;
    public static final String MODE_OVERALL = YuejianReadingStats.MODE_OVERALL;

    /** 四种模式，按 weekly/monthly/annually/overall 固定顺序。 */
    public static final java.util.List<String> MODES =
        java.util.List.of(MODE_WEEKLY, MODE_MONTHLY, MODE_ANNUALLY, MODE_OVERALL);

    public static boolean isSupported(String mode) {
        return MODES.contains(mode);
    }

    /** 由 mode 与"现在"推导周期；时区取自配置（默认 Asia/Shanghai）。 */
    public static StatsPeriod of(String mode, Instant now, ZoneId zone) {
        ZoneId effectiveZone = zone == null ? ZoneId.of("Asia/Shanghai") : zone;
        ZonedDateTime at = now.atZone(effectiveZone);
        return switch (mode) {
            case MODE_WEEKLY -> {
                WeekFields weekFields = WeekFields.ISO;
                int week = at.get(weekFields.weekOfWeekBasedYear());
                int weekYear = at.get(weekFields.weekBasedYear());
                ZonedDateTime start = at.with(DayOfWeek.MONDAY).toLocalDate().atStartOfDay(effectiveZone);
                yield new StatsPeriod(mode, String.format("%d-W%02d", weekYear, week),
                    start.toInstant(), start.plusDays(7).toInstant());
            }
            case MODE_MONTHLY -> {
                ZonedDateTime start = at.withDayOfMonth(1).toLocalDate().atStartOfDay(effectiveZone);
                yield new StatsPeriod(mode, String.format("%04d-%02d", start.getYear(),
                    start.getMonthValue()), start.toInstant(), start.plusMonths(1).toInstant());
            }
            case MODE_ANNUALLY -> {
                ZonedDateTime start = at.withDayOfYear(1).toLocalDate().atStartOfDay(effectiveZone);
                yield new StatsPeriod(mode, String.format("%04d", start.getYear()),
                    start.toInstant(), start.plusYears(1).toInstant());
            }
            case MODE_OVERALL -> new StatsPeriod(mode,
                YuejianReadingStats.OVERALL_PERIOD_KEY, null, null);
            default -> throw new SyncProtocolException("不支持的统计周期：" + mode);
        };
    }
}
