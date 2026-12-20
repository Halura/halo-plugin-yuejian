package xyz.tuchuan.yuejian.endpoint;

import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.YuejianConstants;
import xyz.tuchuan.yuejian.note.HtmlExport;
import xyz.tuchuan.yuejian.note.PrivateMediaService;
import xyz.tuchuan.yuejian.note.PrivateNoteService;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.codec.multipart.Part;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiResponses;
import xyz.tuchuan.yuejian.support.Revisions;
import xyz.tuchuan.yuejian.support.Validations;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * 私人笔记主人端点（DEVELOPMENT_PLAN.md §5.3）。
 *
 * <p>O = /apis/ + OWNER_API_GROUP + /v1alpha1。路由：
 * <ul>
 *   <li>GET  O/private-notes —— 列表（page/size/q，q 仅匹配书名/标题）</li>
 *   <li>GET  O/private-notes/{entryId} —— 读取（未创建返回 exists=false 骨架）</li>
 *   <li>PUT  O/private-notes/{entryId} —— 创建/更新（expectedRevision 乐观锁）</li>
 *   <li>DELETE O/private-notes/{entryId} —— 按版本删除（If-Match）</li>
 *   <li>GET  O/private-notes/{entryId}/export —— 单篇导出（HTML 附件，no-store）</li>
 *   <li>POST O/private-notes/{entryId}/images —— 上传私有图片（multipart，仅 PNG/JPEG）</li>
 *   <li>GET  O/private-notes/{entryId}/images/{mediaId} —— 读取私有图片字节（仅主人）</li>
 * </ul>
 *
 * <p>写端点先 CSRF 后 owner（与 SyncRunsEndpoint 惯例一致）；读端点仅 owner。
 * 私人正文不出现在 URL/日志/公开 HTML——全部走带 no-store 的 JSON/文件响应。
 */
@Component
public class PrivateNoteEndpoint implements CustomEndpoint {

    private final PrivateNoteService notes;
    private final OwnerGuard ownerGuard;
    private final CsrfGuard csrfGuard;
    private final PrivateMediaService media;

    public PrivateNoteEndpoint(PrivateNoteService notes, OwnerGuard ownerGuard, CsrfGuard csrfGuard,
        PrivateMediaService media) {
        this.notes = notes;
        this.ownerGuard = ownerGuard;
        this.csrfGuard = csrfGuard;
        this.media = media;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion(YuejianConstants.OWNER_API_GROUP, YuejianConstants.API_VERSION);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
            .GET("/private-notes", this::list)
            .GET("/private-notes/{entryId}", this::get)
            .GET("/private-notes/{entryId}/export", this::export)
            .PUT("/private-notes/{entryId}", this::put)
            .DELETE("/private-notes/{entryId}", this::delete)
            .POST("/private-notes/{entryId}/images", this::uploadImage)
            .GET("/private-notes/{entryId}/images/{mediaId}", this::getImage)
            .build();
    }

    private Mono<ServerResponse> list(ServerRequest request) {
        // F05-3：读端点同样经 ApiResponses.wrap——未知条目 404 等业务异常
        // 需要结构化错误体，不能裸抛给框架变 500（与 QueryEndpoint 惯例一致）。
        return ApiResponses.wrap(request.exchange(),
            ownerGuard.requireOwner(request.exchange())
                .flatMap(owner -> {
                    int page = intParam(request, "page", 1);
                    int size = sizeParam(request);
                    String q = request.queryParam("q").orElse(null);
                    return notes.list(q, page, size)
                        .flatMap(p -> ApiResponses.okList(request.exchange(),
                            p.items(), p.page(), p.size(), p.total(), false));
                }));
    }

