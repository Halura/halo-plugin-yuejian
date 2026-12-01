package xyz.tuchuan.yuejian.endpoint;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.backup.BackupService;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.repository.SyncRunRepository;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.CsrfTokens;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.security.OriginPolicy;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.YuejianApiException;
import xyz.tuchuan.yuejian.weread.WereadCredentials;
import xyz.tuchuan.yuejian.weread.WereadGatewayClient;

/**
 * 控制台侧端点（分组 {@code console.api.yuejian.tuchuan.xyz}）。
 *
 * <p>DEVELOPMENT_PLAN.md §5.4：
 * <ul>
 *   <li>{@code GET /session}：已绑定只有主人可用；未绑定只有现有超级管理员可用，并在这里拿到初始化 token；</li>
 *   <li>{@code GET /status}：插件/数据版本、safeMode（含 {@code safeModeForced}）、凭据是否存在、
 *       绑定主人、最后一次同步摘要，<strong>不返回任何 Key</strong>；</li>
 *   <li>{@code PUT /settings}：白名单 + expectedRevision 校验；<strong>首次成功写入时绑定主人</strong>。</li>
 * </ul>
 *
 * <p>T10-③新增（与上面三条同一套门禁；导出/恢复是写类操作，额外要求 CSRF）：
 * <ul>
 *   <li>{@code POST /backups/export}：导出七类模型 + 配置的版本化数据包，<strong>不含任何凭据</strong>；</li>
 *   <li>{@code POST /backups/restore}：按数据包恢复，<strong>只补缺不覆盖</strong>，完成后强制回到私密（公开与自动同步关闭、可见门禁关闭）；</li>
 *   <li>{@code GET /backups/status}：备份格式版本、实时逐模型记录数、本次进程内的最近导出/恢复摘要。</li>
 * </ul>
 */
@Component
public class ConsoleEndpoint implements CustomEndpoint {

    private static final String EXPECTED_REVISION = "expectedRevision";

    private final OwnerGuard ownerGuard;
    private final CsrfGuard csrfGuard;
    private final YuejianConfigService configService;
    private final StateRepository stateRepository;
    private final SyncRunRepository syncRunRepository;
    private final OriginPolicy originPolicy;
    private final PluginContext pluginContext;
    private final WereadCredentials credentials;
    private final BackupService backupService;
    private final SafeMode safeMode;

    private final WereadGatewayClient gatewayClient;

    public ConsoleEndpoint(OwnerGuard ownerGuard, CsrfGuard csrfGuard,
        YuejianConfigService configService, StateRepository stateRepository,
        SyncRunRepository syncRunRepository, OriginPolicy originPolicy,
        PluginContext pluginContext, WereadCredentials credentials, BackupService backupService,
        SafeMode safeMode, WereadGatewayClient gatewayClient) {
        this.ownerGuard = ownerGuard;
        this.csrfGuard = csrfGuard;
        this.configService = configService;
        this.stateRepository = stateRepository;
        this.syncRunRepository = syncRunRepository;
        this.originPolicy = originPolicy;
        this.pluginContext = pluginContext;
        this.credentials = credentials;
        this.backupService = backupService;
        this.safeMode = safeMode;
        this.gatewayClient = gatewayClient;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.CONSOLE_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .GET("/session", this::session)
            .GET("/status", this::status)
            .PUT("/settings", this::updateSettings)
            .POST("/backups/export", this::exportBackup)
            .POST("/backups/restore", this::restoreBackup)
            .GET("/backups/status", this::backupStatus)
            .build();
    }

