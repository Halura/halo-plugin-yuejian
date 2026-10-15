package xyz.tuchuan.yuejian.config;

import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.Set;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.security.OriginPolicy;
import xyz.tuchuan.yuejian.support.Validations;

/**
 * 插件公开配置（白名单键）。
 *
 * <p>DEVELOPMENT_PLAN.md §4.2：ConfigMap 只允许这六个键，任何其它键都不得写入。
 * 这里同时被 Setting 表单（Halo Console）与 {@code PUT C/settings} 使用，
 * 两者最终都落到同一个 ConfigMap 的 {@code basic} 组。
 */
public class PublicSettings {

    /** 允许的键（顺序固定，便于文档与测试核对）。 */
    public static final Set<String> WHITELIST_KEYS;

    static {
        Set<String> keys = new LinkedHashSet<>();
        keys.add("publicOrigin");
        keys.add("timeZone");
        keys.add("secretName");
        keys.add("syncEnabled");
        keys.add("syncIntervalHours");
        keys.add("publicEnabled");
        // 用 unmodifiableSet 而不是 Set.copyOf：后者不保留插入顺序，
        // 会让序列化出的 ConfigMap JSON 键序在不同 JVM/调用间漂移，不便审计与比对。
        WHITELIST_KEYS = java.util.Collections.unmodifiableSet(keys);
    }

    private String publicOrigin;

    private String timeZone;

    private String secretName;

    private Boolean syncEnabled;

    private Integer syncIntervalHours;

    private Boolean publicEnabled;

    /** 全部取默认值：未配置地址、默认时区、无 Secret、同步与公开都关闭。 */
    public static PublicSettings defaults() {
        PublicSettings defaults = new PublicSettings();
        defaults.setTimeZone(YuejianConstants.DEFAULT_TIME_ZONE);
        defaults.setSyncEnabled(false);
        defaults.setSyncIntervalHours(YuejianConstants.DEFAULT_SYNC_INTERVAL_HOURS);
        defaults.setPublicEnabled(false);
        return defaults;
    }

    /** 补齐缺省值并做字段校验；返回值可能是自身。 */
    public PublicSettings normalized() {
        if (timeZone == null || timeZone.isBlank()) {
            timeZone = YuejianConstants.DEFAULT_TIME_ZONE;
        }
        if (syncEnabled == null) {
            syncEnabled = false;
        }
        if (publicEnabled == null) {
            publicEnabled = false;
        }
        if (syncIntervalHours == null) {
            syncIntervalHours = YuejianConstants.DEFAULT_SYNC_INTERVAL_HOURS;
        }
        return this;
    }

    /** 校验取值合法性；不合法抛 400。 */
    public PublicSettings validated() {
        if (publicOrigin != null && !publicOrigin.isBlank()) {
            publicOrigin = OriginPolicy.normalize(publicOrigin);
        } else {
            publicOrigin = null;
        }
        // 表单/接口可能带首尾空白，先归一化再校验，避免"看起来对却报 400"
        if (timeZone != null) {
            timeZone = timeZone.trim();
        }
        Validations.requireNonBlank(timeZone, "timeZone");
        try {
            ZoneId.of(timeZone);
        } catch (RuntimeException e) {
            throw new xyz.tuchuan.yuejian.support.YuejianApiException(
                xyz.tuchuan.yuejian.support.ApiErrorCode.VALIDATION_FAILED,
                "timeZone 不是合法时区");
        }
        if (secretName != null && !secretName.isBlank()) {
            secretName = secretName.trim();
            Validations.requireName(secretName, "secretName");
            Validations.require(secretName.startsWith(YuejianConstants.SECRET_NAME_PREFIX),
                "secretName 必须以 " + YuejianConstants.SECRET_NAME_PREFIX + " 开头");
        } else {
            secretName = null;
        }
        Validations.requireRange(syncIntervalHours, "syncIntervalHours",
            YuejianConstants.SYNC_INTERVAL_HOURS_MIN, YuejianConstants.SYNC_INTERVAL_HOURS_MAX);
        return this;
    }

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
