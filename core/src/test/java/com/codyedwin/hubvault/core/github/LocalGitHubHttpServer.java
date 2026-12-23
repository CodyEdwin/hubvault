package com.codyedwin.hubvault.core.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tiny loopback HTTP server for transport-level tests of
 * {@link GitHubRestClient}. Real TLS/authorization is exercised by the
 * env-gated E2E test against api.github.com.
 */
final class LocalGitHubHttpServer implements AutoCloseable {
    interface Responder {
        Resp respond(Req req) throws IOException;
    }

    static final class Req {
        final String method;
        final String path;
        final String query;
        final Map<String, String> headers;
        final String body;

        Req(String method, String path, String query, Map<String, String> headers, String body) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.headers = Collections.unmodifiableMap(headers);
            this.body = body;
        }

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    static final class Resp {
        final int status;
        final Map<String, String> headers = new LinkedHashMap<>();
        final String body;
        final boolean dropConnection;

        Resp(int status, String body) {
            this(status, body, false);
        }

        Resp(int status, String body, boolean dropConnection) {
            this.status = status;
            this.body = body == null ? "" : body;
            this.dropConnection = dropConnection;
        }

        Resp header(String name, String value) {
            headers.put(name, value);
            return this;
        }
    }

    private final HttpServer server;
    private final List<Req> requests = new CopyOnWriteArrayList<>();
    private volatile Responder responder;

    LocalGitHubHttpServer(Responder responder) throws IOException {
        this.responder = responder;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-github-http");
            t.setDaemon(true);
            return t;
        }));
        this.server.start();
    }

    void setResponder(Responder responder) {
        this.responder = responder;
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    List<Req> requests() {
        return new ArrayList<>(requests);
    }

    int requestCount() {
        return requests.size();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getRawPath();
            String query = exchange.getRequestURI().getRawQuery();
            Map<String, String> headers = new LinkedHashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> {
                if (!v.isEmpty()) {
                    headers.put(k.toLowerCase(Locale.ROOT), v.get(0));
                }
            });
            String body = readAll(exchange.getRequestBody());
            Req req = new Req(method, path, query, headers, body);
            requests.add(req);
            Resp resp = responder.respond(req);
            if (resp.dropConnection) {
                exchange.close();
                return;
            }
            if (resp.status == 204 || resp.status == 304) {
                exchange.sendResponseHeaders(resp.status, -1);
            } else {
                byte[] bytes = resp.body.getBytes(StandardCharsets.UTF_8);
                for (Map.Entry<String, String> e : resp.headers.entrySet()) {
                    exchange.getResponseHeaders().add(e.getKey(), e.getValue());
                }
                if (!resp.headers.containsKey("Content-Type")) {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                }
                exchange.sendResponseHeaders(resp.status, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        } catch (RuntimeException e) {
            exchange.sendResponseHeaders(500, -1);
        } finally {
            exchange.close();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    static AtomicInteger requestsMatched(String prefix, List<Req> reqs) {
        AtomicInteger count = new AtomicInteger();
        for (Req r : reqs) {
            if (r.path.startsWith(prefix)) {
                count.incrementAndGet();
            }
        }
        return count;
    }
}
