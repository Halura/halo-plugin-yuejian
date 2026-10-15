package xyz.tuchuan.yuejian.sync;

import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 实例内同步互斥（DEVELOPMENT_PLAN.md §4.3 第 1 步与 §4.4）。
 *
 * <p>同一时刻只允许一个同步批次：同一个请求再次提交时<strong>返回同一个 runId</strong>（幂等），
 * 不同作业在忙时由端点转成 409。互斥只在单个 JVM 内生效（进程重启后由
 * {@code YuejianInitializer} 把未完成批次标 INTERRUPTED，不需要持久化锁）。
 */
@Component
public class SyncMutex {

    private String activeRunId;
    private String activeRequestKey;

    /** 当前占用互斥的 runId。 */
    public synchronized Optional<String> activeRunId() {
        return Optional.ofNullable(activeRunId);
    }

    /**
     * 尝试占用互斥。
     *
     * @param requestKey 幂等键：同一种请求（kind + entryId + 组件集合）视为同一个作业
     * @param runId      本次准备创建的批次
     * @return 占用结果；{@link Decision#sameRequest()} 为 true 时调用方应直接返回
     *     {@link Decision#activeRunId()}
     */
    public synchronized Decision tryAcquire(String requestKey, String runId) {
        if (activeRunId == null) {
            activeRunId = runId;
            activeRequestKey = requestKey;
            return new Decision(true, false, runId);
        }
        if (activeRunId.equals(runId) || requestKey.equals(activeRequestKey)) {
            return new Decision(false, true, activeRunId);
        }
        return new Decision(false, false, activeRunId);
    }

    /** 释放互斥；只有持有者能释放。 */
    public synchronized void release(String runId) {
        if (activeRunId != null && activeRunId.equals(runId)) {
            activeRunId = null;
            activeRequestKey = null;
        }
    }

    /**
     * 无视持有者直接释放（插件停用路径专用）。
     *
     * <p>停用时在途作业会被取消，可能来不及走 {@code doFinally} 的释放；若不放掉这把锁，
     * 重新启用后所有同步都会拿到 409 {@code SYNC_BUSY}，变成"重启一次就再也同步不了"。
     * 因此这里是"停用必须成功"的兜底，而不是常规释放路径。
     */
    public synchronized void releaseAll() {
        activeRunId = null;
        activeRequestKey = null;
    }

    /** 占用结果。 */
    public record Decision(boolean acquired, boolean sameRequest, String activeRunId) {
    }
}
