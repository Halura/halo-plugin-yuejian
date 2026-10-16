package xyz.tuchuan.yuejian.sync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.EntryRepository;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.weread.WereadApi;
import xyz.tuchuan.yuejian.weread.WereadCredentials;
import xyz.tuchuan.yuejian.weread.dto.ShelfSnapshot;

/**
 * 完整书架同步（DEVELOPMENT_PLAN.md §4.3 十步）。
 *
 * <p>关键不变量（验收标准直接检查这些）：
 * <ul>
 *   <li><strong>合并前先关公开门禁</strong>：{@code sourceVisibilityReady=false} 落库 + 内存门禁关闭；
 *       只有本次书架<em>完整</em>合并成功、并完成成员缺失标记之后才重新打开；</li>
 *   <li>中途失败<strong>不清空</strong>旧书架：不执行缺失标记，也不更新
 *       {@code lastSuccessfulShelfAt} / 三类总数；</li>
 *   <li>只有真实成功才更新完整同步时间；网络失败且未开始合并时旧的 lastSuccessfulShelfAt 保持不变；</li>
 *   <li>60 分钟预算用尽时后续组件记为 SKIPPED，并释放互斥锁（由作业层负责）；</li>
 *   <li>组件各自独立成功失败（§4.3-⑨）；配置/认证/升级类错误跳过其余组件，避免无意义出站。</li>
 * </ul>
 */
@Component
public class LibrarySyncService {

    private static final Logger log = LoggerFactory.getLogger(LibrarySyncService.class);

    private final WereadApi api;
    private final WereadCredentials credentials;
    private final StateRepository states;
    private final SourceVisibilityGate gate;
    private final ShelfMergeService shelfMerge;
    private final ProgressRefreshService progressRefresh;
    private final NotebooksSyncService notebooks;
    private final StatsSyncService stats;
    private final EntryRepository entries;
    private final YuejianConfigService config;
    private final Clock clock;

    public LibrarySyncService(WereadApi api, WereadCredentials credentials, StateRepository states,
        SourceVisibilityGate gate, ShelfMergeService shelfMerge,
        ProgressRefreshService progressRefresh, NotebooksSyncService notebooks,
        StatsSyncService stats, EntryRepository entries, YuejianConfigService config,
        Clock clock) {
        this.api = api;
        this.credentials = credentials;
        this.states = states;
        this.gate = gate;
        this.shelfMerge = shelfMerge;
        this.progressRefresh = progressRefresh;
        this.notebooks = notebooks;
        this.stats = stats;
        this.entries = entries;
        this.config = config;
        this.clock = clock;
    }

    public Mono<RunResult> run(String runId, Instant now) {
        RunState state = new RunState();
        Instant deadline = now.plus(YuejianConstants.LIBRARY_SYNC_BUDGET);
        return closeVisibility()
            .then(credentials.configured())
            .flatMap(configured -> {
                if (!configured) {
                    state.fatal = true;
                    state.outcomes.add(ComponentOutcome.failed(SyncComponent.SHELF, 0,
                        "未配置微信读书凭据：secretName 未指向有效的 yuejian- Secret，或 apiKey 为空"));
                    return Mono.empty();
                }
                return api.shelfSync()
                    .flatMap(snapshot -> mergeShelf(state, snapshot, runId, now))
                    .onErrorResume(throwable -> shelfFailure(state, throwable).then());
            })
            .then(Mono.defer(() -> rest(state, runId, now, deadline)))
            .then(Mono.fromSupplier(() -> RunResult.of(state.outcomes, firstProblem(state))));
    }

    /** §4.3-③：合并前先让公开门禁失效（内存 + 落库），失败时保持关闭。 */
    private Mono<Void> closeVisibility() {
        gate.close();
        return states.mutate(spec -> spec.setSourceVisibilityReady(false)).then();
    }

    private Mono<Void> mergeShelf(RunState state, ShelfSnapshot snapshot, String runId, Instant now) {
        return shelfMerge.merge(snapshot, runId, now)
            .flatMap(result -> {
                if (!result.complete()) {
                    state.outcomes.add(ComponentOutcome.failed(SyncComponent.SHELF, result.written(),
                        "书架合并未完整成功（写入 " + result.written() + "/" + result.total()
                            + "）：" + result.message()));
                    return Mono.empty();
                }
                state.outcomes.add(ComponentOutcome.succeeded(SyncComponent.SHELF, result.written(),
                    "书架已完整合并：" + result.written() + " 条"));
                return shelfMerge.markMissing(ShelfMergeService.entryIds(result.items()), now)
                    .flatMap(marked -> persistShelfSuccess(result.items(), now)
                        .doOnNext(ignored -> log.info(
                            "书架完整同步成功，条目 {} 条，标记移出 {} 条", result.written(), marked)));
            })
            .then();
    }

