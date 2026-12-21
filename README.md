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
| [`index.html`](index.html) | Room UI, message rendering, typing and presence updates |
| [`WebSocketConfig.java`](WebSocketConfig.java) | Broker configuration and message-channel executors |
| [`ChatController.java`](ChatController.java) | Registration, room joins, sending messages, and typing events |
| [`ChatService.java`](ChatService.java) | In-memory room and session state, recent history, and broadcasts |
| [`ApiController.java`](ApiController.java) | HTTP endpoints for rooms, users, and server stats |

## Local build status

This repository currently stores Java sources and resources at the root. A fresh clone is not ready to run with Maven as-is. For a standard Maven build, put the Java files under `src/main/java/` according to their declared packages, move `application.properties` to `src/main/resources/`, and place `index.html` under `src/main/resources/templates/`.

The project targets **JDK 21**. Once the layout is in place, the intended start command is `mvn spring-boot:run`, with the app configured for `http://localhost:8080`.

This is a learning prototype. Room history is held in memory, and no load-test results are claimed.
