package com.chatapp.model;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Represents a chat room with thread-safe member tracking.
 */
public class ChatRoom {

    private final String id;
    private final String name;
    private final String description;
    private final String icon;
    // Display names are not unique; identify membership by the socket session.
    private final ConcurrentHashMap<String, String> membersBySession;
    private volatile LocalDateTime lastActivity;
    private final AtomicInteger messageCount = new AtomicInteger();

    public ChatRoom(String id, String name, String description, String icon) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.icon = icon;
        this.membersBySession = new ConcurrentHashMap<>();
        this.lastActivity = LocalDateTime.now();
    }

    public void addUser(String sessionId, String username) {
        membersBySession.put(sessionId, username);
        lastActivity = LocalDateTime.now();
    }

    public void removeUser(String sessionId) {
        membersBySession.remove(sessionId);
    }

    public void incrementMessages() {
        messageCount.incrementAndGet();
        lastActivity = LocalDateTime.now();
    }

    // Getters
    public String getId() { return id; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public String getIcon() { return icon; }
    // Retain the existing display-name view without exposing session IDs.
    public Set<String> getActiveUsers() { return Set.copyOf(membersBySession.values()); }
    public int getActiveUserCount() { return membersBySession.size(); }
    public LocalDateTime getLastActivity() { return lastActivity; }
    public int getMessageCount() { return messageCount.get(); }
}
