package xyz.tuchuan.yuejian.backup;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 版本化备份数据包（T10-③）。
 *
 * <p>这是插件自己的<strong>可移植数据包</strong>，与 Halo 的整站备份是两件事：
 * Halo 内置备份负责"整站可恢复"，本数据包负责"把阅间的记录读出来、再补回一个空实例"。
 * 两者互不替代（DEVELOPMENT_PLAN.md §10.2）。
 *
 * <h2>格式（schemaVersion = 1）</h2>
 * <pre>
 * {
 *   "format": "yuejian-backup",      // 固定值；不认识就直接拒绝
 *   "schemaVersion": 1,              // 数据包格式版本；大于插件支持值时拒绝导入
 *   "exportedAt": "2026-10-14T09:00:00Z",
 *   "pluginVersion": "1.0.0-alpha.1",
 *   "dataSchemaVersion": 1,          // 导出时 YuejianState.spec.schemaVersion
 *   "counts": { "annotation": 12, "entry": 3, ... },
 *   "checksum": "&lt;sha256(data)&gt;",   // 防止残缺/被改动的包被当真
 *   "data": {
 *     "config": { …只含白名单六键… },
 *     "entry": [ { "name": "…", "spec": { … } }, … ],
 *     "privateNote": [...], "annotation": [...], "readingStats": [...],
 *     "publication": [...], "syncRun": [...], "state": [...]
 *   }
 * }
 * </pre>
 *
 * <h2>两条红线（由 {@link BackupService} 落实，这里只承载结构）</h2>
 * <ol>
 *   <li><strong>不含任何凭据</strong>：包内绝不存在 Secret 资源、API Key、Cookie 或授权头；
 *       {@code config.secretName} 只是"要引用哪个 Secret"的<em>名字</em>（符合 DEC-011：State 不存 Key）。</li>
 *   <li><strong>不含 Halo 的版本号字段</strong>：每条记录只保留 {@code name} 与 {@code spec}，
 *       不导出 {@code metadata.version} / 时间戳，避免把源实例的乐观锁版本带进目标实例。</li>
 * </ol>
 */
public class BackupPackage {

    /** 数据包固定标识；不匹配即拒绝。 */
    public static final String FORMAT = "yuejian-backup";

    /** 当前插件能读写的最高数据包格式版本。 */
    public static final int SCHEMA_VERSION = 1;

    private String format;

    private Integer schemaVersion;

    private String exportedAt;

    private String pluginVersion;

    private Integer dataSchemaVersion;

    private String checksum;

    private Map<String, Integer> counts;

