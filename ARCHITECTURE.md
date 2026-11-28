# VidChat — Architecture

This documents the system as it actually exists after Phase A (real-time chat) and Phase B (1:1 calling), not the original plan. The wire contract (every REST endpoint, frame type and error code) lives in `README.md`. This file is about why it's shaped this way. Written to be usable as interview prep: what was built, why it's shaped this way, and two real bugs caught during development that say more about engineering judgment than a feature list does.

## What this is

A WhatsApp-style chat + calling backend built in Java 21 / Spring Boot 3.5.16, deliberately chosen over Go (day job) or Kotlin (Android work) to prove a third, distinct skill area. Three databases, each justified by the shape of the data it holds rather than defaulted to: PostgreSQL for structured relational data (users, contacts), MongoDB for high-volume flexible-schema data (chat messages), Redis for ephemeral fast-lookup data (presence).

## Layering

```
Controller → Service (interface + impl) → Repository → Entity → DB
```

Enforced consistently: controllers only ever speak DTOs (never entities), every service is split into an interface and an implementation even where there's only one implementation (a deliberate Dependency Inversion demonstration, not incidental), repositories only speak entities, constructor injection only via Lombok's `@RequiredArgsConstructor`. The one exception, done consistently: `@Value`-injected config fields (JWT secret, WebRTC STUN/TURN config) skip constructor injection, since that's property injection, not dependency injection.

WebSocket message handling doesn't get its own service layer. `ChatWebSocketHandler` handles the connection lifecycle and dispatch; chat routing lives in `ChatMessageRouter` and call signaling in `CallSignalingRouter` (both call into services); frame writing lives in `SocketMessenger`. That's a conscious choice, not a layering violation: the strict Controller→Service split exists to keep REST handlers thin and testable, but the WebSocket handler's "requests" aren't REST calls, they're a continuous event stream. Introducing a service layer purely to satisfy the pattern would have added indirection without adding testability.

## Identity and auth

Phone number is the primary identifier (WhatsApp-style), username is mandatory at registration and immutable after, email/displayName are optional and filled in later. Login accepts phone number *or* username through one `identifier` field, resolved with a sequential `.or()` fallback chain rather than regex-sniffing which one it is (usernames can contain digits, so format-detection is fragile).

Auth is password-based (BCrypt), not OTP, issuing stateless JWTs (`SessionCreationPolicy.STATELESS`) — chosen for horizontal scalability, no shared session store needed. Two independent auth mechanisms exist for two transports: `JwtAuthFilter` reads the `Authorization` header for REST; `JwtHandshakeInterceptor` reads a `?token=` query param at WebSocket handshake, because browsers can't set custom headers during a WS upgrade. `/ws/**` sits in Spring Security's `permitAll()` list specifically so `JwtAuthFilter` doesn't reject the handshake before the WebSocket-specific interceptor gets a chance to validate it — that's correct by design, not a gap.

**Authorization pattern, applied everywhere a request acts on a specific resource:** identity is always derived from `Authentication.getName()` (REST) or `session.getAttributes().get("phoneNumber")` (WebSocket) — never from an ID in the request body or path. Every ID-scoped mutation verifies the caller owns the resource before acting (`findOwnedContactOrThrow` for contacts, an inline ownership check in `MessageService.markSeen` for receipts, participant checks on every call-signaling handler). This is the single pattern most worth being able to explain in an interview: it's what prevents IDOR across the entire API surface, and it was applied identically to three completely different domains (relational contacts, document-store messages, in-memory call state).

## Real-time infrastructure: one mechanism, reused three times

The core architectural bet of this project: raw WebSocket over STOMP, because WebRTC signaling (a targeted handshake between two specific parties) doesn't map onto STOMP's pub/sub model, and building two different real-time mechanics (STOMP for chat, raw WebSocket for calling anyway) would have been redundant. Everything — chat messages, typing indicators, delivery receipts, and call signaling — flows through the same connection, the same envelope, and the same routing primitive.

