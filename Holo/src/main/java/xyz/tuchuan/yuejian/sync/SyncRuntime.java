package xyz.tuchuan.yuejian.sync;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 插件运行期状态的生命周期（DEC-006 / DEVELOPMENT_PLAN.md §4.5）。
 *
 * <p>{@link #stop()} <strong>只清理进程内的临时状态</strong>：定时循环、在途同步作业与互斥锁、内存缓存。
 * 它<strong>不</strong>调用任何删除或更新业务记录的接口——七类动态模型的数据一律留在 Halo 里，
 * 重新启用插件后原样读回。这也是「注销 Scheme ≠ 删除数据」的同一原则。
 *
 * <p>为什么必须有这个显式入口：Spring 的 {@code DisposableBean.destroy()} 只在插件上下文被销毁时触发，
 * 而"停用插件"并不保证销毁上下文。所以停用路径必须由 {@code YuejianPlugin.stop()} 显式调用本类，
 * 否则停用后定时循环还在跑（出站请求不为 0）、互斥锁还被占用（重新启用后同步永远 409）。
 *
 * <h2>为什么在途作业不写终态</h2>
 * 停用时只取消订阅、释放互斥，<strong>不改写 {@code YuejianSyncRun}</strong>。把 RUNNING/QUEUED 记录
 * 标成 INTERRUPTED 是启动路径 {@code SyncRunRepository.markUnfinishedInterrupted()} 的职责：
 * 让"停用"变成纯清理、不产生任何数据写入；同时保证下次启动一定能把遗留作业收敛成终态。
 */
@Component
public class SyncRuntime {

    private static final Logger log = LoggerFactory.getLogger(SyncRuntime.class);

    private final ScheduledSyncRunner scheduler;
    private final SyncRunService syncRuns;
    private final ChapterCache chapterCache;

    public SyncRuntime(ScheduledSyncRunner scheduler, SyncRunService syncRuns,
        ChapterCache chapterCache) {
        this.scheduler = scheduler;
        this.syncRuns = syncRuns;
        this.chapterCache = chapterCache;
    }

    /** 启用插件时恢复调度（与 {@link #stop()} 对称，支持"停用→启用"循环）。 */
    public void start() {
        scheduler.start();
    }

    /** 停用插件：停调度 → 取消在途作业并释放互斥 → 清缓存。不触碰任何业务记录。 */
    public void stop() {
        scheduler.stop();
        syncRuns.cancelInFlight();
        chapterCache.clear();
        log.info("阅间运行期状态已清理（调度已停、在途作业已取消、互斥已释放、缓存已清空）；业务数据未改动");
    }
}
