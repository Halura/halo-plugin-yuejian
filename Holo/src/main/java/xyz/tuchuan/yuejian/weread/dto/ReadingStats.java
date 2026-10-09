package xyz.tuchuan.yuejian.weread.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import xyz.tuchuan.yuejian.weread.WereadJson;

/**
 * {@code /readdata/detail} 的阅读统计（§7.2-8、§2.4 单位口径）。
 *
 * <p>换算口径（不得改写）：
 * <ul>
 *   <li>{@code totalReadTime} 是<b>秒</b>，是总量的唯一来源；{@code readTimes} 只用于图表/交叉校验，
 *       <b>不能把截断桶的求和当总量</b>；</li>
 *   <li>{@code readTimes} 的键是分桶起始时间戳：周/月模式按天、年度按天（可选 {@code dailyReadTimes}）、
 *       {@code overall} 按年；</li>
 *   <li>{@code dayAverageReadTime} 是<b>自然日</b>平均，不是有效阅读日平均；有效阅读天数看 {@code readDays}；</li>
 *   <li>{@code compare} 是"相对上期的比例"（0.2 ≈ +20%），<b>不是百分比</b>；</li>
 *   <li>{@code preferCategory.val} 是<b>相对权重</b>，不是份额百分比；</li>
 *   <li>{@code preferAuthor.readTime} 是<b>上游格式化字符串</b>（如 "5小时30分钟"），不是秒；</li>
 *   <li>{@code readStat[].counts} 保留上游原文（如 "12本"）；<b>没有可用结构化数量时不靠正则伪造数值</b>；</li>
 *   <li>没有值与真实 0 必须区分：所有计数保持可空。</li>
 * </ul>
 *
 * <p>刻意<b>不解析</b>的字段：{@code rank}（好友排行，不展示）、{@code medals}/{@code preferBooks}/
 * {@code yearReport}/{@code annualList20xx}（活动性字段，不作为通用依赖）。这些字段在上游存在，
 * 但本地模型不承诺它们，记录为 UNKNOWN。
 *
 * <p>UNKNOWN：{@code preferTime} 的 24 个数值单位（小时或秒）与 {@code readRate} 的
 * 存在条件之外的口径未在快照中证实，因此原样保留、不做换算。
 */
