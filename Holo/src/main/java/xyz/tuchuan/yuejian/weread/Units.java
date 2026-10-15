package xyz.tuchuan.yuejian.weread;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 上游单位到本地语义的确定性换算（DEVELOPMENT_PLAN.md §2.4）。
 *
 * <p>本类只做"单位"这件事，不做展示决策：百分比保持 0—100、时间保持秒但给出中文时长、
 * 时间戳按注入的时区格式化为日期。所有方法对 null 返回 null，对非法值如实返回而不假装有值。
 */
public final class Units {

    private Units() {
    }

    /**
     * 阅读进度百分比：上游是整数百分比（1 = 1%），**不做任何缩放**。
     *
     * <p>0 是合法值（还没开始读），null 表示下游拿到的是"证据缺失"，
     * 两者必须能区分，所以这里不把 null 折成 0。
     */
    public static Integer percent(Integer raw) {
        return raw;
    }

    /** 时长（秒）→ 中文可读文本：3600 → "1小时0分钟"，1800 → "30分钟"。 */
    public static String formatDuration(Long seconds) {
        if (seconds == null) {
            return null;
        }
        long total = seconds;
        boolean negative = total < 0;
        if (negative) {
            total = -total;
        }
        StringBuilder text = new StringBuilder();
        if (negative) {
            text.append('-');
        }
        if (total < 60) {
            return text.append(total).append("秒").toString();
        }
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        if (hours > 0) {
            text.append(hours).append("小时").append(minutes).append("分钟");
        } else {
            text.append(minutes).append("分钟");
        }
        return text.toString();
    }

    /** 纪元秒 → 指定时区的 {@code yyyy-MM-dd}；null 原样返回（不编造日期）。 */
    public static String formatDate(Long epochSeconds, ZoneId zone) {
        if (epochSeconds == null) {
            return null;
        }
        ZoneId effective = zone != null ? zone : ZoneId.of("UTC");
        return DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(effective)
            .format(Instant.ofEpochSecond(epochSeconds));
    }

    /** 毫秒时间戳同 {@link #formatDate(Long, ZoneId)}，上游偶尔给毫秒。 */
    public static String formatDateMillis(Long epochMillis, ZoneId zone) {
        if (epochMillis == null) {
            return null;
        }
        return formatDate(epochMillis / 1000L, zone);
    }
}
