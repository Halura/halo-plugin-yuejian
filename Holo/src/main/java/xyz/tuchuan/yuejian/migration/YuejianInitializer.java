package xyz.tuchuan.yuejian.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.ModelSchemes;
import xyz.tuchuan.yuejian.model.YuejianState;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.repository.SyncRunRepository;

/**
 * 插件初始化与迁移入口。
 *
 * <p>DEVELOPMENT_PLAN.md §4.5：启动时注册自定义模型 Scheme（停止时注销），
 * {@code schemaVersion=1} 在<strong>首次成功初始化后</strong>写入，升级只加可选字段或走显式幂等迁移
 * （显式迁移由 {@link YuejianMigrator} 的状态机负责）。
 *
 * <p>幂等性由这三步保证：单例不存在才创建；未完成的同步记录才被标记；
 * schema 已是当前版本且迁移已标记完成时<strong>不写库</strong>（因此重启后 {@code metadata.version} 不变）。
 */
@Component
public class YuejianInitializer {

    private static final Logger log = LoggerFactory.getLogger(YuejianInitializer.class);

    private final ModelSchemes modelSchemes;
    private final StateRepository stateRepository;
    private final SyncRunRepository syncRunRepository;
    private final YuejianMigrator migrator;

    public YuejianInitializer(ModelSchemes modelSchemes, StateRepository stateRepository,
        SyncRunRepository syncRunRepository, YuejianMigrator migrator) {
        this.modelSchemes = modelSchemes;
        this.stateRepository = stateRepository;
        this.syncRunRepository = syncRunRepository;
        this.migrator = migrator;
    }

    /** 注册模型并完成幂等初始化；返回初始化后的单例状态。 */
    public Mono<YuejianState> initialize() {
        return Mono.defer(() -> {
            modelSchemes.registerAll();
            return stateRepository.ensureExists()
                .flatMap(state -> syncRunRepository.markUnfinishedInterrupted()
                    .flatMap(interrupted -> {
                        if (interrupted > 0) {
                            log.info("已有 {} 条未完成的同步记录被标记为 INTERRUPTED", interrupted);
                        }
                        return migrator.migrate();
                    }));
        }).doOnNext(state -> log.info(
                "阅间初始化完成：schemaVersion={} migrationState={} gatewayState={}",
                state.getSpec() == null ? null : state.getSpec().getSchemaVersion(),
                state.getSpec() == null ? null : state.getSpec().getMigrationState(),
                state.getSpec() == null ? null : state.getSpec().getGatewayState()))
            .doOnError(throwable -> log.error("阅间初始化失败", throwable));
    }

    /** 停止插件：注销模型（注销不等于删除数据）。 */
    public void unregister() {
        modelSchemes.unregisterAll();
    }
}