public record ReadingStats(
    Long baseTime,
    Map<String, Long> readTimes,
    Map<String, Long> dailyReadTimes,
    Integer readDays,
    Long totalReadTime,
    Long dayAverageReadTime,
    Double compare,
    List<Longest> readLongest,
    List<Stat> readStat,
    List<Category> preferCategory,
    String preferCategoryWord,
    List<Long> preferTime,
    String preferTimeWord,
    List<Author> preferAuthor,
    Integer authorCount,
    List<Publisher> preferPublisher,
    List<Cp> preferCp,
    Double readRate,
    Long wrReadTime,
    Long wrListenTime,
    Long registTime,
    Long recordReadingTime,
    String readRecordsWord,
    String readDistributionWord,
    List<Integer> readTimeGears,
    Integer styleType
) {

    public ReadingStats {
        readTimes = Map.copyOf(readTimes);
        dailyReadTimes = Map.copyOf(dailyReadTimes);
        readLongest = List.copyOf(readLongest);
        readStat = List.copyOf(readStat);
        preferCategory = List.copyOf(preferCategory);
        preferTime = List.copyOf(preferTime);
        preferAuthor = List.copyOf(preferAuthor);
        preferPublisher = List.copyOf(preferPublisher);
        preferCp = List.copyOf(preferCp);
        readTimeGears = List.copyOf(readTimeGears);
    }

    public static ReadingStats fromJson(JsonNode root) {
        List<Longest> longest = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "readLongest")) {
            longest.add(new Longest(
                BookBrief.fromJson(WereadJson.object(item, "book")),
                AlbumBrief.fromJson(WereadJson.object(item, "albumInfo")),
                WereadJson.longValue(item, "readTime"),
                WereadJson.longValue(item, "recordReadingTime"),
                WereadJson.stringList(item, "tags")));
        }
        List<Stat> stats = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "readStat")) {
            stats.add(new Stat(WereadJson.text(item, "stat"), WereadJson.text(item, "counts"),
                WereadJson.integer(item, "scheme")));
        }
        List<Category> categories = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "preferCategory")) {
            categories.add(new Category(
                WereadJson.integer(item, "categoryId"),
                WereadJson.text(item, "categoryTitle"),
                WereadJson.integer(item, "parentCategoryId"),
                WereadJson.text(item, "parentCategoryTitle"),
                WereadJson.decimal(item, "val"),
                WereadJson.longValue(item, "readingTime"),
                WereadJson.integer(item, "readingCount"),
                WereadJson.integer(item, "categoryType")));
        }
        List<Long> preferTime = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "preferTime")) {
            if (item.isIntegralNumber()) {
                preferTime.add(item.longValue());
            }
        }
        List<Author> authors = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "preferAuthor")) {
            authors.add(new Author(WereadJson.text(item, "authorId"), WereadJson.text(item, "name"),
                WereadJson.integer(item, "count"),
                // 上游这里是格式化字符串（"5小时30分钟"），不是秒：原样保留。
                WereadJson.text(item, "readTime"),
                WereadJson.flag(item, "user")));
        }
        List<Publisher> publishers = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "preferPublisher")) {
            publishers.add(new Publisher(WereadJson.text(item, "name"),
                WereadJson.integer(item, "count")));
        }
        List<Cp> cps = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "preferCp")) {
            cps.add(new Cp(WereadJson.integer(item, "count"),
                // copyrightInfo 的内层结构未证实：只在是文本时保留，其余记 UNKNOWN。
                WereadJson.text(item, "copyrightInfo")));
        }
        List<Integer> gears = new ArrayList<>();
        for (JsonNode item : WereadJson.array(root, "readTimeGears")) {
            if (item.isIntegralNumber()) {
                gears.add(item.intValue());
            }
        }
        return new ReadingStats(
            WereadJson.longValue(root, "baseTime"),
            WereadJson.longMap(root, "readTimes"),
            WereadJson.longMap(root, "dailyReadTimes"),
            WereadJson.integer(root, "readDays"),
            WereadJson.longValue(root, "totalReadTime"),
            WereadJson.longValue(root, "dayAverageReadTime"),
            WereadJson.decimal(root, "compare"),
            longest,
            stats,
            categories,
            WereadJson.text(root, "preferCategoryWord"),
            preferTime,
            WereadJson.text(root, "preferTimeWord"),
            authors,
            WereadJson.integer(root, "authorCount"),
            publishers,
            cps,
            WereadJson.decimal(root, "readRate"),
            WereadJson.longValue(root, "wrReadTime"),
            WereadJson.longValue(root, "wrListenTime"),
            WereadJson.longValue(root, "registTime"),
            WereadJson.longValue(root, "recordReadingTime"),
            WereadJson.text(root, "readRecordsWord"),
            WereadJson.text(root, "readDistributionWord"),
            gears,
            WereadJson.integer(root, "styleType"));
    }

    /**
     * 分桶明细，按桶起始时间升序；键不是数字的分桶被跳过（原始 map 里仍然保留）。
     *
     * <p><b>不要</b>把这些桶求和当作总时长——总量看 {@link #totalReadTime()}（§2.4）。
     */
    public List<Bucket> buckets() {
        Map<Long, Long> parsed = new LinkedHashMap<>();
        readTimes.forEach((key, value) -> {
            Long start = parseKey(key);
            if (start != null) {
                parsed.merge(start, value, Long::sum);
            }
        });
        List<Bucket> buckets = new ArrayList<>(parsed.size());
        parsed.forEach((start, seconds) -> buckets.add(new Bucket(start, seconds)));
        buckets.sort(Comparator.comparingLong(Bucket::startEpochSeconds));
        return Collections.unmodifiableList(buckets);
    }

    private static Long parseKey(String key) {
        try {
            return Long.parseLong(key.trim());
        } catch (RuntimeException notANumber) {
            return null;
        }
    }

    /** 总量（秒）：上游没给 totalReadTime 时返回 null，不用桶求和凑数。 */
    public Long totalReadTimeOrNull() {
        return totalReadTime;
    }

    /** 上游给出的有效阅读天数，没有时为 null。 */
    public Integer readDaysOrNull() {
        return readDays;
    }

    /** 分桶起始时间（秒）。 */
    public record Bucket(long startEpochSeconds, long seconds) {
    }

    /** 读得最久的条目：{@code readTime}/{@code recordReadingTime} 都是秒，{@code tags} 是上游标签。 */
    public record Longest(
        BookBrief book,
        AlbumBrief album,
        Long readTime,
        Long recordReadingTime,
        List<String> tags
    ) {

        public Longest {
            tags = List.copyOf(tags);
        }

        public boolean isAlbum() {
            return album != null;
        }

        public String displayTitle() {
            if (book != null && book.title() != null) {
                return book.title();
            }
            return album != null ? album.name() : null;
        }
    }

    /** 上游文案型统计项：{@code counts} 是原文（"12本"/"45天"），不解析成数字。 */
    public record Stat(String stat, String counts, Integer scheme) {
    }

    /** 偏好分类：{@code val} 是相对权重，{@code readingTime} 是秒。 */
    public record Category(
        Integer categoryId,
        String categoryTitle,
        Integer parentCategoryId,
        String parentCategoryTitle,
        Double val,
        Long readingTime,
        Integer readingCount,
        Integer categoryType
    ) {
    }

    /** 偏好作者：{@code readTime} 是上游格式化字符串，不是秒。 */
    public record Author(String authorId, String name, Integer count, String readTime, Boolean user) {
    }

    /** 偏好出版社：只有名字与计数。 */
    public record Publisher(String name, Integer count) {
    }

    /** 偏好版权方：{@code copyrightInfo} 的内层结构未证实。 */
    public record Cp(Integer count, String copyrightInfo) {
    }
}
