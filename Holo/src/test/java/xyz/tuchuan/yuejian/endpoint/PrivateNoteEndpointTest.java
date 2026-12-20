package xyz.tuchuan.yuejian.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.note.HtmlExport;
import xyz.tuchuan.yuejian.note.PrivateNoteService;
import xyz.tuchuan.yuejian.note.PrivateNoteService.NoteDetail;
import xyz.tuchuan.yuejian.note.PrivateNoteService.NoteListPage;
import xyz.tuchuan.yuejian.note.PrivateNoteService.NoteSummary;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.support.ApiErrorCode;
import xyz.tuchuan.yuejian.support.YuejianApiException;

/**
 * PrivateNoteEndpoint 单元测试：经真实 RouterFunction 匹配路由（pathVariable 可用），
 * 直接调用 handler，断言状态码、错误体结构与 If-Match 透传。
 */
class PrivateNoteEndpointTest {

    private static final String ENTRY_ID = "e-" + "a".repeat(64);

    private final PrivateNoteService notes = mock(PrivateNoteService.class);
    private xyz.tuchuan.yuejian.note.PrivateMediaService media;
    private MockServerWebExchange exchange;
    private RouterFunction<ServerResponse> routes;

    @BeforeEach
    void setUp() {
        OwnerGuard ownerGuard = mock(OwnerGuard.class);
        CsrfGuard csrfGuard = mock(CsrfGuard.class);
        when(ownerGuard.requireOwner(any())).thenReturn(Mono.just("owner"));
        when(csrfGuard.verify(any())).thenReturn(Mono.empty());
        media = mock(xyz.tuchuan.yuejian.note.PrivateMediaService.class);
        routes = new PrivateNoteEndpoint(notes, ownerGuard, csrfGuard, media).endpoint();
        exchange = MockServerWebExchange.from(MockServerHttpRequest
            .get("/private-notes").build());
    }

    // ---------- GET /private-notes/{entryId} ----------

