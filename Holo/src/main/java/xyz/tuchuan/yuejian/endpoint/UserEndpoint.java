package xyz.tuchuan.yuejian.endpoint;

import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.config.YuejianConfigService;
import xyz.tuchuan.yuejian.security.CsrfTokens;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiResponses;

/**
 * 用户侧端点（分组 {@code uc.api.yuejian.tuchuan.xyz}）。
 *
 * <p>DEVELOPMENT_PLAN.md §5.3/§5.6：主人成功读取本组 session 时签发插件局部 CSRF token。
 * 所有响应 {@code Cache-Control: no-store}，身份只认会话（不接受请求里的 owner 参数）。
 */
@Component
public class UserEndpoint implements CustomEndpoint {

    private final OwnerGuard ownerGuard;
    private final YuejianConfigService configService;

    public UserEndpoint(OwnerGuard ownerGuard, YuejianConfigService configService) {
        this.ownerGuard = ownerGuard;
        this.configService = configService;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.OWNER_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .GET("/session", this::session)
            .build();
    }

    private Mono<ServerResponse> session(ServerRequest request) {
        var exchange = request.exchange();
        return ApiResponses.wrap(exchange, ownerGuard.requireOwner(exchange)
            .flatMap(username -> Mono.zip(CsrfTokens.issueOrReuse(exchange), configService.load())
                .flatMap(values -> {
                    var settings = values.getT2();
                    return ApiResponses.ok(exchange, new SessionView(username, true, values.getT1(),
                        settings.getPublicOrigin(), settings.getTimeZone(),
                        settings.getPublicEnabled()));
                })));
    }

    /** O/session 响应体（前端据此拿 token 与展示配置）。 */
    public record SessionView(String username, boolean boundOwner, String csrfToken,
                              String publicOrigin, String timeZone, Boolean publicEnabled) {
    }
}
