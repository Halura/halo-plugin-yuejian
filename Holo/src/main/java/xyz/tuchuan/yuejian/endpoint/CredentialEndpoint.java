package xyz.tuchuan.yuejian.endpoint;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 控制台侧「凭据 Secret 代建」端点（分组 {@code console.api.yuejian.tuchuan.xyz}）。
 *
 * <p>为什么需要它：Halo 2.26.1 的 Console **没有** Secret 管理页，设置表单里的
 * {@code $formkit: secret} 选择器新建时把名称硬编码为 {@code secret-xxxx}，
 * 而本插件要求凭据 Secret 名必须以 {@link YuejianConstants#SECRET_NAME_PREFIX} 开头
 * （{@code PublicSettings#validated} 与 {@code WereadCredentials#secretName} 两层校验）。
 * 普通用户在 Console 里因此<b>无法</b>自行建出合名的 Secret —— 由插件代建/轮换来解决。
 *
 * <p>契约（DEVELOPMENT_PLAN.md §5.4 的 C 组扩展）：
 * <ul>
 *   <li>{@code POST /credential-secret}：请求体 {@code {"apiKey":"<值>"}}；</li>
 *   <li>upsert 固定名 {@link #CREDENTIAL_SECRET_NAME}（{@code yuejian-weread}）的
 *       {@link Secret}（{@code type: Opaque}、字段 {@code apiKey}），再把插件配置的
 *       {@code secretName} 指向它（走 {@link YuejianConfigService#update}，不绕过其 revision 语义）；</li>
 *   <li>响应**只有** {@code {name, configured}}，**绝不回显 Key**。</li>
 * </ul>
 *
 * <h2>凭据不泄露（硬约束）</h2>
 * <ul>
 *   <li>Key 只出现在请求体 → Secret 写入这一条链路上；<b>不进日志</b>（本类不打印任何请求体内容）、
 *       不进响应、不进 ConfigMap（ConfigMap 里只有 Secret 名称）、不进自定义模型；</li>
 *   <li>校验失败的消息里也不含 Key（只有字段名与原因）；</li>
 *   <li>与 {@code WereadCredentials} 的既有口径一致：只记录「有/无」与 Secret 名。</li>
 * </ul>
 */
@Component
public class CredentialEndpoint implements CustomEndpoint {

    /** 插件代建的固定 Secret 名（前缀必须合法；改名会让既有配置指向不存在的 Secret）。 */
    public static final String CREDENTIAL_SECRET_NAME = "yuejian-weread";

    private static final String FIELD_API_KEY = YuejianConstants.SECRET_API_KEY_FIELD;

    private final OwnerGuard ownerGuard;
    private final CsrfGuard csrfGuard;
    private final YuejianConfigService configService;
    private final ReactiveExtensionClient client;

    public CredentialEndpoint(OwnerGuard ownerGuard, CsrfGuard csrfGuard,
        YuejianConfigService configService, ReactiveExtensionClient client) {
        this.ownerGuard = ownerGuard;
        this.csrfGuard = csrfGuard;
        this.configService = configService;
        this.client = client;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.CONSOLE_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .POST("/credential-secret", this::upsertCredentialSecret)
            .build();
    }

    /**
     * 代建/轮换凭据 Secret 并让插件配置指向它。
     *
     * <p>守卫顺序与 {@code ConsoleEndpoint#updateSettings} 完全一致：先过
     * CSRF（Content-Type + Origin + 局部 token）与 OwnerGuard，**再**读请求体
     * ——否则非 JSON 的 Content-Type 会先被 WebFlux 解码器抛成 500，绕过我们 400 的判定。
     */
    private Mono<ServerResponse> upsertCredentialSecret(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange,
            csrfGuard.verify(exchange)
                .then(ownerGuard.requireConsoleAccess(exchange))
                .flatMap(ownerUsername -> request
                    .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {
                    })
                    .switchIfEmpty(Mono.error(
                        YuejianApiException.validationFailed("请求体不能为空")))
                    .flatMap(body -> saveCredential(exchange, body))));
    }

    /** 校验 {@code apiKey} 并落盘；空白/缺失 → 400（消息里只有字段名，不含值）。 */
    private Mono<ServerResponse> saveCredential(ServerWebExchange exchange,
        Map<String, Object> body) {
        Object raw = body.get(FIELD_API_KEY);
        String value = raw instanceof String text ? text : null;
        if (value == null || value.isBlank()) {
            throw YuejianApiException.validationFailed(
                FIELD_API_KEY + " 不能为空（提交要保存的微信读书 API Key）");
        }
        return upsertSecret(value.trim())
            .then(pointSettingsToSecret())
            // 响应只回名称与状态：不包含 Key，也不包含 Key 的长度/片段。
            .then(ApiResponses.ok(exchange, new CredentialView(CREDENTIAL_SECRET_NAME, true)));
    }

    /** upsert {@code yuejian-weread}：不存在则建，存在则轮换（同名字段整体替换）。 */
    private Mono<Secret> upsertSecret(String apiKey) {
        return client.fetch(Secret.class, CREDENTIAL_SECRET_NAME)
            .flatMap(existing -> {
                existing.setType(Secret.SECRET_TYPE_OPAQUE);
                applyApiKey(existing, apiKey);
                return Retries.onConflict(client.update(existing));
            })
            .switchIfEmpty(Mono.defer(() -> {
                Secret created = new Secret();
                Metadata metadata = new Metadata();
                metadata.setName(CREDENTIAL_SECRET_NAME);
                metadata.setAnnotations(Map.of(
                    "description", "阅间微信读书凭据（由插件代建/轮换；本注解不含密钥内容）"));
                created.setMetadata(metadata);
                created.setType(Secret.SECRET_TYPE_OPAQUE);
                applyApiKey(created, apiKey);
                return Retries.onConflict(client.create(created));
            }));
    }

    /**
     * 把 Key 写进 {@code apiKey} 字段。
     *
     * <p>写入时 {@code stringData} 与 {@code data} 都设，保证「新建」与「轮换」把值整体替换。
     * <p><b>实测更正（T17-DOC-1，reviewer2 独立安全审查发现）</b>：本方法此前的注释声称
     * {@code stringData} 是「只写」字段、读取时不返回 —— <b>与实测不符</b>。管理员读取该 Secret 时
     * <b>两种表示都会返回</b>（{@code stringData.apiKey} 文本 + {@code data.apiKey} Base64），
     * 不要以为读回时 {@code stringData} 会被隐去。
     * <p>这不改变安全结论：Key 只落在 <b>Secret 资源</b>内（该资源同时含 {@code stringData} 与
     * {@code data} 两种表示），不出现在日志、C 端点响应、ConfigMap 与前端存储里；
     * 非主人读取该 Secret 会被 RBAC 拒绝。
     */
    private static void applyApiKey(Secret secret, String apiKey) {
        secret.setStringData(Map.of(FIELD_API_KEY, apiKey));
        secret.setData(Map.of(FIELD_API_KEY, apiKey.getBytes(StandardCharsets.UTF_8)));
    }

    /** 让插件配置的 {@code secretName} 指向代建的 Secret（显式提交该键 + 当前 revision）。 */
    private Mono<PublicSettings> pointSettingsToSecret() {
        PublicSettings patch = new PublicSettings();
        patch.setSecretName(CREDENTIAL_SECRET_NAME);
        return configService.revision()
            .defaultIfEmpty("")
            .flatMap(revision -> configService.update(patch, Set.of("secretName"), revision));
    }

    /** C/credential-secret 响应体：**只有**名称与状态，永远不含 Key。 */
    public record CredentialView(String name, boolean configured) {
    }
}
