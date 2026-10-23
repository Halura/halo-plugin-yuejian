package xyz.tuchuan.yuejian.repository;

import java.time.Instant;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;

/**
 * {@link YuejianSyncRun} 仓库。
 *
 * <p>DEVELOPMENT_PLAN.md §4.2：同步记录按 {@code startedAt}/{@code state} 索引，
 * 每类只保留最近 30 次；<strong>插件重启时把未完成（QUEUED/RUNNING）标记为 INTERRUPTED</strong>，
 * 不假装它们还在跑。
 */
@Component
public class SyncRunRepository {

    /** 默认保留条数（计划 §4.2：留最近 30 次）。 */
    public static final int KEEP_RUNS = 30;

    private final ReactiveExtensionClient client;

    public SyncRunRepository(ReactiveExtensionClient client) {
        this.client = client;
    }

    /** 读路径：墓碑（deletionTimestamp 非空）当作不存在。 */
    public Mono<YuejianSyncRun> fetch(String name) {
        return ExtensionLiveness.liveOnly(client.fetch(YuejianSyncRun.class, name));
    }

    /** 写前读：保留墓碑，供"结束本次作业"这类 update 判断版本。 */
    public Mono<YuejianSyncRun> fetchIncludingDeleted(String name) {
        return client.fetch(YuejianSyncRun.class, name);
    }

    /** 读路径：列表过滤墓碑。 */
    public Flux<YuejianSyncRun> listAll() {
        return ExtensionLiveness.liveOnly(rawListAll());
    }

    /** 写前读：列表保留墓碑（重启恢复逐条 update 用）。 */
    public Flux<YuejianSyncRun> listAllIncludingDeleted() {
        return rawListAll();
    }

    private Flux<YuejianSyncRun> rawListAll() {
        return client.listAll(YuejianSyncRun.class, ListOptions.builder().build(), Sort.unsorted());
    }

    public Mono<YuejianSyncRun> create(YuejianSyncRun run) {
        return client.create(run);
    }

    public Mono<YuejianSyncRun> update(YuejianSyncRun run) {
        return client.update(run);
    }

    public Mono<Void> delete(YuejianSyncRun run) {
        return client.delete(run).then();
    }

    /**
     * 未完成的同步记录（QUEUED/RUNNING）。
     *
     * <p>写前读：用原始列表（含墓碑），因为调用方会把它们逐条 update 成 INTERRUPTED；
     * 过滤读会把墓碑当成"不存在"，从而漏标（方案 T3：写前读一律切原始读取）。
     */
    public Flux<YuejianSyncRun> listUnfinished() {
        return listAllIncludingDeleted().filter(SyncRunRepository::isUnfinished);
    }

    /**
     * 把未完成的同步记录标记为 INTERRUPTED（重启恢复用）。
     *
     * @return 被标记的条数
     */
    public Mono<Integer> markUnfinishedInterrupted() {
        Instant now = Instant.now();
        return listUnfinished()
            .concatMap(run -> {
                run.getSpec().setState(YuejianSyncRun.STATE_INTERRUPTED);
                if (run.getSpec().getFinishedAt() == null) {
                    run.getSpec().setFinishedAt(now);
                }
                run.getSpec().setMessage("插件重启，本次同步被中断");
                return client.update(run).thenReturn(1);
            })
            .reduce(0, Integer::sum);
    }

    /** 按 startedAt 倒序取最近 limit 条（内存排序：记录数被 KEEP_RUNS 限制在小量级）。 */
    public Flux<YuejianSyncRun> listRecent(int limit) {
        return listAll()
            .sort((a, b) -> {
                Instant left = a.getSpec() == null ? null : a.getSpec().getStartedAt();
                Instant right = b.getSpec() == null ? null : b.getSpec().getStartedAt();
                if (left == null && right == null) {
                    return 0;
                }
                if (left == null) {
                    return 1;
                }
                if (right == null) {
                    return -1;
                }
                return right.compareTo(left);
            })
            .take(Math.max(0, limit));
    }

    private static boolean isUnfinished(YuejianSyncRun run) {
        if (run.getSpec() == null || run.getSpec().getState() == null) {
            return false;
        }
        String state = run.getSpec().getState();
        return YuejianSyncRun.STATE_QUEUED.equals(state)
            || YuejianSyncRun.STATE_RUNNING.equals(state);
    }
}
