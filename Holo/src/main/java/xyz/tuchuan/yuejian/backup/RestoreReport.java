package xyz.tuchuan.yuejian.backup;

import java.util.ArrayList;
import java.util.List;

/**
 * 恢复结果报告（T10-③）。
 *
 * <p>只报事实：每个模型新建了多少、因为"本地已存在"而保留了多少，以及笔记冲突的逐条判定。
 * 恢复本身<strong>只补缺、不覆盖</strong>（见 {@link BackupService} 的红线 2），所以
 * {@code created + keptLocal} 恒等于数据包里该模型的记录数。
 *
 * <p>末尾三个布尔量记录"恢复后是否已回到私密状态"，它们恒为 {@code true}：
 * 恢复会把 {@code publicEnabled} 与 {@code syncEnabled} 强制关掉、并关闭来源可见门禁，
 * 需人工核验后才允许在设置页重新打开（DEVELOPMENT_PLAN.md §10.3 第 5 步）。
 */
public class RestoreReport {

    /** 逐条笔记冲突明细的回报上限，避免超大响应。 */
    public static final int CONFLICT_REPORT_LIMIT = 50;

    private String restoredAt;

    private Integer backupSchemaVersion;

    private List<ModelCount> models = new ArrayList<>();

    private List<NoteConflict> noteConflicts = new ArrayList<>();

    private boolean noteConflictsTruncated;

    private boolean publicDisabled = true;

    private boolean syncDisabled = true;

    private boolean visibilityGateClosed = true;

    private boolean stateRestored;

    private Integer schemaVersionAfter;

    public String getRestoredAt() {
        return restoredAt;
    }

    public void setRestoredAt(String restoredAt) {
        this.restoredAt = restoredAt;
    }

    public Integer getBackupSchemaVersion() {
        return backupSchemaVersion;
    }

    public void setBackupSchemaVersion(Integer backupSchemaVersion) {
        this.backupSchemaVersion = backupSchemaVersion;
    }

    public List<ModelCount> getModels() {
        return models;
    }

    public void setModels(List<ModelCount> models) {
        this.models = models;
    }

    public List<NoteConflict> getNoteConflicts() {
        return noteConflicts;
    }

    public void setNoteConflicts(List<NoteConflict> noteConflicts) {
        this.noteConflicts = noteConflicts;
    }

    public boolean isNoteConflictsTruncated() {
        return noteConflictsTruncated;
    }

    public void setNoteConflictsTruncated(boolean noteConflictsTruncated) {
        this.noteConflictsTruncated = noteConflictsTruncated;
    }

    public boolean isPublicDisabled() {
        return publicDisabled;
    }

    public void setPublicDisabled(boolean publicDisabled) {
        this.publicDisabled = publicDisabled;
    }

    public boolean isSyncDisabled() {
        return syncDisabled;
    }

    public void setSyncDisabled(boolean syncDisabled) {
        this.syncDisabled = syncDisabled;
    }

    public boolean isVisibilityGateClosed() {
        return visibilityGateClosed;
    }

    public void setVisibilityGateClosed(boolean visibilityGateClosed) {
        this.visibilityGateClosed = visibilityGateClosed;
    }

    public boolean isStateRestored() {
        return stateRestored;
    }

    public void setStateRestored(boolean stateRestored) {
        this.stateRestored = stateRestored;
    }

    public Integer getSchemaVersionAfter() {
        return schemaVersionAfter;
    }

    public void setSchemaVersionAfter(Integer schemaVersionAfter) {
        this.schemaVersionAfter = schemaVersionAfter;
    }

    /** 单个模型的补缺结果。 */
    public record ModelCount(String model, int created, int keptLocal) {
    }

    /**
     * 一条"本地已存在、因此未覆盖"的私人笔记。
     *
     * @param entryId 稳定 ID（也就是记录的 metadata.name）
     * @param decision 判定结果，恒为 {@code KEPT_LOCAL}
     * @param reason {@code LOCAL_NEWER_OR_SAME} / {@code BACKUP_NEWER} / {@code UNKNOWN}——只解释比对结果，动作都是保留本地
     * @param localUpdatedAt 本地笔记的 {@code spec.updatedAt}（ISO-8601，可能为 null）
     * @param backupUpdatedAt 备份包内同一条的 {@code spec.updatedAt}（ISO-8601，可能为 null）
     */
    public record NoteConflict(String entryId, String decision, String reason,
                               String localUpdatedAt, String backupUpdatedAt) {

        public static final String KEPT_LOCAL = "KEPT_LOCAL";
        public static final String LOCAL_NEWER_OR_SAME = "LOCAL_NEWER_OR_SAME";
        public static final String BACKUP_NEWER = "BACKUP_NEWER";
        public static final String UNKNOWN = "UNKNOWN";
    }
}