    private Data data;

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public Integer getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(Integer schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public String getExportedAt() {
        return exportedAt;
    }

    public void setExportedAt(String exportedAt) {
        this.exportedAt = exportedAt;
    }

    public String getPluginVersion() {
        return pluginVersion;
    }

    public void setPluginVersion(String pluginVersion) {
        this.pluginVersion = pluginVersion;
    }

    public Integer getDataSchemaVersion() {
        return dataSchemaVersion;
    }

    public void setDataSchemaVersion(Integer dataSchemaVersion) {
        this.dataSchemaVersion = dataSchemaVersion;
    }

    public String getChecksum() {
        return checksum;
    }

    public void setChecksum(String checksum) {
        this.checksum = checksum;
    }

    public Map<String, Integer> getCounts() {
        return counts;
    }

    public void setCounts(Map<String, Integer> counts) {
        this.counts = counts;
    }

    public Data getData() {
        return data;
    }

    public void setData(Data data) {
        this.data = data;
    }

    /** 数据段：配置 + 七类动态模型。 */
    public static class Data {

        private Config config;

        private List<ModelRecord> entry = new ArrayList<>();

        private List<ModelRecord> privateNote = new ArrayList<>();

        private List<ModelRecord> annotation = new ArrayList<>();

        private List<ModelRecord> readingStats = new ArrayList<>();

        private List<ModelRecord> publication = new ArrayList<>();

        private List<ModelRecord> syncRun = new ArrayList<>();

        private List<ModelRecord> state = new ArrayList<>();

        public Config getConfig() {
            return config;
        }

        public void setConfig(Config config) {
            this.config = config;
        }

        public List<ModelRecord> getEntry() {
            return entry;
        }

        public void setEntry(List<ModelRecord> entry) {
            this.entry = entry == null ? new ArrayList<>() : entry;
        }

        public List<ModelRecord> getPrivateNote() {
            return privateNote;
        }

        public void setPrivateNote(List<ModelRecord> privateNote) {
            this.privateNote = privateNote == null ? new ArrayList<>() : privateNote;
        }

        public List<ModelRecord> getAnnotation() {
            return annotation;
        }

        public void setAnnotation(List<ModelRecord> annotation) {
            this.annotation = annotation == null ? new ArrayList<>() : annotation;
        }

        public List<ModelRecord> getReadingStats() {
            return readingStats;
        }

        public void setReadingStats(List<ModelRecord> readingStats) {
            this.readingStats = readingStats == null ? new ArrayList<>() : readingStats;
        }

        public List<ModelRecord> getPublication() {
            return publication;
        }

        public void setPublication(List<ModelRecord> publication) {
            this.publication = publication == null ? new ArrayList<>() : publication;
        }

        public List<ModelRecord> getSyncRun() {
            return syncRun;
        }

        public void setSyncRun(List<ModelRecord> syncRun) {
            this.syncRun = syncRun == null ? new ArrayList<>() : syncRun;
        }

        public List<ModelRecord> getState() {
            return state;
        }

        public void setState(List<ModelRecord> state) {
            this.state = state == null ? new ArrayList<>() : state;
        }

        /** 全部模型段，供导出计数与导入遍历复用（顺序即文档顺序）。 */
        public Map<String, List<ModelRecord>> models() {
            Map<String, List<ModelRecord>> all = new LinkedHashMap<>();
            all.put("entry", entry);
            all.put("privateNote", privateNote);
            all.put("annotation", annotation);
            all.put("readingStats", readingStats);
            all.put("publication", publication);
            all.put("syncRun", syncRun);
            all.put("state", state);
            return all;
        }
    }

    /**
     * 一条记录：只保留稳定 ID 与业务体。
     *
     * <p>{@code spec} 保持为 {@link JsonNode}：数据包是可独立审计的文档，
     * 解析时不应因为插件侧的字段增删而丢字段（未知字段保留在节点里，供人工比对）。
     */
    public static class ModelRecord {

        private String name;

        private JsonNode spec;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public JsonNode getSpec() {
            return spec;
        }

        public void setSpec(JsonNode spec) {
            this.spec = spec;
        }
    }

    /** 配置段：<strong>只允许</strong>白名单六键（{@code PublicSettings.WHITELIST_KEYS}）。 */
    public static class Config {

        private String publicOrigin;

        private String timeZone;

        private String secretName;

        private Boolean syncEnabled;

        private Integer syncIntervalHours;

        private Boolean publicEnabled;

        public String getPublicOrigin() {
            return publicOrigin;
        }

        public void setPublicOrigin(String publicOrigin) {
            this.publicOrigin = publicOrigin;
        }

        public String getTimeZone() {
            return timeZone;
        }

        public void setTimeZone(String timeZone) {
            this.timeZone = timeZone;
        }

        public String getSecretName() {
            return secretName;
        }

        public void setSecretName(String secretName) {
            this.secretName = secretName;
        }

        public Boolean getSyncEnabled() {
            return syncEnabled;
        }

        public void setSyncEnabled(Boolean syncEnabled) {
            this.syncEnabled = syncEnabled;
        }

        public Integer getSyncIntervalHours() {
            return syncIntervalHours;
        }

        public void setSyncIntervalHours(Integer syncIntervalHours) {
            this.syncIntervalHours = syncIntervalHours;
        }

        public Boolean getPublicEnabled() {
            return publicEnabled;
        }

        public void setPublicEnabled(Boolean publicEnabled) {
            this.publicEnabled = publicEnabled;
        }
    }
}
