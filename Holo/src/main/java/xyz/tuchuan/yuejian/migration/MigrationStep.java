package xyz.tuchuan.yuejian.migration;

import xyz.tuchuan.yuejian.model.YuejianState;

/**
 * 一次显式 schema 迁移（DEVELOPMENT_PLAN.md §4.5：「升级只增加可选字段或执行显式迁移」）。
 *
 * <p><strong>只增量契约（实现必须遵守）</strong>：
 * <ul>
 *   <li>只允许「缺失才补」——仅当目标字段为 {@code null} 时写入默认值；</li>
 *   <li>不得删除任何字段，不得覆盖已有的非 {@code null} 值；</li>
 *   <li>不得改动七类业务记录（Entry/PrivateNote/Annotation/ReadingStats/Publication/SyncRun/State）
 *       的业务语义字段。</li>
 * </ul>
 *
 * <p>满足该契约时，重复执行结果一致（幂等），这正是「迁移中断可继续、少跑/多跑都安全」的前提。
 * 修改已有值或删除字段会让重跑产生不同结果，必须改为新版本号下的显式迁移。
 */
public interface MigrationStep {

    /**
     * 本步骤执行完成后写入 {@code YuejianState.spec.schemaVersion} 的版本号。
     *
     * <p>步骤按该值升序执行；{@code schemaVersion} 已 ≥ 该值的记录不会重跑本步骤。
     */
    int targetVersion();

    /** 人类可读描述，只用于日志与运维诊断。 */
    String description();

    /** 只增量地补齐本版本引入的可选字段。 */
    void applyTo(YuejianState.YuejianStateSpec spec);
}
