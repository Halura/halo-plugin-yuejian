package xyz.tuchuan.yuejian.weread;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 游标推进与终止（验收标准：重复游标终止；§9.1-C03 重复游标停止）。
 */
class CursorPagerTest {

    @Test
    @DisplayName("第一页从 0 开始，正常推进时记录页数")
    void advancesNormally() {
        CursorPager pager = new CursorPager();
        assertThat(pager.current()).isEqualTo("0");
        assertThat(pager.isFirstPage()).isTrue();

        assertThat(pager.accept(true, "1700001000")).isTrue();
        assertThat(pager.current()).isEqualTo("1700001000");
        assertThat(pager.pages()).isEqualTo(1);

        assertThat(pager.accept(true, "1700002000")).isTrue();
        assertThat(pager.current()).isEqualTo("1700002000");
        assertThat(pager.pages()).isEqualTo(2);
    }

    @Test
    @DisplayName("重复游标立即终止，不无限翻页")
    void duplicateCursorTerminates() {
        CursorPager pager = new CursorPager();
        assertThat(pager.accept(true, "1700001000")).isTrue();
        // 上游把同一个游标又发了一次 —— 必须停止。
        assertThat(pager.accept(true, "1700001000")).isFalse();
        assertThat(pager.pages()).isEqualTo(2);
    }

    @Test
    @DisplayName("回包游标等于当前游标也终止")
    void sameAsCurrentTerminates() {
        CursorPager pager = new CursorPager();
        assertThat(pager.accept(true, "0")).isFalse();
        assertThat(pager.pages()).isEqualTo(1);
    }

    @Test
    @DisplayName("空白游标或没有更多数据时终止")
    void blankOrNoMoreTerminates() {
        CursorPager pager = new CursorPager();
        assertThat(pager.accept(true, "  ")).isFalse();
        assertThat(pager.accept(true, null)).isFalse();
        assertThat(pager.accept(false, "1700001000")).isFalse();
        assertThat(pager.pages()).isEqualTo(3);
        assertThat(pager.current()).isEqualTo("0");
    }

    @Test
    @DisplayName("过期游标可以重开第一页")
    void resetReopensFirstPage() {
        CursorPager pager = new CursorPager();
        pager.accept(true, "1700001000");
        pager.accept(true, "1700002000");
        pager.reset();

        assertThat(pager.current()).isEqualTo("0");
        assertThat(pager.pages()).isZero();
        // 重置后同一个游标可以再次出现（过期游标重开场景）。
        assertThat(pager.accept(true, "1700001000")).isTrue();
    }

    @Test
    @DisplayName("诊断信息不含业务数据，只描述游标状态")
    void describeIsDiagnosticOnly() {
        CursorPager pager = new CursorPager();
        assertThat(pager.describe()).isEmpty();
        pager.accept(true, "1700001000");
        assertThat(pager.describe()).hasValueSatisfying(text -> assertThat(text)
            .contains("cursor=1700001000").contains("pages=1").contains("seen="));
    }
}
