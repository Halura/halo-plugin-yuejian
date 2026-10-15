package xyz.tuchuan.yuejian.weread;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;

/**
 * 凭据存在性判定（reviewer1 的 T02-R2-F01）。
 *
 * <p>规则：{@code configured()} 只有「名字合法 + Secret 存在 + 固定 {@code apiKey} 字段非空」
 * 三者同时成立才是 true；空名、非法前缀、Secret 不存在、字段缺失/空白一律 false。
 * 返回值只能是布尔，**不回传也不打印 Key**。
 */
class WereadCredentialsTest {

    private final YuejianConfigService configService = mock(YuejianConfigService.class);

    private final ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);

    private final WereadCredentials credentials = new WereadCredentials(configService, client);

    @Test
    @DisplayName("没有配置 secretName 时为 false，且不查询任何 Secret")
    void falseWhenNoReference() {
        when(configService.load()).thenReturn(Mono.just(settings(null)));

        assertThat(credentials.configured().block()).isFalse();
        verify(client, never()).fetch(eq(Secret.class), anyString());
    }

    @Test
    @DisplayName("secretName 是空白时为 false，且不查询 Secret")
    void falseWhenBlankReference() {
        when(configService.load()).thenReturn(Mono.just(settings("   ")));

        assertThat(credentials.configured().block()).isFalse();
        verify(client, never()).fetch(eq(Secret.class), anyString());
    }

    @Test
    @DisplayName("secretName 不是 yuejian- 前缀时为 false，不读取别人的 Secret")
    void falseWhenForeignPrefix() {
        when(configService.load()).thenReturn(Mono.just(settings("some-other-plugin-secret")));

        assertThat(credentials.configured().block()).isFalse();
        verify(client, never()).fetch(eq(Secret.class), anyString());
    }

    @Test
    @DisplayName("Secret 不存在时为 false")
    void falseWhenSecretMissing() {
        when(configService.load()).thenReturn(Mono.just(settings("yuejian-weread")));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread"))).thenReturn(Mono.empty());

        assertThat(credentials.configured().block()).isFalse();
    }

    @Test
    @DisplayName("Secret 里没有 apiKey 字段时为 false")
    void falseWhenFieldAbsent() {
        when(configService.load()).thenReturn(Mono.just(settings("yuejian-weread")));
        Secret secret = new Secret();
        secret.setStringData(Map.of("otherField", "x"));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread"))).thenReturn(Mono.just(secret));

        assertThat(credentials.configured().block()).isFalse();
    }

    @Test
    @DisplayName("apiKey 为空/空白时为 false（stringData 与 data 两种来源都算）")
    void falseWhenFieldBlank() {
        when(configService.load()).thenReturn(Mono.just(settings("yuejian-weread")));
        Secret blankString = new Secret();
        blankString.setStringData(Map.of("apiKey", "   "));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread")))
            .thenReturn(Mono.just(blankString));
        assertThat(credentials.configured().block()).isFalse();

        Secret blankBytes = new Secret();
        blankBytes.setData(Map.of("apiKey", new byte[0]));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread")))
            .thenReturn(Mono.just(blankBytes));
        assertThat(credentials.configured().block()).isFalse();
    }

    @Test
    @DisplayName("apiKey 非空时为 true（stringData 与 data 两种来源）")
    void trueWhenFieldPresent() {
        when(configService.load()).thenReturn(Mono.just(settings("yuejian-weread")));
        Secret fromStringData = new Secret();
        fromStringData.setStringData(Map.of("apiKey", "synth-not-a-real-key"));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread")))
            .thenReturn(Mono.just(fromStringData));
        assertThat(credentials.configured().block()).isTrue();

        Secret fromData = new Secret();
        fromData.setData(Map.of("apiKey", "synth-not-a-real-key".getBytes(StandardCharsets.UTF_8)));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread"))).thenReturn(Mono.just(fromData));
        assertThat(credentials.configured().block()).isTrue();
    }

    @Test
    @DisplayName("configured() 只返回布尔：即使 Key 存在也不把 Key 带出来")
    void configuredReturnsBooleanOnly() {
        when(configService.load()).thenReturn(Mono.just(settings("yuejian-weread")));
        Secret secret = new Secret();
        secret.setStringData(Map.of("apiKey", "synth-not-a-real-key"));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread"))).thenReturn(Mono.just(secret));

        Object value = credentials.configured().block();

        assertThat(value).isInstanceOf(Boolean.class);
        assertThat(String.valueOf(value)).doesNotContain("synth-not-a-real-key");
    }

    @Test
    @DisplayName("configured() 与实际取 Key 的 apiKey() 判定一致（存在→true/取值成功，缺失→false/失败）")
    void consistentWithApiKey() {
        when(configService.load()).thenReturn(Mono.just(settings("yuejian-weread")));
        Secret secret = new Secret();
        secret.setStringData(Map.of("apiKey", "synth-not-a-real-key"));
        when(client.fetch(eq(Secret.class), eq("yuejian-weread"))).thenReturn(Mono.just(secret));
        assertThat(credentials.configured().block()).isTrue();
        assertThat(credentials.apiKey().block()).isEqualTo("synth-not-a-real-key");

        when(client.fetch(eq(Secret.class), eq("yuejian-weread"))).thenReturn(Mono.empty());
        assertThat(credentials.configured().block()).isFalse();
        try {
            credentials.apiKey().block();
            throw new AssertionError("缺少 Secret 时 apiKey() 必须失败，而不是给空值");
        } catch (WereadException error) {
            assertThat(error.kind()).isEqualTo(WereadException.Kind.NOT_CONFIGURED);
        }
    }

    private static PublicSettings settings(String secretName) {
        PublicSettings settings = new PublicSettings();
        settings.setSecretName(secretName);
        return settings;
    }
}