**`WebSocketSessionRegistry`** — a `ConcurrentHashMap<phoneNumber, WebSocketSession>`, populated on connect and cleared on disconnect. `sendTo(phoneNumber, message)` synchronizes on the target session before writing to it, because Tomcat's `WebSocketSession.sendMessage` isn't safe against concurrent writers targeting the same session. This one class is the entire routing substrate for both chat and calling — built once in Phase A, never touched again in Phase B.

**The wire protocol (`SocketMessage`)** — one envelope for every real-time event type:

```java
record SocketMessage(
    String id,                    // client-minted UUID of a chat message (also on its SENT/DELIVERED/SEEN), else null
    MessageType type,              // CHAT, SENT, TYPING, DELIVERED, SEEN, CALL_REQUEST, CALL_ACCEPT,
                                    // CALL_REJECT, OFFER, ANSWER, ICE_CANDIDATE, CALL_END, ERROR
    String senderPhoneNumber,       // always server-assigned, never trusted from the client
    String recipientPhoneNumber,
    String payload,                 // chat text, or an opaque SDP/ICE string the server never parses
    String callId,                  // present only for call-signaling types
    Instant timestamp                // always server-assigned
)
```

`senderPhoneNumber` and `timestamp` are overwritten server-side on every inbound message before it's relayed — the same "never trust identity from the request" rule from REST, applied to the socket. `callId` is client-generated (a UUID minted by the caller) rather than server-generated, which avoids needing a separate acknowledgment round-trip just to tell the caller its own call's ID.

**Routing** — when a message arrives, look up the recipient in the session registry and forward to *that session specifically*, never broadcast. An offline recipient isn't an error: a chat message stays persisted as SENT and is delivered when they connect, and a call keeps ringing (via push) and is replayed when they connect. Both paths share the same "on connect, catch up" hook.

## Chat feature set

- **Persistence (MongoDB):** every `CHAT` message is saved regardless of delivery outcome — a message sent to an offline recipient still gets written, so it's retrievable on reconnect. `GET /messages/{peerPhoneNumber}` does a symmetric lookup (a single derived query matching either direction) and requires no ownership check beyond "you must be one of the two participants," which the query itself enforces.
- **Typing indicators:** needed zero new code. Because routing was built generically in Phase A rather than hardcoded to `CHAT`, and persistence was explicitly gated to `type == CHAT` only, `TYPING` events already routed correctly and were already excluded from persistence the moment the type existed. A concrete payoff of building the routing layer type-agnostic from the start.
- **Delivered/seen receipts:** `DELIVERED` is *server-generated only* — fired automatically the instant a `CHAT` message is routed to a live session, never accepted as a type a client can send (a client asserting its own delivery status would be spoofable and worthless as a signal). `SEEN` is client-initiated but ownership-checked: `MessageService.markSeen` verifies the caller is the message's actual recorded recipient before mutating anything, and the acknowledgment is routed to the message's *actual* stored sender, not whatever `recipientPhoneNumber` the client happened to send — deriving the routing target from persisted truth rather than trusting client input twice.
- **Presence (Redis):** two keys per user, `presence:online:<phone>` (existence = online) and `presence:lastseen:<phone>` (an ISO instant, written on disconnect). Plugs into the exact same `afterConnectionEstablished`/`afterConnectionClosed` lifecycle hooks the session registry already uses — one connection lifecycle event, two independent features hanging off it.

## Calling feature set

