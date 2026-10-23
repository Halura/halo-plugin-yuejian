package xyz.tuchuan.yuejian.sync;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianReadingStats;
import xyz.tuchuan.yuejian.repository.StatsRepository;
import xyz.tuchuan.yuejian.support.StableIds;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.dto.ReadingStats;

/**
 * §4.3-⑧：刷新周/月/年/总四份统计，<strong>各自独立成功失败</strong>。
 *
 * <p>口径（§2.4）：总时长取上游 {@code totalReadTime}（秒），<strong>不把桶求和当总量</strong>；
 * {@code readStat.counts} 是上游原文；桶保留上游的键（日桶/月桶）而不是重新编号。
 * 一份统计失败不会覆盖旧的那一份（只 upsert 成功的那几个周期）。
 */
@Component
public class StatsSyncService {

    private final WereadApi api;
    private final StatsRepository stats;

    public StatsSyncService(WereadApi api, StatsRepository stats) {
        this.api = api;
        this.stats = stats;
    }

    public Mono<ComponentOutcome> sync(String runId, Instant now, ZoneId zone) {
        return Flux.fromIterable(StatsPeriod.MODES)
            .concatMap(mode -> syncOne(mode, now, zone))
            .collectList()
            .map(this::summarize);
    }

    private Mono<ModeResult> syncOne(String mode, Instant now, ZoneId zone) {
        StatsPeriod period = StatsPeriod.of(mode, now, zone);
        Long baseTime = period.start() == null ? 0L : period.start().getEpochSecond();
        String name = StableIds.statsId(period.periodKey());
        return api.readData(mode, baseTime)
            .filter(Objects::nonNull)
            .switchIfEmpty(Mono.error(xyz.tuchuan.yuejian.weread.WereadException
                .badResponse("统计接口未返回 " + mode + " 数据")))
            .flatMap(reading -> stats.upsert(name, toSpec(period, baseTime, reading, now))
                .flatMap(result -> {
                    if (result.isSkipped()) {
                        // T4：name 还是墓碑 → 本次不写，记为「组件未更新」（沿用部分成功机制）
                        return Mono.just(ModeResult.skipped(mode, period.periodKey(),
                            "统计记录正在删除（墓碑未释放），本次未更新"));
                    }
                    return stats.pruneToKeep(mode, YuejianConstants.READING_STATS_KEEP_PER_MODE)
                        .thenReturn(ModeResult.succeeded(mode, period.periodKey(), 1));
                }))
            .defaultIfEmpty(ModeResult.failed(mode, period.periodKey(),
                "上游未返回数据（不写入，保留旧统计）"))
            .onErrorResume(throwable -> Mono.just(ModeResult.failed(mode, period.periodKey(),
                ComponentOutcome.describe(throwable))));
    }

    private YuejianReadingStats.YuejianReadingStatsSpec toSpec(StatsPeriod period, Long baseTime,
        ReadingStats reading, Instant now) {
        YuejianReadingStats.YuejianReadingStatsSpec spec =
            new YuejianReadingStats.YuejianReadingStatsSpec();
        spec.setMode(period.mode());
        spec.setRequestBaseTime(baseTime);
        spec.setPeriodKey(period.periodKey());
        spec.setPeriodStart(period.start());
        spec.setPeriodEnd(period.end());
        spec.setTotalReadSeconds(reading.totalReadTimeOrNull());
        spec.setReadDays(reading.readDaysOrNull());
        spec.setDayAverageReadSeconds(reading.dayAverageReadTime());
        spec.setBuckets(buckets(reading));
        spec.setReadSummary(readSummary(reading));
        spec.setCategories(categories(reading));
        spec.setFetchedAt(now);
        return spec;
    }

