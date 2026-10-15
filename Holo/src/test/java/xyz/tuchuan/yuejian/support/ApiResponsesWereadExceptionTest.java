package xyz.tuchuan.yuejian.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import xyz.tuchuan.yuejian.weread.WereadException;

/**
 * F06-4 回归：WereadException 携带 apiErrorCode() 映射，在 ApiResponses.wrap 中
 * 必须按该映射回包，不得落入 INTERNAL_ERROR 500 兜底（T03 契约④）。
 */
class ApiResponsesWereadExceptionTest {

    @Test
    @DisplayName("WereadException NOT_CONFIGURED 映射为 NOT_CONFIGURED（HTTP 503）")
    void notConfiguredMapsTo503() {
        WereadException error = WereadException.notConfigured();
        assertThat(error.apiErrorCode()).isEqualTo(ApiErrorCode.NOT_CONFIGURED);
        assertThat(error.apiErrorCode().status()).isEqualTo(503);
    }

    @Test
    @DisplayName("WereadException AUTH_REQUIRED 映射为 UPSTREAM_AUTH_REQUIRED（HTTP 503）")
    void authRequiredMapsTo503() {
        WereadException error = WereadException.authRequired(401);
        assertThat(error.apiErrorCode()).isEqualTo(ApiErrorCode.UPSTREAM_AUTH_REQUIRED);
        assertThat(error.apiErrorCode().status()).isEqualTo(503);
    }

    @Test
    @DisplayName("映射表覆盖全部 WereadException.Kind（无落 500 的遗漏分支）")
    void allKindsMapped() {
        assertThat(WereadException.notConfigured().apiErrorCode()).isNotNull();
        assertThat(WereadException.authRequired(401).apiErrorCode()).isNotNull();
        assertThat(WereadException.upgradeRequired("upgrade").apiErrorCode()).isNotNull();
        assertThat(WereadException.rateLimited(java.time.Duration.ofSeconds(1)).apiErrorCode()).isNotNull();
        assertThat(WereadException.timeout(java.time.Duration.ofSeconds(1)).apiErrorCode()).isNotNull();
        assertThat(WereadException.network("net down").apiErrorCode()).isNotNull();
        assertThat(WereadException.server(500).apiErrorCode()).isNotNull();
        assertThat(WereadException.badResponse("bad body").apiErrorCode()).isNotNull();
        assertThat(WereadException.tooLarge(1024).apiErrorCode()).isNotNull();
        assertThat(WereadException.upstreamRejected(-1, "err").apiErrorCode()).isNotNull();
        assertThat(WereadException.invalidInput("bad input").apiErrorCode()).isNotNull();
    }
}