    private Mono<ServerResponse> get(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(),
            ownerGuard.requireOwner(request.exchange())
                .flatMap(owner -> {
                    String entryId = request.pathVariable("entryId");
                    return notes.detail(entryId)
                        .flatMap(detail -> ApiResponses.ok(request.exchange(), detail));
                }));
    }

    private Mono<ServerResponse> export(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(),
            ownerGuard.requireOwner(request.exchange())
                .flatMap(owner -> notes.export(request.pathVariable("entryId"))
                    .flatMap(file -> ServerResponse.ok()
                        .contentType(MediaType.parseMediaType("text/html;charset=utf-8"))
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                            HtmlExport.contentDisposition(file.filename()))
                        // 用户要求 ⑤：导出文件禁止 MIME 嗅探
                        .header("X-Content-Type-Options", "nosniff")
                        .cacheControl(CacheControl.noStore())
                        .bodyValue(file.content()))));
    }

    /** 上传一张私有图片：先 CSRF（multipart）、再主人、再解析文件字段。 */
    private Mono<ServerResponse> uploadImage(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(),
            csrfGuard.verifyMultipart(request.exchange())
                .then(Mono.defer(() -> ownerGuard.requireOwner(request.exchange())))
                .flatMap(owner -> {
                    String entryId = request.pathVariable("entryId");
                    return request.multipartData()
                        .onErrorMap(error -> error instanceof DecodingException
                            || error.getCause() instanceof DecodingException,
                            error -> YuejianApiException.validationFailed(
                                "上传请求不是合法的 multipart/form-data"))
                        .flatMap(parts -> {
                            if (parts.size() != 1 || parts.getFirst("file") == null
                                || parts.get("file").size() != 1) {
                                return Mono.error(YuejianApiException.validationFailed(
                                    "图片上传只接受一个名为 file 的文件字段"));
                            }
                            Part file = parts.getFirst("file");
                            return media.upload(entryId, owner, file);
                        });
                })
                .flatMap(uploaded -> ApiResponses.okStatus(request.exchange(),
                    HttpStatus.CREATED, uploaded)));
    }

    /** 读取私有图片字节：除主人外一律拿不到内容（未登录由 Halo 鉴权拦截，归属不匹配给 404）。 */
    private Mono<ServerResponse> getImage(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(),
            ownerGuard.requireOwner(request.exchange())
                .flatMap(owner -> media.read(request.pathVariable("entryId"),
                        request.pathVariable("mediaId"), owner)
                    .flatMap(file -> ServerResponse.ok()
                        .contentType(MediaType.parseMediaType(file.mimeType()))
                        .contentLength(file.bytes().length)
                        .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                        .header(HttpHeaders.PRAGMA, "no-cache")
                        .header("X-Content-Type-Options", "nosniff")
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .header("X-Frame-Options", "DENY")
                        .bodyValue(file.bytes()))));
    }

    private Mono<ServerResponse> put(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(),
            csrfGuard.verify(request.exchange())
                .then(ownerGuard.requireOwner(request.exchange()))
                .flatMap(owner -> request.bodyToMono(
                        new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {
                        })
                    .switchIfEmpty(Mono.error(YuejianApiException.validationFailed("请求体不能为空")))
                    .flatMap(body -> {
                        if (body.containsKey("owner") || body.containsKey("ownerUsername")) {
                            throw YuejianApiException.validationFailed("owner 只能由会话确定");
                        }
                        String entryId = request.pathVariable("entryId");
                        String title = parseTitle(body);
                        String bodyHtml = parseBodyHtml(body);
                        String expectedRevision = parseExpectedRevision(body);
                        return notes.save(entryId, owner, title, bodyHtml, expectedRevision);
                    })
                    .flatMap(detail -> ApiResponses.ok(request.exchange(), detail))));
    }

    private Mono<ServerResponse> delete(ServerRequest request) {
        return ApiResponses.wrap(request.exchange(),
            csrfGuard.verify(request.exchange())
                .then(ownerGuard.requireOwner(request.exchange()))
                .flatMap(owner -> {
                    String entryId = request.pathVariable("entryId");
                    // If-Match 缺失交由 Revisions/仓库判 428；旧版本 409。
                    // RFC 7232：ETag 形式为 "0"（带双引号），客户端可能原样回传——剥离可选引号。
                    String raw = request.headers().firstHeader(HttpHeaders.IF_MATCH);
                    if (raw == null) {
                        throw YuejianApiException.versionRequired("缺少 If-Match");
                    }
                    String expectedRevision = stripEntityTagQuotes(raw);
                    if (!raw.strip().equals("\"" + expectedRevision + "\"")
                        || !Revisions.isDecimal(expectedRevision)) {
                        throw YuejianApiException.validationFailed("If-Match 必须是带引号的十进制版本");
                    }
                    return notes.delete(entryId, expectedRevision)
                        .then(ServerResponse.noContent()
                            .cacheControl(CacheControl.noStore())
                            .build());
                }));
    }

    /**
     * RFC 7232 实体标签：客户端会把服务器给的 ETag 原样放回 If-Match，
     * 形如 "0"（带双引号）；这里剥离一层可选引号，仅保留内部十进制串。
     * W/ 前缀（弱校验器）不属于本 API 的语义，原样传给下游按非法 revision 拒绝。
     */
    private static String stripEntityTagQuotes(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    /** title：可空/可空白（导出时回退书名），有值则 ≤120 字符。 */
    private static String parseTitle(Map<String, Object> body) {
        Object raw = body.get("title");
        if (raw == null) {
            return "";
        }
        if (!(raw instanceof String title)) {
            throw YuejianApiException.validationFailed("title 必须是字符串");
        }
        String trimmed = title.strip();
        if (!trimmed.isEmpty()) {
            Validations.require(trimmed.codePointCount(0, trimmed.length()) <= YuejianConstants.NOTE_TITLE_MAX,
                "title 超过 Unicode 字符上限 " + YuejianConstants.NOTE_TITLE_MAX);
        }
        return trimmed;
    }

    /** markdown：必须存在（可为空串=清空正文，不删除记录）。 */
    /**
     * F05-5a：正文键改为 {@code bodyHtml}。
     *
     * <p>旧客户端仍发 {@code markdown} → 明确 400（不静默忽略、不悄悄写入）：
     * "正文已改为 HTML，请改用 bodyHtml；markdown 仅作迁移期回滚字段"。
     */
    private static String parseBodyHtml(Map<String, Object> body) {
        if (body.containsKey("markdown")) {
            throw YuejianApiException.validationFailed(
                "正文已改为 HTML：请改用 bodyHtml 提交（markdown 仅作迁移期回滚字段，接口不再接受）");
        }
        Object raw = body.get("bodyHtml");
        if (raw == null) {
            throw YuejianApiException.validationFailed("bodyHtml 不能缺失（清空正文请传空字符串）");
        }
        if (!(raw instanceof String html)) {
            throw YuejianApiException.validationFailed("bodyHtml 必须是字符串");
        }
        return html;
    }

    /**
     * expectedRevision：缺属性 → 428（§5.3）；显式 null → 创建语义；
     * 十进制字符串 → 条件更新（合法性由 Revisions/仓库校验）。
     */
    private static String parseExpectedRevision(Map<String, Object> body) {
        if (!body.containsKey("expectedRevision")) {
            throw YuejianApiException.versionRequired(
                "缺少 expectedRevision：创建传 null，更新传当前 revision 十进制字符串");
        }
        Object raw = body.get("expectedRevision");
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String revision)) {
            throw YuejianApiException.validationFailed("expectedRevision 必须是十进制字符串或 null");
        }
        try {
            Revisions.parse(revision);
        } catch (IllegalArgumentException illegal) {
            throw YuejianApiException.validationFailed("expectedRevision 必须是十进制字符串");
        }
        return revision;
    }

    private static int intParam(ServerRequest request, String name, int defaultValue) {
        String raw = request.queryParam(name).orElse("");
        if (raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw YuejianApiException.validationFailed(name + " 必须是整数");
        }
    }

    private static int sizeParam(ServerRequest request) {
        int size = intParam(request, "size", 20);
        Validations.requireRange(size, "size", 1, 100);
        return size;
    }
}
