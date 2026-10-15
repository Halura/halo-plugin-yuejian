package xyz.tuchuan.yuejian.endpoint;

import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.model.YuejianPublication;
import xyz.tuchuan.yuejian.publication.PublicationService;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.Revisions;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/** 发布行为只能由已绑定主人经同源 CSRF 调用；请求不能携带任意公开文本。 */
@Component
public class PublicationOwnerEndpoint implements CustomEndpoint {
    private static final ParameterizedTypeReference<Map<String, Object>> BODY =
        new ParameterizedTypeReference<>() { };
    private final OwnerGuard ownerGuard;
    private final CsrfGuard csrfGuard;
    private final PublicationService service;

    public PublicationOwnerEndpoint(OwnerGuard ownerGuard, CsrfGuard csrfGuard,
                                    PublicationService service) {
        this.ownerGuard = ownerGuard;
        this.csrfGuard = csrfGuard;
        this.service = service;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.OWNER_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .POST("/publication-previews", this::preview)
            .POST("/publications", this::create)
            .PUT("/publications/{id}", this::update)
            .DELETE("/publications/{id}", this::withdraw)
            .GET("/publications", this::list)
            .build();
    }

    private Mono<ServerResponse> preview(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), writeAuth(request)
            .then(request.bodyToMono(BODY))
            .switchIfEmpty(Mono.error(YuejianApiException.validationFailed("请求体不能为空")))
            .flatMap(body -> service.preview(kind(body), ref(body), options(body)))
            .flatMap(result -> ApiResponses.ok(request.exchange(), result)));
    }

    private Mono<ServerResponse> create(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), writeAuth(request)
            .then(request.bodyToMono(BODY))
            .switchIfEmpty(Mono.error(YuejianApiException.validationFailed("请求体不能为空")))
            .flatMap(body -> {
                if (revision(body) != null) {
                    throw YuejianApiException.validationFailed("首次发布 expectedRevision 必须为 null");
                }
                return service.create(kind(body), ref(body), options(body), expectedHash(body));
            })
            .flatMap(result -> ApiResponses.okStatus(request.exchange(), HttpStatus.CREATED, result)));
    }

    private Mono<ServerResponse> update(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), writeAuth(request)
            .then(request.bodyToMono(BODY))
            .switchIfEmpty(Mono.error(YuejianApiException.validationFailed("请求体不能为空")))
            .flatMap(body -> {
                String rev = revision(body);
                if (rev == null) {
                    throw YuejianApiException.validationFailed("更新 expectedRevision 必须是十进制字符串");
                }
                return service.update(request.pathVariable("id"), kind(body), ref(body), options(body),
                    expectedHash(body), rev);
            })
            .flatMap(result -> ApiResponses.ok(request.exchange(), result)));
    }

    private Mono<ServerResponse> withdraw(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), writeAuth(request).then(Mono.defer(() -> {
            String tag = request.headers().firstHeader(HttpHeaders.IF_MATCH);
            if (tag == null) {
                throw YuejianApiException.versionRequired("缺少 If-Match");
            }
            if (!tag.matches("\"[0-9]+\"")) {
                throw YuejianApiException.validationFailed("If-Match 必须是带引号的十进制版本");
            }
            String revision = tag.substring(1, tag.length() - 1);
            return service.withdraw(request.pathVariable("id"), revision)
                .then(ServerResponse.noContent().cacheControl(CacheControl.noStore()).build());
        })));
    }

    private Mono<ServerResponse> list(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(), ownerGuard.requireOwner(request.exchange())
            .flatMap(owner -> {
                String kind = request.queryParam("kind").orElse(null);
                if (kind != null && !validKind(kind)) {
                    throw YuejianApiException.validationFailed("kind 不合法");
                }
                String status = request.queryParam("status").orElse(null);
                if (status != null && !status.equals(YuejianPublication.STATUS_PUBLISHED)
                    && !status.equals(YuejianPublication.STATUS_SUSPENDED)
                    && !status.equals(YuejianPublication.STATUS_WITHDRAWN)) {
                    throw YuejianApiException.validationFailed("status 不合法");
                }
                return service.ownerList(kind, status, page(request, "page", 1, 100000),
                    page(request, "size", 20, 100))
                    .flatMap(p -> ApiResponses.okList(request.exchange(), p.items(),
                        p.page(), p.size(), p.total(), false));
            }));
    }

    private Mono<String> writeAuth(ServerRequest request) {
        return csrfGuard.verify(request.exchange())
            .then(ownerGuard.requireOwner(request.exchange()));
    }

    static int page(ServerRequest request, String name, int fallback, int max) {
        String raw = request.queryParam(name).orElse(null);
        if (raw == null) {
            return fallback;
        }
        if (!raw.matches("[1-9][0-9]*") || raw.length() > 8) {
            throw YuejianApiException.validationFailed(name + " 不合法");
        }
        int value = Integer.parseInt(raw);
        if (value > max) {
            throw YuejianApiException.validationFailed(name + " 超出上限");
        }
        return value;
    }

    private static String kind(Map<String, Object> body) {
        Object raw = body.get("kind");
        if (!(raw instanceof String kind) || !validKind(kind)) {
            throw YuejianApiException.validationFailed("kind 只允许 BOOK/ANNOTATION/STATS");
        }
        return kind;
    }

    private static boolean validKind(String kind) {
        return YuejianPublication.KIND_BOOK.equals(kind)
            || YuejianPublication.KIND_ANNOTATION.equals(kind)
            || YuejianPublication.KIND_STATS.equals(kind);
    }

    private static String ref(Map<String, Object> body) {
        Object raw = body.get("sourceRef");
        if (!(raw instanceof String ref) || ref.isBlank() || ref.length() > 253) {
            throw YuejianApiException.validationFailed("sourceRef 不合法");
        }
        return ref;
    }

    private static boolean options(Map<String, Object> body) {
        Object raw = body.get("options");
        if (!(raw instanceof Map<?, ?> map)) {
            throw YuejianApiException.validationFailed("options 必须是对象");
        }
        String kind = kind(body);
        if (YuejianPublication.KIND_BOOK.equals(kind)) {
            if (map.size() > 1 || (map.size() == 1 && !map.containsKey("includeProgress"))) {
                throw YuejianApiException.validationFailed("BOOK 只允许 includeProgress");
            }
            Object progress = map.get("includeProgress");
            if (progress != null && !(progress instanceof Boolean)) {
                throw YuejianApiException.validationFailed("includeProgress 必须为 boolean");
            }
            return Boolean.TRUE.equals(progress);
        }
        if (!map.isEmpty()) {
            throw YuejianApiException.validationFailed("ANNOTATION/STATS options 必须为空对象");
        }
        return false;
    }

    private static String expectedHash(Map<String, Object> body) {
        Object raw = body.get("expectedSourceHash");
        if (!(raw instanceof String hash) || !hash.matches("[a-f0-9]{64}")) {
            throw YuejianApiException.validationFailed("expectedSourceHash 必须是 64 位小写哈希");
        }
        return hash;
    }

    private static String revision(Map<String, Object> body) {
        if (!body.containsKey("expectedRevision")) {
            throw YuejianApiException.versionRequired("缺少 expectedRevision");
        }
        Object raw = body.get("expectedRevision");
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String revision) || !Revisions.isDecimal(revision)) {
            throw YuejianApiException.validationFailed("expectedRevision 必须是十进制字符串或 null");
        }
        return revision;
    }
}
