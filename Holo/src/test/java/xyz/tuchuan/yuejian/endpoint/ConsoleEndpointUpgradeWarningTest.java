package xyz.tuchuan.yuejian.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.config.PublicSettings;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.security.OriginPolicy;
import xyz.tuchuan.yuejian.weread.WereadGatewayClient;

/**
 * CCP-SK106-03：C/status 的 upgradeWarning 取值与序列化形状。
 *
 * <p>测试调用生产代码实际使用的组装方法 {@link ConsoleEndpoint#statusView}，
 * 告警在组装方法内部读取，因此「组装里把告警换成 null」会让本类变红。
 *
 * <p>【真机依据】隔离实例的运行时 Jackson 配置为省略 null 字段（Spring/Halo 的
 * {@code default-property-inclusion}），只测默认 {@code ObjectMapper} 会假绿。故这里同时用
 * {@link JsonInclude.Include#NON_NULL} 的 mapper 模拟运行时，断言 {@code upgradeWarning}
 * 仍被 {@code @JsonInclude(ALWAYS)} 强制输出，而其它可空字段照旧被省略。
 */
class ConsoleEndpointUpgradeWarningTest {

    private static final String WARNING = "请升级 skill";
    private static final Path ENDPOINT_SOURCE =
        Path.of("src/main/java/xyz/tuchuan/yuejian/endpoint/ConsoleEndpoint.java");

    /** Jackson 默认：包含 null 字段（对照用）。 */
    private static final ObjectMapper DEFAULT_JSON = new ObjectMapper();

    /** 模拟真机运行时：省略 null 字段。 */
    private static final ObjectMapper RUNTIME_JSON =
        new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);

    private static ConsoleEndpoint endpoint(Optional<String> warning) {
        WereadGatewayClient gateway = mock(WereadGatewayClient.class);
        when(gateway.upgradeWarningMessage()).thenReturn(warning);
        SafeMode safeMode = mock(SafeMode.class);
        when(safeMode.enabled()).thenReturn(false);
        OriginPolicy origin = mock(OriginPolicy.class);
        when(origin.expectedOrigin()).thenReturn(Mono.just("https://blog.example.com"));
        return new ConsoleEndpoint(mock(xyz.tuchuan.yuejian.security.OwnerGuard.class),
            mock(xyz.tuchuan.yuejian.security.CsrfGuard.class),
            mock(xyz.tuchuan.yuejian.config.YuejianConfigService.class),
            mock(xyz.tuchuan.yuejian.repository.StateRepository.class),
            mock(xyz.tuchuan.yuejian.repository.SyncRunRepository.class),
            origin, mock(run.halo.app.plugin.PluginContext.class),
            mock(xyz.tuchuan.yuejian.weread.WereadCredentials.class),
            mock(xyz.tuchuan.yuejian.backup.BackupService.class), safeMode, gateway);
    }

    private static PublicSettings settings() {
        PublicSettings settings = PublicSettings.defaults();
        settings.setPublicOrigin("https://blog.example.com");
        return settings;
    }

    /** 走生产组装路径：{@code status()} 里调用的就是同一个方法。 */
    private static ConsoleEndpoint.StatusView assembled(ConsoleEndpoint endpoint) {
        return endpoint.statusView(settings(), null, List.of(), false, "0", true);
    }

    @Test
    @DisplayName("默认 mapper（对照）：无告警时 upgradeWarning 为 null 且键存在")
    void noneReportsNullKeyWithDefaultMapper() throws Exception {
        var view = assembled(endpoint(Optional.empty()));

        assertThat(view.upgradeWarning()).isNull();
        assertThat(DEFAULT_JSON.writeValueAsString(view)).contains("\"upgradeWarning\":null");
    }

    @Test
    @DisplayName("默认 mapper（对照）：有告警时与 upgradeWarningMessage() 逐字一致")
    void warningIsPassedThroughWithDefaultMapper() throws Exception {
        var view = assembled(endpoint(Optional.of(WARNING)));

        assertThat(view.upgradeWarning()).isEqualTo(WARNING);
        assertThat(DEFAULT_JSON.writeValueAsString(view))
            .contains("\"upgradeWarning\":\"" + WARNING + "\"");
    }

    @Test
    @DisplayName("NON_NULL 运行时（模拟真机）：无告警时键仍存在且为 null，其它可空字段照旧省略")
    void nullWarningSurvivesNonNullMapper() throws Exception {
        var view = assembled(endpoint(Optional.empty()));
        String json = RUNTIME_JSON.writeValueAsString(view);

        assertThat(json).contains("\"upgradeWarning\":null");
        // 注解只作用于 upgradeWarning：其余可空字段在 NON_NULL 下仍被省略
        assertThat(json).doesNotContain("\"schemaVersion\"");
        assertThat(json).doesNotContain("\"gatewayState\"");
        assertThat(json).doesNotContain("\"sourceVisibilityReady\"");
        assertThat(json).doesNotContain("\"lastSyncRun\"");
    }

    @Test
    @DisplayName("NON_NULL 运行时（模拟真机）：有告警时键与原文仍在")
    void warningSurvivesNonNullMapper() throws Exception {
        var view = assembled(endpoint(Optional.of(WARNING)));

        assertThat(RUNTIME_JSON.writeValueAsString(view))
            .contains("\"upgradeWarning\":\"" + WARNING + "\"");
    }

    @Test
    @DisplayName("源码断言：status() 调用 statusView(...)，全文件只有组装方法构造 StatusView")
    void statusDelegatesToAssemblyMethod() throws IOException {
        String source = Files.readString(ENDPOINT_SOURCE);

        String statusBody = methodBody(source,
            "private Mono<ServerResponse> status(ServerRequest request)",
            "StatusView statusView(PublicSettings settings");
        assertThat(statusBody).contains("statusView(");
        assertThat(statusBody).doesNotContain("new StatusView(");

        String assemblyBody = methodBody(source,
            "StatusView statusView(PublicSettings settings",
            "private Mono<ServerResponse> updateSettings(ServerRequest request)");
        assertThat(assemblyBody).contains("upgradeWarning()");
        assertThat(assemblyBody).doesNotContain("String upgradeWarning");

        assertThat(countOccurrences(source, "new StatusView(")).isEqualTo(1);
    }

    private static String methodBody(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        assertThat(start).as("找不到方法起始标记：%s", startMarker).isGreaterThanOrEqualTo(0);
        int end = source.indexOf(endMarker, start + startMarker.length());
        assertThat(end).as("找不到方法结束标记：%s", endMarker).isGreaterThan(start);
        return source.substring(start, end);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }
}
