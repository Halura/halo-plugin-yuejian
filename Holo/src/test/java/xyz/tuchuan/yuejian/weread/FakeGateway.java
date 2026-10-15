package xyz.tuchuan.yuejian.weread;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 本地假微信读书网关（只用于测试）。
 *
 * <p>为什么不用生产的安全连接器连它：{@code HttpSecurityUtils.secureHttpClient()} 会拦掉回环
 * 地址，所以测试里给被测客户端换成普通 {@code WebClient}——这同时验证了"生产路径不会被
 * 指向本机"这件事（见 {@code WereadGatewayClientTest#secureClientRefusesLoopback}）。
 *
 * <p>它记录每一次请求的 method/path/头/原始 body，供断言"参数平铺、认证头、参数名"用。
 * 脚本化响应按入队顺序弹出；用完之后返回 500（避免测试静默通过）。
 */
final class FakeGateway implements AutoCloseable {

    /** 一次被记录下来的请求。 */
    record Recorded(String method, String path, String authorization, String contentType,
                    String accept, String body) {
    }

    /** 一条脚本化响应。 */
    record Scripted(int status, String body, Map<String, String> headers, Duration delay) {
    }

    private final HttpServer server;

    private final List<Recorded> recorded = Collections.synchronizedList(new ArrayList<>());

    private final Deque<Scripted> scripted = new ArrayDeque<>();

    private FakeGateway(HttpServer server) {
        this.server = server;
    }

    static FakeGateway start() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        FakeGateway gateway = new FakeGateway(server);
        server.createContext("/", gateway::handle);
        server.setExecutor(Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "fake-gateway");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        return gateway;
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/agent/gateway";
    }

    /** 入队一条 JSON 响应（200）。 */
    FakeGateway enqueueJson(String body) {
        return enqueue(200, body, Map.of(), Duration.ZERO);
    }

    /** 入队一条任意状态码响应。 */
    FakeGateway enqueue(int status, String body) {
        return enqueue(status, body, Map.of(), Duration.ZERO);
    }

    /** 入队一条带响应头的响应。 */
    FakeGateway enqueue(int status, String body, Map<String, String> headers) {
        return enqueue(status, body, headers, Duration.ZERO);
    }

    /** 入队一条延迟响应的响应（用于超时用例）。 */
    FakeGateway enqueueDelayed(int status, String body, Duration delay) {
        return enqueue(status, body, Map.of(), delay);
    }

    private FakeGateway enqueue(int status, String body, Map<String, String> headers,
        Duration delay) {
        scripted.addLast(new Scripted(status, body, Map.copyOf(headers), delay));
        return this;
    }

    /** 已记录的请求（快照）。 */
    List<Recorded> requests() {
        synchronized (recorded) {
            return List.copyOf(recorded);
        }
    }

    int requestCount() {
        return requests().size();
    }

    Recorded lastRequest() {
        List<Recorded> all = requests();
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }

    /** 解析最近一次请求的 JSON body（键顺序保留，JSON 类型不丢：数字仍是数字）。 */
    Map<String, Object> lastBody() throws IOException {
        Recorded request = lastRequest();
        if (request == null) {
            return Map.of();
        }
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var node = mapper.readTree(request.body());
        if (!node.isObject()) {
            return Map.of();
        }
        Map<String, Object> flat = new LinkedHashMap<>();
        var fields = ((com.fasterxml.jackson.databind.node.ObjectNode) node).fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            var value = entry.getValue();
            // 必须保留 JSON 类型：断言"参数发成数字还是字符串"是本测试的检查点之一，
            // 用 asText() 会把 50 变成 "50"，让协议偏差永远看不出来。
            flat.put(entry.getKey(), mapper.convertValue(value, Object.class));
        }
        return flat;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body;
        try (InputStream in = exchange.getRequestBody()) {
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        recorded.add(new Recorded(
            exchange.getRequestMethod(),
            exchange.getRequestURI().getPath(),
            exchange.getRequestHeaders().getFirst("Authorization"),
            exchange.getRequestHeaders().getFirst("Content-Type"),
            exchange.getRequestHeaders().getFirst("Accept"),
            body));

        Scripted response;
        synchronized (scripted) {
            response = scripted.pollFirst();
        }
        if (response == null) {
            response = new Scripted(500, "{\"error\":\"no scripted response\"}", Map.of(),
                Duration.ZERO);
        }
        if (!response.delay().isZero()) {
            try {
                Thread.sleep(response.delay().toMillis());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] payload = response.body() == null ? new byte[0]
            : response.body().getBytes(StandardCharsets.UTF_8);
        response.headers().forEach((name, value) ->
            exchange.getResponseHeaders().set(name, value));
        if (payload.length > 0) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(response.status(), payload.length == 0 ? -1 : payload.length);
        if (payload.length > 0) {
            exchange.getResponseBody().write(payload);
        }
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
