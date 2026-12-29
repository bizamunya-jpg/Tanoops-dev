package co.tano.tanoops.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A local stand-in for github.com and api.github.com. Each path answers with queued
 * responses (the last one repeats); every request is recorded.
 */
final class FakeGitHub implements AutoCloseable {

    record Response(int status, String body) {
    }

    record Request(String method, String path, Map<String, String> form, String authorization, String body) {
    }

    private final HttpServer server;
    private final Map<String, Deque<Response>> responses = new HashMap<>();
    final List<Request> requests = new CopyOnWriteArrayList<>();

    FakeGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    URI base() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    FakeGitHub on(String path, int status, String body) {
        responses.computeIfAbsent(path, p -> new ArrayDeque<>()).add(new Response(status, body));
        return this;
    }

    List<Request> requestsTo(String path) {
        return requests.stream().filter(r -> r.path().equals(path)).toList();
    }

    private synchronized void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Request(exchange.getRequestMethod(), path, parseForm(body),
                exchange.getRequestHeaders().getFirst("Authorization"), body));
        Deque<Response> queue = responses.get(path);
        Response response = queue == null || queue.isEmpty() ? new Response(404, "{\"message\":\"Not Found\"}")
                : queue.size() == 1 ? queue.peek() : queue.poll();
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> form = new HashMap<>();
        if (!body.isEmpty()) {
            for (String pair : body.split("&")) {
                String[] kv = pair.split("=", 2);
                form.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
            }
        }
        return form;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
