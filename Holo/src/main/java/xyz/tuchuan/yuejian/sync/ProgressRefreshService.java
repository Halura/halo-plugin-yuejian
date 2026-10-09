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
        AtomicReference<String> firstError = new AtomicReference<>();
        return Flux.fromIterable(entryIds)
            .concatMap(entryId -> refreshOne(entryId, runId, now)
                .doOnNext(ignored -> written.incrementAndGet())
                .onErrorResume(throwable -> {
                    if (isFatal(throwable)) {
                        return Mono.error(throwable);
                    }
                    failed.incrementAndGet();
                    firstError.compareAndSet(null, ComponentOutcome.describe(throwable));
                    return Mono.empty();
                }))
            .then(Mono.fromSupplier(() -> failed.get() == 0
                ? ComponentOutcome.succeeded(SyncComponent.PROGRESS, written.get(),
                    "已刷新 " + written.get() + " 本书进度")
                : ComponentOutcome.failed(SyncComponent.PROGRESS, written.get(),
                    "有 " + failed.get() + " 本进度刷新失败：" + firstError.get())))
            .onErrorResume(throwable -> Mono.just(ComponentOutcome.failed(
                SyncComponent.PROGRESS, throwable)));
    }

    /** 单本刷新；非 BOOK 或缺少上游 ID 时跳过（不发起出站请求）。 */
    public Mono<Void> refreshOne(String entryId, String runId, Instant now) {
        return entries.require(entryId).flatMap(entry -> {
            YuejianEntry.YuejianEntrySpec spec = entry.getSpec();
            if (spec == null || !ShelfItem.TYPE_BOOK.equals(spec.getSourceType())
                || spec.getSourceId() == null || spec.getSourceId().isBlank()) {
                return Mono.empty();
            }
            return api.bookProgress(spec.getSourceId())
                .flatMap(progress -> writeProgress(entryId, spec, progress, runId, now));
        });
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
