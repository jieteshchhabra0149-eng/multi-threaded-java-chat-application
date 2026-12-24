package com.chatapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ChatApplicationSmokeTest {
    private static ConfigurableApplicationContext context;
    private static String baseUrl;
    private static HttpClient client;

    @BeforeAll
    static void startServer() {
        context = SpringApplication.run(ChatApplication.class,
            "--server.port=0", "--server.address=127.0.0.1");
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        baseUrl = "http://127.0.0.1:" + port;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    @AfterAll
    static void stopServer() {
        if (context != null) {
            context.close();
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(15)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rendersChatPage() throws Exception {
        var response = get("/");
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("NexusChat"));
    }

    @Test
    void returnsDefaultRooms() throws Exception {
        var response = get("/api/rooms");
        assertEquals(200, response.statusCode());
        JsonNode rooms = new ObjectMapper().readTree(response.body());
        assertTrue(rooms.isArray());
        Set<String> ids = new HashSet<>();
        rooms.forEach(room -> ids.add(room.get("id").asText()));
        assertEquals(Set.of("general", "tech", "random", "announcements"), ids);
    }

    @Test
    void deliversBrowserStyleChatMessageToAnotherSockJsClient() throws Exception {
        var client = new WebSocketStompClient(new SockJsClient(List.of(
            new WebSocketTransport(new StandardWebSocketClient()))));
        client.setMessageConverter(new MappingJackson2MessageConverter());
        StompSession receiver = null;
        StompSession sender = null;
        var messages = new LinkedBlockingQueue<Map<?, ?>>();
        String senderName = "sender-" + UUID.randomUUID();
        String receiverName = "receiver-" + UUID.randomUUID();
        String messageId = UUID.randomUUID().toString();
        String timestamp = "2025-01-01T12:34:56.123Z";
        try {
            receiver = client.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            receiver.subscribe("/topic/room/general", new StompFrameHandler() {
                public Type getPayloadType(StompHeaders headers) { return Map.class; }
                public void handleFrame(StompHeaders headers, Object payload) {
                    messages.add((Map<?, ?>) payload);
                }
            });
            receiver.send("/app/chat.register", Map.of("username", receiverName));

            // Observing the receiver's own join establishes subscription readiness.
            awaitMessage(messages, "content", receiverName + " joined the room");

            sender = client.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            sender.send("/app/chat.register", Map.of("username", senderName));
            awaitMessage(messages, "content", senderName + " joined the room");

            // Match the browser's JSON payload, including its ISO-8601 UTC timestamp.
            sender.send("/app/chat.send", Map.of(
                "id", messageId, "content", "hello over SockJS", "sender", senderName,
                "avatar", "🙂", "color", "#00D4FF", "type", "CHAT", "room", "general",
                "timestamp", timestamp));
            Map<?, ?> received = awaitMessage(messages, "id", messageId);
            assertEquals("hello over SockJS", received.get("content"));
            assertEquals(senderName, received.get("sender"));
            assertEquals("general", received.get("room"));
            assertEquals(timestamp, received.get("timestamp"));
            JsonNode history = new ObjectMapper().readTree(get("/api/rooms/general/history").body());
            assertTrue(history.isArray());
            assertTrue(java.util.stream.StreamSupport.stream(history.spliterator(), false)
                .anyMatch(message -> messageId.equals(message.path("id").asText())
                    && timestamp.equals(message.path("timestamp").asText())));
        } finally {
            if (sender != null && sender.isConnected()) sender.disconnect();
            if (receiver != null && receiver.isConnected()) receiver.disconnect();
            client.stop();
        }
    }

    private Map<?, ?> awaitMessage(BlockingQueue<Map<?, ?>> messages, String key, String value)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            Map<?, ?> received = messages.poll(remaining, TimeUnit.NANOSECONDS);
            if (received == null) break;
            if (value.equals(received.get(key))) return received;
        }
        throw new AssertionError("Timed out waiting for " + key + "=" + value);
    }
}
