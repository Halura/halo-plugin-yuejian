package xyz.tuchuan.yuejian.sync;

import java.time.Instant;

/**
 * 阅读状态判定（DEVELOPMENT_PLAN.md §2.2 第 3/4 条）。
 *
 * <p>优先级：{@code finishReading==1} 或有效 {@code progress==100} → FINISHED；有效 1—99
 * 或明确已开始阅读 → READING；有效 0 且没有已开始信号 → NOT_STARTED；其余（缺失/无效）→ UNKNOWN。
 *
 * <p>读完标记为真但进度不是 100 时<strong>保留原始进度</strong>（供主人诊断，
 * 展示层提示"已读完，来源进度待核对"），不把源数值改成 100，也不从年份/时长推断完成。
 */
public final class ReadingState {

    public static final String FINISHED = "FINISHED";
    public static final String READING = "READING";
    public static final String NOT_STARTED = "NOT_STARTED";
    public static final String UNKNOWN = "UNKNOWN";

    private ReadingState() {
    }

    /**
     * 判定阅读状态。
     *
     * @param sourceFinishFlag 上游"已读完"标记，null 表示没有该证据
     * @param progressPercent  上游进度，null 表示没有该证据；超出 0..100 视为无效
     * @param explicitlyStarted 是否另有明确"已开始阅读"信号（如 progress 回包的 isStartReading）
     */
    public static String of(Boolean sourceFinishFlag, Integer progressPercent,
        boolean explicitlyStarted) {
        Integer progress = valid(progressPercent);
        if (Boolean.TRUE.equals(sourceFinishFlag) || (progress != null && progress == 100)) {
            return FINISHED;
        }
        if (progress != null && progress >= 1) {
            return READING;
        }
        if (explicitlyStarted) {
            return READING;
        }
        if (progress != null) {
            return NOT_STARTED;
        }
        return UNKNOWN;
    }

    /** 去掉不在 0..100 的进度值。 */
    public static Integer valid(Integer progressPercent) {
        if (progressPercent == null || progressPercent < 0 || progressPercent > 100) {
            return null;
        }
        return progressPercent;
    }

    /** 读完日期只有在上游确实给了 finishTime 时才展示，这里只做"是否存在"判断。 */
    public static boolean hasFinishTime(Instant finishTime) {
        return finishTime != null;
    }

    /** 进度是否未知（界面显示"进度待同步"，不填 0%）。 */
    public static boolean progressUnknown(Integer progressPercent) {
        return valid(progressPercent) == null;
    }
}
