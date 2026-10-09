package xyz.tuchuan.yuejian.weread;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 单位换算的边界行为（DEVELOPMENT_PLAN.md 验收标准：progress=1 显示 1%；3600 秒为 1 小时）。
 */
class UnitsTest {

    @Test
    @DisplayName("进度是整数百分比：1 就是 1%，0 与 null 必须区分")
    void percentIsNotRescaled() {
        assertThat(Units.percent(1)).isEqualTo(1);
        assertThat(Units.percent(0)).isZero();
        assertThat(Units.percent(99)).isEqualTo(99);
        assertThat(Units.percent(100)).isEqualTo(100);
        assertThat(Units.percent(null)).isNull();
    }

    @Test
    @DisplayName("秒 → 中文时长：3600 是 1 小时")
    void durationInSeconds() {
        assertThat(Units.formatDuration(3600L)).isEqualTo("1小时0分钟");
        assertThat(Units.formatDuration(5400L)).isEqualTo("1小时30分钟");
        assertThat(Units.formatDuration(1800L)).isEqualTo("30分钟");
        assertThat(Units.formatDuration(60L)).isEqualTo("1分钟");
        assertThat(Units.formatDuration(59L)).isEqualTo("59秒");
        assertThat(Units.formatDuration(0L)).isEqualTo("0秒");
        assertThat(Units.formatDuration(null)).isNull();
    }

    @Test
    @DisplayName("时间戳按给定时区转日期；null 不编造日期")
    void dateFormatting() {
        // 1700000000 = 2023-11-14 22:13:20 UTC = 2023-11-15 06:13:20 Asia/Shanghai
        assertThat(Units.formatDate(1700000000L, ZoneId.of("UTC"))).isEqualTo("2023-11-14");
        assertThat(Units.formatDate(1700000000L, ZoneId.of("Asia/Shanghai")))
            .isEqualTo("2023-11-15");
        assertThat(Units.formatDate(1699999999L, ZoneId.of("Asia/Shanghai")))
            .isEqualTo("2023-11-15");
        assertThat(Units.formatDate(null, ZoneId.of("UTC"))).isNull();
        assertThat(Units.formatDateMillis(1700000000000L, ZoneId.of("UTC")))
            .isEqualTo("2023-11-14");
        assertThat(Units.formatDateMillis(null, ZoneId.of("UTC"))).isNull();
    }
}
