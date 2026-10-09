package xyz.tuchuan.yuejian.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 公开配置的白名单、默认值与校验规则。
 *
 * <p>这里断言的重点不是 getter/setter，而是三件会伤到线上的事：白名单顺序稳定（JSON 键序可审计）、
 * 默认关闭同步与公开、非法值在写库之前被拒。
 */
class PublicSettingsTest {

    @Test
    void whitelistKeepsStableOrder() {
        assertEquals(
            List.of("publicOrigin", "timeZone", "secretName", "syncEnabled", "syncIntervalHours",
                "publicEnabled"),
            new ArrayList<>(PublicSettings.WHITELIST_KEYS));
    }

    @Test
    void defaultsDisableSyncAndPublication() {
        PublicSettings settings = PublicSettings.defaults();
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, settings.getTimeZone());
        assertEquals(Boolean.FALSE, settings.getSyncEnabled());
        assertEquals(YuejianConstants.DEFAULT_SYNC_INTERVAL_HOURS, settings.getSyncIntervalHours());
        assertEquals(Boolean.FALSE, settings.getPublicEnabled());
        assertNull(settings.getPublicOrigin());
        assertNull(settings.getSecretName());
    }

    @Test
    void normalizedKeepsProvidedValuesAndFillsTheRest() {
        PublicSettings settings = new PublicSettings();
        settings.setPublicOrigin("https://blog.example.com");
        settings.setSecretName("yuejian-weread");

        PublicSettings normalized = settings.normalized();
        assertEquals("https://blog.example.com", normalized.getPublicOrigin());
        assertEquals("yuejian-weread", normalized.getSecretName());
        assertEquals(YuejianConstants.DEFAULT_TIME_ZONE, normalized.getTimeZone());
        assertEquals(Boolean.FALSE, normalized.getSyncEnabled());
        assertEquals(YuejianConstants.DEFAULT_SYNC_INTERVAL_HOURS, normalized.getSyncIntervalHours());
        assertEquals(Boolean.FALSE, normalized.getPublicEnabled());
    }

    @Test
    void validatedNormalizesOriginAndDropsBlankOptionals() {
        PublicSettings settings = new PublicSettings();
        settings.setPublicOrigin("  HTTPS://Blog.Example.COM/  ");
        settings.setSecretName("   ");
        settings.setTimeZone("  Asia/Shanghai  ");

        PublicSettings validated = settings.validated();
        assertEquals("https://blog.example.com", validated.getPublicOrigin());
        assertNull(validated.getSecretName());
        assertEquals("Asia/Shanghai", validated.getTimeZone());
    }

    @Test
    void validatedRejectsUnknownTimeZone() {
        PublicSettings settings = PublicSettings.defaults();
        settings.setTimeZone("Mars/Olympus");
        YuejianApiException error = assertThrows(YuejianApiException.class, settings::validated);
        assertEquals(ApiErrorCode.VALIDATION_FAILED, error.code());
    }

    @Test
    void validatedRejectsSecretNameWithoutPluginPrefix() {
        PublicSettings settings = PublicSettings.defaults();
        settings.setSecretName("weread-key");
        YuejianApiException error = assertThrows(YuejianApiException.class, settings::validated);
        assertEquals(ApiErrorCode.VALIDATION_FAILED, error.code());
        // 消息只说明规则，不回显被拒绝的值
        assertTrue(!error.getMessage().contains("weread-key"), error.getMessage());
    }

    @Test
    void validatedRejectsIntervalOutOfRange() {
        PublicSettings tooSmall = PublicSettings.defaults();
        tooSmall.setSyncIntervalHours(0);
        assertEquals(ApiErrorCode.VALIDATION_FAILED,
            assertThrows(YuejianApiException.class, tooSmall::validated).code());

        PublicSettings tooLarge = PublicSettings.defaults();
        tooLarge.setSyncIntervalHours(169);
        assertEquals(ApiErrorCode.VALIDATION_FAILED,
            assertThrows(YuejianApiException.class, tooLarge::validated).code());
    }

    @Test
    void validatedRejectsOriginWithoutScheme() {
        PublicSettings settings = PublicSettings.defaults();
        settings.setPublicOrigin("blog.example.com");
        assertEquals(ApiErrorCode.VALIDATION_FAILED,
            assertThrows(YuejianApiException.class, settings::validated).code());
    }

    @Test
    void whitelistIsUnmodifiable() {
        assertThrows(UnsupportedOperationException.class,
            () -> PublicSettings.WHITELIST_KEYS.add("apiKey"));
        assertEquals(Set.of("publicOrigin", "timeZone", "secretName", "syncEnabled",
            "syncIntervalHours", "publicEnabled"), PublicSettings.WHITELIST_KEYS);
    }
}
