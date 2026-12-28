package io.webhookrelay;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntUnaryOperator;

/** A tiny webhook receiver: records every request and answers with a status the test controls. */
final class TestReceiver implements AutoCloseable {

    record Received(String body, String signature, String timestamp, String webhookId, String attempt) {
    }

    final List<Received> received = new CopyOnWriteArrayList<>();
    /** Maps the 1-based request number to the HTTP status to answer with. */
    volatile IntUnaryOperator status = n -> 200;

    private final HttpServer server;

    TestReceiver() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/hook", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var h = exchange.getRequestHeaders();
            received.add(new Received(body, h.getFirst("X-Webhook-Signature"), h.getFirst("X-Webhook-Timestamp"),
                    h.getFirst("X-Webhook-Id"), h.getFirst("X-Webhook-Attempt")));
            exchange.sendResponseHeaders(status.applyAsInt(received.size()), -1);
            exchange.close();
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