    @Test
    void getExistingNoteReturnsEnvelopeWithRevision() {
        when(notes.detail(ENTRY_ID)).thenReturn(Mono.just(detail(true, "7")));

        ServerResponse response = invoke("GET", "/private-notes/" + ENTRY_ID, null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(body()).contains("\"exists\":true").contains("\"revision\":\"7\"")
            .contains("\"title\":\"标题\"");
    }

    @Test
    void getUnknownEntryReturns404StructuredError() {
        when(notes.detail(ENTRY_ID)).thenReturn(Mono.error(
            new YuejianApiException(ApiErrorCode.NOT_FOUND, "条目不存在")));

        ServerResponse response = invoke("GET", "/private-notes/" + ENTRY_ID, null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body()).contains("NOT_FOUND").contains("条目不存在");
    }

    @Test
    void getUncreatedNoteReturnsSkeletonNot404() {
        when(notes.detail(ENTRY_ID)).thenReturn(Mono.just(detail(false, null)));

        ServerResponse response = invoke("GET", "/private-notes/" + ENTRY_ID, null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(body()).contains("\"exists\":false").contains("\"revision\":null");
    }

    // ---------- PUT /private-notes/{entryId} ----------

    @Test
    void putForwardsParsedFieldsAndGuards() {
        when(notes.save(ENTRY_ID, "owner", "新标题", "新正文", "3"))
            .thenReturn(Mono.just(detail(true, "4")));

        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID,
            Map.of("title", "新标题", "bodyHtml", "新正文", "expectedRevision", "3"), null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        verify(notes).save(ENTRY_ID, "owner", "新标题", "新正文", "3");
    }

    @Test
    @DisplayName("F05-5a：旧客户端发 markdown → 400 VALIDATION_FAILED（明确文案，不静默忽略）")
    void putRejectsLegacyMarkdownKey() {
        Map<String, Object> legacy = new HashMap<>();
        legacy.put("title", "t");
        legacy.put("markdown", "旧正文");
        legacy.put("expectedRevision", "1");

        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID, legacy, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body()).contains("VALIDATION_FAILED").contains("bodyHtml");
        verify(notes, never()).save(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("F05-5a：读取详情返回 bodyHtml/bodyFormat，不返回 markdown 与 legacyMarkdown")
    void getDetailReturnsBodyHtmlOnly() {
        when(notes.detail(ENTRY_ID)).thenReturn(Mono.just(detail(true, "2")));

        ServerResponse response = invoke("GET", "/private-notes/" + ENTRY_ID, null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        String json = body();
        assertThat(json).contains("\"bodyHtml\"", "\"bodyFormat\"", "\"HTML\"");
        assertThat(json).doesNotContain("\"markdown\"", "\"legacyMarkdown\"");
    }

    @Test
    void putMissingExpectedRevisionPropertyReturns428() {
        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID,
            Map.of("title", "t", "bodyHtml", "m"), null);

        assertThat(response.statusCode())
            .isEqualTo(HttpStatus.valueOf(ApiErrorCode.VERSION_REQUIRED.status()));
        assertThat(body()).contains("VERSION_REQUIRED");
        verify(notes, never()).save(any(), any(), any(), any(), any());
    }

    @Test
    void putNullExpectedRevisionMeansCreate() {
        when(notes.save(ENTRY_ID, "owner", "t", "m", null))
            .thenReturn(Mono.just(detail(true, "1")));

        Map<String, Object> bodyMap = new HashMap<>();
        bodyMap.put("title", "t");
        bodyMap.put("bodyHtml", "m");
        bodyMap.put("expectedRevision", null);
        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID, bodyMap, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        verify(notes).save(ENTRY_ID, "owner", "t", "m", null);
    }

    @Test
    void putHtmlBodyRejected400WithoutCallingService() {
        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID,
            Map.of("bodyHtml", "<script>x</script>", "expectedRevision", ""), null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(notes, never()).save(any(), any(), any(), any(), any());
    }

    @Test
    void putClientSuppliedOwnerRejectedBeforeWrite() {
        Map<String, Object> bodyMap = new HashMap<>();
        bodyMap.put("bodyHtml", "私人");
        bodyMap.put("expectedRevision", null);
        bodyMap.put("ownerUsername", "outsider");
        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID, bodyMap, null);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(notes, never()).save(any(), any(), any(), any(), any());
    }

    @Test
    void putEmptyBodyReturns400() {
        ServerResponse response = invoke("PUT", "/private-notes/" + ENTRY_ID, null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(notes, never()).save(any(), any(), any(), any(), any());
    }

    // ---------- DELETE /private-notes/{entryId} ----------

    @Test
    void deleteForwardsIfMatchAndReturns204() {
        when(notes.delete(ENTRY_ID, "5")).thenReturn(Mono.empty());

        ServerResponse response = invoke("DELETE", "/private-notes/" + ENTRY_ID, null, "\"5\"");

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(notes).delete(ENTRY_ID, "5");
    }

    @Test
    void deleteMissingIfMatchForwardsNullAndYields428() {
        when(notes.delete(ENTRY_ID, null)).thenReturn(Mono.error(
            new YuejianApiException(ApiErrorCode.VERSION_REQUIRED, "缺少 revision")));

        ServerResponse response = invoke("DELETE", "/private-notes/" + ENTRY_ID, null, null);

        assertThat(response.statusCode())
            .isEqualTo(HttpStatus.valueOf(ApiErrorCode.VERSION_REQUIRED.status()));
    }

    @Test
    void deleteStaleRevisionYields409() {
        when(notes.delete(ENTRY_ID, "4")).thenReturn(Mono.error(
            new YuejianApiException(ApiErrorCode.VERSION_CONFLICT, "数据已被其它请求更新")));

        ServerResponse response = invoke("DELETE", "/private-notes/" + ENTRY_ID, null, "\"4\"");

        assertThat(response.statusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void deleteStripsQuotedEntityTagPerRfc7232() {
        // RFC 7232：客户端把 ETag 原样放回 If-Match，形如 "5"（带双引号）；
        // 端点必须剥离引号后传给服务层（F05-5）。
        when(notes.delete(ENTRY_ID, "5")).thenReturn(Mono.empty());

        ServerResponse response = invoke("DELETE", "/private-notes/" + ENTRY_ID, null, "\"5\"");

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(notes).delete(ENTRY_ID, "5");
    }

    @Test
    void deleteStripsQuotedEntityTagWithSurroundingWhitespace() {
        when(notes.delete(ENTRY_ID, "7")).thenReturn(Mono.empty());

        ServerResponse response = invoke("DELETE", "/private-notes/" + ENTRY_ID, null, " \"7\" ");

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(notes).delete(ENTRY_ID, "7");
    }

    // ---------- GET /private-notes ----------

    @Test
    void listForwardsParamsAndReturnsOkList() {
        NoteSummary summary = new NoteSummary(ENTRY_ID, "1", "标题", "wb-1", "三体", "刘慈欣",
            Instant.parse("2026-10-09T00:00:00Z"));
        when(notes.list("三体", 2, 10))
            .thenReturn(Mono.just(new NoteListPage(List.of(summary), 2, 10, 1)));

        // MockServerHttpRequest 不解码百分号编码（生产由 Netty 解码），直接传原始中文
        ServerResponse response = invokeQuery(
            "/private-notes?q=三体&page=2&size=10");

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(body()).contains("\"page\":2").contains("\"size\":10").contains("\"total\":1");
    }

    // ---------- GET /private-notes/{entryId}/export ----------

    @Test
    void exportReturnsHtmlAttachmentWithNoStore() {
        when(notes.export(ENTRY_ID)).thenReturn(Mono.just(
            new HtmlExport.ExportFile("<html>正文</html>", "note-" + ENTRY_ID + ".html")));

        ServerResponse response = invoke("GET", "/private-notes/" + ENTRY_ID + "/export", null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.headers().getContentType().toString())
            .describedAs("F05-5a：导出为 text/html;charset=utf-8").contains("text/html")
            .contains("charset=utf-8");
        assertThat(response.headers().getFirst("Content-Disposition"))
            .contains("attachment").contains(".html");
        assertThat(response.headers().getFirst("X-Content-Type-Options"))
            .describedAs("用户要求 ⑤：导出必须禁 MIME 嗅探").isEqualTo("nosniff");
        assertThat(response.headers().getCacheControl()).contains("no-store");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("正文");
    }

    @Test
    void exportUnknownEntryReturns404Structured() {
        when(notes.export(ENTRY_ID)).thenReturn(Mono.error(
            new YuejianApiException(ApiErrorCode.NOT_FOUND, "条目不存在")));

        ServerResponse response = invoke("GET", "/private-notes/" + ENTRY_ID + "/export", null, null);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body()).contains("NOT_FOUND");
    }

    // ---------- helpers ----------

    /**
     * 经 RouterFunction 路由后调用 handler。body 经 JacksonJsonEncoder 产出 JSON 字节。
     */
    private ServerResponse invoke(String method, String pathWithinApp,
                                  Map<String, Object> jsonBody, String ifMatch) {
        // 测试直接用相对路径：RouterFunction 按 pathWithinApplication 匹配，
        // 生产环境由 Halo 把 CustomEndpoint 挂到 /apis/{group}/{version} 前缀下。
        String fullPath = pathWithinApp;
        MockServerHttpRequest request;
        if ("PUT".equals(method)) {
            MockServerHttpRequest.BodyBuilder put = MockServerHttpRequest.put(fullPath)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON);
            if (ifMatch != null) {
                put.header("If-Match", ifMatch);
            }
            if (jsonBody != null) {
                // Jackson 3（tools.jackson）与主工程 ConsoleEndpoint 同源序列化。
                // 注意：body(String) 直接返回 MockServerHttpRequest（终结方法，不可再 build()）。
                String json = tools.jackson.databind.json.JsonMapper.builder().build()
                    .writeValueAsString(jsonBody);
                request = put.body(json);
            } else {
                request = put.build();
            }
        } else {
            MockServerHttpRequest.BaseBuilder<?> get = "DELETE".equals(method)
                ? MockServerHttpRequest.delete(fullPath)
                : MockServerHttpRequest.get(fullPath);
            if (ifMatch != null) {
                get.header("If-Match", ifMatch);
            }
            request = get.build();
        }
        exchange = MockServerWebExchange.from(request);

        ServerRequest serverRequest = ServerRequest.create(exchange,
            List.of(new org.springframework.http.codec.DecoderHttpMessageReader<>(
                new JacksonJsonDecoder())));
        var matched = routes.route(serverRequest).block();
        assertThat(matched).as("路由应匹配: %s %s", method, pathWithinApp).isNotNull();
        return writeResponse(matched.handle(serverRequest).block());
    }

    @Test
    void uploadImageRequiresMultipartCsrfBeforeOwnerAndParsing() {
        var guard = mock(CsrfGuard.class);
        var owner = mock(OwnerGuard.class);
        when(guard.verifyMultipart(any())).thenReturn(Mono.error(YuejianApiException.csrfRejected("缺少 token")));
        var isolated = new PrivateNoteEndpoint(notes, owner, guard, media).endpoint();
        var ex = MockServerWebExchange.from(MockServerHttpRequest
            .post("/private-notes/" + ENTRY_ID + "/images")
            .contentType(org.springframework.http.MediaType.MULTIPART_FORM_DATA).build());
        ServerRequest serverRequest = ServerRequest.create(ex, List.of());
        var matched = isolated.route(serverRequest).block();
        assertThat(matched).as("POST 图片上传路由应匹配").isNotNull();
        ServerResponse response = writeResponse(matched.handle(serverRequest).block(), ex);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(ex.getResponse().getBodyAsString().block()).contains("CSRF_REJECTED").contains("缺少 token");
        verify(media, never()).upload(any(), any(), any());
        verify(owner, never()).requireOwner(any());
    }

    private ServerRequest uploadRequest(String raw) {
        var req = org.springframework.mock.http.server.reactive.MockServerHttpRequest
            .post("/private-notes/" + ENTRY_ID + "/images")
            .contentType(new org.springframework.http.MediaType("multipart", "form-data",
                java.util.Map.of("boundary", "boundary123")))
            .body(raw);
        exchange = MockServerWebExchange.from(req);
        var reader = new org.springframework.http.codec.multipart.DefaultPartHttpMessageReader();
        var multipart = new org.springframework.http.codec.multipart.MultipartHttpMessageReader(reader);
        return ServerRequest.create(exchange, List.of(multipart));
    }

    private static String partBody(String disposition, String mime, String content) {
        return "--boundary123\r\nContent-Disposition: form-data; " + disposition + "\r\n"
            + "Content-Type: " + mime + "\r\n\r\n" + content + "\r\n";
    }

    @Test
    void uploadImageReturns201EnvelopeAndRejectsBadParts() {
        var csrf = mock(CsrfGuard.class);
        var owner = mock(OwnerGuard.class);
        when(csrf.verifyMultipart(any())).thenReturn(Mono.empty());
        when(owner.requireOwner(any())).thenReturn(Mono.just("owner"));
        var isolated = new PrivateNoteEndpoint(notes, owner, csrf, media).endpoint();
        when(media.upload(any(), any(), any())).thenAnswer(invocation -> Mono.just(
            new xyz.tuchuan.yuejian.note.PrivateMediaService.UploadedImage(
                "med_" + "b".repeat(32), ENTRY_ID, 68L, "image/png", 3, 2,
                "/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/private-notes/" + ENTRY_ID + "/images/med_" + "b".repeat(32),
                Instant.parse("2026-10-09T00:00:00Z"))));

        ServerRequest request = uploadRequest(partBody("name=\"file\"; filename=\"a.png\"", "image/png", "PNGDATA")
            + "--boundary123--\r\n");
        var r = isolated.route(request).block();
        assertThat(r).isNotNull();
        ServerResponse response = writeResponse(r.handle(request).block());
        assertThat(response.statusCode()).isEqualTo(HttpStatus.CREATED);
        String json = body();
        assertThat(json).contains("med_" + "b".repeat(32)).contains("image/png").contains("\"width\":3")
            .doesNotContain("storageKey").doesNotContain("ownerUsername").doesNotContain("owner").contains("\"meta\"");
        var captor = org.mockito.ArgumentCaptor.forClass(org.springframework.http.codec.multipart.Part.class);
        verify(media).upload(org.mockito.ArgumentMatchers.eq(ENTRY_ID), org.mockito.ArgumentMatchers.eq("owner"), captor.capture());
        assertThat(captor.getValue().name()).isEqualTo("file");
        assertThat(captor.getValue().headers().getContentType()).isEqualTo(org.springframework.http.MediaType.IMAGE_PNG);
        // 上传结果带上真实内容，已交给服务解析
        var buffers = org.springframework.core.io.buffer.DataBufferUtils.join(captor.getValue().content()).block();
        byte[] bytes = new byte[buffers.readableByteCount()];
        buffers.read(bytes);
        org.springframework.core.io.buffer.DataBufferUtils.release(buffers);
        assertThat(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("PNGDATA");

        // 未知字段 / 重复文件字段 / 缺文件字段 -> 400，不调用媒体服务
        for (String raw : List.of(
            partBody("name=\"avatar\"; filename=\"a.png\"", "image/png", "x") + "--boundary123--\r\n",
            partBody("name=\"file\"; filename=\"a.png\"", "image/png", "x")
                + partBody("name=\"file\"; filename=\"b.png\"", "image/png", "y") + "--boundary123--\r\n",
            "--boundary123--\r\n")) {
            ServerRequest badReq = uploadRequest(raw);
            ServerResponse bad = writeResponse(isolated.route(badReq).block().handle(badReq).block());
            assertThat(bad.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(body()).contains("VALIDATION_FAILED");
        }
        verify(media, org.mockito.Mockito.times(1)).upload(any(), any(), any());

        // 非法 multipart 语法 -> 400 而不是 500
        ServerRequest junk = uploadRequest("not a multipart body");
        ServerResponse junkResp = writeResponse(isolated.route(junk).block().handle(junk).block());
        assertThat(junkResp.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body()).contains("VALIDATION_FAILED");
    }

    @Test
    void getImageReturnsPrivateBytesWithStrictSecurityHeaders() {
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        String mediaId = "med_" + "b".repeat(32);
        when(media.read(ENTRY_ID, mediaId, "owner")).thenReturn(Mono.just(
            new xyz.tuchuan.yuejian.note.PrivateMediaService.MediaFile(png, "image/png")));
        exchange = MockServerWebExchange.from(MockServerHttpRequest
            .get("/private-notes/" + ENTRY_ID + "/images/" + mediaId).build());
        ServerRequest request = ServerRequest.create(exchange, List.of());
        var matched = routes.route(request).block();
        assertThat(matched).isNotNull();
        ServerResponse response = matched.handle(request).block();
        response.writeTo(exchange, new org.springframework.web.reactive.function.server.ServerResponse.Context() {
            @Override public List<org.springframework.http.codec.HttpMessageWriter<?>> messageWriters() {
                return List.of(new org.springframework.http.codec.EncoderHttpMessageWriter<>(
                    new org.springframework.core.codec.ByteArrayEncoder()));
            }
            @Override public List<org.springframework.web.reactive.result.view.ViewResolver> viewResolvers() {
                return List.of();
            }
        }).block();
        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.headers().getContentType()).isEqualTo(org.springframework.http.MediaType.IMAGE_PNG);
        assertThat(response.headers().getContentLength()).isEqualTo(png.length);
        var headers = exchange.getResponse().getHeaders();
        assertThat(headers.getCacheControl()).contains("private").contains("no-store");
        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(headers.getFirst("Content-Security-Policy")).isEqualTo("default-src 'none'; sandbox");
        assertThat(headers.getFirst("X-Frame-Options")).isEqualTo("DENY");
        assertThat(headers.getFirst("Pragma")).isEqualTo("no-cache");
        var written = org.springframework.core.io.buffer.DataBufferUtils.join(exchange.getResponse().getBody()).block();
        byte[] received = new byte[written.readableByteCount()];
        written.read(received);
        org.springframework.core.io.buffer.DataBufferUtils.release(written);
        assertThat(received).containsExactly(png);

        when(media.read(ENTRY_ID, mediaId, "owner")).thenReturn(Mono.error(YuejianApiException.notFound("图片不存在")));
        exchange = MockServerWebExchange.from(MockServerHttpRequest
            .get("/private-notes/" + ENTRY_ID + "/images/" + mediaId).build());
        ServerRequest missingReq = ServerRequest.create(exchange, List.of());
        ServerResponse notFound = writeResponse(routes.route(missingReq).block().handle(missingReq).block());
        assertThat(notFound.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body()).contains("NOT_FOUND").contains("图片不存在");
    }

    private ServerResponse invokeQuery(String pathWithQuery) {
        exchange = MockServerWebExchange.from(MockServerHttpRequest.get(pathWithQuery).build());
        ServerRequest request = ServerRequest.create(exchange, List.of());
        var matched = routes.route(request).block();
        assertThat(matched).as("路由应匹配: %s", pathWithQuery).isNotNull();
        return writeResponse(matched.handle(request).block());
    }

    /** ServerResponse 只声明体不落盘；显式 writeTo 使 MockServerHttpResponse 可读。 */
    private ServerResponse writeResponse(ServerResponse response) {
        return writeResponse(response, exchange);
    }

    private ServerResponse writeResponse(ServerResponse response, MockServerWebExchange target) {
        if (response != null) {
            response.writeTo(target,
                new org.springframework.web.reactive.function.server.ServerResponse.Context() {
                    @Override
                    public List<org.springframework.http.codec.HttpMessageWriter<?>> messageWriters() {
                        return List.of(new org.springframework.http.codec.EncoderHttpMessageWriter<>(
                            new JacksonJsonEncoder()),
                            new org.springframework.http.codec.EncoderHttpMessageWriter<>(
                                org.springframework.core.codec.CharSequenceEncoder.allMimeTypes()),
                            new org.springframework.http.codec.EncoderHttpMessageWriter<>(
                                new org.springframework.core.codec.ByteArrayEncoder()));
                    }

                    @Override
                    public List<org.springframework.web.reactive.result.view.ViewResolver> viewResolvers() {
                        return List.of();
                    }
                }).block();
        }
        return response;
    }

    /** 读取 Mock 响应体（bodyValue 与 JSON writer 都会写入 MockServerHttpResponse）。 */
    private String body() {
        String cached = exchange.getResponse().getBodyAsString().block();
        return cached == null ? "" : cached;
    }

    private static NoteDetail detail(boolean exists, String revision) {
        return new NoteDetail(ENTRY_ID, exists, revision, "标题", "正文", "HTML",
            exists ? Instant.parse("2026-10-09T00:00:00Z") : null);
    }
}
