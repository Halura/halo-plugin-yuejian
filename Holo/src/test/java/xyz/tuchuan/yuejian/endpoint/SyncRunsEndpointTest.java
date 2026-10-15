package xyz.tuchuan.yuejian.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.DecoderHttpMessageReader;
import org.springframework.http.codec.EncoderHttpMessageWriter;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import xyz.tuchuan.yuejian.model.YuejianSyncRun;
import xyz.tuchuan.yuejian.security.CsrfGuard;
import xyz.tuchuan.yuejian.security.OwnerGuard;
import xyz.tuchuan.yuejian.sync.SyncRunService;

/**
 * SyncRunsEndpoint 单元测试（Q6）：经真实 RouterFunction 匹配 {@code POST /sync-runs}，
 * 断言 {@code kind=LIBRARY} 携带 {@code entryId}/{@code components} 时**忽略但不报错**
 * （与 {@code docs/openapi.yaml} 冻结契约一致），同时留下可定位的 WARN 告警。
 */
class SyncRunsEndpointTest {

    private static final String ENTRY_ID = "e-" + "a".repeat(64);

    private final SyncRunService syncRuns = mock(SyncRunService.class);
    private MockServerWebExchange exchange;
    private RouterFunction<ServerResponse> routes;
    private ch.qos.logback.classic.Logger endpointLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        OwnerGuard ownerGuard = mock(OwnerGuard.class);
        CsrfGuard csrfGuard = mock(CsrfGuard.class);
        when(ownerGuard.requireOwner(any())).thenReturn(Mono.just("owner"));
        when(csrfGuard.verify(any())).thenReturn(Mono.empty());
        when(syncRuns.start(any()))
            .thenReturn(Mono.just(new SyncRunService.Handle("run-1", true)));
        routes = new SyncRunsEndpoint(ownerGuard, csrfGuard, syncRuns).endpoint();
        appender = new ListAppender<>();
        appender.start();
        endpointLogger =
            (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(SyncRunsEndpoint.class);
        endpointLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        endpointLogger.detachAppender(appender);
    }

    @Test
    @DisplayName("Q6：LIBRARY 带 entryId+components → 202 不报错，但记 WARN 且字段确被忽略")
    void libraryIgnoresEntryIdAndComponentsAndWarns() {
        ServerResponse response = post(Map.of("kind", "LIBRARY", "entryId", ENTRY_ID,
            "components", List.of("PROGRESS")));

        assertThat(response.statusCode()).as("契约：不报错").isEqualTo(HttpStatus.ACCEPTED);
        assertThat(warnMessages()).hasSize(1);
        assertThat(warnMessages().get(0)).contains("kind=LIBRARY")
            .contains("entryId").contains("components").contains("已忽略");

        SyncRunService.Request request = capturedRequest();
        assertThat(request.kind()).isEqualTo(YuejianSyncRun.RUN_KIND_LIBRARY);
        assertThat(request.entryId()).as("LIBRARY 不消费 entryId").isNull();
        assertThat(request.components()).as("LIBRARY 不消费 components").isNull();
    }

    @Test
    @DisplayName("Q6：LIBRARY 只带 entryId → 告警只点出 entryId")
    void libraryWithOnlyEntryIdWarnsForThatFieldOnly() {
        ServerResponse response = post(Map.of("kind", "LIBRARY", "entryId", ENTRY_ID));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(warnMessages()).hasSize(1);
        assertThat(warnMessages().get(0)).contains("entryId").doesNotContain("components");
        assertThat(capturedRequest().entryId()).isNull();
    }

    @Test
    @DisplayName("Q6 对照：LIBRARY 不带这两字段 → 无告警（告警是有条件的）")
    void libraryWithoutExtraFieldsDoesNotWarn() {
        ServerResponse response = post(Map.of("kind", "LIBRARY"));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(warnMessages()).isEmpty();
        assertThat(capturedRequest().kind()).isEqualTo(YuejianSyncRun.RUN_KIND_LIBRARY);
    }

    @Test
    @DisplayName("Q6 对照：显式传 null 视为未传 → 无告警")
    void libraryWithExplicitNullsDoesNotWarn() {
        Map<String, Object> body = new HashMap<>();
        body.put("kind", "LIBRARY");
        body.put("entryId", null);
        body.put("components", null);

        ServerResponse response = post(body);

        assertThat(response.statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(warnMessages()).isEmpty();
    }

    @Test
    @DisplayName("回归：kind=BOOK 仍原样透传 entryId/components，且无告警")
    void bookRequestForwardsFieldsWithoutWarn() {
        ServerResponse response = post(Map.of("kind", "BOOK", "entryId", ENTRY_ID,
            "components", List.of("PROGRESS", "DETAIL")));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(warnMessages()).isEmpty();

        SyncRunService.Request request = capturedRequest();
        assertThat(request.kind()).isEqualTo(YuejianSyncRun.RUN_KIND_BOOK);
        assertThat(request.entryId()).isEqualTo(ENTRY_ID);
        assertThat(request.components()).containsExactly("PROGRESS", "DETAIL");
    }

    @Test
    @DisplayName("回归：kind=BOOK 缺 components 仍 400（告警不改变既有校验）")
    void bookRequestWithoutComponentsStillRejected() {
        ServerResponse response = post(Map.of("kind", "BOOK", "entryId", ENTRY_ID));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body()).contains("components");
        assertThat(warnMessages()).isEmpty();
    }

    // ---------- helpers ----------

    private SyncRunService.Request capturedRequest() {
        ArgumentCaptor<SyncRunService.Request> captor =
            ArgumentCaptor.forClass(SyncRunService.Request.class);
        verify(syncRuns).start(captor.capture());
        return captor.getValue();
    }

    private List<String> warnMessages() {
        return appender.list.stream()
            .filter(event -> event.getLevel() == Level.WARN)
            .map(ILoggingEvent::getFormattedMessage)
            .toList();
    }

    /** 经 RouterFunction 路由后调用 handler；body 经 JacksonJsonEncoder 产出 JSON 字节。 */
    private ServerResponse post(Map<String, Object> jsonBody) {
        String json = tools.jackson.databind.json.JsonMapper.builder().build()
            .writeValueAsString(jsonBody);
        exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/sync-runs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(json));

        ServerRequest serverRequest = ServerRequest.create(exchange,
            List.of(new DecoderHttpMessageReader<>(new JacksonJsonDecoder())));
        var matched = routes.route(serverRequest).block();
        assertThat(matched).as("路由应匹配: POST /sync-runs").isNotNull();
        return writeResponse(matched.handle(serverRequest).block());
    }

    /** ServerResponse 只声明体不落盘；显式 writeTo 使 MockServerHttpResponse 可读。 */
    private ServerResponse writeResponse(ServerResponse response) {
        if (response != null) {
            response.writeTo(exchange,
                new org.springframework.web.reactive.function.server.ServerResponse.Context() {
                    @Override
                    public List<org.springframework.http.codec.HttpMessageWriter<?>> messageWriters() {
                        return List.of(new EncoderHttpMessageWriter<>(new JacksonJsonEncoder()),
                            new EncoderHttpMessageWriter<>(
                                org.springframework.core.codec.CharSequenceEncoder.allMimeTypes()));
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
}
