# VidChat — Current State & Known Gotchas

If you're picking this project up without the conversation history that produced it, read this file fully before writing any code. It tells you what's actually built (vs. planned), and — importantly — a set of bugs that have already happened once and are likely to happen again if you're not specifically watching for them.

## What's actually implemented and tested, right now
- **Auth**: `POST /auth/register` (phone + username + password), `POST /auth/login` (phone or username via `identifier` field + password). JWT issued on both.
- **Profile**: `GET /users/me`, `PUT /users/me` (email + displayName only — username is not editable), `GET /users/{id}` (public lookup, read-only).
- **Contacts**: `POST /contacts` (add by identifier), `GET /contacts` (list), `PATCH /contacts/{id}/favourite` (British spelling in the path; the JSON field is `favorite`), `PATCH /contacts/{id}/block`, `DELETE /contacts/{id}` — all with ownership verification.
- **Messages (REST)**: `GET /messages/{peerPhoneNumber}` (full history with one peer, oldest first, scoped to the caller), `GET /conversations` (one entry per peer: `peerPhoneNumber`, `peerDisplayName`, `peerUsername`, `lastMessage {id, senderPhoneNumber, payload, sentAt, status}`, `unreadCount`; newest first). `unreadCount` = messages from the peer to the caller whose status is not `SEEN`. It's computed by a Mongo aggregation (`MessageRepository.findConversationSummaries`), and peer profiles come from one batched Postgres lookup.
- **Presence (REST)**: `GET /presence/{phoneNumber}`, which reads Redis (`presence:online:*`, `presence:lastseen:*`).
- **Calls (REST)**: `GET /calls/ice-servers`, with STUN from `application.properties`. TURN is unconfigured.
- **Device token**: `PUT /users/me/device-token`. Push itself is a stub (`PushNotificationServiceImpl` logs `[PUSH-STUB]` and sends nothing).
- **WebSocket `/ws/chat`** (JWT validated at handshake via `?token=`). Roadmap A1–A7 and B1–B4 are built:
  - Session registry (`WebSocketSessionRegistry`, phone number → session) and targeted routing. One frame shape for everything: `SocketMessage {id, type, senderPhoneNumber, recipientPhoneNumber, payload, callId, timestamp}`, plus an optional `clientMessageId`, which is only serialized when it's set.
  - `CHAT` is persisted to Mongo (`messages`, status `SENT`), then:
    - the sender gets `SENT` (`id` = persisted id, `clientMessageId` echoed back);
    - the recipient gets the `CHAT`, if online;
    - the sender gets `DELIVERED` (same id) and the status becomes `DELIVERED`.
  - If the recipient is offline, the sender still gets `SENT`, push is stubbed, and no DELIVERED is ever sent later.
  - `SEEN` (client sends `id`): only the message's real recipient can mark it. The status becomes `SEEN` and the stored original sender gets `SEEN`.
  - `TYPING` is relayed and not persisted. `SENT`/`DELIVERED` from a client are rejected (server-generated only).
  - Presence: Redis online/last-seen is set on connect and disconnect.
  - Calls: `CALL_REQUEST/ACCEPT/REJECT`, `OFFER/ANSWER/ICE_CANDIDATE`, `CALL_END`. Calls are tracked in `CallRegistry` (participant checks on every frame), and a disconnect mid-call sends `CALL_END` to the peer.
- **Not built yet**: real FCM push (B5), redelivery of offline messages on reconnect, enforcement of blocking, and pagination. Known bugs are listed in `e2e/REPORT.md` (for example, a reconnect can orphan the live socket, and blocking has no effect).

## Tests
- `src/test` (JUnit 5 + Mockito + Testcontainers) covers `GET /conversations` (controller with the real security chain, service, and the Mongo aggregation against a real `mongo:7` container) and the `SENT` ack. The Mongo test needs Docker and skips itself without it.
- `e2e/` is a black-box suite against a running server (`e2e/run.sh`), with results in `e2e/REPORT.md`.
- There's no Maven wrapper and no `mvn` on PATH. Use IntelliJ's bundled one: `"/Applications/IntelliJ IDEA.app/Contents/plugins/maven-plugin/lib/maven3/bin/mvn" clean verify`.

