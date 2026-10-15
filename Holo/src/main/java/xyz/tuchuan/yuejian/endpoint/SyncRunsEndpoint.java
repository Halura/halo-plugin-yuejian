package xyz.tuchuan.yuejian.endpoint;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.sync.SyncRunService;

/**
 * 同步作业端点（分组 {@code uc.api.yuejian.tuchuan.xyz}，DEVELOPMENT_PLAN.md §5.3）。
 *
 * <ul>
 *   <li>{@code POST O/sync-runs}：提交同步作业，立即返回 {@code 202} + runId；
 *       同一运行请求重复提交返回同一个 runId；不同作业忙碌返回 {@code 409 SYNC_BUSY}；</li>
 *   <li>{@code GET O/sync-runs/{runId}}：查询作业状态——各组件状态、简短错误与重试建议；
 *       不返回上游正文或任何凭据。</li>
 * </ul>
 *
 * <p>仅主人可用；POST 带 JSON 请求体，因此与 Console PUT/settings 一样先过
 * {@link CsrfGuard#verify}（JSON 内容类型 + Origin + CSRF token）再读请求体。
 * 单书作业只允许 {@code DETAIL/PROGRESS/ANNOTATIONS}（校验在 {@link SyncRunService#start}）。
 */
@Component
public class SyncRunsEndpoint implements CustomEndpoint {

    private static final Logger log = LoggerFactory.getLogger(SyncRunsEndpoint.class);

    /** 作业请求体允许的字段（其余一律拒绝，与 Console settings 同风格）。 */
    private static final Set<String> ALLOWED_KEYS = Set.of("kind", "entryId", "components");

    private final OwnerGuard ownerGuard;
    private final CsrfGuard csrfGuard;
    private final SyncRunService syncRuns;

    public SyncRunsEndpoint(OwnerGuard ownerGuard, CsrfGuard csrfGuard, SyncRunService syncRuns) {
        this.ownerGuard = ownerGuard;
        this.csrfGuard = csrfGuard;
        this.syncRuns = syncRuns;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.OWNER_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .POST("/sync-runs", this::create)
            .GET("/sync-runs/{runId}", this::get)
            .build();
    }

