package xyz.tuchuan.yuejian.repository;

import java.time.Instant;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.support.ExtensionLiveness;
import xyz.tuchuan.yuejian.support.Retries;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * {@link YuejianState} 单例仓库（name 固定 {@code main}）。
 *
 * <p>DEVELOPMENT_PLAN.md §4.2/§4.5：
 * <ul>
 *   <li>单例 {@code main}，创建后<strong>不由静态 YAML 重置</strong>，也不能存 Key；</li>
 *   <li>{@code schemaVersion=1} 在首次成功初始化后写入，重启不得覆盖；</li>
 *   <li>主人首次绑定后设置页禁止更换（换人返回 403）；</li>
 * </ul>
 */
@Component
public class StateRepository {

    private final ReactiveExtensionClient client;

    public StateRepository(ReactiveExtensionClient client) {
        this.client = client;
    }

    /** 读路径：只读获取；不存在或已删除（墓碑）返回空。 */
    public Mono<YuejianState> fetch() {
        return ExtensionLiveness.liveOnly(
            client.fetch(YuejianState.class, YuejianState.SINGLETON_NAME));
    }

    /** 写前读：保留墓碑，供 ensureExists/绑定判断"创建还是更新"。 */
    public Mono<YuejianState> fetchIncludingDeleted() {
        return client.fetch(YuejianState.class, YuejianState.SINGLETON_NAME);
    }

    /**
     * 取出单例，不存在则创建（不含 schemaVersion，交由迁移状态机在成功后写入）。
     *
     * <p>幂等：已存在时<strong>不做任何写入</strong>。
     */
    public Mono<YuejianState> ensureExists() {
        // 写路径：墓碑也算"已存在"，否则会在墓碑上 create 而撞 409。
        return fetchIncludingDeleted().switchIfEmpty(Mono.defer(this::create));
    }

    /** 已绑定主人的用户名；未绑定返回空。 */
    public Mono<String> boundOwner() {
        return fetch().mapNotNull(state -> {
            if (state.getSpec() == null) {
                return null;
            }
            String owner = state.getSpec().getBoundOwnerUsername();
            return owner == null || owner.isBlank() ? null : owner;
        });
    }

    /**
     * 绑定主人（首次配置）。已绑定同一账号时幂等返回；已绑定其它账号返回 403。
     */
    public Mono<YuejianState> bindOwner(String username, String accountLabel) {
        Objects.requireNonNull(username, "username");
        return ensureExists().flatMap(state -> {
            String bound = state.getSpec().getBoundOwnerUsername();
            if (bound != null && !bound.isBlank()) {
                if (bound.equals(username)) {
                    return Mono.just(state);
                }
                return Mono.error(YuejianApiException.ownerRequired(
                    "本插件已绑定主人 " + bound + "，不允许更换"));
            }
            state.getSpec().setBoundOwnerUsername(username);
            if (accountLabel != null && !accountLabel.isBlank()) {
                state.getSpec().setAccountLabel(accountLabel);
            }
            state.getSpec().setBoundAt(Instant.now());
            return Retries.onConflict(client.update(state));
        });
    }

    /** 读改写单例（并发冲突最多重试 3 次）。 */
    public Mono<YuejianState> mutate(Consumer<YuejianState.YuejianStateSpec> mutator) {
        Objects.requireNonNull(mutator, "mutator");
        return Retries.onConflict(ensureExists().flatMap(state -> {
            if (state.getSpec() == null) {
                state.setSpec(newSpec());
            }
            mutator.accept(state.getSpec());
            return client.update(state);
        }));
    }

    private Mono<YuejianState> create() {
        YuejianState state = new YuejianState();
        Metadata metadata = new Metadata();
        metadata.setName(YuejianState.SINGLETON_NAME);
        state.setMetadata(metadata);
        state.setSpec(newSpec());
        return client.create(state)
            // 并发创建时以库里已有的为准；重新读取再失败就抛出原始异常
            .onErrorResume(throwable -> fetchIncludingDeleted()
                .switchIfEmpty(Mono.error(throwable)));
    }

    private YuejianState.YuejianStateSpec newSpec() {
        YuejianState.YuejianStateSpec spec = new YuejianState.YuejianStateSpec();
        spec.setGatewayState(YuejianState.GATEWAY_UNCONFIGURED);
        spec.setMigrationState(YuejianState.MIGRATION_NONE);
        spec.setSourceVisibilityReady(false);
        return spec;
    }
}
