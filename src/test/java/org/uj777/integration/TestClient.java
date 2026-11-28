package org.uj777.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

// A real HTTP + WebSocket client (JDK java.net.http), talking to the app exactly as a mobile client would.
class TestClient {

    record User(String phoneNumber, String username, String token) {}

    record Response(int status, JsonNode body) {}

    private final int port;
    private final ObjectMapper objectMapper;
    private final HttpClient http = HttpClient.newHttpClient();

    TestClient(int port, ObjectMapper objectMapper) {
        this.port = port;
        this.objectMapper = objectMapper;
    }

    User register(String phoneNumber, String username) {
        Response r = request("POST", "/auth/register", null,
                "{\"phoneNumber\":\"" + phoneNumber + "\",\"username\":\"" + username + "\",\"password\":\"Passw0rd!it\"}");
        if (r.status() != 201) {
            throw new IllegalStateException("register failed: " + r.status() + " " + r.body());
        }
        return new User(phoneNumber, username, r.body().get("token").asText());
    }

    Response request(String method, String path, String token, String jsonBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .method(method, jsonBody == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(jsonBody));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode body = response.body().isBlank() ? null : objectMapper.readTree(response.body());
            return new Response(response.statusCode(), body);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    Response get(String path, User user) {
        return request("GET", path, user == null ? null : user.token(), null);
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    Socket connect(User user) {
        Socket socket = new Socket();
        socket.ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws/chat?token=" + user.token()), socket)
                .join();
        return socket;
    }

    // Collects every frame; waitFor consumes the first frame matching a predicate, so assertions don't depend on
    // the arrival order of unrelated frames.
    class Socket implements WebSocket.Listener, AutoCloseable {
        private final List<JsonNode> inbox = new CopyOnWriteArrayList<>();
        private final StringBuilder partial = new StringBuilder();
        private final CompletableFuture<Void> closed = new CompletableFuture<>();
        private WebSocket ws;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                try {
                    inbox.add(objectMapper.readTree(partial.toString()));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(null);
        }

        void send(ObjectNode frame) {
            ws.sendText(frame.toString(), true).join();
        }

        ObjectNode frame(String type) {
            return objectMapper.createObjectNode().put("type", type);
        }

        String chat(User to, String payload) {
            String id = UUID.randomUUID().toString();
            send(frame("CHAT").put("id", id).put("recipientPhoneNumber", to.phoneNumber()).put("payload", payload));
            return id;
        }

        JsonNode waitFor(Predicate<JsonNode> predicate, long timeoutMs) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                Iterator<JsonNode> it = inbox.iterator();
                while (it.hasNext()) {
                    JsonNode frame = it.next();
                    if (predicate.test(frame)) {
                        inbox.remove(frame);
                        return frame;
                    }
                }
                sleep(20);
            }
            return null;
        }

        JsonNode waitFor(Predicate<JsonNode> predicate) {
            return waitFor(predicate, 3000);
        }

        boolean expectNone(Predicate<JsonNode> predicate, long ms) {
            return waitFor(predicate, ms) == null;
        }

        boolean isOpen() {
            return !closed.isDone() && !ws.isOutputClosed();
        }

        @Override
        public void close() {
            if (!closed.isDone()) {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
                try {
                    closed.get(2, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // server didn't echo the close in time; the connection is being torn down regardless
                }
            }
            sleep(300); // let afterConnectionClosed finish server-side before the test continues
        }
    }

    static Predicate<JsonNode> type(String type) {
        return f -> type.equals(f.path("type").asText());
    }

    static Predicate<JsonNode> type(String type, String field, String value) {
        return f -> type.equals(f.path("type").asText()) && value.equals(f.path(field).asText(null));
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
