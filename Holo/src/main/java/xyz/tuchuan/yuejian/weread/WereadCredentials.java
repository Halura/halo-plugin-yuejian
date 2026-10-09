package xyz.tuchuan.yuejian.weread;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.YuejianConfigService;

/**
 * 从 Halo Secret 读取微信读书 API Key（DEVELOPMENT_PLAN.md §4.2、§7.1）。
 *
 * <p>规则与理由：
 * <ul>
 *   <li>Secret 名只允许 {@code yuejian-} 前缀：即使有人手改了 ConfigMap，也读不到别的插件的 Secret。</li>
 *   <li>只读固定字段 {@link YuejianConstants#SECRET_API_KEY_FIELD}（{@code apiKey}），
 *       不接受配置页指定任意字段名。</li>
 *   <li>{@code stringData} 在 Halo 里是<b>只写</b>字段（写入时合并进 {@code data}，读取时不返回），
 *       所以从 API 读回来的对象通常只有 {@code data}；{@code getData()} 在 Java 侧已经是
 *       解码后的字节（JSON 里才表现为 base64），两种来源都按"直接取字符串"处理。</li>
 *   <li>Key 不进日志：本类只记录"有/无"与 Secret 名，绝不打印值。</li>
 * </ul>
 */
@Component
public class WereadCredentials {

    private static final Logger log = LoggerFactory.getLogger(WereadCredentials.class);

    private final YuejianConfigService configService;

    private final ReactiveExtensionClient client;

    public WereadCredentials(YuejianConfigService configService, ReactiveExtensionClient client) {
        this.configService = configService;
        this.client = client;
    }

    /** 校验过的 Secret 名；未配置或前缀不合法时返回空。 */
    public Mono<String> secretName() {
        return configService.load()
            // 必须用 justOrEmpty：Reactor 的 map 不接受 null 返回值，
            // 未配置 secretName 时直接 map 会抛 NPE（而不是"没配置"）。
            .flatMap(settings -> Mono.justOrEmpty(settings.getSecretName()))
            .filter(name -> !name.isBlank())
            .filter(name -> {
                boolean allowed = name.startsWith(YuejianConstants.SECRET_NAME_PREFIX);
                if (!allowed) {
                    // 只记名字，便于排查配置错误；名字里不含密钥材料。
                    log.warn("忽略不合法的 Secret 名（必须 {} 前缀）：{}",
                        YuejianConstants.SECRET_NAME_PREFIX, name);
                }
                return allowed;
            });
    }

    /**
     * 可用的 API Key。
     *
     * <p>未配置 Secret、Secret 不存在、字段缺失或空白，统一失败为
     * {@link WereadException.Kind#NOT_CONFIGURED}，让上层给出"需配置"而不是"网络错误"。
     */
    public Mono<String> apiKey() {
        return secretName()
            .switchIfEmpty(Mono.error(WereadException.notConfigured()))
            .flatMap(name -> client.fetch(Secret.class, name)
                .switchIfEmpty(Mono.error(WereadException.notConfigured()))
                .flatMap(secret -> {
                    String key = extractApiKey(secret);
                    if (key == null) {
                        return Mono.error(WereadException.notConfigured());
                    }
                    return Mono.just(key);
                }));
    }

    /**
     * 凭据是否真的可用：Secret 名合法、Secret 存在、固定 {@code apiKey} 字段非空。
     *
     * <p>DEVELOPMENT_PLAN.md §5.4：C/status 要显示"凭据是否存在"，且<strong>不返回 Key</strong>。
     * 所以这里只给布尔：名字缺失/空白、前缀不合法、Secret 不存在、字段缺失或空白，一律 false
     * （与 {@link #apiKey()} 的区别是把"没有"表达成 false，而不是失败信号）。
     * 判定复用同一读取边界，日志只记录有/无与 Secret 名，绝不打印值。
     */
    public Mono<Boolean> configured() {
        return secretName()
            .flatMap(name -> client.fetch(Secret.class, name)
                .map(secret -> extractApiKey(secret) != null))
            .defaultIfEmpty(false);
    }

    /**
     * 提取 {@code apiKey}；缺失或空白返回 null。
     *
     * <p>注意 {@link Secret#getData()} 在 Java 侧已经是<b>解码后的字节</b>
     * （模型字段是 {@code Map<String, byte[]>}，JSON 序列化时才表现为 base64），
     * 所以这里不再 base64 解码——对解码后的字节再解一次会把 Key 弄坏。
     */
    public static String extractApiKey(Secret secret) {
        Objects.requireNonNull(secret, "secret");
        String plain = value(secret.getStringData());
        if (plain == null) {
            plain = value(secret.getData());
        }
        if (plain == null) {
            return null;
        }
        String trimmed = plain.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String value(Map<String, ?> map) {
        if (map == null) {
            return null;
        }
        Object raw = map.get(YuejianConstants.SECRET_API_KEY_FIELD);
        if (raw == null) {
            return null;
        }
        if (raw instanceof String text) {
            return text;
        }
        if (raw instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        return null;
    }
}
