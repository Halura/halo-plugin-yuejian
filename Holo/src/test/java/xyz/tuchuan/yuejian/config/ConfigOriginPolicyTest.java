package xyz.tuchuan.yuejian.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import reactor.core.publisher.Mono;
import run.halo.app.infra.ExternalUrlSupplier;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 期望 Origin 的取值顺序与 fail-closed 行为。
 *
 * <p>这几条断言对应 DEVELOPMENT_PLAN.md §5.6③：只认配置值与站点外部地址，
 * 拿不到就 503，绝不从请求头推导。
 */
class ConfigOriginPolicyTest {

    private YuejianConfigService configService;

    private ExternalUrlSupplier externalUrlSupplier;

    private Environment environment;

    private ConfigOriginPolicy policy;

    @BeforeEach
    void setUp() {
        configService = mock(YuejianConfigService.class);
        externalUrlSupplier = mock(ExternalUrlSupplier.class);
        environment = mock(Environment.class);
        policy = new ConfigOriginPolicy(configService, externalUrlSupplier, environment);
    }

    @Test
    void configuredPublicOriginWins() {
        stubSettings("https://blog.example.com/");
        assertEquals("https://blog.example.com", policy.expectedOrigin().block());
    }

    @Test
    void absoluteSiteExternalUrlIsUsedWhenConfigIsEmpty() {
        stubSettings(null);
        when(externalUrlSupplier.get()).thenReturn(URI.create("https://blog.example.com"));
        assertEquals("https://blog.example.com", policy.expectedOrigin().block());
    }

    @Test
    void nonAbsoluteSiteUrlFallsBackToProperty() {
        stubSettings(null);
        // 隔离实例上插件上下文拿到的是这种非绝对 URI（无 scheme），必须退回属性
        when(externalUrlSupplier.get()).thenReturn(URI.create("/"));
        when(environment.getProperty(ConfigOriginPolicy.EXTERNAL_URL_PROPERTY))
            .thenReturn("http://127.0.0.1:18090");
        assertEquals("http://127.0.0.1:18090", policy.expectedOrigin().block());
    }

    @Test
    void supplierFailureFallsBackToProperty() {
        stubSettings(null);
        when(externalUrlSupplier.get()).thenThrow(new IllegalStateException("no site url"));
        when(environment.getProperty(ConfigOriginPolicy.EXTERNAL_URL_PROPERTY))
            .thenReturn(" http://127.0.0.1:18090 ");
        assertEquals("http://127.0.0.1:18090", policy.expectedOrigin().block());
    }

    @Test
    void nothingAvailableIsSafeMode() {
        stubSettings(null);
        when(externalUrlSupplier.get()).thenReturn(URI.create("/"));
        when(environment.getProperty(ConfigOriginPolicy.EXTERNAL_URL_PROPERTY)).thenReturn(null);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> policy.expectedOrigin().block());
        assertEquals(ApiErrorCode.SAFE_MODE, error.code());
    }

    @Test
    void unusablePropertyIsStillSafeMode() {
        stubSettings(null);
        when(externalUrlSupplier.get()).thenReturn(null);
        when(environment.getProperty(ConfigOriginPolicy.EXTERNAL_URL_PROPERTY))
            .thenReturn("not-a-url");
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> policy.expectedOrigin().block());
        assertEquals(ApiErrorCode.SAFE_MODE, error.code());
    }

    @Test
    void invalidConfiguredOriginIsSafeMode() {
        stubSettings("blog.example.com");
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> policy.expectedOrigin().block());
        assertEquals(ApiErrorCode.SAFE_MODE, error.code());
    }

    private void stubSettings(String publicOrigin) {
        PublicSettings settings = PublicSettings.defaults();
        settings.setPublicOrigin(publicOrigin);
        when(configService.load()).thenReturn(Mono.just(settings));
    }
}
