package xyz.tuchuan.yuejian.sync;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianEntry;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.WereadException;
import xyz.tuchuan.yuejian.weread.dto.BookProgress;

/**
 * BOOK 进度刷新（DEVELOPMENT_PLAN.md §4.3 第 6 步）。
 *
 * <p>只对 BOOK 调书籍专用接口；首次全部取，之后只刷新"进度未知"或"超过 24 小时"的条目。
 * 进度写入走 {@code mergeFromSource}（非书架来源），因此<strong>不可能</strong>覆盖书架隐私字段。
 *
 * <p><b>只回查"来自同步"的条目</b>（{@link #isUpstreamBook}）：`lastSeenRun` 非空表示这条目录
 * 是某次同步从上游书架拿回来的，它的 {@code sourceId} 才是上游认得的 bookId。手工/测试写入的条目
 * （没有 `lastSeenRun`）没有上游身份，把它们的 id 发出去必然被拒——2026-10-15 实测（脱敏）：
 * 真实数字型 id 与 {@code CB_} 开头 id 均 **HTTP 200**，而我们自造的 id（如 {@code b08-verify-book}、
 * {@code collection}）均 **HTTP 499 {"errcode":-2003,"errmsg":"参数格式错误"}**，正是线上那次
 * 「有 1 本进度刷新失败」的来源。跳过时**如实计入组件消息**，不伪装成成功。
 */
@Component
public class ProgressRefreshService {

    /** 进度新鲜度上限（§4.3 第 6 步、§4.4）。 */
    public static final Duration STALE_AFTER = Duration.ofHours(24);

    /** 允许写入的字段。 */
    static final Set<String> FIELDS = Set.of("progressPercent", "readingState", "finishTime",
        "fetchedAt", "lastSeenRun", "readUpdatedAt");

    private final WereadApi api;
    private final EntryRepository entries;

    public ProgressRefreshService(WereadApi api, EntryRepository entries) {
        this.api = api;
        this.entries = entries;
    }

    /** 是否需要刷新：进度未知或抓取时间超过 24 小时。 */
    public static boolean needsRefresh(YuejianEntry.YuejianEntrySpec spec, Instant now) {
        if (spec == null) {
            return true;
        }
        if (ReadingState.progressUnknown(spec.getProgressPercent())) {
            return true;
        }
        if (spec.getFetchedAt() == null) {
            return true;
        }
        return spec.getFetchedAt().isBefore(now.minus(STALE_AFTER));
    }

    /** 逐个刷新给定条目；鉴权/升级类错误立即停止整组件。 */
    public Mono<ComponentOutcome> refresh(Collection<String> entryIds, String runId, Instant now) {
        AtomicInteger written = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicInteger skipped = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        return Flux.fromIterable(entryIds)
            .concatMap(entryId -> entries.require(entryId)
                .flatMap(entry -> {
                    YuejianEntry.YuejianEntrySpec spec = entry.getSpec();
                    if (!isUpstreamBook(spec)) {
                        // 非上游条目（手工/测试写入、或非 BOOK）：不发请求，单独计数并披露。
                        skipped.incrementAndGet();
                        return Mono.empty();
                    }
                    // 注意：refreshSpec 返回 Mono<Void>，不会发元素——必须用 doOnSuccess，
                    // 用 doOnNext 的话计数永远是 0（旧实现即如此，itemCount 一直报 0）。
                    return refreshSpec(entryId, spec, runId, now)
                        .doOnSuccess(ignored -> written.incrementAndGet());
                })
                .onErrorResume(throwable -> {
                    if (isFatal(throwable)) {
                        return Mono.error(throwable);
                    }
                    failed.incrementAndGet();
                    firstError.compareAndSet(null, ComponentOutcome.describe(throwable));
                    return Mono.empty();
                }))
            .then(Mono.fromSupplier(() -> summarize(written, failed, skipped, firstError)))
            .onErrorResume(throwable -> Mono.just(ComponentOutcome.failed(
                SyncComponent.PROGRESS, throwable)));
    }

