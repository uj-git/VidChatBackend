# VidChat: Current State & Known Gotchas

Read this fully before writing code if you're picking the project up without the history that produced it. It says what's actually built (not planned), how to run and test it, and the bug patterns that have bitten this project more than once.

## What's implemented and tested
Phases A (chat) and B (1:1 calling) of `Roadmap.md` are complete, including B5 (FCM push). `README.md` has the full REST and WebSocket contract. In short:

- **Auth:** `POST /auth/register` (phone + username + password) and `POST /auth/login` (`identifier` = phone or username). Both return a JWT.
- **Profile:** `GET/PUT /users/me` (email + displayName; username is immutable), `PUT/DELETE /users/me/device-token`. There is **no** `GET /users/{id}`; older docs claimed one.
- **Contacts:** add (by username/phone/email), list, `PATCH /contacts/{id}/favourite` (British in the path, `favorite` in the JSON), `PATCH /contacts/{id}/block`, delete. All ownership-checked.
- **Messages:** `GET /messages/{peer}` (newest first, `page`/`size`/`since`) and `GET /conversations` (one entry per peer, with last message and unread count).
- **Presence:** `GET /presence/{phone}`, contacts only (403 otherwise). Hidden (offline, no last seen) if that user blocked you.
- **Calls:** `GET /calls/ice-servers`. STUN always; TURN with time-limited HMAC credentials when `TURN_URLS` + `TURN_SECRET` are set.
- **WebSocket `/ws/chat?token=`:** one envelope (`SocketMessage`) for everything.
  - **Chat:** CHAT with a client-minted UUID `id`, SENT/DELIVERED/SEEN receipts, TYPING.
  - **Offline catch-up:** pending messages are delivered on connect.
  - **Idempotency:** a retry with the same `id` is re-acked, not re-delivered.
  - **Calls:** CALL_REQUEST/ACCEPT/REJECT, OFFER/ANSWER/ICE_CANDIDATE, CALL_END. The server also generates `busy`, `missed` (45 s ring timeout) and `peer disconnected`.
  - **Offline callees:** they keep ringing and get the CALL_REQUEST replayed on connect.
  - **ERROR frames** with stable codes for every rejected frame.
  - **Blocking** is silent everywhere.
- **Push:** real FCM through firebase-admin when `FIREBASE_CREDENTIALS_PATH` is set, otherwise logged as `[PUSH-STUB]`. Dead tokens are cleared automatically.
- **Code layout:** `ChatWebSocketHandler` is only lifecycle and dispatch. Chat logic is in `ChatMessageRouter`, calls in `CallSignalingRouter`, frame writing in `SocketMessenger`.

## Not built (deliberately, or not yet)
- Group chat, group calls, media messages and multi-device are out of v1 (`PRD.md`).
- Single instance only: the session registry and call state are in memory. The scaling path is in the README.
- No Mongo indexes and no Flyway migrations yet (schema is managed by `ddl-auto=update`).
- Push isn't verified against a real Firebase project, and TURN isn't verified against a real coturn. Both are only unit-tested and checked by format.

## Running and testing
- `docker compose up --build` after `cp .env.example .env` and filling in `JWT_SECRET` (32+ chars) and `DB_PASSWORD`.
- **Local:** `JWT_SECRET`, `DB_USERNAME` and `DB_PASSWORD` are required env vars; everything else defaults to localhost (README has the full table). **The app refuses to start without a 32+ character `JWT_SECRET`**; there is no fallback any more.
- There's no Maven wrapper and no `mvn` on PATH on the dev machine. Use IntelliJ's bundled one: `"/Applications/IntelliJ IDEA.app/Contents/plugins/maven-plugin/lib/maven3/bin/mvn" clean verify`.
- `mvn test`: unit tests plus Testcontainers integration tests (real Postgres/Mongo/Redis, real WS clients). **Needs Docker running**; without it they skip.
- `e2e/run.sh`: a black-box suite against a running server. Exits non-zero unless everything passes. Start the server with `CALLS_RING_TIMEOUT_SECONDS=4` and run with `RING_TIMEOUT_SECONDS=4` to avoid 45 s waits.
- The Postman collection was removed; `e2e/` replaced it.
- Docker containers `vidchat-pg` (postgres:16, user `postgres`), `vidchat-mongo` and `vidchat-redis` exist on the dev machine on default ports: `docker start vidchat-pg vidchat-mongo vidchat-redis`.
- `SPRING_PROFILES_ACTIVE=dev` turns on SQL logging and DEBUG logs. They're off by default.

## Read `Decisions.md` and `Rules.md` before changing anything
Several things that look like bugs are deliberate, for example:
- blocked users get a SENT ack;
- `CALL_NOT_FOUND` is also returned to non-participants;
- presence returns 403 for non-contacts;
- `/ws/**` and `/error` are `permitAll`;
- LAZY fetch on `Contact`.

## Recurring bug patterns from this project's real history (watch for these)

**1. Stale incremental compilation.** By far the most common cause of confusing bugs: the source looks right but the running code doesn't match, because the IDE's incremental compiler didn't update `target/classes`. Always do a full clean rebuild before concluding the logic is wrong.

**2. Schema drift from `ddl-auto=update`.** It adds tables and columns, but does **not** widen a `varchar`, relax `nullable`, or fix a constraint. Example: `users.phone_number` went from 15 to 16 characters, so existing DBs need `ALTER TABLE users ALTER COLUMN phone_number TYPE varchar(16)`.

**3. Kotlin syntax in `.java` files.** `arrayOf(...)` and `[...]` literals have slipped in before. If compile errors are cryptic, look for these.

**4. Spring Data derived query names.** They must match property paths exactly (`existsByOwner_PhoneNumberAndContactUser_PhoneNumberAndBlockedTrue`), or the app fails at **startup** with a confusing parameter error.

**5. JWT secret length.** jjwt needs 256-bit keys. This is now enforced at startup (`JwtUtil.validateSecret`).

**6. Silent security failures.** `JwtAuthenticationEntryPoint` returns a JSON 401 body. Don't remove it. `/error` must stay permitted, or every server error shows up as 401.

**7. The `User` import collision.** `org.springframework.security.core.userdetails.User` vs `org.uj777.entity.User`. Check the import when `User.builder()` lacks a field.

**8. LAZY relations without a transaction.** Open-session-in-view is off. Touching `Contact.owner`/`contactUser` outside `@Transactional` throws `LazyInitializationException`, which surfaces as a 500. `ContactServiceImpl` is `@Transactional` for this reason.

**9. Message ids are client-minted UUIDs.** Persist them with `insert()`, never `save()`: `save()` upserts, and would let a client overwrite someone else's message.

## Definition of done
1. Full clean rebuild.
2. `mvn test` green (with Docker running).
3. Start the server and run `e2e/run.sh`: green, including at least one negative case for the new behaviour.
4. Update README's contract tables if the API or protocol changed.
