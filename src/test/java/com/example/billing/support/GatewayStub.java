package com.example.billing.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * HTTP stub of the payment gateway on a free local port: every route answers from its queue of scripted replies, then
 * with its default reply, and records every request it received.
 */
public final class GatewayStub implements AutoCloseable {

    public static final String CHARGE = "POST /v1/charges";
    public static final String CHARGE_STATUS = "GET /v1/charges";
    public static final String REFUND = "POST /v1/refunds";
    public static final String REFUND_STATUS = "GET /v1/refunds";

    public static final Reply CHARGE_SUCCEEDED =
            Reply.of(201, "{\"chargeId\": \"ch_1\", \"status\": \"SUCCEEDED\", \"declineCode\": null}");
    public static final Reply REFUND_SUCCEEDED = Reply.of(201, "{\"refundId\": \"re_1\", \"status\": \"SUCCEEDED\"}");

    private final HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final Map<String, Deque<Reply>> scripted = new ConcurrentHashMap<>();
    private final Map<String, Reply> defaults = new ConcurrentHashMap<>();

    private GatewayStub(HttpServer server) {
        this.server = server;
    }

    public static GatewayStub start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            GatewayStub stub = new GatewayStub(server);
            server.createContext("/", stub::handle);
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "gateway-stub");
                thread.setDaemon(true);
                return thread;
            }));
            stub.reset();
            server.start();
            return stub;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        requests.clear();
        scripted.clear();
        defaults.put(CHARGE, CHARGE_SUCCEEDED);
        defaults.put(REFUND, REFUND_SUCCEEDED);
        defaults.put(CHARGE_STATUS, Reply.of(404, ""));
        defaults.put(REFUND_STATUS, Reply.of(404, ""));
    }

    public GatewayStub script(String route, Reply... replies) {
        scripted.computeIfAbsent(route, key -> new ConcurrentLinkedDeque<>()).addAll(List.of(replies));
        return this;
    }

    public GatewayStub always(String route, Reply reply) {
        defaults.put(route, reply);
        return this;
    }

    public List<Recorded> requests(String route) {
        return requests.stream().filter(request -> request.route().equals(route)).toList();
    }

    public List<Recorded> requests() {
        return List.copyOf(requests);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Recorded(route, exchange.getRequestURI().getRawQuery(),
                Map.copyOf(exchange.getRequestHeaders()), body));
        Reply reply = Optional.ofNullable(scripted.get(route)).map(Deque::poll)
                .orElseGet(() -> defaults.getOrDefault(route, Reply.of(404, "")));
        reply.await();
        byte[] payload = reply.body().getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = exchange.getResponseBody()) {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), payload.length == 0 ? -1 : payload.length);
            out.write(payload);
        } catch (IOException ex) {
            exchange.close();
        }
    }

    /**
     * Scripted answer: status, body, an optional delay and an optional latch the answer waits for.
     */
    public record Reply(int status, String body, Duration delay, CountDownLatch release) {

        public static Reply of(int status, String body) {
            return new Reply(status, body, Duration.ZERO, null);
        }

        public Reply delayed(Duration by) {
            return new Reply(status, body, by, release);
        }

        public Reply heldUntil(CountDownLatch latch) {
            return new Reply(status, body, delay, latch);
        }

        void await() {
            try {
                if (release != null) {
                    release.await(30, TimeUnit.SECONDS);
                }
                Thread.sleep(delay);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Request as the stub received it; header names are as the JDK server normalised them.
     */
    public record Recorded(String route, String query, Map<String, List<String>> headers, String body) {

        public String header(String name) {
            return headers.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                    .map(entry -> String.join(",", entry.getValue()))
                    .findFirst()
                    .orElse(null);
        }
    }
}
