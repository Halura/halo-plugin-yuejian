package xyz.tuchuan.yuejian.endpoint;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.HandlerFunction;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

/**
 * 阅读栏目**页面路由**（Branch B08 / T09）。
 *
 * <p>它只做一件事：把 {@code GET /reading} 渲染到插件模板
 * {@code src/main/resources/templates/yuejian.html}（B06/T08 交付）。
 * 本类<b>不含任何业务数据</b>、不读凭据、不区分主人/访客——身份能力切换在客户端
 * 会话探测后完成（见模板文件头的设计约束第 3 条）。
 *
 * <h2>为什么是「实现 {@code RouterFunction<ServerResponse>} 的 Bean」</h2>
 * 依据 Halo 2.26.1 自带实现的实测（jar 内类，非推测）：
 * <ul>
 *   <li>{@code run.halo.app.plugin.DefaultPluginApplicationContextFactory$PluginRouterFunctionManager}
 *       在插件上下文 {@code ContextRefreshedEvent} 时按
 *       {@code ResolvableType.forClassWithGenerics(RouterFunction.class, ServerResponse.class)}
 *       取出<b>全部</b> {@code RouterFunction<ServerResponse>} Bean，交给
 *       {@code PluginRouterFunctionRegistry#register(...)}；</li>
 *   <li>{@code run.halo.app.plugin.DefaultPluginRouterFunctionRegistry} 实现
 *       {@code RouterFunction<ServerResponse>}，把这些路由函数直接挂进全局路由
 *       （请求先包成 {@code SecureServerRequest}）。</li>
 * </ul>
 * 因此插件里一个 {@code RouterFunction<ServerResponse>} Bean 就能注册**顶层**路径；
 * 既有 {@code CustomEndpoint} 那套负责的是 {@code /apis/<group>/<version>} 业务 API，与本类无关。
 *
 * <h2>为什么视图名是 {@code plugin:plugin-yuejian:yuejian}</h2>
 * {@code run.halo.app.theme.engine.PluginClassloaderTemplateResolver} 的模板名正则实测为
 * {@code plugin:([A-Za-z0-9\-.]+):(.+)}=「plugin:插件名:模板名」，按插件类加载器解析
 * {@code templates/<模板名>.html}；插件名取 {@code plugin.yaml} 的 {@code metadata.name}。
 *
 * <h2>路径边界（硬约束）</h2>
 * 只精确匹配 {@code /reading}，<b>不</b>匹配 {@code /reading/**}：后者已由
 * {@code src/main/resources/extensions/reading-assets.yaml} 的 ReverseProxy 映射到 JAR 内
 * {@code static/reading}（前台阅读前端资源），本类不得覆盖或改写该映射。
 */
@Component
public class ReadingPageEndpoint implements RouterFunction<ServerResponse> {

    /** 插件模板视图名（plugin:插件名:模板名）。 */
    private static final String READING_VIEW = "plugin:plugin-yuejian:yuejian";

    /** 页面路由表：只有一条精确匹配的 GET /reading。 */
    private final RouterFunction<ServerResponse> routes = RouterFunctions.route()
        .GET("/reading", this::renderReadingPage)
        .build();

    @Override
    public Mono<HandlerFunction<ServerResponse>> route(ServerRequest request) {
        return routes.route(request);
    }

    private Mono<ServerResponse> renderReadingPage(ServerRequest request) {
        // HTML 与业务 JSON 一样 no-store（docs/openapi.yaml 的 headers/NoStore 口径），
        // 避免代理/浏览器缓存住一个可能随会话变化身份判定的页面壳。
        return ServerResponse.ok()
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .render(READING_VIEW);
    }
}