    /** 导出备份数据包（写类操作：过 CSRF 与 Console 门禁）。 */
    private Mono<ServerResponse> exportBackup(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange,
            csrfGuard.verify(exchange)
                .then(ownerGuard.requireConsoleAccess(exchange))
                .flatMap(username -> backupService.export())
                .flatMap(pkg -> ApiResponses.ok(exchange, pkg)));
    }

    /**
     * 从备份数据包恢复（写类操作：过 CSRF 与 Console 门禁）。
     *
     * <p>先 {@code parse}（格式/版本/校验和/逐条结构）再 {@code restore}：
     * 残缺或被改动的包在写库之前就被拒绝，不会写进去一半。
     */
    private Mono<ServerResponse> restoreBackup(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange,
            csrfGuard.verify(exchange)
                .then(ownerGuard.requireConsoleAccess(exchange))
                .flatMap(username -> request.bodyToMono(JsonNode.class)
                    .switchIfEmpty(Mono.error(
                        YuejianApiException.validationFailed("请求体不能为空")))
                    .flatMap(body -> backupService.restore(backupService.parse(body))))
                .flatMap(report -> ApiResponses.ok(exchange, report)));
    }

    /** 备份能力与实时记录数（只读：与 GET /status 一致，不要求 CSRF）。 */
    private Mono<ServerResponse> backupStatus(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange,
            ownerGuard.requireConsoleAccess(exchange)
                .flatMap(username -> backupService.status())
                .flatMap(status -> ApiResponses.ok(exchange, status)));
    }

    private Mono<ServerResponse> session(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireConsoleAccess(exchange)
            .flatMap(username -> Mono.zip(CsrfTokens.issueOrReuse(exchange), configService.load(),
                    stateRepository.ensureExists(), configService.revision(),
                    credentials.configured())
                .flatMap(values -> {
                    PublicSettings settings = values.getT2();
                    YuejianState.YuejianStateSpec state = values.getT3().getSpec();
                    String bound = state == null ? null : state.getBoundOwnerUsername();
                    boolean initialized = bound != null && !bound.isBlank();
                    return ApiResponses.ok(exchange, new SessionView(username, initialized,
                        !initialized, values.getT1(), settings.getPublicOrigin(),
                        settings.getTimeZone(), values.getT5(),
                        settings.getSyncEnabled(), settings.getSyncIntervalHours(),
                        settings.getPublicEnabled(),
                        state == null ? null : state.getSchemaVersion(),
                        values.getT4(),
                        pluginContext.getVersion()));
                })));
    }

    private Mono<ServerResponse> status(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireConsoleAccess(exchange)
            .flatMap(username -> Mono.zip(configService.load(), stateRepository.ensureExists(),
                    syncRunRepository.listRecent(1).collectList(), effectiveSafeMode(),
                    configService.revision(), credentials.configured())
                .flatMap(values -> {
                    PublicSettings settings = values.getT1();
                    YuejianState.YuejianStateSpec state = values.getT2().getSpec();
                    var runs = values.getT3();
                    return ApiResponses.ok(exchange,
                        statusView(settings, state, runs, values.getT4(), values.getT5(),
                            values.getT6()));
                })));
    }

    /**
     * 组装 C/status 响应体（包级可见：测试走同一条生产组装路径，而不是自己构造 record）。
     *
     * <p>告警在本方法内部读取（{@link #upgradeWarning()}），签名里没有告警参数，
     * 调用方无法把它替换成 null；{@code status()} 只负责取数据并调用本方法。
     */
    StatusView statusView(PublicSettings settings, YuejianState.YuejianStateSpec state,
        List<YuejianSyncRun> runs, Boolean safeModeEffective, String settingsRevision,
        Boolean secretConfigured) {
        return new StatusView(
            pluginContext.getVersion(),
            state == null ? null : state.getSchemaVersion(),
            state == null ? null : state.getGatewayState(),
            state == null ? null : state.getMigrationState(),
            state == null ? null : state.getBoundOwnerUsername(),
            settings.getPublicOrigin(),
            secretConfigured,
            settings.getSyncEnabled(),
            settings.getPublicEnabled(),
            state == null ? null : state.getSourceVisibilityReady(),
            settingsRevision,
            runs.isEmpty() ? null : RunView.of(runs.get(0)),
            safeModeEffective,
            safeMode.enabled(),
            upgradeWarning());
    }

    private Mono<ServerResponse> updateSettings(ServerRequest request) {
        var exchange = request.exchange();
        // 顺序很重要：先把 CSRF/Origin/Content-Type 与 OwnerGuard 过完，再读请求体。
        // 2026-10-08 隔离实例实测：先 bodyToMono 的话，非 JSON Content-Type 会由 WebFlux
        // 解码器先抛 UnsupportedMediaTypeStatusException，绕过我们 400 的判定、变成 500。
        return ApiResponses.wrap(exchange,
            csrfGuard.verify(exchange)
                .then(ownerGuard.requireConsoleAccess(exchange))
                .flatMap(ownerUsername -> request
                    .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {
                    })
                    .switchIfEmpty(Mono.error(
                        YuejianApiException.validationFailed("请求体不能为空")))
                    .flatMap(body -> {
                        validateFields(body);
                        PublicSettings patch = toSettings(body);
                        String expected = asString(body.get(EXPECTED_REVISION));
                        return configService.update(patch, explicitKeys(body), expected)
                            .flatMap(saved -> ensureBound(ownerUsername).thenReturn(saved))
                            .flatMap(saved -> Mono.zip(revision(), credentials.configured())
                                .flatMap(values -> ApiResponses.ok(exchange,
                                    new SettingsView(saved.getPublicOrigin(),
                                        saved.getTimeZone(), values.getT2(), saved.getSyncEnabled(),
                                        saved.getSyncIntervalHours(), saved.getPublicEnabled(),
                                        values.getT1()))));
                    })));
    }

    /** 首次成功写入配置时绑定主人；已绑定则不动。 */
    private Mono<Void> ensureBound(String username) {
        return stateRepository.boundOwner()
            .flatMap(existing -> Mono.<Void>empty())
            .switchIfEmpty(Mono.defer(() -> stateRepository.bindOwner(username, null).then()));
    }

    /** 当前配置对象的 revision（十进制字符串）。 */
    private Mono<String> revision() {
        return configService.revision();
    }

    /**
     * 有效安全模式：两个来源取或。
     *
     * <ol>
     *   <li>系统属性/配置强制开启（{@code -Dyuejian.safe-mode=true}）——出站与公开被关闭；</li>
     *   <li>站点外部地址无法确定（没配 {@code publicOrigin} 且拿不到 Halo 外部地址）——写操作一律拒绝。</li>
     * </ol>
     * 两者都表示"现在不该有写入或出站"，所以状态页统一报 {@code safeMode=true}，
     * 再用 {@code safeModeForced} 区分到底是不是本进程被强制冻住。
     *
     * <p>包内可见而非 private：状态端点的组装依赖整个 WebFlux 请求链，本方法是可以独立钉住的判定逻辑。
     */
    Mono<Boolean> effectiveSafeMode() {
        if (safeMode.enabled()) {
            return Mono.just(true);
        }
        return originPolicy.expectedOrigin()
            .map(origin -> false)
            .defaultIfEmpty(true)
            .onErrorReturn(true);
    }

    /**
     * 上游升级告警（瞬时值，CCP-SK106-03）：本次进程内最近一次「提示升级但回包可用」的文本。
     *
     * <p>不落库、不迁移：源头是 {@code WereadGatewayClient} 的内存 {@code AtomicReference}，
     * 重启即失，{@code clearUpgrade()} 同时清空。没有告警时返回 {@code null}（键仍然出现在响应体里）。
     *
     * <p>包内可见而非 private：与 {@link #effectiveSafeMode()} 同理，可独立钉住而不必拉起整条
     * WebFlux 请求链。
     */
    String upgradeWarning() {
        return gatewayClient.upgradeWarningMessage().orElse(null);
    }

    /** 本次请求显式提交的白名单键（不含 expectedRevision）；值为 null 表示清空该项。 */
    private static Set<String> explicitKeys(Map<String, Object> body) {
        Set<String> keys = new LinkedHashSet<>();
        for (String key : body.keySet()) {
            if (PublicSettings.WHITELIST_KEYS.contains(key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static void validateFields(Map<String, Object> body) {
        for (String key : body.keySet()) {
            if (!PublicSettings.WHITELIST_KEYS.contains(key) && !EXPECTED_REVISION.equals(key)) {
                throw YuejianApiException.validationFailed("不支持的字段：" + key);
            }
        }
        if (!body.containsKey(EXPECTED_REVISION)) {
            throw YuejianApiException.versionRequired(
                "缺少 expectedRevision（首次初始化请显式传 null）");
        }
    }

    private static PublicSettings toSettings(Map<String, Object> body) {
        PublicSettings patch = new PublicSettings();
        if (body.containsKey("publicOrigin")) {
            patch.setPublicOrigin(asString(body.get("publicOrigin")));
        }
        if (body.containsKey("timeZone")) {
            patch.setTimeZone(asString(body.get("timeZone")));
        }
        if (body.containsKey("secretName")) {
            patch.setSecretName(asString(body.get("secretName")));
        }
        if (body.containsKey("syncEnabled")) {
            patch.setSyncEnabled(asBoolean(body.get("syncEnabled")));
        }
        if (body.containsKey("syncIntervalHours")) {
            patch.setSyncIntervalHours(asInteger(body.get("syncIntervalHours")));
        }
        if (body.containsKey("publicEnabled")) {
            patch.setPublicEnabled(asBoolean(body.get("publicEnabled")));
        }
        return patch;
    }

    private static String asString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        throw YuejianApiException.validationFailed("字段类型必须是字符串");
    }

    private static Boolean asBoolean(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw YuejianApiException.validationFailed("字段类型必须是布尔值");
    }

    private static Integer asInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            double asDouble = number.doubleValue();
            if (asDouble != Math.rint(asDouble)) {
                throw YuejianApiException.validationFailed("字段类型必须是整数");
            }
            return number.intValue();
        }
        throw YuejianApiException.validationFailed("字段类型必须是整数");
    }

    /** C/session 响应体。 */
    public record SessionView(String username, boolean initialized, boolean canInitialize,
                              String csrfToken, String publicOrigin, String timeZone,
                              boolean secretConfigured, Boolean syncEnabled,
                              Integer syncIntervalHours, Boolean publicEnabled,
                              Integer schemaVersion, String settingsRevision,
                              String pluginVersion) {
    }

    /** C/status 响应体（不含任何 Key）。 */
    public record StatusView(String pluginVersion, Integer schemaVersion, String gatewayState,
                             String migrationState, String boundOwnerUsername,
                             String publicOrigin, boolean secretConfigured, Boolean syncEnabled,
                             Boolean publicEnabled, Boolean sourceVisibilityReady,
                             String settingsRevision, RunView lastSyncRun, boolean safeMode,
                             boolean safeModeForced,
                             @JsonInclude(JsonInclude.Include.ALWAYS) String upgradeWarning) {
    }

    /** C/settings 响应体。 */
    public record SettingsView(String publicOrigin, String timeZone, boolean secretConfigured,
                               Boolean syncEnabled, Integer syncIntervalHours,
                               Boolean publicEnabled, String revision) {
    }

    /** 同步记录摘要。 */
    public record RunView(String name, String kind, String state, String startedAt,
                          String finishedAt, String message) {

        static RunView of(YuejianSyncRun run) {
            String kind = null;
            String state = null;
            String startedAt = null;
            String finishedAt = null;
            String message = null;
            if (run.getSpec() != null) {
                kind = run.getSpec().getKind();
                state = run.getSpec().getState();
                startedAt = run.getSpec().getStartedAt() == null
                    ? null : run.getSpec().getStartedAt().toString();
                finishedAt = run.getSpec().getFinishedAt() == null
                    ? null : run.getSpec().getFinishedAt().toString();
                message = run.getSpec().getMessage();
            }
            return new RunView(run.getMetadata() == null ? null : run.getMetadata().getName(),
                kind, state, startedAt, finishedAt, message);
        }
    }
}
