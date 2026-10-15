package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import java.util.List;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 同步批次记录。
 *
 * <p>metadata.name = 随机 UUID（非稳定 ID：每次同步都是新批次）。
 * 只保留最近 {@link YuejianConstants#SYNC_RUN_KEEP} 次；不保存任何上游正文。
 * 插件启动时把上次未完成的 RUNNING/QUEUED 批次标为 INTERRUPTED。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianSyncRun.KIND,
    plural = YuejianSyncRun.PLURAL,
    singular = "yuejiansyncrun"
)
public class YuejianSyncRun extends AbstractExtension {

    public static final String KIND = "YuejianSyncRun";
    public static final String PLURAL = "yuejiansyncruns";

    public static final String RUN_KIND_LIBRARY = "LIBRARY";
    public static final String RUN_KIND_BOOK = "BOOK";

    public static final String STATE_QUEUED = "QUEUED";
    public static final String STATE_RUNNING = "RUNNING";
    public static final String STATE_SUCCEEDED = "SUCCEEDED";
    public static final String STATE_PARTIAL = "PARTIAL";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_INTERRUPTED = "INTERRUPTED";

    public static final String TRIGGER_MANUAL = "MANUAL";
    public static final String TRIGGER_SCHEDULED = "SCHEDULED";
    public static final String TRIGGER_SYSTEM = "SYSTEM";

    private YuejianSyncRunSpec spec;

    public YuejianSyncRunSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianSyncRunSpec spec) {
        this.spec = spec;
    }

    /** 同步批次字段。 */
    public static class YuejianSyncRunSpec {

        /** LIBRARY（整架）/ BOOK（单本）。 */
        private String kind;

        /** BOOK 批次指向的书目 ID；LIBRARY 批次为 null。 */
        private String entryId;

        /** QUEUED / RUNNING / SUCCEEDED / PARTIAL / FAILED / INTERRUPTED。 */
        private String state;

        /** MANUAL / SCHEDULED / SYSTEM。 */
        private String trigger;

        private Instant startedAt;

        private Instant finishedAt;

        /** 各子步骤结果。 */
        private List<Component> components;

        /** 失败或部分失败时的简短原因（不得含上游正文/认证头/Key）。 */
        private String message;

        public String getKind() {
            return kind;
        }

        public void setKind(String kind) {
            this.kind = kind;
        }

        public String getEntryId() {
            return entryId;
        }

        public void setEntryId(String entryId) {
            this.entryId = entryId;
        }

        public String getState() {
            return state;
        }

        public void setState(String state) {
            this.state = state;
        }

        public String getTrigger() {
            return trigger;
        }

        public void setTrigger(String trigger) {
            this.trigger = trigger;
        }

        public Instant getStartedAt() {
            return startedAt;
        }

        public void setStartedAt(Instant startedAt) {
            this.startedAt = startedAt;
        }

        public Instant getFinishedAt() {
            return finishedAt;
        }

        public void setFinishedAt(Instant finishedAt) {
            this.finishedAt = finishedAt;
        }

        public List<Component> getComponents() {
            return components;
        }

        public void setComponents(List<Component> components) {
            this.components = components;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }
    }

    /** 一个子步骤的执行结果。 */
    public static class Component {

        /** 子步骤名，如 shelf / details / annotations。 */
        private String name;

        /** SUCCEEDED / FAILED / SKIPPED。 */
        private String state;

        /** 处理的条目数。 */
        private Integer itemCount;

        /** 简短结果说明（不含上游正文）。 */
        private String message;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getState() {
            return state;
        }

        public void setState(String state) {
            this.state = state;
        }

        public Integer getItemCount() {
            return itemCount;
        }

        public void setItemCount(Integer itemCount) {
            this.itemCount = itemCount;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }
    }
}
