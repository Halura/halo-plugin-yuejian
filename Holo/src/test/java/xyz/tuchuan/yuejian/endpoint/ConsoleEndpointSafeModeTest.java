package xyz.tuchuan.yuejian.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.config.SafeMode;
import xyz.tuchuan.yuejian.security.OriginPolicy;

/**
 * T10-②：Console 状态页报出的 safeMode 语义。
 *
 * <p>只钉判定逻辑（{@link ConsoleEndpoint#effectiveSafeMode()}）；状态端点的完整 HTTP 组装
 * 依赖整个 WebFlux 请求链，留待隔离实例验收（t5）。
 */
class ConsoleEndpointSafeModeTest {

    private SafeMode safeMode(boolean enabled) {
        SafeMode safe = mock(SafeMode.class);
        when(safe.enabled()).thenReturn(enabled);
        return safe;
    }

    private OriginPolicy origin(Mono<String> result) {
        OriginPolicy policy = mock(OriginPolicy.class);
        when(policy.expectedOrigin()).thenReturn(result);
        return policy;
    }

    private ConsoleEndpoint endpoint(SafeMode safeMode, OriginPolicy origin) {
        return new ConsoleEndpoint(mock(xyz.tuchuan.yuejian.security.OwnerGuard.class),
            mock(xyz.tuchuan.yuejian.security.CsrfGuard.class),
            mock(xyz.tuchuan.yuejian.config.YuejianConfigService.class),
            mock(xyz.tuchuan.yuejian.repository.StateRepository.class),
            mock(xyz.tuchuan.yuejian.repository.SyncRunRepository.class),
            origin, mock(run.halo.app.plugin.PluginContext.class),
            mock(xyz.tuchuan.yuejian.weread.WereadCredentials.class),
            mock(xyz.tuchuan.yuejian.backup.BackupService.class), safeMode,
            mock(xyz.tuchuan.yuejian.weread.WereadGatewayClient.class));
    }

    @Test
    @DisplayName("被 -Dyuejian.safe-mode=true 强制开启时报 safeMode=true（与 Origin 是否可解析无关）")
    void forcedSafeModeIsReportedEvenWhenOriginResolves() {
        ConsoleEndpoint endpoint = endpoint(safeMode(true),
            origin(Mono.just("https://blog.example.com")));

        assertThat(endpoint.effectiveSafeMode().block()).isTrue();
    }

    @Test
    @DisplayName("未强制时沿用原语义：Origin 可解析 → false，不可解析 → true")
    void originFallbackSemanticsUnchanged() {
        assertThat(endpoint(safeMode(false), origin(Mono.just("https://blog.example.com")))
            .effectiveSafeMode().block()).isFalse();
        assertThat(endpoint(safeMode(false), origin(Mono.empty()))
            .effectiveSafeMode().block()).isTrue();
        assertThat(endpoint(safeMode(false),
            origin(Mono.error(new IllegalStateException("外部地址读不到"))))
            .effectiveSafeMode().block()).isTrue();
    }
}
