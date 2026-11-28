# VidChat Backend: End-to-End Test Report

**Run:** 2026-11-27, against `http://localhost:8080` with Postgres 16, MongoDB and Redis all live.
**Code under test:** commit `006115f` (the latest commit that touches `src/`; `main` is now `f47b36e`, which adds only `e2e/`). The server was running from a second checkout at `/Users/uj/VidChatBackend` (`java -jar target/VidChatBackend-1.0-SNAPSHOT.jar`, built 23:30), which is the same source.
**No source code was modified.**

| Suite | PASS | PARTIAL | FAIL |
|---|---|---|---|
| REST (`rest.test.mjs`) | 28 | 1 | 1 |
| WebSocket (`ws.test.mjs`) | 16 | 4 | 4 |
| Postman collection via newman | 13/13 requests 2xx | n/a | 0 (but the collection has **0 assertions**) |

Reproduce with `e2e/run.sh`. Raw output is written to `e2e/results/` (`rest.json`, `ws.json`, `newman.json`, `run.log`).

**Method:** every test registers fresh users with unique phone numbers, so runs never collide. WebSocket tests use real, concurrent `ws` clients, one per user. Presence is checked directly in Redis (raw RESP `EXISTS presence:online:<phone>`) and also via `GET /presence`. Message persistence and status are checked through `GET /messages/{peer}`, which reads Mongo.

**Not verified:** server stdout was not visible, so the `[PUSH-STUB]` log lines that offline chats and calls should emit were not observed.

---

## 1. REST

