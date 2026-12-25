package com.chatapp.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatRoomConcurrencyTest {
    @Test
    void countsEveryMessageWhenWritersRunConcurrently() throws Exception {
        var room = new ChatRoom("test", "Test", "", "");
        int writers = 16;
        int messagesPerWriter = 10_000;
        var ready = new CountDownLatch(writers);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(writers)) {
            var futures = new ArrayList<Future<?>>();
            for (int writer = 0; writer < writers; writer++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int message = 0; message < messagesPerWriter; message++) {
                        room.incrementMessages();
                    }
                    return null;
                }));
            }
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }
            for (var future : futures) future.get(15, TimeUnit.SECONDS);
        }
        assertEquals(writers * messagesPerWriter, room.getMessageCount(),
            "Concurrent message increments must not be lost");
    }
}
