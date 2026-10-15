package xyz.tuchuan.yuejian.sync;

import xyz.tuchuan.yuejian.weread.WereadException;

/**
 * 同步组件共用的失败判定。
 *
 * <p>§4.3-⑨：组件各自独立成功失败，单个组件失败不影响其它组件。唯一的例外是
 * <strong>配置/认证/升级</strong>这类「继续调用上游只会重复失败」的错误：由
 * {@link #fatal(Throwable)} 判定后，整轮同步跳过后续组件（记为 SKIPPED 而不是假成功）。
 */
final class SyncFailures {

    private SyncFailures() {
    }

    static boolean fatal(Throwable throwable) {
        if (!(throwable instanceof WereadException weread)) {
            return false;
        }
        return switch (weread.kind()) {
            case NOT_CONFIGURED, AUTH_REQUIRED, UPGRADE_REQUIRED -> true;
            default -> false;
        };
    }

    /** 上游异常里携带的网关状态（只有配置/认证/升级三种错误有值）。 */
    static String gatewayStateOf(Throwable throwable) {
        if (!(throwable instanceof WereadException weread)) {
            return null;
        }
        return weread.gatewayState().orElse(null);
    }
}
