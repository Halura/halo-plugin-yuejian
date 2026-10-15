package xyz.tuchuan.yuejian.backup;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 备份/恢复状态快照（Console {@code GET /backups/status} 的响应）。
 *
 * <p>为了支撑 DEVELOPMENT_PLAN.md §10.3 第 4 步「恢复后核对动态模型是否仍在」，
 * 这里带上当前<strong>实时</strong>的逐模型记录数（7 次只读列举，不写库）。
 *
 * <p>{@code lastExport} / {@code lastRestore} 只记录<strong>本次进程生命周期内</strong>发生过的动作，
 * 不落库、重启即清空——避免为了记忆"上次备份时间"去改冻结的 {@code YuejianState} schema。
 * 无记录时返回 {@code null}，界面应显示"本次运行尚未执行"，不得显示一个编造的时间。
 */
public class BackupStatus {

    private String format = BackupPackage.FORMAT;

    private Integer backupSchemaVersion = BackupPackage.SCHEMA_VERSION;

    /**
     * 导出包是否已排除凭据。恒为 {@code true}：
     * {@link BackupService} 从不会读取 Halo Secret，包内也没有承载凭据的字段。
     */
    private boolean secretsExcluded = true;

    private Map<String, Integer> modelCounts = new LinkedHashMap<>();

    private ExportSummary lastExport;

    private RestoreReport lastRestore;

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public Integer getBackupSchemaVersion() {
        return backupSchemaVersion;
    }

    public void setBackupSchemaVersion(Integer backupSchemaVersion) {
        this.backupSchemaVersion = backupSchemaVersion;
    }

    public boolean isSecretsExcluded() {
        return secretsExcluded;
    }

    public void setSecretsExcluded(boolean secretsExcluded) {
        this.secretsExcluded = secretsExcluded;
    }

    public Map<String, Integer> getModelCounts() {
        return modelCounts;
    }

    public void setModelCounts(Map<String, Integer> modelCounts) {
        this.modelCounts = modelCounts;
    }

    public ExportSummary getLastExport() {
        return lastExport;
    }

    public void setLastExport(ExportSummary lastExport) {
        this.lastExport = lastExport;
    }

    public RestoreReport getLastRestore() {
        return lastRestore;
    }

    public void setLastRestore(RestoreReport lastRestore) {
        this.lastRestore = lastRestore;
    }

    /** 最近一次导出的摘要（不包含数据本体，避免状态接口回吐私人笔记）。 */
    public record ExportSummary(String exportedAt, String pluginVersion, Integer dataSchemaVersion,
                                String checksum, Map<String, Integer> counts) {
    }
}
