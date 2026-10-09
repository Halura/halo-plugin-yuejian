package xyz.tuchuan.yuejian.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.BeanFields;
import xyz.tuchuan.yuejian.support.Revisions;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 插件配置的读写（只碰白名单键）。
 *
 * <p>存储落点是插件自己的 ConfigMap（{@code PluginContext.getConfigMapName()}），
 * 键为 Setting 组名，值为该组配置的 JSON 字符串——与 Halo 的
 * {@code DefaultReactiveSettingFetcher} 完全一致，因此 Halo Console 的插件设置表单
 * 与 {@code PUT C/settings} 改的是同一份数据。
 */
@Component
public class YuejianConfigService {

    private static final Logger log = LoggerFactory.getLogger(YuejianConfigService.class);

    private final ReactiveExtensionClient client;

    private final PluginContext pluginContext;

    private final ObjectMapper mapper = new ObjectMapper();

    public YuejianConfigService(ReactiveExtensionClient client, PluginContext pluginContext) {
        this.client = client;
        this.pluginContext = pluginContext;
    }

    /** 插件配置 ConfigMap；未创建/名字为空时返回空 Mono。 */
    public Mono<ConfigMap> configMap() {
        var name = pluginContext.getConfigMapName();
        if (name == null || name.isBlank()) {
            return Mono.empty();
        }
        return client.fetch(ConfigMap.class, name);
    }

    /** 读取配置；未创建或该组为空时返回默认值。 */
    public Mono<PublicSettings> load() {
        return configMap().map(this::parse)
            .defaultIfEmpty(PublicSettings.defaults());
    }

    /**
     * 把 ConfigMap 的 {@code basic} 组解析成配置对象。
     *
     * <p>只读取白名单键，未知键忽略；JSON 损坏时记警告并回退默认值
     * （写操作另有 fail-closed 校验，见 {@link ConfigOriginPolicy}）。
     */
    PublicSettings parse(ConfigMap configMap) {
        var defaults = PublicSettings.defaults();
        var data = configMap == null ? null : configMap.getData();
        if (data == null) {
            return defaults;
        }
        var json = data.get(YuejianConstants.SETTING_GROUP_BASIC);
        if (json == null || json.isBlank()) {
            return defaults;
        }
        JsonNode node;
        try {
            node = mapper.readTree(json);
        } catch (JsonProcessingException e) {
            log.warn("插件配置 JSON 无法解析，回退默认值（键名={}）",
                YuejianConstants.SETTING_GROUP_BASIC);
            return defaults;
        }
        if (!node.isObject()) {
            log.warn("插件配置 JSON 不是对象，回退默认值（键名={}）",
                YuejianConstants.SETTING_GROUP_BASIC);
            return defaults;
        }
        for (var key : PublicSettings.WHITELIST_KEYS) {
            var value = node.get(key);
            if (value == null || value.isNull() || value.isMissingNode()) {
                continue;
            }
            applyJson(key, value, defaults);
        }
        return defaults;
    }

    /**
     * 按白名单更新配置：未提供的键保持原值，先校验 revision 再落库。
     *
     * @param patch 只包含要修改的键
     * @param explicitKeys 客户端本次显式提交的键（值为 JSON null 表示"清空该项"，
     *     与"没提交这个键"必须区分开，否则凭据引用等字段无法被清除）
     * @param expectedRevision 客户端携带的 revision
     */
    public Mono<PublicSettings> update(PublicSettings patch, Collection<String> explicitKeys,
        String expectedRevision) {
        var explicit = explicitKeys == null ? Set.<String>of() : Set.copyOf(explicitKeys);
        var revision = expectedRevision == null ? null : expectedRevision.trim();
        var hasRevision = revision != null && !revision.isEmpty();
        return load().flatMap(current -> {
            var merged = merge(current, patch, explicit);
            merged.validated();
            return configMap().flatMap(existing -> {
                if (hasRevision) {
                    Revisions.requireMatches(revision, versionOf(existing));
                    return persist(existing, merged);
                }
                if (hasContent(existing)) {
                    return Mono.error(YuejianApiException.versionConflict(
                        "配置已存在，写入必须携带 expectedRevision"));
                }
                // 真正的首次初始化：Halo 会为 plugin.yaml 声明的 configMapName 预建一个
                // 空 ConfigMap，所以"对象在、basic 组没有任何内容"才算未初始化，
                // 此时允许 expectedRevision=null 完成初始化（2026-10-08 隔离实例验收发现：
                // 只认"对象不存在"会让首次初始化永远拿不到 409 之外的答案）。
                return persist(existing, merged);
            }).switchIfEmpty(Mono.defer(() -> {
                if (hasRevision) {
                    return Mono.error(YuejianApiException.versionConflict(
                        "配置尚不存在，不能按版本更新"));
                }
                return persist(null, merged);
            }));
        });
    }

