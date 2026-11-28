# VidChatBackend

A WhatsApp-style backend for 1:1 chat and 1:1 audio/video calling, in Java 21 / Spring Boot 3.5.

- **Chat:** real-time text over one WebSocket, with client-minted message ids, SENT / DELIVERED / SEEN receipts, typing indicators, catch-up of messages received while offline, paged history and a conversation list.
- **Calls:** WebRTC signaling (offer/answer/ICE relay) with busy detection, ring timeout, offline ringing woken by push, and time-limited TURN credentials. Media never passes through the backend.
- **Around it:** phone-number identity with JWT auth, contacts with blocking, presence, and FCM push.

Out of scope for v1: group chat, group calls, media messages and multi-device (see `PRD.md`).

## Architecture

```mermaid
flowchart LR
    A[Android client] -- "REST + Bearer JWT" --> API
    A -- "WebSocket /ws/chat?token=JWT" --> WS
    subgraph app [Spring Boot app, single instance]
        API[REST controllers] --> SVC[Services, interface + impl]
        WS[ChatWebSocketHandler] --> CR[ChatMessageRouter]
        WS --> CSR[CallSignalingRouter]
        CR --> SVC
        CSR --> REG[(CallRegistry, in-memory)]
        WS --> SR[(WebSocketSessionRegistry, in-memory)]
        HB[PresenceHeartbeat, every 30s] --> SVC
    end
    SVC --> PG[(PostgreSQL: users, contacts)]
    SVC --> MG[(MongoDB: messages)]
    SVC --> RD[(Redis: presence)]
    SVC -- "firebase-admin" --> FCM[FCM]
    A -. "media, peer-to-peer or via TURN" .- B[Other client]
    A -. "TURN credentials from GET /calls/ice-servers" .- T[coturn]
```

Each store holds the kind of data it suits: relational users and contacts in Postgres, high-volume messages in Mongo, ephemeral presence with TTLs in Redis. Layering is Controller → Service (interface + impl) → Repository. The WebSocket side has a thin handler (connection lifecycle and dispatch) and two routers that hold the chat and call logic.

## Running it

**Everything in Docker (one command):**

```bash
cp .env.example .env      # fill in JWT_SECRET (>= 32 chars) and DB_PASSWORD
docker compose up --build # app on http://localhost:8080, ws://localhost:8080/ws/chat
```

Postgres, Mongo and Redis are only reachable on the compose network. Data persists in named volumes (`docker compose down -v` wipes it).

**Locally against your own databases:**

```bash
export JWT_SECRET=$(openssl rand -base64 48) DB_USERNAME=postgres DB_PASSWORD=...
mvn clean package -DskipTests && java -jar target/VidChatBackend-1.0-SNAPSHOT.jar
# SPRING_PROFILES_ACTIVE=dev adds SQL logging and DEBUG security/app logs
```

The app refuses to start if `JWT_SECRET` is missing or shorter than 32 characters.

## Environment variables

| Variable | Required | Default | Purpose |
|---|---|---|---|
| `JWT_SECRET` | **yes** | none | HMAC key for JWTs, at least 32 characters. Startup fails without it. |
| `DB_USERNAME` | **yes** | none | Postgres user |
| `DB_PASSWORD` | **yes** | none | Postgres password |
| `DB_URL` | no | `jdbc:postgresql://localhost:5432/vidchat_db` | Postgres JDBC URL (compose sets it) |
| `MONGODB_URI` | no | `mongodb://localhost:27017/vidchat_messages` | Mongo URI. Put credentials in it if Mongo has auth. |
| `REDIS_HOST` / `REDIS_PORT` | no | `localhost` / `6379` | Redis |
| `REDIS_PASSWORD` | no | empty | Redis password, if any |
| `FIREBASE_CREDENTIALS_PATH` | no | empty | Path to a Firebase service-account JSON. If unset, pushes are logged (`[PUSH-STUB]`), not sent. If set but unreadable, startup fails. |
| `TURN_URLS` | no | empty | Comma-separated `turn:`/`turns:` URLs. TURN is only offered when this **and** `TURN_SECRET` are set. |
| `TURN_SECRET` | no | empty | coturn `static-auth-secret` |
| `TURN_CREDENTIAL_TTL_SECONDS` | no | `3600` | Lifetime of issued TURN credentials |
| `STUN_URLS` | no | Google public STUN | Comma-separated `stun:` URLs |
| `CALLS_RING_TIMEOUT_SECONDS` | no | `45` | Unanswered calls end as `missed` after this long |
| `JWT_EXPIRATION_MS` | no | `86400000` | Token lifetime (24 h) |
| `SPRING_PROFILES_ACTIVE` | no | none | `dev` for verbose local logging |
| `APP_PORT` | no | `8080` | Host port (docker compose only) |

