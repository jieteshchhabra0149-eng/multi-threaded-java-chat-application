# NexusChat

**A real-time Java chat prototype for exploring WebSockets and concurrency.**

NexusChat combines a Spring Boot backend with a Thymeleaf interface. Users can join chat rooms, exchange messages over STOMP, and see typing and presence updates.

## What the project demonstrates

- **Real-time messaging:** STOMP over WebSocket, with a SockJS fallback.
- **Java 21 concurrency:** Virtual-thread executors handle asynchronous chat events and broadcasts.
- **Room state:** The service tracks users, rooms, and recent messages in memory.
- **Two interfaces:** WebSocket events handle live updates; REST endpoints expose room, user, and server information.

## How it fits together

```text
Browser (Thymeleaf + JavaScript)
  → STOMP / WebSocket → ChatController → ChatService
  ← room broadcasts ← Spring messaging broker
```

| Start here | What to look for |
| --- | --- |
| [`index.html`](src/main/resources/templates/index.html) | Room UI, message rendering, typing and presence updates |
| [`WebSocketConfig.java`](src/main/java/com/chatapp/config/WebSocketConfig.java) | Broker configuration and message-channel thread pools |
| [`ChatController.java`](src/main/java/com/chatapp/controller/ChatController.java) | Registration, room joins, sending messages, and typing events |
| [`ChatService.java`](src/main/java/com/chatapp/service/ChatService.java) | In-memory room and session state, recent history, and broadcasts |
| [`ApiController.java`](src/main/java/com/chatapp/controller/ApiController.java) | HTTP endpoints for rooms, users, and server stats |

## Quick start

Prerequisites: JDK 21 and Maven 3.8 or newer.

```bash
mvn clean verify
java -jar target/multithreaded-chat-1.0.0.jar --server.address=127.0.0.1
```

Open http://localhost:8080 in two browser tabs and choose different usernames. Join the same room and try sending a message. You can also inspect the default rooms at http://localhost:8080/api/rooms.

Room presence counts active socket sessions, not unique display names. Two tabs may use the same display name; leaving or disconnecting from one does not remove the other from the room.

A retry of `POST /api/rooms` with the same room `id` returns the existing room (HTTP 200). Creation does not rename the existing room, reset its counters or discard its message history.

The repository uses the standard Maven directory layout: Java under `src/main/java`, application configuration under `src/main/resources`, Thymeleaf templates under `src/main/resources/templates`, and integration tests under `src/test/java`.

## Scope and limitations

NexusChat is a local learning prototype. It does not have production authentication; do not expose it to a public network. Room history is in memory and no load-test results are claimed. The integration tests check the main chat page, default rooms, a real two-client SockJS/STOMP message exchange with its history entry, duplicate room creation preserving a live room’s members, name, message counter and history, and independent room membership for two sessions sharing a display name. Chat message timestamps use ISO-8601 UTC strings compatible with the browser’s `Date.toISOString()`. This is not a browser UI, load, or general concurrency test.


### Room-switch regression checks

Run `node --test tests/room-switch.test.cjs` (Node.js 22+, no npm install).
The tests execute the actual inline browser JavaScript in a deterministic VM
with STOMP and DOM doubles. They cover old room message/typing subscriptions,
rapid switching and private history acknowledgement ordering, overlap between
live events and history, preserving unsent drafts, and reconnecting to the
selected room after a missing acknowledgement. Duplicate login events during
the fading overlay cannot create a second socket or replace the accepted
display name; invalid blank input still permits retry. This protects the frontend
state machine; it does not replace actual browser/network or production
authorization testing. The Java integration suite remains the real local
SockJS/STOMP protocol regression check. It also exercises immediate send-then-switch
traffic and requires each message to remain in the original room. The server
processes each socket's incoming frames in order; independent sockets and async
outbound broadcasts remain concurrent.