| Feature | Result | Evidence | Notes |
|---|---|---|---|
| Register A and B | PASS | 201, token issued, `profileComplete=false` | |
| Login by username | PASS | 200 | |
| Login by phone number | PASS | 200, correct `phoneNumber` | |
| Login, wrong password | PASS | `401 {"error":"Invalid credentials"}` | |
| Login, unknown user | PASS | `401 {"error":"Invalid credentials"}` | Same message as wrong password, so users can't be enumerated via login |
| Duplicate register, same phone | PASS | `400 Phone number already registered` | |
| Duplicate register, same username | PASS | `400 Username already taken` | |
| Register validation | PASS | 400 with field errors for `password, phoneNumber, username` | |
| Register with 16-char phone (`+` and 15 digits) | **FAIL** | `401 {"error":"Unauthorized","path":"/error"}` | Regex allows 16 chars but the column is `varchar(15)`. The DB exception is unhandled and gets masked as 401 (bug #3) |
| 3 concurrent identical registers | PARTIAL | statuses `201, 401, 401` | Unique constraint prevents a duplicate row, but the losers get 401 instead of 400 (bug #3) |
| No token on protected endpoint | PASS | 401 | |
| Garbage or tampered-signature token | PASS | 401 / 401 | |
| `GET /users/me` | PASS | 200, no password hash in body | |
| `PUT /users/me` | PASS | 200; GET reflects change; next login has `profileComplete=true` | |
| `PUT /users/me`, email owned by another user | PASS | `400 Email already in use` | |
| `PUT /users/me`, invalid body | PASS | 400 with field errors | |
| `PUT /users/me/device-token` | PASS | valid → 204, blank → 400 | |
| Add contact by phone / username / email | PASS | 201 for all three | |
| Add contact: self / duplicate / unknown | PASS | 400 / 400 / 400 | Unknown is 400, not 404; error text typo "phone number. or email" |
| List contacts | PASS | 200, 2 contacts | |
| Toggle favourite twice | PASS | `true → false` | Path says `/favourite`, field says `favorite` |
| Toggle block twice | PASS | `true → false` | |
| **IDOR:** B favourite/block/delete on A's contact ID | PASS | 400 / 400 / 400; A's contact unchanged | Ownership check works. "does not belong to you" vs "Contact not found" lets a caller probe which IDs exist; 404 for both would be tighter |
| Contact ID nonexistent / non-numeric | PASS | 400 / 400 | |
| Remove contact | PASS | 204; list empty; second delete → 400 | |
| `GET /messages/{peer}` | PASS | 200 `[]` (populated history covered in WS suite) | |
| `GET /messages/{peer}` without token | PASS | 401 | |
| `GET /presence/{phone}` | PASS | 200 `{"online":false,"lastSeenAt":null}` | Any logged-in user can read presence for **any** number, contact or not, even unregistered (bug #11) |
| `GET /calls/ice-servers` | PASS | 2 Google STUN URLs; no token → 401 | TURN unconfigured (documented gap) |

## 2. WebSocket: chat, receipts, presence

| Feature | Result | Evidence | Notes |
|---|---|---|---|
| Handshake without token / bad token | PASS | HTTP 401 / 401 | |
| Handshake with valid token | PASS | 101 | |
| CHAT A→B live | PASS | B received it with `from=A`; A received `DELIVERED` with the same id; Mongo `status=DELIVERED` | A spoofed `senderPhoneNumber` in the frame was overwritten by the server |
| History symmetric and participant-scoped | PASS | A sees 1, B sees 1, C querying `/messages/B` sees 0 of A↔B | |
| CHAT to offline B, then B reconnects | PARTIAL | No DELIVERED while offline; stored `status=SENT`. On reconnect: nothing pushed to B, no DELIVERED to A, status still `SENT`. B can fetch it via `GET /messages` | Persisted, but never redelivered and never marked delivered (bug #6) |
| TYPING relay | PASS | B got `TYPING` from A; history count unchanged (2 → 2) | |
| SEEN from B reaches A | PASS | A got `SEEN` from B; Mongo `status=SEEN` | Routed to the stored sender even though the frame named C as recipient |
| SEEN by non-recipient (sender itself, third party C, unknown id) | PASS | No SEEN reached A; status stayed `DELIVERED`; sockets still alive | Rejection is silent, with no error frame back (bug #12) |
| Client-sent DELIVERED | PASS | Forged DELIVERED did not reach A | |
| Malformed frames (non-JSON, unknown type, missing recipient) | PASS | Follow-up CHAT delivered; socket still open | |
| CHAT to unregistered number | PARTIAL | Message persisted (1 document) | No recipient validation (bug #10) |
| CHAT with null / 200 KB payload | PARTIAL | Null payload accepted, persisted, delivered. 200 KB: not delivered and **sender socket closed by server** | No content validation; oversized frame kills the connection with no error frame (bug #9) |
| Presence online/offline in Redis | PASS | Redis: online `true` while connected, `false` after; `lastseen` written. REST matches | Online key has no TTL, so a server crash leaves users "online" forever (bug #11) |
| **Reconnect:** A connects twice, OLD socket closes | **FAIL** | While both open: new socket gets messages. After closing the old one, the new socket is still open but **did not receive** B's message; B got no DELIVERED; status `SENT`; Redis `online=false`; REST `online=false` | Bug #1 |

## 3. WebSocket: calls

| Feature | Result | Evidence | Notes |
|---|---|---|---|
| REQUEST → ACCEPT → OFFER/ANSWER/ICE (both ways) → END | PASS | Every step relayed with payloads intact; ICE after END dropped; nothing persisted to Mongo | |
| Call reject | PASS | Caller accepting own call blocked; A got `CALL_REJECT`; OFFER after reject dropped | |
| Callee offline | PASS | A got `CALL_END` with `payload="callee offline"` from callee; callId freed for reuse | No missed-call record anywhere |
| Disconnect mid-call (active) | PASS | A got `CALL_END "peer disconnected"` | |
| Disconnect while ringing (caller drops) | PASS | Callee got `CALL_END` | |
| Non-participant C sends ACCEPT/OFFER/END/REQUEST on A↔B's callId | PASS | Nothing reached A or B; real call continued | |
| Duplicate callId | PASS | Second `CALL_REQUEST` suppressed | |
| Call frames without `recipientPhoneNumber` | PARTIAL | `CALL_ACCEPT` without recipient silently dropped | Generic guard runs before call handlers, so clients must send a field the server ignores (bug #13) |
| Calling yourself | **FAIL** | A received its own `CALL_REQUEST`, and its own `CALL_ACCEPT` was relayed back | Bug #5 |
| Second call while callee busy | **FAIL** | C's call rang B during an active A↔B call; C got no busy/reject. After B disconnected, only one participant got `CALL_END`, and the other call was still in the registry relaying ICE. **Which call leaked differed between runs** (run 1: C→B, run 2: A↔B) | Bug #4 |
| Blocked user messaging/calling the blocker | **FAIL** | A blocked B (`blocked=true`). B→A CHAT delivered **and** persisted; TYPING delivered; `CALL_REQUEST` rang A; B still sees A online | Bug #2 |

---

## Bugs, prioritized

### P1: breaks core behaviour for real users

1. **Reconnect orphans the live socket** (`WebSocketSessionRegistry.remove`, `ChatWebSocketHandler.afterConnectionClosed`). Cleanup removes the registry entry *by phone number*, so when an old socket's close arrives after a new socket registered, the new one is unregistered and the presence key is deleted. The user looks offline and silently receives no messages or calls, while their socket stays open. On mobile, where the old TCP connection often dies after the app reconnects, this is the normal case, not an edge case. *Evidence:* WS "Reconnect".
2. **Blocking has no effect.** `contacts.blocked` is stored but nothing reads it: chat, typing, call requests, presence and history all ignore it. *Evidence:* WS "Blocked user".
3. **Every server error is reported as `401 Unauthorized`.** `SecurityConfig` doesn't `permitAll()` `/error`, so when any exception isn't handled by `GlobalExceptionHandler`, Spring's forward to `/error` is rejected by the security filter. Clients get `401 {"path":"/error"}`. An Android client will treat this as "session expired" and log the user out, and real 500s are invisible in client telemetry. Confirmed directly: `GET /error` → 401. *Evidence:* REST "16-char phone", "concurrent register".

### P2: wrong behaviour in reachable scenarios

4. **No busy check for calls, and disconnect cleans up only one call.** A user in an active call can be rung by, and accept, more calls. `CallRegistry.findActiveCallInvolving` uses `findFirst()`, so on disconnect only one call is ended and cleaned up; the other party is never told and the entry leaks. Which call leaks depends on `ConcurrentHashMap` iteration order (it differed between runs). *Evidence:* WS "Second call while busy".
5. **Self-calls are allowed.** No `caller != callee` check: a call to yourself is registered, rings your own socket, and can be accepted. *Evidence:* WS "Calling yourself".
6. **Offline messages are never redelivered or marked delivered.** They're persisted with `status=SENT`, but on reconnect nothing is replayed, no DELIVERED reaches the sender, and the status never changes. Clients have to poll `GET /messages/{peer}` per conversation, and it has no `since`/unread filter or pagination. *Evidence:* WS "CHAT to offline B".
7. **Phone validation and DB column disagree.** `^\+?[0-9]{10,15}$` allows 16 characters but `users.phone_number` is `length = 15`, so registration fails with an unhandled DB error (shown as 401, see #3). *Evidence:* REST "16-char phone".
8. **Register race.** `existsBy…` check-then-insert; concurrent identical registrations: one 201, the rest hit `DataIntegrityViolationException`, which isn't mapped (shown as 401, see #3). No duplicate row is created. *Evidence:* REST "concurrent register".

### P3: hardening and consistency

9. **Oversized frame closes the socket silently.** A 200 KB CHAT is not delivered and the server closes the sender's connection without an error frame (default WebSocket text buffer). Set an explicit limit and reject with a message instead.
10. **No recipient or content validation on CHAT.** Messages to unregistered numbers and null payloads are accepted, persisted, and trigger push lookups.
11. **Presence privacy and staleness.** `GET /presence/{phone}` works for any number, not just contacts. `presence:online:*` has no TTL or heartbeat, so a crash or kill leaves everyone "online" indefinitely.
12. **Silent rejections.** Rejected SEEN, unauthorized call signals, and malformed frames get no error frame, so clients can't distinguish "dropped" from "slow".
13. **`recipientPhoneNumber` required on call frames that ignore it.** `CALL_ACCEPT`/`CALL_REJECT`/`CALL_END` without it are silently dropped.
14. **Postman collection asserts nothing.** 13 requests, 0 assertions, and a hardcoded register body (`+911234567890`/`testuser1`), so after the first run Register returns 400 and later runs say nothing about correctness. The `e2e/` suite is the stronger regression check.
15. **Cosmetic.** Typo "phone number. or email". `/favourite` path vs `favorite` field. Not-found and not-owned both return 400 with different messages (a 404 for both would avoid probing which IDs exist).

### What works well

Auth (login, JWT validation, the separate WebSocket handshake auth), every REST ownership check (IDOR attempts rejected), server-side overwrite of sender identity, SEEN ownership and routing to the stored sender, client-forged DELIVERED rejected, the full call-signaling happy path, participant checks on every call frame, duplicate-callId protection, and disconnect handling for a *single* call all behaved correctly under real concurrent clients.
