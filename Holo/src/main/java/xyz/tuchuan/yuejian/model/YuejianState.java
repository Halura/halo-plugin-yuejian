package xyz.tuchuan.yuejian.model;

import java.time.Instant;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;
import xyz.tuchuan.yuejian.YuejianConstants;

/**
 * 插件全局状态（单例，metadata.name 固定为 {@code main}）。
 *
 * <p>这是"绑定主人"的唯一权威来源（DEVELOPMENT_PLAN.md §4.2）：配置里的值不能覆盖它，
 * 静态 YAML 也不重置它。这里<strong>不保存任何 Key</strong>，只保存 Secret 名称。
 */
@GVK(
    group = YuejianConstants.API_GROUP,
    version = YuejianConstants.API_VERSION,
    kind = YuejianState.KIND,
    plural = YuejianState.PLURAL,
    singular = "yuejianstate"
)
public class YuejianState extends AbstractExtension {

    public static final String KIND = "YuejianState";
    public static final String PLURAL = "yuejianstates";

    /** 单例名称。 */
    public static final String SINGLETON_NAME = YuejianConstants.STATE_NAME;

    public static final String GATEWAY_UNCONFIGURED = "UNCONFIGURED";
    public static final String GATEWAY_READY = "READY";
    public static final String GATEWAY_AUTH_REQUIRED = "AUTH_REQUIRED";
    public static final String GATEWAY_UPGRADE_REQUIRED = "UPGRADE_REQUIRED";

    public static final String MIGRATION_NONE = "NONE";
    public static final String MIGRATION_REQUIRED = "REQUIRED";
    public static final String MIGRATION_COMPLETED = "COMPLETED";
    public static final String MIGRATION_FAILED = "FAILED";

    private YuejianStateSpec spec;

    public YuejianStateSpec getSpec() {
        return spec;
    }

    public void setSpec(YuejianStateSpec spec) {
        this.spec = spec;
    }

    /** 状态字段。 */
    public static class YuejianStateSpec {

        /** 已应用的 schema 版本；首次成功初始化后写入 1。 */
        private Integer schemaVersion;

        /** 已绑定的 Halo 用户名；null 表示尚未绑定主人。 */
        private String boundOwnerUsername;

        /** 展示用的账号标签（脱敏文本，不存账号 ID 原文之外的凭据）。 */
        private String accountLabel;

        /** 绑定时点。 */
        private Instant boundAt;

        /** 最近一次成功整架同步的时间。 */
        private Instant lastSuccessfulShelfAt;

        /** 最近一次成功整架同步的计数摘要。 */
        private ShelfCounts lastCompleteShelfCounts;

        /** 来源可见性是否已就绪（首次整架同步判定私密属性后为 true）。 */
        private Boolean sourceVisibilityReady;

        /** UNCONFIGURED / READY / AUTH_REQUIRED / UPGRADE_REQUIRED。 */
        private String gatewayState;

        /** NONE / REQUIRED / COMPLETED / FAILED。 */
        private String migrationState;

        public Integer getSchemaVersion() {
            return schemaVersion;
        }

        public void setSchemaVersion(Integer schemaVersion) {
            this.schemaVersion = schemaVersion;
        }

        public String getBoundOwnerUsername() {
            return boundOwnerUsername;
        }

        public void setBoundOwnerUsername(String boundOwnerUsername) {
            this.boundOwnerUsername = boundOwnerUsername;
        }

        public String getAccountLabel() {
            return accountLabel;
        }

        public void setAccountLabel(String accountLabel) {
            this.accountLabel = accountLabel;
        }

        public Instant getBoundAt() {
            return boundAt;
        }

        public void setBoundAt(Instant boundAt) {
            this.boundAt = boundAt;
        }

        public Instant getLastSuccessfulShelfAt() {
            return lastSuccessfulShelfAt;
        }

        public void setLastSuccessfulShelfAt(Instant lastSuccessfulShelfAt) {
            this.lastSuccessfulShelfAt = lastSuccessfulShelfAt;
        }

        public ShelfCounts getLastCompleteShelfCounts() {
            return lastCompleteShelfCounts;
        }

        public void setLastCompleteShelfCounts(ShelfCounts lastCompleteShelfCounts) {
            this.lastCompleteShelfCounts = lastCompleteShelfCounts;
        }

        public Boolean getSourceVisibilityReady() {
            return sourceVisibilityReady;
        }

        public void setSourceVisibilityReady(Boolean sourceVisibilityReady) {
            this.sourceVisibilityReady = sourceVisibilityReady;
        }

        public String getGatewayState() {
            return gatewayState;
        }

        public void setGatewayState(String gatewayState) {
            this.gatewayState = gatewayState;
        }

        public String getMigrationState() {
            return migrationState;
        }

        public void setMigrationState(String migrationState) {
            this.migrationState = migrationState;
        }
    }

    /** 整架同步计数摘要；不存任何条目标题。 */
    public static class ShelfCounts {

        private Integer total;

        private Integer inShelf;

        private Integer secret;

        /** 私密属性尚未判定（sourceSecret=null）的条目数。 */
        private Integer unknownPrivacy;

        /** 三类来源数量仅由完整书架成功同步写入；旧记录缺失保持 null。 */
        private Integer book;
        private Integer album;
        private Integer mp;

        public Integer getBook() {
            return book;
        }

        public void setBook(Integer book) {
            this.book = book;
        }

        public Integer getAlbum() {
            return album;
        }

        public void setAlbum(Integer album) {
            this.album = album;
        }

        public Integer getMp() {
            return mp;
        }

        public void setMp(Integer mp) {
            this.mp = mp;
        }

        public Integer getTotal() {
            return total;
        }

        public void setTotal(Integer total) {
            this.total = total;
        }

        public Integer getInShelf() {
            return inShelf;
        }

        public void setInShelf(Integer inShelf) {
            this.inShelf = inShelf;
        }

        public Integer getSecret() {
            return secret;
        }

        public void setSecret(Integer secret) {
            this.secret = secret;
        }

        public Integer getUnknownPrivacy() {
            return unknownPrivacy;
        }

        public void setUnknownPrivacy(Integer unknownPrivacy) {
            this.unknownPrivacy = unknownPrivacy;
        }
    }
}