## REST API

Everything except `/auth/**` needs `Authorization: Bearer <token>`. The caller's identity always comes from the token, never from the path or body. Errors are JSON: `{"error": "..."}` (validation errors map field → message). 401 means unauthenticated, 403 forbidden, 409 a conflict with existing data, 500 a server bug (the details are only in the server log).

| Method | Path | Notes |
|---|---|---|
| POST | `/auth/register` | `{phoneNumber, username, password}` → 201 `{token, userId, phoneNumber, profileComplete}`. 400 duplicate or invalid, 409 lost a concurrent duplicate. |
| POST | `/auth/login` | `{identifier (phone or username), password}` → 200, or 401 |
| GET | `/users/me` | own profile |
| PUT | `/users/me` | `{email, displayName}` (username is immutable) |
| PUT | `/users/me/device-token` | `{deviceToken}`: the FCM registration token → 204 |
| DELETE | `/users/me/device-token` | call on logout so the device stops getting pushes → 204 |
| POST | `/contacts` | `{identifier}`: a username, phone or email → 201 |
| GET | `/contacts` | own contacts |
| PATCH | `/contacts/{id}/favourite` | toggle (the JSON field is `favorite`) |
| PATCH | `/contacts/{id}/block` | toggle (see Blocking below) |
| DELETE | `/contacts/{id}` | 204 |
| GET | `/messages/{peerPhone}?page=0&size=50&since=<ISO-8601>` | history with one peer, **newest first**. `size` 1–200. `since` is exclusive. |
| GET | `/conversations` | one entry per peer: `peerPhoneNumber, peerDisplayName, peerUsername, lastMessage{id, senderPhoneNumber, payload, sentAt, status}, unreadCount`, newest first |
| GET | `/presence/{phone}` | `{phoneNumber, online, lastSeenAt}`, only for your own contacts (or yourself), otherwise 403 |
| GET | `/calls/ice-servers` | `{iceServers: [{urls, username, credential}], ttlSeconds}` (see TURN below) |

`/ws/**` and `/error` are public at the HTTP-security level. The WebSocket authenticates itself at the handshake.

## WebSocket contract

Connect to `ws://<host>/ws/chat?token=<JWT>`. A bad or missing token gets HTTP 401 at the handshake. Every frame, in both directions, is one JSON envelope:

```json
{ "id": "...", "type": "CHAT", "senderPhoneNumber": "...", "recipientPhoneNumber": "...",
  "payload": "...", "callId": "...", "timestamp": "2026-11-28T09:00:00Z" }
```

The server always sets `senderPhoneNumber` and `timestamp` itself and ignores what the client sends. One connection per user: a new connection replaces the old one, and the old socket closing later has no effect.

**Limits:** `payload` may be up to 65,536 characters; longer gets `ERROR PAYLOAD_TOO_LARGE` and the connection stays open. Frames over 256 KB in total are closed by the transport with code 1009.

### Message types