    private Mono<ServerResponse> create(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange, csrfGuard.verify(exchange)
            .then(ownerGuard.requireOwner(exchange))
            .flatMap(username -> request.bodyToMono(
                    new ParameterizedTypeReference<Map<String, Object>>() {
                    })
                .switchIfEmpty(Mono.error(
                    YuejianApiException.validationFailed("请求体不能为空")))
                .flatMap(this::parse)
                .flatMap(req -> syncRuns.start(req))
                .flatMap(handle -> ApiResponses.okStatus(exchange, HttpStatus.ACCEPTED,
                    new SyncRunCreatedView(handle.runId(), handle.created())))));
    }

    private Mono<ServerResponse> get(ServerRequest request) {
        var exchange = request.exchange();
        // GET 为只读查询，与 Console GET /status 一致：只做主人校验，CSRF 门禁仅用于 POST。
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange)
            .flatMap(username -> {
                String runId = request.pathVariable("runId");
                return syncRuns.find(runId)
                    .switchIfEmpty(Mono.error(
                        YuejianApiException.notFound("同步作业不存在：" + runId)))
                    .flatMap(run -> ApiResponses.ok(exchange, SyncRunView.of(run)));
            }));
    }

    /** 请求体 → {@link SyncRunService.Request}；未知字段、类型不符一律 400。 */
    private Mono<SyncRunService.Request> parse(Map<String, Object> body) {
        return Mono.defer(() -> {
            for (String key : body.keySet()) {
                if (!ALLOWED_KEYS.contains(key)) {
                    return Mono.error(YuejianApiException.validationFailed("不支持的字段：" + key));
                }
            }
            String kind = requireString(body, "kind");
            if (YuejianSyncRun.RUN_KIND_BOOK.equals(kind)) {
                String entryId = requireString(body, "entryId");
                Object raw = body.get("components");
                if (!(raw instanceof List<?> list) || list.isEmpty()) {
                    return Mono.error(YuejianApiException.validationFailed(
                        "单书同步必须提供非空 components（DETAIL/PROGRESS/ANNOTATIONS）"));
                }
                List<String> components = new ArrayList<>();
                for (Object item : list) {
                    if (!(item instanceof String name) || name.isBlank()) {
                        return Mono.error(YuejianApiException.validationFailed(
                            "components 必须是非空字符串数组"));
                    }
                    components.add(name);
                }
                return Mono.just(SyncRunService.Request.book(entryId, components,
                    YuejianSyncRun.TRIGGER_MANUAL));
            }
            if (!YuejianSyncRun.RUN_KIND_LIBRARY.equals(kind)) {
                return Mono.error(YuejianApiException.validationFailed(
                    "不支持的同步类型：" + kind + "（只允许 LIBRARY 或 BOOK）"));
            }
            warnIgnoredLibraryFields(body);
            return Mono.just(SyncRunService.Request.library(YuejianSyncRun.TRIGGER_MANUAL));
        });
    }

    /**
     * {@code kind=LIBRARY} 时 {@code entryId}/{@code components} 被忽略：留一条明确告警。
     *
     * <p>契约（{@code docs/openapi.yaml}、DECISIONS Q6）规定 LIBRARY 不校验、也不报错这两个字段，
     * 因此这里<strong>只记日志、不改变响应</strong>——静默忽略容易被调用方误读为「已按组件过滤」。
     * 仅当字段确实带了非 null 值时才告警（客户端显式传 null 不算误用）。
     */
    private static void warnIgnoredLibraryFields(Map<String, Object> body) {
        List<String> ignored = new ArrayList<>();
        for (String key : List.of("entryId", "components")) {
            if (body.get(key) != null) {
                ignored.add(key);
            }
        }
        if (!ignored.isEmpty()) {
            log.warn("kind=LIBRARY 不接受 {}，本次已忽略（不校验、不报错）；需要按组件同步请改用 kind=BOOK",
                String.join("、", ignored));
        }
    }

    private static String requireString(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw YuejianApiException.validationFailed("缺少必填字段：" + key);
        }
        return s;
    }

    /** POST /sync-runs 202 响应体。{@code created=false} 表示复用了正在运行的同一作业。 */
    public record SyncRunCreatedView(String runId, boolean created) {
    }

    /** GET /sync-runs/{runId} 响应体：组件状态 + 重试建议，无上游正文/凭据。 */
    public record SyncRunView(String runId, String kind, String entryId, String trigger,
                              String state, Instant startedAt, Instant finishedAt, String message,
                              List<ComponentView> components, boolean retryable,
                              String retryHint) {

        public record ComponentView(String name, String state, Integer itemCount,
                                    String message) {

            static ComponentView of(YuejianSyncRun.Component component) {
                return new ComponentView(component.getName(), component.getState(),
                    component.getItemCount(), component.getMessage());
            }
        }

        static SyncRunView of(YuejianSyncRun run) {
            var spec = run.getSpec();
            List<ComponentView> components = new ArrayList<>();
            if (spec.getComponents() != null) {
                for (YuejianSyncRun.Component component : spec.getComponents()) {
                    components.add(ComponentView.of(component));
                }
            }
            boolean retryable;
            String hint;
            switch (spec.getState() == null ? "" : spec.getState()) {
                case YuejianSyncRun.STATE_SUCCEEDED -> {
                    retryable = false;
                    hint = "同步成功，无需重试";
                }
                case YuejianSyncRun.STATE_PARTIAL -> {
                    retryable = true;
                    hint = "部分组件未成功，可重新提交同一作业补齐失败组件";
                }
                case YuejianSyncRun.STATE_FAILED -> {
                    retryable = true;
                    hint = "作业失败，可重新提交同一作业";
                }
                case YuejianSyncRun.STATE_INTERRUPTED -> {
                    retryable = true;
                    hint = "作业被中断（通常是插件重启），可重新提交同一作业";
                }
                default -> {
                    retryable = false;
                    hint = "作业进行中，请稍后刷新查看";
                }
            }
            return new SyncRunView(run.getMetadata() == null ? null : run.getMetadata().getName(),
                spec.getKind(), spec.getEntryId(), spec.getTrigger(), spec.getState(),
                spec.getStartedAt(), spec.getFinishedAt(), spec.getMessage(), components,
                retryable, hint);
        }
    }
}
