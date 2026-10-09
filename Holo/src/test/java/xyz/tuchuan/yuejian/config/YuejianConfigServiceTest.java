package xyz.tuchuan.yuejian.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.plugin.PluginContext;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 配置读写：只碰白名单六键、区分"未提交"与"显式 null"、写前校验 revision。
 *
 * <p>这里刻意不启动 Spring 上下文：被测行为是"给什么 ConfigMap 就得到什么结果"，
 * 用真实对象 + mock 客户端比 WebTestClient 更直接，也避免把 §5.6 的 HTTP 层
 * 防线与配置语义混在一个测试里。
 */
class YuejianConfigServiceTest {

    private static final String CONFIG_MAP_NAME = "plugin-yuejian-config";

    private ReactiveExtensionClient client;

    private YuejianConfigService service;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        PluginContext pluginContext = mock(PluginContext.class);
        when(pluginContext.getConfigMapName()).thenReturn(CONFIG_MAP_NAME);
        service = new YuejianConfigService(client, pluginContext);
    }

    @Test
    void loadFallsBackToDefaultsWhenConfigMapMissing() {
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.empty());
        PublicSettings settings = service.load().block();
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, settings.getTimeZone());
        assertEquals(Boolean.FALSE, settings.getSyncEnabled());
        assertEquals(YuejianConstants.DEFAULT_SYNC_INTERVAL_HOURS, settings.getSyncIntervalHours());
        assertEquals(Boolean.FALSE, settings.getPublicEnabled());
        assertNull(settings.getPublicOrigin());
        assertNull(settings.getSecretName());
    }

    @Test
    void loadParsesWhitelistAndIgnoresUnknownKeys() {
        ConfigMap configMap = configMapWithData(Map.of("basic",
            "{\"timeZone\":\"UTC\",\"publicOrigin\":\"https://blog.example.com\","
                + "\"syncEnabled\":true,\"syncIntervalHours\":12,"
                + "\"unexpected\":\"x\",\"publicEnabled\":\"yes\"}"));
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(configMap));

        PublicSettings settings = service.load().block();
        assertEquals("UTC", settings.getTimeZone());
        assertEquals("https://blog.example.com", settings.getPublicOrigin());
        assertEquals(Boolean.TRUE, settings.getSyncEnabled());
        assertEquals(12, settings.getSyncIntervalHours());
        // 未知键被忽略；类型不符的值（字符串给布尔）也退回默认，不抛异常
        assertEquals(Boolean.FALSE, settings.getPublicEnabled());
    }

    @Test
    void loadFallsBackToDefaultsOnBrokenJson() {
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME))
            .thenReturn(Mono.just(configMapWithData(Map.of("basic", "{not json"))));
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, service.load().block().getTimeZone());

        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME))
            .thenReturn(Mono.just(configMapWithData(Map.of("basic", "[1,2,3]"))));
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, service.load().block().getTimeZone());

        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME))
            .thenReturn(Mono.just(configMapWithData(Map.of("basic", ""))));
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, service.load().block().getTimeZone());
    }

    @Test
    void firstWriteCreatesConfigMapWithOnlyProvidedKeys() {
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.empty());
        when(client.create(any(ConfigMap.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        PublicSettings patch = new PublicSettings();
        patch.setPublicOrigin("https://blog.example.com");
        PublicSettings saved = service.update(patch, Set.of("publicOrigin"), null).block();

        assertEquals("https://blog.example.com", saved.getPublicOrigin());
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, saved.getTimeZone());

        ArgumentCaptor<ConfigMap> captor = ArgumentCaptor.forClass(ConfigMap.class);
        verify(client).create(captor.capture());
        ConfigMap created = captor.getValue();
        assertEquals(CONFIG_MAP_NAME, created.getMetadata().getName());
        String json = created.getData().get("basic");
        assertTrue(json.contains("\"publicOrigin\":\"https://blog.example.com\""), json);
        assertTrue(json.contains("\"timeZone\":\"Asia/Shanghai\""), json);
        // 未提供的键不落库：凭据引用不允许被"顺手"写上
        assertFalse(json.contains("secretName"), json);
    }

    @Test
    void updateMergesAndRequiresMatchingRevision() {
        ConfigMap existing = configMapWithData(Map.of("basic",
            "{\"timeZone\":\"UTC\",\"secretName\":\"yuejian-old\"}"));
        version(existing, 4L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));
        when(client.update(any(ConfigMap.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        PublicSettings patch = new PublicSettings();
        patch.setSyncEnabled(true);
        PublicSettings saved = service.update(patch, Set.of("syncEnabled"), "4").block();

        assertEquals(Boolean.TRUE, saved.getSyncEnabled());
        assertEquals("UTC", saved.getTimeZone());
        assertEquals("yuejian-old", saved.getSecretName());
        ArgumentCaptor<ConfigMap> captor = ArgumentCaptor.forClass(ConfigMap.class);
        verify(client).update(captor.capture());
        String json = captor.getValue().getData().get("basic");
        assertTrue(json.contains("\"syncEnabled\":true"), json);
        assertTrue(json.contains("\"secretName\":\"yuejian-old\""), json);
    }

    @Test
    void updateRejectsMissingOrStaleRevision() {
        ConfigMap existing = configMapWithData(Map.of("basic", "{\"timeZone\":\"UTC\"}"));
        version(existing, 4L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));

        PublicSettings patch = new PublicSettings();
        patch.setSyncEnabled(true);

        YuejianApiException missing = assertThrows(YuejianApiException.class,
            () -> service.update(patch, Set.of("syncEnabled"), null).block());
        assertEquals(ApiErrorCode.VERSION_CONFLICT, missing.code());

        YuejianApiException stale = assertThrows(YuejianApiException.class,
            () -> service.update(patch, Set.of("syncEnabled"), "3").block());
        assertEquals(ApiErrorCode.VERSION_CONFLICT, stale.code());

        YuejianApiException malformed = assertThrows(YuejianApiException.class,
            () -> service.update(patch, Set.of("syncEnabled"), "abc").block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, malformed.code());

        verify(client, never()).update(any(ConfigMap.class));
    }

    @Test
    void updateOnMissingConfigMapRejectsProvidedRevision() {
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.empty());
        PublicSettings patch = new PublicSettings();
        patch.setSyncEnabled(true);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> service.update(patch, Set.of("syncEnabled"), "1").block());
        assertEquals(ApiErrorCode.VERSION_CONFLICT, error.code());
        verify(client, never()).create(any(ConfigMap.class));
    }

    /**
     * Halo 会按 plugin.yaml 的 configMapName 预建一个空 ConfigMap，所以"对象在但 basic 组没内容"
     * 必须允许 expectedRevision=null 完成首次初始化，否则隔离实例上永远无法初始化
     * （2026-10-08 真实实例实测：只认"对象不存在"会返回 409）。
     */
    @Test
    void initializationIsAllowedWhenConfigMapExistsButHasNoContent() {
        ConfigMap existing = new ConfigMap();
        Metadata metadata = new Metadata();
        metadata.setName(CONFIG_MAP_NAME);
        metadata.setVersion(1L);
        existing.setMetadata(metadata);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));
        when(client.update(any(ConfigMap.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        PublicSettings patch = new PublicSettings();
        patch.setPublicOrigin("http://127.0.0.1:18090");
        PublicSettings saved = service.update(patch, Set.of("publicOrigin"), null).block();

        assertEquals("http://127.0.0.1:18090", saved.getPublicOrigin());
        ArgumentCaptor<ConfigMap> captor = ArgumentCaptor.forClass(ConfigMap.class);
        verify(client).update(captor.capture());
        String json = captor.getValue().getData().get("basic");
        assertTrue(json.contains("\"publicOrigin\":\"http://127.0.0.1:18090\""), json);
    }

    /** 空数据（data 为空 Map）同样算未初始化。 */
    @Test
    void initializationIsAllowedWhenBasicGroupIsBlank() {
        ConfigMap existing = configMapWithData(Map.of("basic", "  "));
        version(existing, 5L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));
        when(client.update(any(ConfigMap.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        PublicSettings patch = new PublicSettings();
        patch.setTimeZone("UTC");
        PublicSettings saved = service.update(patch, Set.of("timeZone"), null).block();
        assertEquals("UTC", saved.getTimeZone());
        verify(client).update(any(ConfigMap.class));
    }

    /** 已初始化后必须携带 revision，防止"初始化重跑覆盖数据"。 */
    @Test
    void initializedConfigRequiresRevisionEvenForNull() {
        ConfigMap existing = configMapWithData(Map.of("basic", "{\"timeZone\":\"UTC\"}"));
        version(existing, 3L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));

        PublicSettings patch = new PublicSettings();
        patch.setSyncEnabled(true);
        YuejianApiException error = assertThrows(YuejianApiException.class,
            () -> service.update(patch, Set.of("syncEnabled"), null).block());
        assertEquals(ApiErrorCode.VERSION_CONFLICT, error.code());
        verify(client, never()).update(any(ConfigMap.class));
    }

    @Test
    void revisionIsZeroWhenConfigMapMissing() {
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.empty());
        assertEquals("0", service.revision().block());
    }

    @Test
    void revisionExposesConfigMapVersion() {
        ConfigMap existing = configMapWithData(Map.of("basic", "{\"timeZone\":\"UTC\"}"));
        version(existing, 12L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));
        assertEquals("12", service.revision().block());
    }

    @Test
    void unchangedJsonIsNotWrittenBack() {
        ConfigMap existing = configMapWithData(Map.of("basic",
            "{\"timeZone\":\"Asia/Shanghai\",\"syncEnabled\":false,"
                + "\"syncIntervalHours\":6,\"publicEnabled\":false}"));
        version(existing, 1L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));

        PublicSettings patch = new PublicSettings();
        patch.setSyncEnabled(false);
        service.update(patch, Set.of("syncEnabled"), "1").block();
        verify(client, never()).update(any(ConfigMap.class));
    }

    @Test
    void explicitNullClearsFieldWhileOmittedKeyIsKept() {
        ConfigMap existing = configMapWithData(Map.of("basic",
            "{\"timeZone\":\"UTC\",\"secretName\":\"yuejian-old\"}"));
        version(existing, 7L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));
        when(client.update(any(ConfigMap.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        PublicSettings patch = new PublicSettings();
        patch.setSecretName(null);
        PublicSettings saved = service.update(patch, Set.of("secretName"), "7").block();

        assertNull(saved.getSecretName());
        ArgumentCaptor<ConfigMap> captor = ArgumentCaptor.forClass(ConfigMap.class);
        verify(client).update(captor.capture());
        String json = captor.getValue().getData().get("basic");
        assertFalse(json.contains("secretName"), json);
        assertTrue(json.contains("\"timeZone\":\"UTC\""), json);
    }

    @Test
    void updateValidatesBeforeWriting() {
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.empty());

        PublicSettings badSecret = new PublicSettings();
        badSecret.setSecretName("weread-key");
        YuejianApiException secretError = assertThrows(YuejianApiException.class,
            () -> service.update(badSecret, Set.of("secretName"), null).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, secretError.code());

        PublicSettings badInterval = new PublicSettings();
        badInterval.setSyncIntervalHours(0);
        YuejianApiException intervalError = assertThrows(YuejianApiException.class,
            () -> service.update(badInterval, Set.of("syncIntervalHours"), null).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, intervalError.code());

        PublicSettings badOrigin = new PublicSettings();
        badOrigin.setPublicOrigin("blog.example.com");
        YuejianApiException originError = assertThrows(YuejianApiException.class,
            () -> service.update(badOrigin, Set.of("publicOrigin"), null).block());
        assertEquals(ApiErrorCode.VALIDATION_FAILED, originError.code());

        verify(client, never()).create(any(ConfigMap.class));
    }

    @Test
    void blankStringIsNormalizedToAbsent() {
        ConfigMap existing = configMapWithData(Map.of("basic", "{\"timeZone\":\"UTC\"}"));
        version(existing, 2L);
        when(client.fetch(ConfigMap.class, CONFIG_MAP_NAME)).thenReturn(Mono.just(existing));
        when(client.update(any(ConfigMap.class)))
            .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        PublicSettings patch = new PublicSettings();
        patch.setPublicOrigin("   ");
        PublicSettings saved = service.update(patch, Set.of("publicOrigin"), "2").block();
        assertNull(saved.getPublicOrigin());
    }

    private static ConfigMap configMapWithData(Map<String, String> data) {
        ConfigMap configMap = new ConfigMap();
        configMap.setData(new LinkedHashMap<>(data));
        return configMap;
    }

    private static void version(ConfigMap configMap, long version) {
        Metadata metadata = new Metadata();
        metadata.setName(CONFIG_MAP_NAME);
        metadata.setVersion(version);
        configMap.setMetadata(metadata);
    }
}