| type | Sent by | Fields | Meaning |
|---|---|---|---|
| `CHAT` | client → server → recipient | `id` (client UUID), `recipientPhoneNumber`, `payload` | a text message |
| `SENT` | server → sender | `id` | persisted (one tick) |
| `DELIVERED` | server → sender | `id` | reached the recipient's socket (two ticks) |
| `SEEN` | client (recipient) → server → sender | `id` | the recipient read it. Only the real recipient can send it. |
| `TYPING` | client → server → recipient | `recipientPhoneNumber`, `payload` (free-form, e.g. `"true"`) | ephemeral, never stored |
| `CALL_REQUEST` | caller → server → callee | `callId` (caller UUID), `recipientPhoneNumber`, `payload` (e.g. `"video"`) | ring |
| `CALL_ACCEPT` / `CALL_REJECT` | callee → server → caller | `callId` | answer or decline (`CALL_REJECT` payload `"busy"` is server-generated) |
| `OFFER` / `ANSWER` / `ICE_CANDIDATE` | either participant → other | `callId`, `payload` (opaque SDP/ICE) | WebRTC negotiation. Never parsed by the server. |
| `CALL_END` | either participant, or server | `callId`, `payload` (reason) | hang up; server reasons: `missed`, `peer disconnected` |
| `ERROR` | server → client | `payload` = error code, `id`/`callId` of the offending frame | your frame was rejected |

After `CALL_REQUEST`, no frame needs `recipientPhoneNumber`: the server routes to the other participant recorded for that `callId`. Clients may send `SENT`, `DELIVERED` and `ERROR`, but they are rejected (`SERVER_GENERATED_ONLY`).

### Chat flow

The client mints a UUID per message before sending, and every ack and retry refers to that id:

```jsonc
// A -> server
{"type":"CHAT","id":"6f1c...e2","recipientPhoneNumber":"+919800000002","payload":"hi"}
// server -> A, once persisted
{"type":"SENT","id":"6f1c...e2","senderPhoneNumber":"+919800000001","recipientPhoneNumber":"+919800000002","timestamp":"..."}
// server -> B (if online)
{"type":"CHAT","id":"6f1c...e2","senderPhoneNumber":"+919800000001","recipientPhoneNumber":"+919800000002","payload":"hi","timestamp":"..."}
// server -> A
{"type":"DELIVERED","id":"6f1c...e2","senderPhoneNumber":"+919800000002","recipientPhoneNumber":"+919800000001","timestamp":"..."}
// B -> server, when shown on screen
{"type":"SEEN","id":"6f1c...e2"}
// server -> A
{"type":"SEEN","id":"6f1c...e2","senderPhoneNumber":"+919800000002","recipientPhoneNumber":"+919800000001","timestamp":"..."}
```

- **Retries:** resend the same `CHAT` (same `id`) if no `SENT` arrives. A duplicate is re-acked with `SENT` and never delivered twice. Reusing someone else's id gets `ERROR ID_CONFLICT`.
- **Offline recipient:** the sender gets `SENT` only, and the recipient gets a push. When the recipient connects, every pending message is pushed to them in send order, and each sender gets its `DELIVERED`. Clients should de-duplicate incoming `CHAT`s by `id`.
- **SEEN** is per message. `unreadCount` in `/conversations` counts messages from the peer that are not `SEEN`.

### Call flow

```jsonc
// A -> server
{"type":"CALL_REQUEST","callId":"c0ffee...","recipientPhoneNumber":"+919800000002","payload":"video"}
// server -> B:          CALL_REQUEST (same callId, payload)
// B -> server:          {"type":"CALL_ACCEPT","callId":"c0ffee..."}           server -> A: CALL_ACCEPT
// A -> server:          {"type":"OFFER","callId":"c0ffee...","payload":"v=0..."}  server -> B: OFFER
// B -> server:          ANSWER, then both sides: ICE_CANDIDATE ... (relayed as-is)
// either -> server:     {"type":"CALL_END","callId":"c0ffee..."}              server -> other: CALL_END
```

Server-generated outcomes:

```jsonc
// callee already in an active call (or the caller is already in a call):
{"type":"CALL_REJECT","callId":"c0ffee...","senderPhoneNumber":"<callee>","payload":"busy"}
// not answered within CALLS_RING_TIMEOUT_SECONDS (sent to both sides):
{"type":"CALL_END","callId":"c0ffee...","payload":"missed"}
// the other participant's connection dropped:
{"type":"CALL_END","callId":"c0ffee...","payload":"peer disconnected"}
```

