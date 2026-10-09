package xyz.tuchuan.yuejian.weread;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * 上游游标推进器（DEVELOPMENT_PLAN.md §7.2、§9.1-C03）。
 *
 * <p>上游存在两种翻页风格：显式游标（notebooks 的 {@code lastSort}、search/recommend 的
 * {@code maxIdx}、similar 的 {@code idx}）与"回包自带游标"（reviews 的 {@code synckey}）。
 * 本类只回答一个问题：<b>下一个游标能不能推进</b>。
 *
 * <p>规则（三条都是为了在任何异常上游下都能停止，而不是死循环）：
 * <ol>
 *   <li>游标为 null/空白 → 停止；</li>
 *   <li>游标已经在本次遍历中见过 → 停止（重复游标终止）；</li>
 *   <li>否则记录并放行。</li>
 * </ol>
 *
 * <p>不复用"当前页当全部"的隐式假设：调用方必须显式 {@link #accept} 每页游标，
 * 只有 {@code hasMore} 为真时才继续。{@link #reset()} 用于过期游标重开第一页。
 *
 * <p>本类不是线程安全的，每次遍历用一个实例。
 */
public final class CursorPager {

    /** 第一页固定游标：notebooks/reviews 用 0，search/recommend/similar 用 0。 */
    public static final String FIRST_CURSOR = "0";

    private final Set<String> seen = new LinkedHashSet<>();

    private String current = FIRST_CURSOR;

    private int pages;

    /** 当前游标（还未取过的那个）；停止后仍是最后一次被接受的游标。 */
    public String current() {
        return current;
    }

    /** 已经取过的页数。 */
    public int pages() {
        return pages;
    }

    /** 已经见过的游标（含第一页游标），用于诊断。 */
    public Set<String> seen() {
        return Set.copyOf(seen);
    }

    /**
     * 记录"当前页已取完"，并按上游给的下一页游标决定是否继续。
     *
     * @param nextCursor 上游返回的下一页游标；null/空白表示上游没有下一页
     * @return true 表示可以继续取下一页
     */
    public boolean accept(String nextCursor) {
        pages++;
        if (nextCursor == null || nextCursor.isBlank()) {
            return false;
        }
        String normalized = nextCursor.trim();
        if (normalized.equals(current) || seen.contains(normalized)) {
            return false;
        }
        seen.add(normalized);
        current = normalized;
        return true;
    }

    /** 等价于 {@code accept(hasMore ? nextCursor : null)}：hasMore 为假时立刻停止。 */
    public boolean accept(boolean hasMore, String nextCursor) {
        return accept(hasMore ? nextCursor : null);
    }

    /** 只在第一页时有效：判断"给上游的初始游标"是否可以设置。 */
    public boolean isFirstPage() {
        return pages == 0;
    }

    /** 过期/失败后重开第一页：清空历史，允许同一个游标再次出现。 */
    public void reset() {
        seen.clear();
        current = FIRST_CURSOR;
        pages = 0;
    }

    /** 便于日志的当前状态（不含业务数据）。 */
    public Optional<String> describe() {
        if (pages == 0) {
            return Optional.empty();
        }
        return Optional.of("cursor=" + current + ", pages=" + pages + ", seen=" + seen.size());
    }
}
