# VidChat — Architecture Decisions Log

Decisions already made, with the reasoning behind them, so they aren't accidentally re-litigated or reversed by someone (human or agent) picking this project up without the original context.

## Identity & Auth

**Phone number as primary identifier, not email.** Modeled on WhatsApp's identity model deliberately, since that's the product being built toward.

**Username mandatory at registration, immutable after.** Originally optional (set during profile completion), changed to mandatory-at-registration partway through because the product decision was made that every user needs a stable handle from day one. No "change username" endpoint exists — if this becomes a real requirement, it needs its own uniqueness re-check logic, not a silent addition to profile update.

**Login accepts phone OR username via one `identifier` field**, resolved with a sequential fallback (`findByPhoneNumber(...).or(() -> findByUsername(...))`), not format-detection (regex-sniffing "is this a phone number or username" was explicitly rejected as fragile — usernames can contain digits).

**Password auth, not OTP — for now.** OTP-based (WhatsApp-style) registration was the original design and was fully reasoned through, including using Redis for OTP storage with a TTL and mocking SMS delivery via console logging rather than integrating a real provider. It was deliberately reverted to password-based auth to keep velocity up. The `AuthService` interface boundary exists specifically so this swap is *feasible* later without a full rewrite — but swapping it back involves a real product decision (what happens to existing password-based accounts?) that hasn't been made. **Do not silently reintroduce OTP without that decision being made explicitly.**

**JWT, stateless, not server-side sessions.** Chosen for horizontal scalability — no shared session store needed across instances. `SecurityConfig` explicitly sets `SessionCreationPolicy.STATELESS`.

**Two separate auth mechanisms for two transports, not one unified system.** `JwtAuthFilter` (REST, reads `Authorization` header) and `JwtHandshakeInterceptor` (WebSocket, reads `?token=` query param at handshake — browsers cannot set custom headers during a WS upgrade). `/ws/**` is in `SecurityConfig`'s `permitAll()` list *specifically because* `JwtAuthFilter` would otherwise reject every WebSocket handshake (no header ever present) — this is correct, not a gap.

## Profile / Authorization pattern