    /** 组件消息：失败优先（保持原有严格口径），其次披露跳过数，最后是纯成功。 */
    private static ComponentOutcome summarize(AtomicInteger written, AtomicInteger failed,
        AtomicInteger skipped, AtomicReference<String> firstError) {
        if (failed.get() > 0) {
            return ComponentOutcome.failed(SyncComponent.PROGRESS, written.get(),
                "有 " + failed.get() + " 本进度刷新失败：" + firstError.get());
        }
        if (skipped.get() > 0) {
            return ComponentOutcome.succeeded(SyncComponent.PROGRESS, written.get(),
                "已刷新 " + written.get() + " 本书进度；跳过 " + skipped.get()
                    + " 条无上游来源的条目（未发起请求）");
        }
        return ComponentOutcome.succeeded(SyncComponent.PROGRESS, written.get(),
            "已刷新 " + written.get() + " 本书进度");
    }

    /**
     * 这条目录是否"来自上游书架"：BOOK 类型、有 sourceId、且某次同步见过它（{@code lastSeenRun} 非空）。
     *
     * <p>进度刷新是"回查上游"，前提是这本书由上游给出；没有 {@code lastSeenRun} 的条目是手工/测试
     * 写入的，其 id 不是上游 bookId，发出去必被拒（实测 -2003「参数格式错误」）。
     */
    public static boolean isUpstreamBook(YuejianEntry.YuejianEntrySpec spec) {
        return spec != null
            && ShelfItem.TYPE_BOOK.equals(spec.getSourceType())
            && spec.getSourceId() != null && !spec.getSourceId().isBlank()
            && spec.getLastSeenRun() != null && !spec.getLastSeenRun().isBlank();
    }

    /** 单本刷新（单书批次用）：非上游条目直接跳过，不发起出站请求。 */
    public Mono<Void> refreshOne(String entryId, String runId, Instant now) {
        return entries.require(entryId).flatMap(entry -> {
            YuejianEntry.YuejianEntrySpec spec = entry.getSpec();
            if (!isUpstreamBook(spec)) {
                return Mono.empty();
            }
            return refreshSpec(entryId, spec, runId, now);
        });
    }

    /** 真正发起出站请求并写入进度（调用方已确认这是上游条目）。 */
    private Mono<Void> refreshSpec(String entryId, YuejianEntry.YuejianEntrySpec spec,
        String runId, Instant now) {
        return api.bookProgress(spec.getSourceId())
            .flatMap(progress -> writeProgress(entryId, spec, progress, runId, now));
    }

    private Mono<Void> writeProgress(String entryId, YuejianEntry.YuejianEntrySpec current,
        BookProgress progress, String runId, Instant now) {
        YuejianEntry.YuejianEntrySpec patch = new YuejianEntry.YuejianEntrySpec();
        patch.setProgressPercent(ReadingState.valid(progress.progress()));
        patch.setReadingState(ReadingState.of(current.getSourceFinishFlag(), progress.progress(),
            Boolean.TRUE.equals(progress.isStartReading())));
        if (progress.progress() != null && progress.progress() == 100
            && progress.finishTime() != null) {
            patch.setFinishTime(Instant.ofEpochSecond(progress.finishTime()));
        }
        if (progress.updateTime() != null) {
            patch.setReadUpdatedAt(Instant.ofEpochSecond(progress.updateTime()));
        }
        patch.setFetchedAt(now);
        patch.setLastSeenRun(runId);
        return entries.mergeFromSource(entryId, patch, FIELDS).then();
    }

    /** 鉴权/升级/未配置：后续组件不必再试。 */
    static boolean isFatal(Throwable throwable) {
        if (!(throwable instanceof WereadException weread)) {
            return false;
        }
        return switch (weread.kind()) {
            case NOT_CONFIGURED, AUTH_REQUIRED, UPGRADE_REQUIRED -> true;
            default -> false;
        };
    }
}