- **Signaling (`CALL_REQUEST` → `CALL_ACCEPT`/`CALL_REJECT` → `OFFER`/`ANSWER`/`ICE_CANDIDATE` ×N → `CALL_END`):** all routed through the identical mechanism chat uses. SDP offers/answers and ICE candidates pass through as opaque strings — the server relays them without ever parsing their contents, which is the correct backend role for WebRTC signaling (media negotiation is a client concern; the backend's only job is getting the metadata from one peer to the other).
- **Call state (`CallRegistry`):** an in-memory `ConcurrentHashMap<callId, CallState>` tracking the two participants and a `RINGING`/`ACTIVE` status, structurally identical in spirit to the session registry. Every signaling handler validates the sender is an actual participant in that specific call before doing anything (same ownership pattern as `SEEN` receipts, applied to a third, entirely different data store — this time not a store at all, just a map). `CALL_ACCEPT`/`CALL_REJECT` additionally require the actor be specifically the callee, not the caller accepting their own call.
- **ICE server config:** `GET /calls/ice-servers`, config-driven, returns public Google STUN servers by default (free, zero-signup). TURN entries are structurally supported (username/credential fields exist) but left empty — see Known Gaps.
- **Disconnect-during-call cleanup:** `afterConnectionClosed` checks whether the disconnecting user was in an active call and, if so, notifies the other participant with a synthetic `CALL_END` and removes the call state — the third feature riding on that same connection-lifecycle hook.

## Two real bugs, caught by actually testing against live clients, not by code review

Both of these were only findable by exercising the system with real WebSocket connections — the code looked correct in review both times.

**1. Call-state registration race condition.** The first implementation of `CALL_REQUEST` relayed the ring to the callee *before* writing the call's state into `CallRegistry`. In a two-client test, Bob's client was fast enough to receive the ring and send `CALL_ACCEPT` back before the server had finished writing the call into the registry — so the accept got rejected as "call not found," even though the call had genuinely just been requested. The fix was ordering, not locking: register state *before* relaying, so there's no window where the callee can reference a call the server hasn't recorded yet. Caught because the test used two real, independently-scheduled async clients instead of a single-threaded simulation — a sequential/mocked test would never have exposed the race.

**2. Postman sandbox scope collision.** The Postman collection's test scripts (auto-saving the JWT after Register/Login, auto-saving the contact ID after Add Contact) all declared `const data = pm.response.json();` at the top level. Running the collection end-to-end with Newman — not just opening it in the Postman UI and clicking through — threw `SyntaxError: Identifier 'data' has already been declared` on the second and third scripts. Postman's script sandbox reuses one JS scope across all script executions within a single collection run, so three independent `const data` declarations collided. The failure was silent in a worse way than a crash: the token simply never got saved, so every subsequent request 401'd, and the actual root cause (a JS scoping bug three requests upstream) was easy to misdiagnose as "auth is broken." Fixed by wrapping each script body in an IIFE so each execution gets its own scope. Worth remembering as a general lesson: shared-interpreter test runners can have scope leakage between "independent" script blocks that a per-request mental model doesn't anticipate.

## Hardening after the first live end-to-end run

The `e2e/` suite found the bugs listed in `e2e/REPORT.md`. All of them are fixed, and the reasoning is in `Decisions.md`. The ones with an architectural lesson:

- **The reconnect race:** removing the registry entry by phone number meant an old socket's late close unregistered the new one. Now removal is by `(phone, session)`, atomically.
- **Presence that couldn't expire:** the online key now has a TTL, refreshed by a heartbeat.
- **Errors masked as 401** by a secured `/error`.
- **Blocking that nothing enforced.** It's now silent everywhere, including calls, which become "suppressed" calls that ring and end as missed.
- **Calls:** no busy check, and only one of several calls ended on disconnect.
- **An 8 KB default WebSocket buffer** that closed sockets on ordinary SDP offers.

## Known gaps — documented, not oversights

- **Single instance.** Session registry, call state and ring timers are in memory. The scaling path (Redis pub/sub for cross-instance routing, call state in Redis) is in the README.
- **External infrastructure.** Push is real FCM (firebase-admin) when `FIREBASE_CREDENTIALS_PATH` is set, and TURN credentials are real coturn REST-API HMACs when `TURN_URLS`/`TURN_SECRET` are set. Neither has been exercised against a live Firebase project or coturn server; both are unit-tested and degrade cleanly (logged push, STUN only) when unconfigured.
- **Multi-device and group calls are explicitly out of scope**, not gaps; see `PRD.md`. A single `deviceToken` column on `User` (not a per-device table) follows directly from the single-active-session decision.

## How the pieces fit together, in one sentence

Everything real-time — chat, typing, receipts, presence, and calling — is different payloads flowing through one session registry, one wire protocol, and one routing function, built once in Phase A specifically so Phase B could reuse it instead of duplicating it; the three databases each hold exactly the kind of data they're good at holding, and the same "derive identity from the authenticated connection, never trust it from the payload" rule is enforced identically across REST, WebSocket messages, and call-signaling ownership checks.
