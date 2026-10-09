package xyz.tuchuan.yuejian.sync;

import java.util.List;
import java.util.Set;

/**
 * 同步组件名与状态常量（DEVELOPMENT_PLAN.md §4.3）。
 *
 * <p>组件的划分与状态机是 T04 的对外契约：整架批次按 {@link #LIBRARY_ORDER} 依次执行，
 * 单书批次只允许 {@link #BOOK_ALLOWED} 中的组件。组件名会写进
 * {@code YuejianSyncRun.spec.components[].name}，前端与文档都依赖这些字面量。
 */
public final class SyncComponent {

    /** 完整书架（含隐私先行写入、缺失标记、成功时间与计数）。 */
    public static final String SHELF = "SHELF";

    /** 需要刷新的 BOOK 进度（§4.3 第 6 步）。 */
    public static final String PROGRESS = "PROGRESS";

    /** 完整笔记本概览（§4.3 第 7 步）。 */
    public static final String NOTEBOOKS = "NOTEBOOKS";

    /** 四种周期统计（§4.3 第 8 步）。 */
    public static final String STATS = "STATS";

    /** 单书：书籍简介与元数据。 */
    public static final String DETAIL = "DETAIL";

    /** 单书：划线（章节标题回填）。 */
    public static final String ANNOTATIONS = "ANNOTATIONS";

    /** 整架批次的固定执行顺序。 */
    public static final List<String> LIBRARY_ORDER = List.of(SHELF, PROGRESS, NOTEBOOKS, STATS);

    /** 单书批次允许的组件。 */
    public static final Set<String> BOOK_ALLOWED = Set.of(DETAIL, PROGRESS, ANNOTATIONS);

    public static final String COMPONENT_SUCCEEDED = "SUCCEEDED";
    public static final String COMPONENT_FAILED = "FAILED";
    public static final String COMPONENT_SKIPPED = "SKIPPED";

    private SyncComponent() {
    }

    /** 是否是可以写在 {@code components[]} 里的组件名。 */
    public static boolean isKnown(String name) {
        return LIBRARY_ORDER.contains(name) || BOOK_ALLOWED.contains(name);
    }

    /** 单书批次组件是否合法（只允许 DETAIL/PROGRESS/ANNOTATIONS）。 */
    public static boolean isBookAllowed(String name) {
        return BOOK_ALLOWED.contains(name);
    }
}