## Read `Decisions.md` and `Rules.md` before changing anything
Several things that might look like bugs or oversights on first read of the code are deliberate, already-discussed choices (e.g., `Contact`'s LAZY fetch types, the `/ws/**` permitAll rule, password auth instead of OTP). Check `Decisions.md` before "fixing" something that isn't broken.

## Recurring bug patterns from this project's real history — watch for these specifically

**1. Stale incremental compilation.** By far the most common source of confusing bugs — source code looks correct, but the running behavior doesn't match, because IntelliJ's incremental compiler didn't actually pick up the change into `target/classes`. Fix: full `Build → Rebuild Project`, not just Run. This alone resolved probably a third of the real bugs hit while building this project.

**2. Schema drift from `ddl-auto=update`.** This setting reliably adds new tables/columns, but does **not** reliably relax an existing `nullable=false`, widen a `varchar` length, or fix a mismatched unique constraint name. Symptom: an entity change compiles fine, but inserts/updates fail with a constraint violation that doesn't match what the (correct) entity code says should happen. Fix: drop and recreate the affected table(s) in dev.

**3. Kotlin/Java syntax mixing.** The developer has a Kotlin background. At least one real bug was caused by Kotlin array-literal syntax (`arrayOf(...)`, `[...]`) accidentally typed into a `.java` file. If something won't compile and the error is cryptic, check for Kotlin syntax leaking in.

**4. Spring Data JPA derived query method naming.** Method names must exactly match the property-path convention (`existsByOwnerIdAndContactUserId`, not `existsOwnerByContactUserId`) or Spring fails at **application startup** with a parameter-count mismatch error that can be non-obvious to trace back to the actual typo.

**5. JWT secret length.** `jjwt` 0.12.x enforces HMAC-SHA key-length requirements — a secret under 256 bits (32+ characters) throws `WeakKeyException` the moment a token is generated. Any example/placeholder secret should be verified long enough before use, not assumed fine because it "looks like a secret."

**6. Silent Spring Security 403s.** By default, Spring Security returns an empty-bodied 403 on auth failure, which makes debugging genuinely difficult. This project already has a fix in place: `JwtAuthenticationEntryPoint` returns a real JSON body with the actual reason. If you're extending security config, don't remove or bypass this — it's there because debugging blind cost real time before it existed.

**7. The `User` import collision.** `org.springframework.security.core.userdetails.User` and this project's own `org.uj777.entity.User` share a class name. IDE autocomplete has picked the wrong one before. Always double check the import when `User.builder()...` doesn't resolve a field you expect it to have.

## Environment setup (for local dev)
- `JWT_SECRET` is set as an IntelliJ run-configuration environment variable (not a `.env` file — deliberately decided to keep setup simple for a solo dev project). If running via a different mechanism (e.g., handed to an agent running headless), this needs to be set some other way — check `application.properties` for the exact property name (`jwt.secret`) and its fallback default.
- PostgreSQL 18.4, local install, database name `vidchat_db`. MongoDB (`localhost:27017`, db `vidchat_messages`) and Redis (`localhost:6379`) are also required. There are also Docker containers `vidchat-pg` (postgres:16), `vidchat-mongo` and `vidchat-redis` on the default ports: `docker start vidchat-pg vidchat-mongo vidchat-redis`.
- `spring.jpa.hibernate.ddl-auto=update`, `spring.jpa.show-sql=true` currently on.
- A Postman collection (`VidChatBackend.postman_collection.json`) and environment (`VidChat_Local.postman_environment.json`) already exist covering Auth/User/Contact/Message (including `GET /conversations`, with assertions)/Call/Presence, with token auto-save scripts on Register/Login. Import both rather than rebuilding test coverage from scratch.

## What to do differently going forward, given the above
Before declaring any new feature "done": (1) do a full rebuild, not incremental, (2) actually run a real request/connection against it from Postman or a test client, (3) test at least one negative case (unauthorized, not-found, invalid input), not just the happy path. This project's actual velocity problem so far hasn't been "writing the code" — it's been discovering, one slow round-trip at a time, that something silently didn't compile/apply the way it looked like it should. Front-loading the rebuild-and-real-test habit avoids repeating that.
