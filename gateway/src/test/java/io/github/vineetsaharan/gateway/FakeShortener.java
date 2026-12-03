package io.github.vineetsaharan.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Stands in for the shortener: records what reached it and answers the few paths the gateway forwards. */
final class FakeShortener implements AutoCloseable {

    record Seen(String method, String path, Map<String, List<String>> headers) {

        String header(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue().get(0);
                }
            }
            return null;
        }
    }

    private final HttpServer server;
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private volatile long slowDelayMillis = 1500;

    FakeShortener() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    List<Seen> requests() {
        return new ArrayList<>(seen);
    }

    void forget() {
        seen.clear();
    }

    void slowDelay(long millis) {
        slowDelayMillis = millis;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        seen.add(new Seen(method, path, Map.copyOf(exchange.getRequestHeaders())));
        exchange.getRequestBody().readAllBytes();
        // The real shortener echoes the correlation id it was given, so the gateway sees the header from both sides.
        String correlation = exchange.getRequestHeaders().getFirst("X-Correlation-Id");
        if (correlation != null) {
            exchange.getResponseHeaders().set("X-Correlation-Id", correlation);
        }

        if (method.equals("GET") && path.equals("/abc123")) {
            exchange.getResponseHeaders().set("Location", "https://example.com/some/very/long/url");
            exchange.getResponseHeaders().set("Cache-Control", "private, max-age=0");
            respond(exchange, 302, null, "");
        } else if (method.equals("POST") && path.equals("/urls")) {
            respond(exchange, 201, "application/json", "{\"short_url\":\"http://short.ly/abc123\"}");
        } else if (method.equals("GET") && path.equals("/urls")) {
            respond(exchange, 200, "application/json", "[]");
        } else if (method.equals("DELETE") && path.equals("/urls/abc123")) {
            respond(exchange, 204, null, "");
        } else if (method.equals("GET") && path.equals("/urls/abc123/analytics")) {
            respond(exchange, 200, "application/json", "{\"total_clicks\":0}");
        } else if (method.equals("POST") && path.startsWith("/auth/")) {
            respond(exchange, 200, "application/json", "{\"access_token\":\"x\"}");
        } else if (method.equals("GET") && path.equals("/slow")) {
            try {
                Thread.sleep(slowDelayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "text/plain", "late");
        } else {
            respond(exchange, 404, "application/problem+json", "{\"status\":404}");
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (contentType != null) {
            exchange.getResponseHeaders().set("Content-Type", contentType);
        }
        exchange.sendResponseHeaders(status, status == 204 || bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0 && status != 204) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