- **Callee offline:** the call keeps ringing, and the callee gets a high-priority data push `{type: CALL_REQUEST, callId, callerPhoneNumber}`. When their socket connects, the `CALL_REQUEST` is replayed. If nobody answers in time, both sides get `missed`.
- **Accepting one call** turns away the callee's other ringing calls with `CALL_REJECT busy`.
- **Disconnect:** every call the user is in ends.

### ERROR codes

```jsonc
{"type":"ERROR","id":"6f1c...e2","recipientPhoneNumber":"<you>","payload":"UNKNOWN_RECIPIENT","timestamp":"..."}
```

| Code | When |
|---|---|
| `MALFORMED_FRAME` | not JSON, not an object, or a field of the wrong shape |
| `UNKNOWN_TYPE` | `type` missing or not one of the types above |
| `SERVER_GENERATED_ONLY` | the client sent `SENT`, `DELIVERED` or `ERROR` |
| `MISSING_RECIPIENT` / `SELF_RECIPIENT` / `UNKNOWN_RECIPIENT` | no recipient, yourself, or not a registered user (CHAT, TYPING, CALL_REQUEST) |
| `INVALID_ID` | CHAT `id` missing or not a UUID, or SEEN without an `id` |
| `ID_CONFLICT` | the CHAT `id` belongs to another sender's message |
| `MISSING_PAYLOAD` | empty CHAT |
| `PAYLOAD_TOO_LARGE` | payload over 65,536 characters |
| `SEEN_REJECTED` | message not found, or not addressed to you |
| `MISSING_CALL_ID` / `CALL_ID_IN_USE` | call frame without `callId`, or a CALL_REQUEST reusing a live one |
| `CALL_NOT_FOUND` | no such call, or you aren't in it (deliberately the same code) |
| `INVALID_CALL_STATE` | e.g. accepting your own call, or one that is no longer ringing |

### Blocking

