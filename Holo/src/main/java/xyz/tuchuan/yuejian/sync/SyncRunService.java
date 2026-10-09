package xyz.tuchuan.yuejian.sync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import run.halo.app.extension.Metadata;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.SyncRunRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 同步作业生命周期（§5.3：{@code POST O/sync-runs} 立即 202 + runId）。
 *
 * <p>规则：
 * <ul>
 *   <li>同一运行请求（LIBRARY 全局、BOOK 按 entryId+组件集合）重复提交 → <strong>返回同一个 runId</strong>，
 *       不产生第二个作业；</li>
 *   <li>不同作业正在运行 → 409 {@code SYNC_BUSY}；</li>
 *   <li>作业在后台执行，结束（无论成功失败）都要写终态并<strong>释放互斥锁</strong>；</li>
 *   <li>只保留最近 {@link YuejianConstants#SYNC_RUN_KEEP} 个作业记录。</li>
 * </ul>
 */
@Component
public class SyncRunService {

    private static final Logger log = LoggerFactory.getLogger(SyncRunService.class);

    /** LIBRARY 作业的请求键（与触发器无关，所以定时与手动不会互相插队）。 */
    public static final String REQUEST_KEY_LIBRARY = "LIBRARY";

    private final SyncRunRepository runs;
    private final SyncMutex mutex;
    private final LibrarySyncService librarySync;
    private final BookSyncService bookSync;
    private final Clock clock;
    private final Scheduler worker = Schedulers.boundedElastic();

    public SyncRunService(SyncRunRepository runs, SyncMutex mutex, LibrarySyncService librarySync,
        BookSyncService bookSync, Clock clock) {
        this.runs = runs;
        this.mutex = mutex;
        this.librarySync = librarySync;
        this.bookSync = bookSync;
        this.clock = clock;
    }

    /** 一次同步请求（端点入参 → 请求对象）。 */
    public record Request(String kind, String entryId, List<String> components, String trigger) {

        public static Request library(String trigger) {
            return new Request(YuejianSyncRun.RUN_KIND_LIBRARY, null, null, trigger);
        }

        public static Request book(String entryId, List<String> components, String trigger) {
            return new Request(YuejianSyncRun.RUN_KIND_BOOK, entryId, components, trigger);
        }

        public String requestKey() {
            if (YuejianSyncRun.RUN_KIND_BOOK.equals(kind)) {
                List<String> sorted = new ArrayList<>(components == null ? List.of() : components);
                sorted.sort(String::compareTo);
                return "BOOK:" + entryId + ":" + String.join(",", sorted);
            }
            return REQUEST_KEY_LIBRARY;
        }
    }

    /** 提交结果：{@code created=false} 表示复用了正在运行的同一作业。 */
    public record Handle(String runId, boolean created) {
    }

    public Mono<Handle> start(Request request) {
        return Mono.defer(() -> {
            String problem = validate(request);
            if (problem != null) {
                return Mono.error(YuejianApiException.validationFailed(problem));
            }
            String runId = newRunId();
            SyncMutex.Decision decision = mutex.tryAcquire(request.requestKey(), runId);
            if (!decision.acquired()) {
                if (decision.sameRequest()) {
                    return Mono.just(new Handle(decision.activeRunId(), false));
                }
                return Mono.error(YuejianApiException.syncBusy(
                    "已有同步作业正在运行：" + decision.activeRunId()));
            }
            return createRun(request, runId)
                .doOnNext(run -> executeAsync(request, runId))
                .map(run -> new Handle(runId, true))
                .onErrorResume(throwable -> {
                    mutex.release(runId);
                    return Mono.error(throwable);
                });
        });
    }

    public Mono<YuejianSyncRun> find(String runId) {
        return runs.fetch(runId);
    }

    public boolean busy() {
        return mutex.activeRunId().isPresent();
    }

    private static String validate(Request request) {
        if (request == null) {
            return "缺少同步请求";
        }
        if (YuejianSyncRun.RUN_KIND_BOOK.equals(request.kind())) {
            if (request.entryId() == null || request.entryId().isBlank()) {
                return "单书同步必须提供 entryId";
            }
            if (request.components() == null || request.components().isEmpty()) {
                return "单书同步必须提供非空 components（DETAIL/PROGRESS/ANNOTATIONS）";
            }
            for (String component : request.components()) {
                if (!SyncComponent.isBookAllowed(component)) {
                    return "单书同步不支持组件：" + component + "（只允许 DETAIL/PROGRESS/ANNOTATIONS）";
                }
            }
            return null;
        }
        if (!YuejianSyncRun.RUN_KIND_LIBRARY.equals(request.kind())) {
            return "不支持的同步类型：" + request.kind() + "（只允许 LIBRARY 或 BOOK）";
        }
        return null;
    }

    private Mono<YuejianSyncRun> createRun(Request request, String runId) {
        YuejianSyncRun run = new YuejianSyncRun();
        Metadata metadata = new Metadata();
        metadata.setName(runId);
        run.setMetadata(metadata);
        YuejianSyncRun.YuejianSyncRunSpec spec = new YuejianSyncRun.YuejianSyncRunSpec();
        spec.setKind(request.kind());
        spec.setEntryId(request.entryId());
        spec.setTrigger(request.trigger() == null ? YuejianSyncRun.TRIGGER_MANUAL : request.trigger());
        spec.setState(YuejianSyncRun.STATE_QUEUED);
        spec.setStartedAt(clock.instant());
        List<YuejianSyncRun.Component> components = new ArrayList<>();
        for (String name : requestedComponents(request)) {
            YuejianSyncRun.Component component = new YuejianSyncRun.Component();
            component.setName(name);
            components.add(component);
        }
        spec.setComponents(components);
        run.setSpec(spec);
        return runs.create(run);
    }

    private static List<String> requestedComponents(Request request) {
        if (YuejianSyncRun.RUN_KIND_BOOK.equals(request.kind())) {
            return List.copyOf(request.components());
        }
        return SyncComponent.LIBRARY_ORDER;
    }

    private void executeAsync(Request request, String runId) {
        Mono<RunResult> work = YuejianSyncRun.RUN_KIND_BOOK.equals(request.kind())
            ? bookSync.sync(request.entryId(), request.components(), runId, clock.instant())
            : librarySync.run(runId, clock.instant());
        work.subscribeOn(worker)
            .onErrorResume(throwable -> Mono.just(RunResult.of(
                List.of(ComponentOutcome.skipped("RUN",
                    "作业异常终止：" + ComponentOutcome.describe(throwable))), null)))
            .flatMap(result -> finish(runId, result))
            .doFinally(signal -> mutex.release(runId))
            .subscribe(ignored -> {
            }, throwable -> log.error("同步作业 {} 收尾失败", runId, throwable));
    }

    private Mono<Void> finish(String runId, RunResult result) {
        return runs.fetch(runId)
            .flatMap(run -> {
                if (run.getSpec() == null) {
                    return Mono.error(new IllegalStateException("作业缺少 spec：" + runId));
                }
                run.getSpec().setState(result.state());
                run.getSpec().setFinishedAt(clock.instant());
                run.getSpec().setComponents(result.toComponents());
                run.getSpec().setMessage(result.message());
                return runs.update(run);
            })
            .then(prune())
            .then();
    }

    private Mono<Void> prune() {
        return runs.listRecent(YuejianConstants.SYNC_RUN_KEEP + 5)
            .skip(YuejianConstants.SYNC_RUN_KEEP)
            .concatMap(runs::delete)
            .then();
    }

    private static String newRunId() {
        return "r-" + UUID.randomUUID().toString().replace("-", "");
    }
}