    /** 当前配置的 revision（十进制字符串）；ConfigMap 尚未创建时视为 "0"。 */
    public Mono<String> revision() {
        return configMap().map(configMap -> {
            var value = Revisions.of(versionOf(configMap));
            return value == null ? "0" : value;
        }).defaultIfEmpty("0");
    }

    /** basic 组是否已经写入过内容（空 ConfigMap 或空值都算未初始化）。 */
    private static boolean hasContent(ConfigMap configMap) {
        var data = configMap.getData();
        if (data == null) {
            return false;
        }
        var json = data.get(YuejianConstants.SETTING_GROUP_BASIC);
        return json != null && !json.isBlank();
    }

    private static Long versionOf(ConfigMap configMap) {
        return configMap.getMetadata() == null ? null : configMap.getMetadata().getVersion();
    }

    /**
     * 把 patch 合并到 current 上：只在 patch 里出现过的键（explicit）才允许覆盖为 null，
     * 其余键保持 current 的值，避免"没提交"被误当成"清空"。
     */
    private PublicSettings merge(PublicSettings current, PublicSettings patch,
        Set<String> explicit) {
        var merged = new PublicSettings();
        for (var key : PublicSettings.WHITELIST_KEYS) {
            var patched = BeanFields.read(patch, key);
            Object value;
            if (explicit.contains(key)) {
                value = patched;
            } else {
                value = patched != null ? patched : BeanFields.read(current, key);
            }
            BeanFields.write(merged, key, value);
        }
        return merged;
    }

    private Mono<PublicSettings> persist(ConfigMap existing, PublicSettings settings) {
        var json = toJson(settings);
        if (existing == null) {
            var created = new ConfigMap();
            var metadata = new Metadata();
            var name = pluginContext.getConfigMapName();
            metadata.setName(name);
            created.setMetadata(metadata);
            created.putDataItem(YuejianConstants.SETTING_GROUP_BASIC, json);
            return client.create(created).thenReturn(settings);
        }
        Map<String, String> data = existing.getData() == null
            ? new LinkedHashMap<>()
            : new LinkedHashMap<>(existing.getData());
        if (json.equals(data.get(YuejianConstants.SETTING_GROUP_BASIC))) {
            return Mono.just(settings);
        }
        data.put(YuejianConstants.SETTING_GROUP_BASIC, json);
        existing.setData(data);
        return client.update(existing).thenReturn(settings);
    }

    /** 序列化时只输出白名单键；null 值不落库（缺省即"未配置"）。 */
    private String toJson(PublicSettings settings) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (var key : PublicSettings.WHITELIST_KEYS) {
            var value = BeanFields.read(settings, key);
            if (value != null) {
                values.put(key, value);
            }
        }
        try {
            return mapper.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("配置序列化失败", e);
        }
    }

    /**
     * 把 ConfigMap 里的单个 JSON 值写进 {@link PublicSettings}。
     *
     * <p>读路径必须容错：ConfigMap 可以被运维手工编辑，值类型写错时不能连累整个
     * settings/status 端点 500，只跳过这一项并留下告警（写路径由 ConsoleEndpoint
     * 的类型检查严格把关）。
     */
    private void applyJson(String key, JsonNode value, PublicSettings target) {
        Object converted;
        if (value.isBoolean()) {
            converted = value.booleanValue();
        } else if (value.isIntegralNumber()) {
            converted = value.intValue();
        } else if (value.isTextual()) {
            var text = value.textValue();
            converted = text.isBlank() ? null : text.trim();
        } else {
            log.warn("配置项 {} 的类型不受支持，已忽略该项", key);
            return;
        }
        try {
            BeanFields.write(target, key, converted);
        } catch (IllegalArgumentException e) {
            log.warn("配置项 {} 的类型与配置模型不匹配，已忽略该项", key);
        }
    }
}
