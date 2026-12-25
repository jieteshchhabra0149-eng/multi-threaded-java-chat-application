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

    @Test
    void duplicateRoomCreationPreservesExistingRoomAndHistory() throws Exception {
        var stompClient = new WebSocketStompClient(new SockJsClient(List.of(
            new WebSocketTransport(new StandardWebSocketClient()))));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        StompSession session = null;
        var messages = new LinkedBlockingQueue<Map<?, ?>>();
        String username = "room-replay-" + UUID.randomUUID();
        String messageId = UUID.randomUUID().toString();
        try {
            session = stompClient.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            session.subscribe("/topic/room/general", new StompFrameHandler() {
                public Type getPayloadType(StompHeaders headers) { return Map.class; }
                public void handleFrame(StompHeaders headers, Object payload) {
                    messages.add((Map<?, ?>) payload);
                }
            });
            session.send("/app/chat.register", Map.of("username", username));
            awaitMessage(messages, "content", username + " joined the room");
            session.send("/app/chat.send", Map.of(
                "id", messageId, "content", "existing history", "sender", username,
                "avatar", "🙂", "color", "#00D4FF", "type", "CHAT", "room", "general",
                "timestamp", "2025-01-01T12:34:56.123Z"));
            awaitMessage(messages, "id", messageId);

            var mapper = new ObjectMapper();
            JsonNode existing = roomById(mapper.readTree(get("/api/rooms").body()), "general");
            assertEquals("General", existing.path("name").asText());
            assertTrue(existing.path("activeUsers").asInt() >= 1);
            assertTrue(existing.path("messageCount").asInt() >= 1);

            // A replay with the same ID must not replace the room and discard its contents.
            var duplicate = client.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/rooms"))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                    "{\"id\":\"general\",\"name\":\"Duplicate name\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, duplicate.statusCode());
            JsonNode after = roomById(mapper.readTree(get("/api/rooms").body()), "general");
            JsonNode history = mapper.readTree(get("/api/rooms/general/history").body());
            assertAll("Room creation replay must preserve live room state",
                () -> assertEquals(existing.path("name").asText(), after.path("name").asText()),
                // Other disconnected sessions may still be undergoing cleanup, but ours is connected.
                () -> assertTrue(after.path("activeUsers").asInt() >= 1, "connected member was lost"),
                () -> assertEquals(existing.path("messageCount").asInt(),
                    after.path("messageCount").asInt(), "message counter was reset"),
                () -> assertTrue(java.util.stream.StreamSupport.stream(history.spliterator(), false)
                    .anyMatch(msg -> messageId.equals(msg.path("id").asText())),
                    "existing message was lost"));
        } finally {
            if (session != null && session.isConnected()) session.disconnect();
            stompClient.stop();
        }
    }

    @Test
    void sessionsWithTheSameDisplayNameKeepIndependentRoomMembership() throws Exception {
        var stompClient = new WebSocketStompClient(new SockJsClient(List.of(
            new WebSocketTransport(new StandardWebSocketClient()))));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        StompSession first = null;
        StompSession second = null;
        var generalMessages = new LinkedBlockingQueue<Map<?, ?>>();
        var techMessages = new LinkedBlockingQueue<Map<?, ?>>();
        String sharedName = "shared-display-" + UUID.randomUUID();
        try {
            first = stompClient.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            subscribe(first, "/topic/room/general", generalMessages);
            first.send("/app/chat.register", Map.of("username", sharedName));
            awaitMessage(generalMessages, "content", sharedName + " joined the room");

            subscribe(first, "/topic/room/tech", techMessages);
            first.send("/app/chat.join", Map.of("roomId", "tech"));
            awaitMessage(techMessages, "content", sharedName + " joined the room");

            second = stompClient.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            second.send("/app/chat.register", Map.of("username", sharedName));
            awaitMessage(generalMessages, "content", sharedName + " joined the room");
            second.send("/app/chat.join", Map.of("roomId", "tech"));
            awaitMessage(techMessages, "content", sharedName + " joined the room");

            // The count is by connected session, even if display names are identical.
            int bothConnected = activeRoomMembers("tech");

            second.disconnect();
            // The LEAVE event is sent after server-side membership cleanup completes.
            awaitMessage(techMessages, "content", sharedName + " left the room");
            int oneConnected = activeRoomMembers("tech");

            assertAll("Each socket must have independent membership",
                () -> assertEquals(2, bothConnected, "two sessions were collapsed into one user"),
                () -> assertEquals(1, oneConnected, "disconnect removed the surviving member"));
        } finally {
            if (second != null && second.isConnected()) second.disconnect();
            if (first != null && first.isConnected()) first.disconnect();
            stompClient.stop();
        }
    }

    @Test
    void reportsEveryConcurrentChatMessageInTheRoomApi() throws Exception {
        var stompClient = new WebSocketStompClient(new SockJsClient(List.of(
            new WebSocketTransport(new StandardWebSocketClient()))));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        var sessions = new java.util.ArrayList<StompSession>();
        var generalMessages = new LinkedBlockingQueue<Map<?, ?>>();
        var roomMessages = new LinkedBlockingQueue<Map<?, ?>>();
        String roomId = "random";
        int writers = 4;
        int perWriter = 40;
        String prefix = "burst-" + UUID.randomUUID();
        var mapper = new ObjectMapper();
        int before = roomById(mapper.readTree(get("/api/rooms").body()), roomId)
            .path("messageCount").asInt();
        try {
            for (int i = 0; i < writers; i++) {
                var session = stompClient.connectAsync(baseUrl + "/ws",
                    new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
                sessions.add(session);
                if (i == 0) {
                    subscribe(session, "/topic/room/general", generalMessages);
                    subscribe(session, "/topic/room/" + roomId, roomMessages);
                }
                String username = prefix + "-" + i;
                session.send("/app/chat.register", Map.of("username", username));
                awaitMessage(generalMessages, "content", username + " joined the room");
                session.send("/app/chat.join", Map.of("roomId", roomId));
                awaitMessage(roomMessages, "content", username + " joined the room");
            }
            try (var executor = java.util.concurrent.Executors.newFixedThreadPool(writers)) {
                var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
                for (int i = 0; i < writers; i++) {
                    int writer = i;
                    tasks.add(executor.submit(() -> {
                        for (int j = 0; j < perWriter; j++) {
                            String id = prefix + "-" + writer + "-" + j;
                            sessions.get(writer).send("/app/chat.send", Map.of(
                                "id", id, "content", "test burst", "sender", prefix + "-" + writer,
                                "avatar", "🙂", "color", "#00D4FF", "type", "CHAT", "room", roomId,
                                "timestamp", "2025-01-01T12:34:56.123Z"));
                        }
                        return null;
                    }));
                }
                for (var task : tasks) task.get(15, TimeUnit.SECONDS);
            }
            // Observe each distinct delivered event before reading the server's counter.
            Set<String> expected = new HashSet<>();
            for (int i = 0; i < writers; i++) {
                for (int j = 0; j < perWriter; j++) expected.add(prefix + "-" + i + "-" + j);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!expected.isEmpty()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                var message = roomMessages.poll(remaining, TimeUnit.NANOSECONDS);
                if (message == null) break;
                expected.remove(message.get("id"));
            }
            assertTrue(expected.isEmpty(), "Missing delivered messages: " + expected.size());
            int after = roomById(mapper.readTree(get("/api/rooms").body()), roomId)
                .path("messageCount").asInt();
            assertEquals(writers * perWriter, after - before,
                "The room API must count all delivered messages, even under concurrent traffic");

            var history = mapper.readTree(get("/api/rooms/" + roomId + "/history").body());
            assertEquals(100, history.size(), "Room history must retain exactly 100 messages");
            Set<String> historyIds = new HashSet<>();
            history.forEach(message -> {
                String id = message.path("id").asText();
                assertTrue(id.startsWith(prefix + "-"), "History retained a stale message");
                assertTrue(historyIds.add(id), "History contains a duplicate message");
            });
        } finally {
            for (var session : sessions) if (session.isConnected()) session.disconnect();
            stompClient.stop();
        }
    }

    @Test
    void joiningSocketReceivesExistingRoomHistoryWithoutLeakingToAnotherSocket() throws Exception {
        var stompClient = new WebSocketStompClient(new SockJsClient(List.of(
            new WebSocketTransport(new StandardWebSocketClient()))));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        StompSession writer = null;
        StompSession reader = null;
        var writerHistory = new LinkedBlockingQueue<List<?>>();
        var readerHistory = new LinkedBlockingQueue<List<?>>();
        var generalMessages = new LinkedBlockingQueue<Map<?, ?>>();
        var roomMessages = new LinkedBlockingQueue<Map<?, ?>>();
        String roomId = "announcements";
        String messageId = UUID.randomUUID().toString();
        String writerName = "writer-" + UUID.randomUUID();
        String readerName = "reader-" + UUID.randomUUID();
        try {
            writer = stompClient.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            subscribeHistory(writer, writerHistory);
            subscribe(writer, "/topic/room/general", generalMessages);
            subscribe(writer, "/topic/room/" + roomId, roomMessages);
            writer.send("/app/chat.register", Map.of("username", writerName));
            awaitMessage(generalMessages, "content", writerName + " joined the room");
            assertNotNull(writerHistory.poll(5, TimeUnit.SECONDS),
                "Initial anonymous registration must receive a history snapshot");
            writer.send("/app/chat.join", Map.of("roomId", roomId));
            awaitMessage(roomMessages, "content", writerName + " joined the room");
            var initiallyEmpty = writerHistory.poll(5, TimeUnit.SECONDS);
            assertNotNull(initiallyEmpty, "Writer must receive its own room history");
            assertTrue(initiallyEmpty.isEmpty(), "Fresh announcements room must start empty");
            writer.send("/app/chat.send", Map.of(
                "id", messageId, "content", "history before reader joined", "sender", writerName,
                "avatar", "🙂", "color", "#00D4FF", "type", "CHAT", "room", roomId,
                "timestamp", "2025-01-01T12:34:56.123Z"));
            awaitMessage(roomMessages, "id", messageId);
            // Confirm the message was stored before connecting the reader.
            var history = new ObjectMapper().readTree(get("/api/rooms/" + roomId + "/history").body());
            assertEquals(1, history.size());
            assertEquals(messageId, history.get(0).path("id").asText());

            reader = stompClient.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            subscribeHistory(reader, readerHistory);
            reader.send("/app/chat.register", Map.of("username", readerName));
            awaitMessage(generalMessages, "content", readerName + " joined the room");
            reader.send("/app/chat.join", Map.of("roomId", roomId));
            awaitMessage(roomMessages, "content", readerName + " joined the room");

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            List<?> delivered = null;
            while (System.nanoTime() < deadline) {
                var batch = readerHistory.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (batch == null) break;
                if (containsHistoryId(batch, messageId)) {
                    delivered = batch;
                    break;
                }
            }
            assertNotNull(delivered, "Joining anonymous socket never received its /user/queue/history");
            assertEquals(1, delivered.size());
            assertEquals("history before reader joined", ((Map<?, ?>) delivered.getFirst()).get("content"));
            // The writer already received its own snapshots before the message was sent.
            // The reader's targeted response must not reach it.
            long noLeakDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
            while (System.nanoTime() < noLeakDeadline) {
                var batch = writerHistory.poll(noLeakDeadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (batch == null) break;
                assertFalse(containsHistoryId(batch, messageId), "History response leaked to writer socket");
            }
        } finally {
            if (reader != null && reader.isConnected()) reader.disconnect();
            if (writer != null && writer.isConnected()) writer.disconnect();
            stompClient.stop();
        }
    }

    @Test
    void immediateSendThenRoomSwitchRetainsMessageInOriginalRoom() throws Exception {
        var stompClient = new WebSocketStompClient(new SockJsClient(List.of(
            new WebSocketTransport(new StandardWebSocketClient()))));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        StompSession session = null;
        var histories = new LinkedBlockingQueue<List<?>>();
        String username = "switch-" + UUID.randomUUID();
        var mapper = new ObjectMapper();
        try {
            session = stompClient.connectAsync(baseUrl + "/ws",
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
            subscribeHistory(session, histories);
            session.send("/app/chat.register", Map.of("username", username));
            assertNotNull(histories.poll(10, TimeUnit.SECONDS), "Registration history missing");

            String current = "general";
            for (int i = 0; i < 25; i++) {
                String next = current.equals("general") ? "tech" : "general";
                String id = UUID.randomUUID().toString();
                // A user may press Send then immediately select another room.
                session.send("/app/chat.send", Map.of(
                    "id", id, "content", "before room switch", "sender", username,
                    "avatar", "🙂", "color", "#00D4FF", "type", "CHAT", "room", current,
                    "timestamp", "2025-01-01T12:34:56.123Z"));
                session.send("/app/chat.join", Map.of("roomId", next));
                assertNotNull(histories.poll(10, TimeUnit.SECONDS), "Next room history missing");

                var original = mapper.readTree(get("/api/rooms/" + current + "/history").body());
                var destination = mapper.readTree(get("/api/rooms/" + next + "/history").body());
                assertTrue(java.util.stream.StreamSupport.stream(original.spliterator(), false)
                    .anyMatch(m -> id.equals(m.path("id").asText())),
                    "Sent message missing from its original room at iteration " + i);
                assertFalse(java.util.stream.StreamSupport.stream(destination.spliterator(), false)
                    .anyMatch(m -> id.equals(m.path("id").asText())),
                    "Sent message leaked to the joined room at iteration " + i);
                current = next;
            }
        } finally {
            if (session != null && session.isConnected()) session.disconnect();
            stompClient.stop();
        }
    }

    private boolean containsHistoryId(List<?> batch, String id) {
        return batch.stream().anyMatch(element ->
            element instanceof Map<?, ?> map && id.equals(map.get("id")));
    }

    private void subscribeHistory(StompSession session, BlockingQueue<List<?>> history) {
        session.subscribe("/user/queue/history", new StompFrameHandler() {
            public Type getPayloadType(StompHeaders headers) { return List.class; }
            public void handleFrame(StompHeaders headers, Object payload) {
                history.add((List<?>) payload);
            }
        });
    }

    private void subscribe(StompSession session, String destination,
                           BlockingQueue<Map<?, ?>> messages) {
        session.subscribe(destination, new StompFrameHandler() {
            public Type getPayloadType(StompHeaders headers) { return Map.class; }
            public void handleFrame(StompHeaders headers, Object payload) {
                messages.add((Map<?, ?>) payload);
            }
        });
    }

    private int activeRoomMembers(String roomId) throws Exception {
        var response = get("/api/rooms");
        assertEquals(200, response.statusCode());
        return roomById(new ObjectMapper().readTree(response.body()), roomId)
            .path("activeUsers").asInt();
    }

    private JsonNode roomById(JsonNode rooms, String id) {
        return java.util.stream.StreamSupport.stream(rooms.spliterator(), false)
            .filter(room -> id.equals(room.path("id").asText()))
            .findFirst().orElseThrow(() -> new AssertionError("Missing room " + id));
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