**Self-only profile endpoints: `GET/PUT /users/me`.** `/me` operations always derive identity from the authenticated token, never from a client-supplied ID. This specifically prevents IDOR (any authenticated user updating someone else's profile by changing an ID in the request). There is no `PUT /users/{id}`. Earlier docs also described a read-only `GET /users/{id}`, but it was never implemented. If it's added, keep it read-only and decide what a non-contact may see.

## Contacts

**`Contact` is modeled as its own full entity, not a plain `@ManyToMany` join table.** It carries extra fields (`nickname`, `blocked`, `favorite`) that a bare join table can't express — this is the standard JPA pattern for "relationship with attributes," and a deliberate example of going beyond the textbook `@ManyToMany` case.

**Both `@ManyToOne` relations on `Contact` (`owner`, `contactUser`) are explicitly `FetchType.LAZY`**, overriding the default `EAGER` — to avoid loading full `User` objects on every row when listing someone's contacts (N+1-adjacent concern, addressed proactively rather than discovered later).

**Contact identifier lookup (`AddContactRequest.identifier` → username/phone/email) uses a sequential `.or()` chain (worst case: 3 queries), not a single custom `@Query` with an `OR` across three columns (always 1 query).** This was an explicit, discussed tradeoff — the single-query version is the "more optimized" approach and is a legitimate thing to mention as a future improvement, but was consciously not built now, since the performance difference is irrelevant at this project's actual data scale. Don't "fix" this as an unprompted optimization; it was a deliberate choice, not an oversight.

## Real-time infrastructure

**Raw WebSocket, not STOMP — for both chat and calling.** Reasoning: STOMP's pub/sub model (subscribe to a destination, receive broadcasts) fits chat well but doesn't map naturally onto WebRTC signaling, which is a targeted handshake between two specific parties (offer → specific recipient → answer → ICE candidates), not a broadcast. Rather than learn STOMP for chat and then raw WebSocket for signaling anyway, raw WebSocket was chosen for both — one real-time mechanics model, reused. This was a deliberate architecture-first decision, not a default.

**Group calls need SFU infrastructure and are explicitly out of v1 scope** (see `PRD.md`) — this is a direct consequence of the mesh-vs-SFU tradeoff for group WebRTC, not an oversight.

## Database version

**Spring Boot 3.5.16 (the final 3.x patch), not 4.x, despite 4.x being current.** Explicit, conscious tradeoff: avoid an unfamiliar major-version migration (Spring Framework 7 under the hood) while still learning Spring fundamentals. Revisit once the basics are solid — this is not a "stuck on old version" situation, it's a sequencing choice.

## Why this project exists in Java/Spring at all

The developer's day job (UIDAI) is Go; their Android work (day-to-day, ~2.4 years experience) is Kotlin. This project is deliberately built in Java/Spring Boot specifically to prove a third, distinct skill area on their resume — breadth across the JVM/backend ecosystem beyond what their job and mobile work already demonstrate. **Do not suggest or default to Go or Kotlin anywhere in this codebase** — that would defeat the entire purpose of the project.

## Messaging contract

**Client-minted message ids (supersedes the earlier server-id + `clientMessageId` design).** The client generates a UUID per CHAT and sends it as `id`, and it becomes the Mongo `_id`. The sender knows the id before the server answers, so the optimistic bubble, the SENT/DELIVERED/SEEN acks and a retry after a dropped connection all refer to one id, with no correlation field. Rules:
- the id must be a UUID, compared lowercased;
- it's written with `insert()`, never `save()`. `save()` is an upsert, so any client could overwrite any message by sending its id;
- the `_id` unique index decides concurrent cases. Same sender + existing id = an idempotent retry: re-ack `SENT`, and don't route or push again. A different sender = `ERROR ID_CONFLICT`, and the stored message is untouched.
The previous objection to client-chosen ids (collision/overwrite) is answered by insert-only writes plus the conflict check.

**`SENT` is its own ack, sent once persisted and before routing**, so for any id it always comes before `DELIVERED`/`SEEN`. `DELIVERED` alone wasn't enough: it never arrived for offline recipients.

**Offline catch-up is pushed on connect, not polled.** On connect, every CHAT addressed to the user that is still `SENT` is delivered oldest first, marked `DELIVERED`, and each online sender gets its `DELIVERED`. It stops at the first failed write, and the rest is retried on the next connect. A live message and the replay can race for the same id, so clients de-duplicate by `id` (cheap, because the id is client-minted anyway).

**`GET /messages/{peer}` is newest first with `page`/`size`/`since`.** Page 0 is what a chat screen shows on open, later pages scroll back, and `since` is for catch-up after a gap. Changing from oldest-first was a deliberate contract change made together with paging, since paging oldest-first makes "latest N" need a count first.

**`GET /conversations` is computed by a Mongo aggregation, not by loading messages into the JVM.** `$match` (caller is sender or recipient, `type: CHAT`) → `$sort sentAt desc` → `$group` by peer (`$first` for the last message, a conditional `$sum` for unread) → `$sort`. The result maps to a read-only projection record (`repository/projection/ConversationSummary`). This is the one place a repository returns something other than an entity, because an aggregation bucket isn't a stored document; the service still converts it to DTOs. Peer profiles come from one batched `findByPhoneNumberIn`. The service re-checks that each returned message involves the caller (defence in depth against the pipeline string being edited incorrectly later).

**Field names follow the existing message DTOs (`payload`, `sentAt`, `senderPhoneNumber`)** across REST and WebSocket, so the Android client has one vocabulary for messages.

**ERROR frames for every rejection, except where silence is the point.** Payload = a stable `SocketErrorCode` (add values, never rename them); `id`/`callId` = the offending frame's. Two deliberate merges, so errors can't be used to probe for other users' ids: "call not found" and "not a participant" are both `CALL_NOT_FOUND`, and "message not found" and "not yours" are both `SEEN_REJECTED`.

**Payload and buffer limits.** Tomcat's default text buffer is 8 KB, and a larger frame closes the socket (1009) with no chance to reply. That would also kill calls, since SDP offers are often over 8 KB. The buffer is now 256 KB and payloads are capped at 64K characters. Anything between the two is parsed and answered with `PAYLOAD_TOO_LARGE`. Tomcat allocates the buffer per session, which is why it isn't set higher.

**No Mongo indexes yet.** `auto-index-creation` is off by default, and at current volume the collection scans don't matter. Before real load, add `{recipientPhoneNumber, status, sentAt}` (offline catch-up) and `{senderPhoneNumber, sentAt}` + `{recipientPhoneNumber, sentAt}` (history, conversations).

## Blocking

**Blocking is silent and one-directional.** "B blocked A" means B's own contact row for A has `blocked=true`.
- A's CHATs to B get `SENT` (one tick that never becomes two) and are not persisted, routed or pushed.
- A's TYPING is dropped.
- A's calls become *suppressed* calls: they ring on A's side and end as `missed` at the timeout, the same as an unavailable callee. B is never rung, pushed or replayed. B isn't a participant, so B can't see or accept the call, it doesn't make B busy, and it doesn't end when B disconnects. A is never told "busy".
- `GET /presence/B` for A returns `online=false, lastSeenAt=null`.
An error or a missing ack would tell A they've been blocked; mimicking "unavailable" doesn't. Existing history isn't touched, and B can still message A (WhatsApp prompts you to unblock first; that's a client concern).

## Calls

**Offline callees keep ringing.** A CALL_REQUEST to a callee with no socket stays `RINGING`, sends a high-priority data push, and is replayed (with its original payload) when the callee's socket connects. If nobody answers within `calls.ring-timeout-seconds` (45 s), both sides get `CALL_END "missed"`. Ending the call immediately ("callee offline") made the call push useless: the woken app had nothing to answer.

