package xyz.tuchuan.yuejian.config;

import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.infra.ExternalUrlSupplier;
import xyz.tuchuan.yuejian.security.OriginPolicy;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 由配置决定的期望 Origin。
 *
 * <p>取值顺序：配置的 {@code publicOrigin} → 站点 {@code halo.external-url}
 * （DEVELOPMENT_PLAN.md §5.6：配置为空时用站点外部地址兜底，绝不放宽成"任意来源"）。
 * 站点外部地址先问 {@link ExternalUrlSupplier}，它在隔离实例里可能返回非绝对 URI
 * （插件上下文里没有站点级外部地址），此时退回 Spring Environment 里的
 * {@code halo.external-url}——真实安装验收时就是靠这一层拿到
 * {@code http://127.0.0.1:18090}，而不是靠 Host 头或转发头推导。
 *
 * <p>两者都拿不到、或配置值非法时，一律以 503 SAFE_MODE 拒绝写请求（fail-closed）。
 */
@Component
public class ConfigOriginPolicy implements OriginPolicy {

    /** 站点外部地址的 Spring 属性名（隔离实例用 -D 传入，生产由 Halo 配置提供）。 */
    static final String EXTERNAL_URL_PROPERTY = "halo.external-url";

    private static final Logger log = LoggerFactory.getLogger(ConfigOriginPolicy.class);

    private final YuejianConfigService configService;

    private final ExternalUrlSupplier externalUrlSupplier;

    private final Environment environment;

    public ConfigOriginPolicy(YuejianConfigService configService,
        ExternalUrlSupplier externalUrlSupplier, Environment environment) {
        this.configService = configService;
        this.externalUrlSupplier = externalUrlSupplier;
        this.environment = environment;
    }

    @Override
    public Mono<String> expectedOrigin() {
        return configService.load().map(settings -> {
            var configured = settings.getPublicOrigin();
            return configured != null && !configured.isBlank() ? configured : siteExternalUrl();
        }).map(ConfigOriginPolicy::normalizeOrReject);
    }

    /**
     * 站点外部地址：优先用 Halo 的 {@link ExternalUrlSupplier}，拿不到绝对地址时
     * 退回 {@code halo.external-url} 属性；都没有则 SAFE_MODE。
     */
    private String siteExternalUrl() {
        URI uri = supplierUri();
        if (uri != null && uri.isAbsolute() && uri.getScheme() != null) {
            return uri.toString();
        }
        String property = environment.getProperty(EXTERNAL_URL_PROPERTY);
        if (property != null && !property.isBlank()) {
            return property.trim();
        }
        throw new YuejianApiException(ApiErrorCode.SAFE_MODE,
            "站点外部地址未配置，已拒绝写操作");
    }

    private URI supplierUri() {
        try {
            return externalUrlSupplier.get();
        } catch (RuntimeException e) {
            log.debug("读取站点外部地址失败：{}", e.getClass().getSimpleName());
            return null;
        }
    }

    private static String normalizeOrReject(String raw) {
        try {
            return OriginPolicy.normalize(raw);
        } catch (YuejianApiException e) {
            log.warn("期望 Origin 非法，写操作被拒绝：{}", e.getMessage());
            throw new YuejianApiException(ApiErrorCode.SAFE_MODE,
                "配置的 publicOrigin 非法，已拒绝写操作");
        }
    }
}
