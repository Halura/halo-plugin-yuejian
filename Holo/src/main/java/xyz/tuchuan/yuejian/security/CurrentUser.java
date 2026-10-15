package xyz.tuchuan.yuejian.security;

import java.security.Principal;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 当前登录身份。
 *
 * <p>DEVELOPMENT_PLAN.md §5.2：未登录（含匿名身份）一律 401；超级管理员判定用
 * Halo 的 {@code ROLE_super-role} 权限（{@code AuthorityUtils.SUPER_ROLE_NAME="super-role"} +
 * {@code ROLE_PREFIX="ROLE_"}，已在隔离实例的 Halo 2.26.1 字节码中核实）。
 */
public final class CurrentUser {

    /** 无 ROLE_ 前缀的短名，兼容部分 Halo 版本直接给出裸角色名的情形。 */
    private static final String SUPER_ROLE_SHORT = "super-role";

    private CurrentUser() {
    }

    /** 已登录身份；匿名或未登录返回空。 */
    public static Mono<Authentication> authentication(ServerWebExchange exchange) {
        return exchange.getPrincipal()
            .filter(CurrentUser::isRealUser)
            .cast(Authentication.class);
    }

    /** 已登录用户名；未登录返回空。 */
    public static Mono<String> username(ServerWebExchange exchange) {
        return authentication(exchange).map(Principal::getName);
    }

    /** 必须有登录身份，否则 401 LOGIN_REQUIRED。 */
    public static Mono<String> requireUsername(ServerWebExchange exchange) {
        return username(exchange)
            .switchIfEmpty(Mono.error(YuejianApiException.loginRequired()));
    }

    /** 是否 Halo 超级管理员。 */
    public static Mono<Boolean> isSuperAdmin(ServerWebExchange exchange) {
        return authentication(exchange).map(CurrentUser::hasSuperRole).defaultIfEmpty(false);
    }

    static boolean hasSuperRole(Authentication authentication) {
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String value = authority.getAuthority();
            if (YuejianConstants.SUPER_ADMIN_AUTHORITY.equals(value)
                || SUPER_ROLE_SHORT.equals(value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRealUser(Principal principal) {
        return principal instanceof Authentication authentication
            && authentication.isAuthenticated()
            && !(authentication instanceof AnonymousAuthenticationToken);
    }
}
