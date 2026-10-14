package xyz.tuchuan.yuejian.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * CredentialEndpoint 单元测试（T16）：经真实 RouterFunction 匹配路由，直接调用 handler。
 *
 * <p>覆盖：非主人拒绝；空/空白 apiKey → 400；新建路径（Secret 名与字段正确、配置 secretName 已更新、
 * <b>响应体不含 Key</b>）；轮换路径（已有 Secret 时走 update 而不是 create）；以及「Key 不进响应」的
 * 负向断言。
 */
class CredentialEndpointTest {

    private static final String API_KEY = "wrk-test-placeholder";

    private final OwnerGuard ownerGuard = mock(OwnerGuard.class);
    private final CsrfGuard csrfGuard = mock(CsrfGuard.class);
    private final YuejianConfigService configService = mock(YuejianConfigService.class);
    private final ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);

    private MockServerWebExchange exchange;
    private RouterFunction<ServerResponse> routes;

    @BeforeEach
    void setUp() {
        when(csrfGuard.verify(any())).thenReturn(Mono.empty());
        when(ownerGuard.requireConsoleAccess(any())).thenReturn(Mono.just("owner"));
        when(configService.revision()).thenReturn(Mono.just("3"));
        when(configService.update(any(), any(), anyString()))
            .thenReturn(Mono.just(PublicSettings.defaults()));
        routes = new CredentialEndpoint(ownerGuard, csrfGuard, configService, client).endpoint();
    }

    @Test
    @DisplayName("非主人 → 拒绝，且不写 Secret、不改配置")
    void nonOwnerRejectedBeforeAnyWrite() {
        when(ownerGuard.requireConsoleAccess(any())).thenReturn(Mono.error(
            new YuejianApiException(ApiErrorCode.OWNER_REQUIRED, "仅主人可用")));

        ServerResponse response = invoke(Map.of("apiKey", API_KEY));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(body()).contains("OWNER_REQUIRED");
        verify(client, never()).create(any());
        verify(client, never()).update(any());
        verify(configService, never()).update(any(), any(), anyString());
    }

    @Test
    @DisplayName("空 apiKey → 400，且不写任何东西")
    void blankApiKeyRejected() {
        ServerResponse response = invoke(Map.of("apiKey", "   "));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body()).contains("VALIDATION_FAILED");
        verify(client, never()).create(any());
        verify(configService, never()).update(any(), any(), anyString());
    }

    @Test
    @DisplayName("缺失 apiKey → 400")
    void missingApiKeyRejected() {
        ServerResponse response = invoke(Map.of("other", "x"));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(client, never()).create(any());
    }

    @Test
    @DisplayName("空请求体 → 400（不是 500）")
    void emptyBodyRejected() {
        ServerResponse response = invoke(null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body()).contains("VALIDATION_FAILED");
    }

    @Test
    @DisplayName("新建：Secret 名为 yuejian-weread、字段 apiKey，配置 secretName 指向它，响应不含 Key")
    void createPathWritesFixedNameAndFieldAndPointsSettings() {
        when(client.fetch(Secret.class, CredentialEndpoint.CREDENTIAL_SECRET_NAME))
            .thenReturn(Mono.empty());
        when(client.create(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        ServerResponse response = invoke(Map.of("apiKey", API_KEY));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);

        ArgumentCaptor<Secret> created = ArgumentCaptor.forClass(Secret.class);
        verify(client).create(created.capture());
        Secret secret = created.getValue();
        assertThat(secret.getMetadata().getName())
            .isEqualTo(CredentialEndpoint.CREDENTIAL_SECRET_NAME)
            .isEqualTo("yuejian-weread")
            .startsWith(YuejianConstants.SECRET_NAME_PREFIX);
        assertThat(secret.getType()).isEqualTo(Secret.SECRET_TYPE_OPAQUE);
        assertThat(secret.getStringData())
            .containsEntry(YuejianConstants.SECRET_API_KEY_FIELD, API_KEY);
        assertThat(new String(secret.getData().get(YuejianConstants.SECRET_API_KEY_FIELD),
            StandardCharsets.UTF_8)).isEqualTo(API_KEY);
        // 注解里只有说明文字，不能出现 Key
        assertThat(secret.getMetadata().getAnnotations().toString()).doesNotContain(API_KEY);

        // 配置指向该 Secret：显式提交 secretName 键 + 当前 revision
        ArgumentCaptor<PublicSettings> patch = ArgumentCaptor.forClass(PublicSettings.class);
        verify(configService).update(patch.capture(), eq(java.util.Set.of("secretName")), eq("3"));
        assertThat(patch.getValue().getSecretName()).isEqualTo("yuejian-weread");

        // **响应绝不回显 Key**
        assertThat(body())
            .contains("yuejian-weread")
            .contains("\"configured\":true")
            .doesNotContain(API_KEY)
            .doesNotContain("apiKey");
    }

    @Test
    @DisplayName("轮换：已有 Secret 时走 update（整体替换 apiKey），不再 create")
    void rotatePathUpdatesExistingSecret() {
        Secret existing = new Secret();
        Metadata metadata = new Metadata();
        metadata.setName(CredentialEndpoint.CREDENTIAL_SECRET_NAME);
        existing.setMetadata(metadata);
        existing.setData(Map.of(YuejianConstants.SECRET_API_KEY_FIELD,
            "old-key".getBytes(StandardCharsets.UTF_8)));
        when(client.fetch(Secret.class, CredentialEndpoint.CREDENTIAL_SECRET_NAME))
            .thenReturn(Mono.just(existing));
        when(client.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        ServerResponse response = invoke(Map.of("apiKey", API_KEY));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        ArgumentCaptor<Secret> updated = ArgumentCaptor.forClass(Secret.class);
        verify(client).update(updated.capture());
        assertThat(updated.getValue().getStringData())
            .containsEntry(YuejianConstants.SECRET_API_KEY_FIELD, API_KEY);
        assertThat(new String(updated.getValue().getData()
            .get(YuejianConstants.SECRET_API_KEY_FIELD), StandardCharsets.UTF_8))
            .isEqualTo(API_KEY);
        verify(client, never()).create(any());
        assertThat(body()).doesNotContain(API_KEY);
    }

    @Test
    @DisplayName("前缀规则仍然生效：配置写入前会经过 PublicSettings 校验（本端点用合法名）")
    void writtenSecretNameKeepsRequiredPrefix() {
        when(client.fetch(Secret.class, CredentialEndpoint.CREDENTIAL_SECRET_NAME))
            .thenReturn(Mono.empty());
        when(client.create(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        invoke(Map.of("apiKey", API_KEY));

        ArgumentCaptor<PublicSettings> patch = ArgumentCaptor.forClass(PublicSettings.class);
        verify(configService).update(patch.capture(), any(), anyString());
        // 送进 update 的补丁本身必须带合法前缀；并且「补丁合并进当前配置后」能过 validated()。
        // （validated() 是对**合并结果**做的整体校验，所以这里用 defaults() 代表当前配置，
        //   只覆盖 secretName，模拟 YuejianConfigService.update 内部的合并语义。）
        assertThat(patch.getValue().getSecretName())
            .startsWith(YuejianConstants.SECRET_NAME_PREFIX);
        PublicSettings merged = PublicSettings.defaults();
        merged.setSecretName(patch.getValue().getSecretName());
        assertThat(merged.validated().getSecretName()).isEqualTo("yuejian-weread");
    }

    private ServerResponse invoke(Map<String, Object> bodyMap) {
        MockServerHttpRequest.BodyBuilder builder = MockServerHttpRequest
            .post("/credential-secret")
            .header("Content-Type", "application/json");
        MockServerHttpRequest request =
            bodyMap == null ? builder.build() : builder.body(encode(bodyMap));
        exchange = MockServerWebExchange.from(request);
        ServerRequest serverRequest = ServerRequest.create(exchange,
            List.of(new org.springframework.http.codec.DecoderHttpMessageReader<>(
                new JacksonJsonDecoder())));
        var matched = routes.route(serverRequest).block();
        assertThat(matched).as("路由应匹配: POST /credential-secret").isNotNull();
        ServerResponse response = matched.handle(serverRequest).block();
        writeResponse(response);
        return response;
    }

    private static String encode(Map<String, Object> bodyMap) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(bodyMap);
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalStateException(error);
        }
    }

    private void writeResponse(ServerResponse response) {
        if (response == null) {
            return;
        }
        response.writeTo(exchange,
            new org.springframework.web.reactive.function.server.ServerResponse.Context() {
                @Override
                public List<org.springframework.http.codec.HttpMessageWriter<?>> messageWriters() {
                    return List.of(
                        new org.springframework.http.codec.EncoderHttpMessageWriter<>(
                            new JacksonJsonEncoder()),
                        new org.springframework.http.codec.EncoderHttpMessageWriter<>(
                            org.springframework.core.codec.CharSequenceEncoder.allMimeTypes()));
                }

                @Override
                public List<org.springframework.web.reactive.result.view.ViewResolver> viewResolvers() {
                    return List.of();
                }
            }).block();
    }

    private String body() {
        String cached = exchange.getResponse().getBodyAsString().block();
        return cached == null ? "" : cached;
    }
}