    /** 桶保留上游的键（§2.4：周/月为日桶、年为月桶、overall 为年桶）；键按可解析的数值排序。 */
    private static List<YuejianReadingStats.YuejianReadingStatsSpec.StatBucket> buckets(
        ReadingStats reading) {
        Map<String, Long> readTimes = reading.readTimes();
        if (readTimes == null || readTimes.isEmpty()) {
            return List.of();
        }
        List<String> keys = new ArrayList<>(readTimes.keySet());
        keys.sort((left, right) -> {
            Long a = parseLong(left);
            Long b = parseLong(right);
            if (a != null && b != null) {
                return Long.compare(a, b);
            }
            return left.compareTo(right);
        });
        List<YuejianReadingStats.YuejianReadingStatsSpec.StatBucket> result = new ArrayList<>();
        for (String key : keys) {
            YuejianReadingStats.YuejianReadingStatsSpec.StatBucket bucket =
                new YuejianReadingStats.YuejianReadingStatsSpec.StatBucket();
            bucket.setKey(key);
            bucket.setReadSeconds(readTimes.get(key));
            result.add(bucket);
        }
        return result;
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static List<YuejianReadingStats.YuejianReadingStatsSpec.ReadSummary> readSummary(
        ReadingStats reading) {
        if (reading.readLongest() == null) {
            return List.of();
        }
        List<YuejianReadingStats.YuejianReadingStatsSpec.ReadSummary> result = new ArrayList<>();
        for (ReadingStats.Longest longest : reading.readLongest()) {
            if (longest == null) {
                continue;
            }
            YuejianReadingStats.YuejianReadingStatsSpec.ReadSummary summary =
                new YuejianReadingStats.YuejianReadingStatsSpec.ReadSummary();
            if (longest.book() != null) {
                summary.setEntryId(StableIds.entryId(ShelfItem.TYPE_BOOK, longest.book().bookId()));
                summary.setTitle(longest.book().title());
                summary.setAuthor(longest.book().author());
                summary.setCoverUrl(longest.book().cover());
            } else if (longest.album() != null) {
                summary.setEntryId(StableIds.entryId(ShelfItem.TYPE_ALBUM,
                    longest.album().albumId()));
                summary.setTitle(longest.album().name());
                summary.setAuthor(longest.album().authorName());
                summary.setCoverUrl(longest.album().cover());
            }
            summary.setReadSeconds(longest.readTime() != null
                ? longest.readTime() : longest.recordReadingTime());
            result.add(summary);
        }
        return result;
    }

    private static List<YuejianReadingStats.YuejianReadingStatsSpec.CategoryShare> categories(
        ReadingStats reading) {
        if (reading.preferCategory() == null) {
            return List.of();
        }
        List<YuejianReadingStats.YuejianReadingStatsSpec.CategoryShare> result = new ArrayList<>();
        for (ReadingStats.Category category : reading.preferCategory()) {
            if (category == null) {
                continue;
            }
            YuejianReadingStats.YuejianReadingStatsSpec.CategoryShare share =
                new YuejianReadingStats.YuejianReadingStatsSpec.CategoryShare();
            share.setCategory(category.categoryTitle() != null
                ? category.categoryTitle()
                : (category.categoryId() == null ? null : String.valueOf(category.categoryId())));
            share.setReadSeconds(category.readingTime());
            share.setReadCount(category.readingCount());
            result.add(share);
        }
        return result;
    }

    private ComponentOutcome summarize(List<ModeResult> results) {
        int ok = 0;
        List<String> problems = new ArrayList<>();
        Map<String, String> keys = new LinkedHashMap<>();
        for (ModeResult result : results) {
            if (result.ok()) {
                ok++;
                keys.put(result.mode(), result.periodKey());
            } else {
                problems.add(result.mode() + "：" + result.message());
            }
        }
        if (problems.isEmpty()) {
            return ComponentOutcome.succeeded(SyncComponent.STATS, ok,
                "四份统计均已刷新：" + keys);
        }
        boolean allSkipped = results.stream().allMatch(ModeResult::skipped);
        if (allSkipped) {
            // 全是墓碑未释放：不是上游失败，记为「组件未更新」（沿用部分成功机制里的跳过态）
            return ComponentOutcome.skipped(SyncComponent.STATS,
                "统计记录正在删除（墓碑未释放），本次未更新：" + String.join("；", problems));
        }
        return ComponentOutcome.failed(SyncComponent.STATS, ok,
            "部分统计未刷新（保留旧数据）：" + String.join("；", problems));
    }

    private record ModeResult(String mode, String periodKey, boolean ok, String message,
        int itemCount, boolean skipped) {

        static ModeResult succeeded(String mode, String periodKey, int itemCount) {
            return new ModeResult(mode, periodKey, true, null, itemCount, false);
        }

        static ModeResult skipped(String mode, String periodKey, String message) {
            return new ModeResult(mode, periodKey, false, message, 0, true);
        }

        static ModeResult failed(String mode, String periodKey, String message) {
            return new ModeResult(mode, periodKey, false, message, 0, false);
        }
    }
}
