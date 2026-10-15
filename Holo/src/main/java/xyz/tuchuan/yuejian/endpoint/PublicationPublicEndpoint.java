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
import xyz.tuchuan.yuejian.publication.PublicationService;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/** 访客和普通登录用户共同只读接口；过滤必须由服务端在分页前完成。 */
@Component
public class PublicationPublicEndpoint implements CustomEndpoint {
    private final PublicationService service;

    public PublicationPublicEndpoint(PublicationService service) {
        this.service = service;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.PUBLIC_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .GET("/books", this::books)
            .GET("/books/{publicationId}", this::book)
            .GET("/books/{publicationId}/annotations", this::bookAnnotations)
            .GET("/annotations", this::annotations)
            .GET("/summaries", this::summaries)
            .build();
    }

    private Mono<ServerResponse> books(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), Mono.defer(() -> {
            String q = request.queryParam("q").orElse(null);
            if (q != null && q.codePointCount(0, q.length()) > 100) {
                throw YuejianApiException.validationFailed("q 不能超过 100 字");
            }
            String type = request.queryParam("type").orElse(null);
            if (type != null && !"BOOK".equals(type) && !"ALBUM".equals(type)) {
                throw YuejianApiException.validationFailed("type 不合法");
            }
            String status = request.queryParam("status").orElse(null);
            if (status != null && !status.equals("READING") && !status.equals("FINISHED")
                && !status.equals("NOT_STARTED") && !status.equals("UNKNOWN")) {
                throw YuejianApiException.validationFailed("status 不合法");
            }
            String sort = request.queryParam("sort").orElse("published");
            if (!sort.equals("published") && !sort.equals("title") && !sort.equals("progress")) {
                throw YuejianApiException.validationFailed("sort 不合法");
            }
            return service.publicBooks(q, status, sort,
                    PublicationOwnerEndpoint.page(request, "page", 1, 100000),
                    PublicationOwnerEndpoint.page(request, "size", 20, 100))
                .map(p -> "ALBUM".equals(type)
                    ? new PublicationService.Page<>(java.util.List.of(), p.page(), p.size(), 0)
                    : p)
                .flatMap(p -> ApiResponses.okList(request.exchange(), p.items(),
                    p.page(), p.size(), p.total(), false));
        }));
    }

    private Mono<ServerResponse> book(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), service.publicBook(request.pathVariable("publicationId"))
            .flatMap(p -> ApiResponses.ok(request.exchange(), p)));
    }

    private Mono<ServerResponse> annotations(ServerRequest request) {
        return annotationList(request, null);
    }

    private Mono<ServerResponse> bookAnnotations(ServerRequest request) {
        return annotationList(request, request.pathVariable("publicationId"));
    }

    private Mono<ServerResponse> annotationList(ServerRequest request, String parent) {
        return ApiResponses.wrap(request.exchange(), Mono.defer(() -> {
            String kind = request.queryParam("kind").orElse(null);
            if (kind != null && !kind.equals("HIGHLIGHT") && !kind.equals("THOUGHT")) {
                throw YuejianApiException.validationFailed("kind 不合法");
            }
            return service.publicAnnotations(parent, kind,
                    PublicationOwnerEndpoint.page(request, "page", 1, 100000),
                    PublicationOwnerEndpoint.page(request, "size", 20, 100))
                .flatMap(p -> ApiResponses.okList(request.exchange(), p.items(),
                    p.page(), p.size(), p.total(), false));
        }));
    }

    private Mono<ServerResponse> summaries(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), Mono.defer(() -> service.publicStats(
                PublicationOwnerEndpoint.page(request, "page", 1, 100000),
                PublicationOwnerEndpoint.page(request, "size", 20, 100))
            .flatMap(p -> ApiResponses.okList(request.exchange(), p.items(),
                p.page(), p.size(), p.total(), false))));
    }
}
