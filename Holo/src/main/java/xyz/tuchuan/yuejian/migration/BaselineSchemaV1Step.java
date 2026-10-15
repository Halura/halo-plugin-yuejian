package xyz.tuchuan.yuejian.migration;

import org.springframework.stereotype.Component;
import xyz.tuchuan.yuejian.model.YuejianState;

/**
 * v1 基线迁移：把 {@link YuejianState.YuejianStateSpec} 补齐到 v1 的约定形状
 * （{@code gatewayState} / {@code migrationState} / {@code sourceVisibilityReady} 三个可选字段）。
 *
 * <p>为什么需要：这三个字段在 {@code StateRepository.newSpec()} 里都有默认值，所以**全新安装**上本步
 * 是空转；但 `schemaVersion` 编号引入之前落库的记录可能缺少它们，读出来是 {@code null}，
 * 会让 Console 状态页与同步门禁拿到 {@code null} 而不是约定的初值。本步就是这类记录的入口迁移。
 *
 * <p>只增量：三个字段都是「{@code null} 才补」。已存在的值——例如主人已绑定后写下的
 * {@code sourceVisibilityReady=true}、{@code gatewayState=READY}——一律保留，所以对老记录
 * 与全新记录都安全，且重复执行结果一致（幂等）。
 */
@Component
public class BaselineSchemaV1Step implements MigrationStep {

    @Override
    public int targetVersion() {
        return 1;
    }

    @Override
    public String description() {
        return "补齐 YuejianState 可选字段默认值（gatewayState/migrationState/sourceVisibilityReady）";
    }

    @Override
    public void applyTo(YuejianState.YuejianStateSpec spec) {
        if (spec.getGatewayState() == null) {
            spec.setGatewayState(YuejianState.GATEWAY_UNCONFIGURED);
        }
        if (spec.getMigrationState() == null) {
            spec.setMigrationState(YuejianState.MIGRATION_NONE);
        }
        if (spec.getSourceVisibilityReady() == null) {
            spec.setSourceVisibilityReady(false);
        }
    }
}