**Busy rules.** The caller gets `CALL_REJECT "busy"` if the callee is in an ACTIVE call or the caller is already in any call. When a callee accepts one call, their other ringing calls are turned away as busy, so nobody can be in two calls. The busy check and the create are atomic (one lock on `CallRegistry`).

**Disconnect ends every call the user is in**, ringing or active, and each peer gets `CALL_END "peer disconnected"`. A considered alternative: keep calls where the disconnecting user is the *callee* ringing, and push them instead, for apps whose socket dies when backgrounded. That wasn't built; it's the next refinement if Android background behaviour needs it.

**Only CALL_REQUEST names a recipient.** Every later call frame is routed to the other participant recorded in `CallState`, so `recipientPhoneNumber` is neither required nor trusted.

**TURN credentials are derived, not stored.** `GET /calls/ice-servers` uses coturn's REST-API scheme: `username = "<expiry unix seconds>:<phone>"`, `credential = base64(HMAC-SHA1(TURN_SECRET, username))`, TTL configurable (1 h). coturn verifies the HMAC and the expiry itself, so nothing per-user is persisted, a leaked credential dies at its expiry, and rotating the secret revokes everything. The rejected alternative, one static TURN username/password in every client, is extractable from the APK and valid forever. TURN is only returned when both `TURN_URLS` and `TURN_SECRET` are set.

## Push (FCM)

**Real FCM via firebase-admin, with a logging fallback.** Without `FIREBASE_CREDENTIALS_PATH` there's no `FirebaseMessaging` bean; pushes are logged and startup logs one warning, so dev and tests need no Firebase project. A path that is set but unreadable fails startup rather than silently dropping production pushes.

**Chat pushes carry the sender, not the text** (it would pass through Google's servers; the app fetches it over the socket). **Call pushes are data-only, HIGH priority, with TTL = ring timeout**, because a call push that arrives after the call was missed is worse than none.

**Dead tokens are cleared conditionally.** On `UNREGISTERED` / `INVALID_ARGUMENT` / `SENDER_ID_MISMATCH`, the token is cleared with `UPDATE ... WHERE device_token = <the token used>`, so a fresh token registered meanwhile survives. `DELETE /users/me/device-token` exists for logout.

## Presence

**`presence:online:<phone>` has a 90 s TTL, refreshed every 30 s** by the instance holding the socket (`PresenceHeartbeat`), so a crashed server can't leave users online forever. The TTL is 3x the refresh interval, so one slow tick doesn't flicker anyone offline. **Presence is contacts-only** (403 otherwise), so an account can't poll arbitrary numbers.

**The session registry removes by (phone, session), not by phone.** On reconnect the new socket registers before the old socket's close is processed. Removing by phone unregistered the live socket, and the user silently stopped receiving everything. A stale close is now a no-op for presence and calls.

## Errors and configuration

**`/error` is permitted, unhandled exceptions are 500, and unique-constraint races are 409.** Before, any unmapped exception was forwarded to a secured `/error` and reached the client as 401, which an Android client treats as "log the user out".

**`users.phone_number` is 16 characters** ("+" plus the 15-digit E.164 maximum), so it agrees with the validation regex. Existing dev databases need a manual `ALTER TABLE users ALTER COLUMN phone_number TYPE varchar(16)`, because `ddl-auto=update` doesn't widen columns.

**All secrets come from the environment, and a missing or short `JWT_SECRET` fails startup.** The DB password and a JWT fallback secret were previously committed. Both are in git history, so treat them as compromised and never reuse them. SQL logging and DEBUG security logging live in the `dev` profile only. Bearer tokens are never logged.

**Open-session-in-view is off.** Services that touch LAZY relations (`ContactServiceImpl`) are `@Transactional` instead, so a request doesn't hold a DB connection while the response is written. The integration tests caught exactly this: block/favourite/delete returned 500 until the service had its own transaction.

## Testing

**`src/test` uses Testcontainers wherever behaviour depends on a real store**: the Mongo aggregation, duplicate-key handling, and full-app integration tests against Postgres, Mongo and Redis with real HTTP/WebSocket clients. Mocks would test nothing there. Container tests are `@Testcontainers(disabledWithoutDocker = true)`. Controller tests use `@WebMvcTest` with the real `SecurityConfig`/`JwtAuthFilter`, so the 401 cases exercise the actual auth chain.

**The Postman collection was removed in favour of `e2e/`.** It had no assertions and a hard-coded register body that 400s on every re-run, so it couldn't fail. `e2e/run.sh` covers every endpoint and frame type with assertions and exits non-zero on any failure.

## Deployment

**Single instance, deliberately.** The session registry, call state and ring timers are in-process. The scaling path (Redis pub/sub for cross-instance routing, call state in Redis) is written up in the README; it isn't built because nothing needs it yet.

**Docker:** a multi-stage build (Maven → JRE 21, non-root user), and a compose file that publishes only the app port; the databases are on the compose network only.
