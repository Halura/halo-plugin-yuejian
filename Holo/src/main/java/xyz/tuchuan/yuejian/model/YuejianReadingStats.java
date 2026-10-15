package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import java.util.List;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 阅读统计快照。
 *
 * <p>metadata.name = {@code s-<sha256(periodKey)>}；同一 mode + periodKey 唯一，
 * 每个 mode 最多保留最近 {@link YuejianConstants#READING_STATS_KEEP_PER_MODE} 份。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianReadingStats.KIND,
    plural = YuejianReadingStats.PLURAL,
    singular = "yuejianreadingstats"
)
public class YuejianReadingStats extends AbstractExtension {

    public static final String KIND = "YuejianReadingStats";
    public static final String PLURAL = "yuejianreadingstats";

    public static final String MODE_WEEKLY = "weekly";
    public static final String MODE_MONTHLY = "monthly";
    public static final String MODE_ANNUALLY = "annually";
    public static final String MODE_OVERALL = "overall";

    /** overall 模式的固定 periodKey。 */
    public static final String OVERALL_PERIOD_KEY = "overall-current";

    private YuejianReadingStatsSpec spec;

    public YuejianReadingStatsSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianReadingStatsSpec spec) {
        this.spec = spec;
    }

    /** 统计字段。 */
    public static class YuejianReadingStatsSpec {

        /** weekly / monthly / annually / overall。 */
        private String mode;

        /** 请求基准时间；0 表示"当前周期"。 */
        private Long requestBaseTime;

        /** 周期键，由 mode + periodStart 推导，overall 固定为 overall-current。 */
        private String periodKey;

        private Instant periodStart;

        private Instant periodEnd;

        /** 周期内总阅读秒数。 */
        private Long totalReadSeconds;

        /** 周期内阅读天数。 */
        private Integer readDays;

        /** 日均阅读秒数。 */
        private Long dayAverageReadSeconds;

        /** 分日/分时桶。 */
        private List<StatBucket> buckets;

        /** 阅读条目摘要。 */
        private List<ReadSummary> readSummary;

        /** 分类占比。 */
        private List<CategoryShare> categories;

        private Instant fetchedAt;

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public Long getRequestBaseTime() {
            return requestBaseTime;
        }

        public void setRequestBaseTime(Long requestBaseTime) {
            this.requestBaseTime = requestBaseTime;
        }

        public String getPeriodKey() {
            return periodKey;
        }

        public void setPeriodKey(String periodKey) {
            this.periodKey = periodKey;
        }

        public Instant getPeriodStart() {
            return periodStart;
        }

        public void setPeriodStart(Instant periodStart) {
            this.periodStart = periodStart;
        }

        public Instant getPeriodEnd() {
            return periodEnd;
        }

        public void setPeriodEnd(Instant periodEnd) {
            this.periodEnd = periodEnd;
        }

        public Long getTotalReadSeconds() {
            return totalReadSeconds;
        }

        public void setTotalReadSeconds(Long totalReadSeconds) {
            this.totalReadSeconds = totalReadSeconds;
        }

        public Integer getReadDays() {
            return readDays;
        }

        public void setReadDays(Integer readDays) {
            this.readDays = readDays;
        }

        public Long getDayAverageReadSeconds() {
            return dayAverageReadSeconds;
        }

        public void setDayAverageReadSeconds(Long dayAverageReadSeconds) {
            this.dayAverageReadSeconds = dayAverageReadSeconds;
        }

        public List<StatBucket> getBuckets() {
            return buckets;
        }

        public void setBuckets(List<StatBucket> buckets) {
            this.buckets = buckets;
        }

        public List<ReadSummary> getReadSummary() {
            return readSummary;
        }

        public void setReadSummary(List<ReadSummary> readSummary) {
            this.readSummary = readSummary;
        }

        public List<CategoryShare> getCategories() {
            return categories;
        }

        public void setCategories(List<CategoryShare> categories) {
            this.categories = categories;
        }

        public Instant getFetchedAt() {
            return fetchedAt;
        }

        public void setFetchedAt(Instant fetchedAt) {
            this.fetchedAt = fetchedAt;
        }

        /** 一个统计桶；字段名沿用上游返回，不额外解释。 */
        public static class StatBucket {

            private String key;

            private Long readSeconds;

            private Integer readCount;

            public String getKey() {
                return key;
            }

            public void setKey(String key) {
                this.key = key;
            }

            public Long getReadSeconds() {
                return readSeconds;
            }

            public void setReadSeconds(Long readSeconds) {
                this.readSeconds = readSeconds;
            }

            public Integer getReadCount() {
                return readCount;
            }

            public void setReadCount(Integer readCount) {
                this.readCount = readCount;
            }
        }

        /** 单条目的阅读摘要；只放白名单字段，不含正文与私人笔记。 */
        public static class ReadSummary {

            private String entryId;

            private String title;

            private String author;

            private String coverUrl;

            private Long readSeconds;

            private Integer progressPercent;

            public String getEntryId() {
                return entryId;
            }

            public void setEntryId(String entryId) {
                this.entryId = entryId;
            }

            public String getTitle() {
                return title;
            }

            public void setTitle(String title) {
                this.title = title;
            }

            public String getAuthor() {
                return author;
            }

            public void setAuthor(String author) {
                this.author = author;
            }

            public String getCoverUrl() {
                return coverUrl;
            }

            public void setCoverUrl(String coverUrl) {
                this.coverUrl = coverUrl;
            }

            public Long getReadSeconds() {
                return readSeconds;
            }

            public void setReadSeconds(Long readSeconds) {
                this.readSeconds = readSeconds;
            }

            public Integer getProgressPercent() {
                return progressPercent;
            }

            public void setProgressPercent(Integer progressPercent) {
                this.progressPercent = progressPercent;
            }
        }

        /** 分类占比。 */
        public static class CategoryShare {

            private String category;

            private Long readSeconds;

            private Integer readCount;

            public String getCategory() {
                return category;
            }

            public void setCategory(String category) {
                this.category = category;
            }

            public Long getReadSeconds() {
                return readSeconds;
            }

            public void setReadSeconds(Long readSeconds) {
                this.readSeconds = readSeconds;
            }

            public Integer getReadCount() {
                return readCount;
            }

            public void setReadCount(Integer readCount) {
                this.readCount = readCount;
            }
        }
    }
}
