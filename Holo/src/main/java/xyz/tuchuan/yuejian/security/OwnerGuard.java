package xyz.tuchuan.yuejian.security;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.repository.StateRepository;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 主人校验（单 Halo 主人 + 单微信读书账号）。
 *
 * <p>DEVELOPMENT_PLAN.md §5.2/§5.4：
 * <ul>
 *   <li>用户侧（O）端点：必须登录，且登录用户名等于已绑定主人；</li>
 *   <li>控制台侧（C）端点：已绑定时只有主人可用；<strong>未绑定时只允许现有超级管理员</strong>完成初始化；
 *       不接受请求里传来的 owner 参数——只认会话身份；</li>
 *   <li>未登录 401，非主人 403，且都不泄露数据是否存在。</li>
 * </ul>
 */
@Component
public class OwnerGuard {

    private final StateRepository stateRepository;

    public OwnerGuard(StateRepository stateRepository) {
        this.stateRepository = stateRepository;
    }

    /** O 端点：返回主人用户名，否则 401/403。 */
    public Mono<String> requireOwner(ServerWebExchange exchange) {
        return CurrentUser.requireUsername(exchange)
            .flatMap(username -> stateRepository.boundOwner()
                .flatMap(owner -> {
                    if (owner.equals(username)) {
                        return Mono.just(username);
                    }
                    return Mono.error(YuejianApiException.ownerRequired(
                        "当前账号不是本插件主人"));
                })
                .switchIfEmpty(Mono.error(YuejianApiException.ownerRequired(
                    "插件尚未完成初始化绑定，暂不可用"))));
    }

    /** C 端点：返回操作者用户名，否则 401/403。 */
    public Mono<String> requireConsoleAccess(ServerWebExchange exchange) {
        return CurrentUser.requireUsername(exchange)
            .flatMap(username -> stateRepository.boundOwner()
                .flatMap(owner -> {
                    if (owner.equals(username)) {
                        return Mono.just(username);
                    }
                    return Mono.error(YuejianApiException.ownerRequired(
                        "插件已绑定主人，只有主人可以访问控制台接口"));
                })
                .switchIfEmpty(Mono.defer(() -> requireSuperAdmin(exchange, username))));
    }

    private Mono<String> requireSuperAdmin(ServerWebExchange exchange, String username) {
        return CurrentUser.isSuperAdmin(exchange)
            .flatMap(isSuper -> isSuper
                ? Mono.just(username)
                : Mono.error(YuejianApiException.ownerRequired(
                    "插件尚未绑定主人，只有现有超级管理员可以完成初始化")));
    }
}