    /** 只有真正完整成功才落这三项（§4.3-⑤）。 */
    private Mono<Void> persistShelfSuccess(List<ShelfItem> items, Instant now) {
        return states.mutate(spec -> {
            spec.setLastSuccessfulShelfAt(now);
            spec.setLastCompleteShelfCounts(ShelfItem.counts(items));
            spec.setSourceVisibilityReady(true);
            spec.setGatewayState(YuejianState.GATEWAY_READY);
        }).doOnNext(ignored -> gate.open()).then();
    }

    private Mono<Void> shelfFailure(RunState state, Throwable throwable) {
        state.outcomes.add(ComponentOutcome.failed(SyncComponent.SHELF, 0,
            ComponentOutcome.describe(throwable)));
        if (SyncFailures.fatal(throwable)) {
            state.fatal = true;
        }
        String gatewayState = SyncFailures.gatewayStateOf(throwable);
        if (gatewayState == null) {
            return Mono.empty();
        }
        return states.mutate(spec -> spec.setGatewayState(gatewayState)).then();
    }

    private Mono<Void> rest(RunState state, String runId, Instant now, Instant deadline) {
        if (state.fatal) {
            for (String component : List.of(SyncComponent.PROGRESS, SyncComponent.NOTEBOOKS,
                SyncComponent.STATS)) {
                state.outcomes.add(ComponentOutcome.skipped(component,
                    "上游未配置/需要重新认证/需要升级技能，本轮跳过"));
            }
            return Mono.empty();
        }
        return component(state, SyncComponent.PROGRESS, deadline,
                () -> progress(state, runId, now))
            .then(component(state, SyncComponent.NOTEBOOKS, deadline,
                () -> notebooks.sync(runId, now)))
            .then(component(state, SyncComponent.STATS, deadline,
                () -> zone().flatMap(zone -> stats.sync(runId, now, zone))));
    }

    private Mono<ComponentOutcome> progress(RunState state, String runId, Instant now) {
        return entries.listAll()
            .filter(entry -> entry.getSpec() != null
                && ShelfItem.TYPE_BOOK.equals(entry.getSpec().getSourceType())
                && ProgressRefreshService.needsRefresh(entry.getSpec(), now))
            .map(entry -> entry.getMetadata().getName())
            .collectList()
            .flatMap(ids -> ids.isEmpty()
                ? Mono.just(ComponentOutcome.succeeded(SyncComponent.PROGRESS, 0,
                    "没有需要刷新的书籍进度（24 小时新鲜度规则）"))
                : progressRefresh.refresh(ids, runId, now));
    }

    private Mono<Void> component(RunState state, String name, Instant deadline,
        Supplier<Mono<ComponentOutcome>> action) {
        if (Instant.now(clock).isAfter(deadline)) {
            state.outcomes.add(ComponentOutcome.skipped(name, "60 分钟预算已用尽，本轮未执行"));
            return Mono.empty();
        }
        return action.get().doOnNext(state.outcomes::add).then();
    }

    /**
     * 读取配置时区。
     *
     * <p>原先用 {@code config.load().block()} 在响应式链里阻塞调用线程；现在改为返回
     * {@code Mono}，由 STATS 组件在自己的订阅里取用。读取失败或时区字符串非法都回退默认时区，
     * 与原来的 try/catch 语义一致；{@code config.load()} 契约上不会为空（内部有
     * {@code defaultIfEmpty}），这里仍兜一层默认时区，避免 STATS 因空配置被静默跳过。
     */
    private Mono<ZoneId> zone() {
        return config.load()
            .map(settings -> {
                String timeZone = settings == null ? null : settings.getTimeZone();
                return timeZone == null || timeZone.isBlank()
                    ? ZoneId.of(YuejianConstants.DEFAULT_TIME_ZONE) : ZoneId.of(timeZone);
            })
            .switchIfEmpty(Mono.fromSupplier(() -> ZoneId.of(YuejianConstants.DEFAULT_TIME_ZONE)))
            .onErrorResume(RuntimeException.class, e -> {
                log.warn("读取配置时区失败，回退默认时区", e);
                return Mono.just(ZoneId.of(YuejianConstants.DEFAULT_TIME_ZONE));
            });
    }

    private static String firstProblem(RunState state) {
        RunResult result = RunResult.of(state.outcomes, null);
        return result.firstProblem();
    }

    private static final class RunState {
        private final List<ComponentOutcome> outcomes = new ArrayList<>();
        private boolean fatal;
    }
}
