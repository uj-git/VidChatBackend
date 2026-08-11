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

**`GET /users/{id}` (any user, by ID) is split from `GET/PUT /users/me` (self only).** `/me` operations always derive identity from the authenticated token, never from a client-supplied ID — this specifically prevents IDOR (any authenticated user updating someone else's profile by changing an ID in the request). `/{id}` is read-only by design; there is no `PUT /users/{id}`.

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
