# VidChat — Current State & Known Gotchas

If you're picking this project up without the conversation history that produced it, read this file fully before writing any code. It tells you what's actually built (vs. planned), and — importantly — a set of bugs that have already happened once and are likely to happen again if you're not specifically watching for them.

## What's actually implemented and tested, right now
- **Auth**: `POST /auth/register` (phone + username + password), `POST /auth/login` (phone or username via `identifier` field + password). JWT issued on both.
- **Profile**: `GET /users/me`, `PUT /users/me` (email + displayName only — username is not editable), `GET /users/{id}` (public lookup, read-only).
- **Contacts**: `POST /contacts` (add by identifier), `GET /contacts` (list), `PATCH /contacts/{id}/favorite`, `PATCH /contacts/{id}/block`, `DELETE /contacts/{id}` — all with ownership verification.
- **WebSocket**: `/ws/chat` endpoint, JWT validated at handshake via query param, identity stored in session attributes. Currently just logs connect/message/disconnect — **no routing, no persistence, no session registry yet.** This is the actual next thing to build (see `Roadmap.md` Phase A1).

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
- PostgreSQL 18.4, local install, database name `vidchat_db`.
- `spring.jpa.hibernate.ddl-auto=update`, `spring.jpa.show-sql=true` currently on.
- A Postman collection (`VidChatBackend.postman_collection.json`) and environment (`VidChat_Local.postman_environment.json`) already exist covering Auth/User/Contact, with token auto-save scripts on Register/Login. Import both rather than rebuilding test coverage from scratch.

## What to do differently going forward, given the above
Before declaring any new feature "done": (1) do a full rebuild, not incremental, (2) actually run a real request/connection against it from Postman or a test client, (3) test at least one negative case (unauthorized, not-found, invalid input), not just the happy path. This project's actual velocity problem so far hasn't been "writing the code" — it's been discovering, one slow round-trip at a time, that something silently didn't compile/apply the way it looked like it should. Front-loading the rebuild-and-real-test habit avoids repeating that.
