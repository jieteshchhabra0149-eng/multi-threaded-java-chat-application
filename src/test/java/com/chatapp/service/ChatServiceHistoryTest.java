package com.chatapp.service;

import com.chatapp.model.ChatMessage;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.ExecutorSubscribableChannel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ChatServiceHistoryTest {
    private ChatService service() {
        return new ChatService(new SimpMessagingTemplate(new ExecutorSubscribableChannel()));
    }

    private ChatMessage message(String content, String roomId) {
        return ChatMessage.chat("history-test", "🙂", "#000", content, roomId);
    }

    @Test
    void snapshotsRemainStableAndCannotMutateTheRoomHistory() {
        ChatService service = service();
        service.registerUser("history-test", "snapshot-session");
        service.joinRoom("snapshot-session", "general");

        List<ChatMessage> expected = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            ChatMessage message = message("message-" + i, "general");
            expected.add(message);
            service.processMessage("snapshot-session", message);
        }
        List<ChatMessage> snapshot = service.getRoomHistory("general");
        assertEquals(expected.subList(1, 101), snapshot);
        ChatMessage next = message("next", "general");
        service.processMessage("snapshot-session", next);
        expected.add(next);

        assertAll(
            () -> assertEquals(expected.subList(1, 101).stream().map(ChatMessage::id).toList(),
                snapshot.stream().map(ChatMessage::id).toList(),
                "A history read must represent a stable point in time"),
            () -> assertEquals(expected.subList(2, 102), service.getRoomHistory("general")),
            () -> assertThrows(UnsupportedOperationException.class, snapshot::clear,
                "A history reader must not be able to modify the room's buffer")
        );
        assertEquals(expected.subList(2, 102), service.getRoomHistory("general"));
    }

    @Test
    void concurrentBurstsRetainExactlyTheMostRecentHundredAppends() throws Exception {
        ChatService service = service();
        int writers = 16, waves = 25;
        for (int i = 0; i < writers; i++) {
            service.registerUser("writer-" + i, "history-session-" + i);
            service.joinRoom("history-session-" + i, "general");
        }
        int minSize = Integer.MAX_VALUE;
        int maxSize = 0;
        try (var executor = Executors.newFixedThreadPool(writers)) {
            for (int wave = 0; wave < waves; wave++) {
                // Each wave uses its own room, prefilled to exactly 99 messages.
                String roomId = "history-" + wave;
                service.createRoom(roomId, roomId, "", "");
                for (int i = 0; i < writers; i++) service.joinRoom("history-session-" + i, roomId);
                var knownIds = new HashSet<String>();
                var seedIds = new ArrayList<String>();
                for (int i = 0; i < 99; i++) {
                    var msg = message("seed-" + i, roomId);
                    knownIds.add(msg.id());
                    seedIds.add(msg.id());
                    service.processMessage("history-session-0", msg);
                }
                var gate = new CyclicBarrier(writers);
                var tasks = new ArrayList<Future<?>>();
                var burstIds = new HashSet<String>();
                for (int w = 0; w < writers; w++) {
                    String session = "history-session-" + w;
                    var msg = message("burst-" + w, roomId);
                    burstIds.add(msg.id());
                    knownIds.add(msg.id());
                    tasks.add(executor.submit(() -> {
                        gate.await(5, TimeUnit.SECONDS);
                        service.processMessage(session, msg);
                        return null;
                    }));
                }
                for (var task : tasks) task.get(10, TimeUnit.SECONDS);
                List<ChatMessage> snapshot = service.getRoomHistory(roomId);
                minSize = Math.min(minSize, snapshot.size());
                maxSize = Math.max(maxSize, snapshot.size());
                var ids = new HashSet<>(snapshot.stream().map(ChatMessage::id).toList());
                assertEquals(snapshot.size(), ids.size(), "duplicate history IDs");
                assertTrue(knownIds.containsAll(ids), "unexpected history message");
                assertTrue(ids.containsAll(burstIds), "lost a recent message");
                assertEquals(seedIds.subList(15, 99),
                    snapshot.stream().limit(84).map(ChatMessage::id).toList(),
                    "Must retain the newest 84 seeded messages in original order");
            }
        }
        System.out.printf("History bounds after %d bursts: min=%d max=%d%n", waves, minSize, maxSize);
        assertEquals(100, minSize, "History evicted too many messages under concurrent writes");
        assertEquals(100, maxSize, "History exceeded its configured bound");
    }
}
