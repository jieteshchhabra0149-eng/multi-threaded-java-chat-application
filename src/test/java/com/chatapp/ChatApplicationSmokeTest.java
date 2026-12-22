package com.chatapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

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
}