If B has blocked A (B's contact row for A has `blocked=true`):

- A's CHATs to B get `SENT` and nothing else: they're not stored, delivered or pushed.
- A's TYPING to B is dropped.
- A's calls to B ring and end as `missed`, exactly like an unavailable callee. B is never rung.
- `GET /presence/B` for A returns `online=false, lastSeenAt=null`.

There is no ERROR, by design: the blocked user can't tell they've been blocked.

## Testing

- `mvn test` runs unit tests plus integration tests that boot the real app against **Testcontainers** Postgres 16, Mongo 7 and Redis 7, with real HTTP and WebSocket clients. They cover auth, the concurrent register race, contact IDOR, presence privacy, live chat and receipts, offline replay, idempotent retry and id conflict, blocking, ERROR frames, the call happy path, busy and self-call, ring timeout, offline-callee replay, disconnect cleanup and the reconnect race. Docker is required; without it the container-backed tests skip themselves.
- `e2e/run.sh` is a black-box suite against a running server (`BASE_URL`, default `http://localhost:8080`). Set `RING_TIMEOUT_SECONDS` to match the server so the timeout tests don't wait 45 s. It exits non-zero unless every check passes, and prints a summary table.
- **The Postman collection was removed in favour of `e2e/`.** It had no assertions and a hard-coded register body, so it couldn't fail. `e2e/` covers every endpoint and frame type with assertions.

## Limitations and how to scale

This is a **single-instance** design. The session registry (who's connected where), call state and ring timers are in-process memory. Running two instances behind a load balancer would break routing: A's socket on instance 1 can't reach B's socket on instance 2, and a call's state would exist on only one of them.

The path to horizontal scaling, without changing the client contract:

1. **Cross-instance routing over Redis pub/sub.** Each instance subscribes to a channel per connected user (or one channel per instance, plus a `user → instance` key in Redis with the same TTL/heartbeat as presence). `SocketMessenger.send` writes locally if the user is connected there and publishes otherwise. Its boolean "delivered" result becomes an ack from the owning instance.
2. **Call state in Redis** (a hash per `callId`, plus a per-user "in call" key for busy checks, made atomic with a Lua script or `WATCH`/`MULTI`), and ring timeouts as Redis keys with expiry and keyspace notifications, or a sorted set swept by any instance.
3. **Sticky sessions aren't required** once 1 and 2 exist. The WebSocket can land on any instance.
4. Presence already works across instances (Redis with TTL). Mongo, Postgres and FCM are already shared.

Other known limits:

- No Mongo indexes are declared yet. Add `{recipientPhoneNumber, status, sentAt}` and `{senderPhoneNumber, sentAt}` before real volume.
- Schema is managed by `ddl-auto=update` rather than migrations (Flyway would be the next step).
- The block and recipient lookups hit Postgres on every CHAT/TYPING frame; a small cache would remove that.

## Design decisions

The full log, with reasoning, is in `Decisions.md`. In short:

- **Raw WebSocket, not STOMP:** WebRTC signaling is targeted request/response between two peers, not pub/sub. One envelope and one routing primitive serve chat and calls.
- **Client-minted message ids** (UUID → Mongo `_id`, written with `insert`, never upsert): the sender knows the id before the server answers, so retries are idempotent and acks need no correlation field. A reused id from another sender is a conflict, never an overwrite.
- **Blocking is silent:** a blocked user sees exactly what an unavailable recipient produces (SENT without DELIVERED; a call that rings and is missed), so blocking can't be detected.
- **Offline callees keep ringing:** the call push wakes the app, and the `CALL_REQUEST` is replayed on connect, instead of failing the call instantly and making the push pointless.
- **TURN credentials are derived, not stored:** they use coturn's REST-API HMAC scheme with a TTL. Nothing per-user is persisted, and a leaked credential expires on its own.
- **Push content stays minimal:** chat pushes carry the sender, not the text (it would transit Google). Call pushes are data-only, high priority, with a TTL equal to the ring timeout.
- **Presence keys expire:** a 90 s TTL refreshed every 30 s by the instance holding the socket, so a crash can't leave users online forever.
- **Errors are honest:** unhandled exceptions are 500 with the details only in the logs (no longer masked as 401 by a secured `/error`), and DB unique-constraint races are 409.

## TURN (coturn)

`GET /calls/ice-servers` always returns the STUN servers from `STUN_URLS`. When `TURN_URLS` **and** `TURN_SECRET` are both set, it also returns a TURN entry with short-lived credentials, using coturn's REST-API scheme:

- `username` = `<unix expiry seconds>:<caller phone number>`, where expiry = now + `TURN_CREDENTIAL_TTL_SECONDS` (default 3600)
- `credential` = `base64(HMAC-SHA1(TURN_SECRET, username))`
- the response's `ttlSeconds` tells the client how long the credentials last. Fetch again before a call once that has elapsed.

Nothing per-user is stored. A leaked credential stops working at its expiry, and rotating `TURN_SECRET` invalidates every issued credential at once.

The matching coturn config (`/etc/turnserver.conf`). Use the same secret value as the backend's `TURN_SECRET`:

```conf
# auth: the backend mints the credentials, coturn only verifies them
use-auth-secret
static-auth-secret=<same value as TURN_SECRET>
realm=<your domain>

listening-port=3478
tls-listening-port=5349
cert=/etc/letsencrypt/live/<your domain>/fullchain.pem
pkey=/etc/letsencrypt/live/<your domain>/privkey.pem

# relay ports; open these (UDP) in the firewall
min-port=49152
max-port=65535
# if coturn runs behind NAT (most cloud VMs): external-ip=<public ip>/<private ip>

fingerprint
no-cli
# never relay into private networks (stops TURN being used to reach your internal services)
denied-peer-ip=10.0.0.0-10.255.255.255
denied-peer-ip=172.16.0.0-172.31.255.255
denied-peer-ip=192.168.0.0-192.168.255.255
```

And the backend side:

```bash
TURN_URLS=turn:turn.example.com:3478?transport=udp,turn:turn.example.com:3478?transport=tcp,turns:turn.example.com:5349
TURN_SECRET=<long random string>
```
