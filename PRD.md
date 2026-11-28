# VidChat: Product Requirements Document

## What this is
A WhatsApp-style real-time chat and 1:1 calling backend, built as a resume project to show backend engineering depth. It's deliberately in **Java/Spring Boot**, not Go (the developer's day-job stack) or Kotlin (their Android day-to-day), to prove ecosystem breadth. Stack: Java 21, Spring Boot 3.5.16, PostgreSQL (users, contacts), MongoDB (messages), Redis (presence), Firebase Cloud Messaging (push), and coturn-compatible TURN credentials.

## Identity model
- **Phone number** is the primary identifier (WhatsApp-style): required and unique.
- **Username** is mandatory at registration and immutable afterwards (no "change username" endpoint; one would need its own design).
- **Email** and **displayName** are optional, filled in later via `PUT /users/me`.
- Login accepts phone number **or** username through a single `identifier` field.
- Auth is **password-based**, not OTP. See `Decisions.md` for why, and why OTP must not be reintroduced without an explicit product decision.

## v1 scope: complete

All of v1 is built and covered by automated tests (unit, Testcontainers integration, and the `e2e/` black-box suite):

1. Auth (register, login by phone or username), JWT, profile, device token register/clear
2. Contacts: add (username/phone/email), list, favourite, block, remove. All ownership-checked.
3. Real-time 1:1 text messaging over one WebSocket, routed to the specific recipient and persisted in MongoDB
4. Client-minted message ids with idempotent retries
5. Delivered / Seen receipts, plus a SENT ack
6. Typing indicators
7. Offline catch-up: messages received while offline are delivered on connect
8. Paged message history, and a conversation list with unread counts
9. Presence (online, last seen) in Redis with crash-safe expiry. Contacts only.
10. Blocking: silent; covers chat, typing, calls and presence
11. 1:1 audio and video call signaling (offer/answer/ICE relay; media is peer-to-peer and never touches the backend)
12. Busy detection, ring timeout ("missed"), cleanup when a participant disconnects mid-call
13. Calls to offline callees keep ringing via push and are replayed when the callee connects
14. STUN/TURN config endpoint with time-limited TURN credentials (coturn REST-API scheme)
15. FCM push for incoming messages and calls
16. Protocol hardening: ERROR frames with stable codes, payload limits, recipient validation
17. Deployment: Dockerfile and docker-compose (app + Postgres + Mongo + Redis), secrets from environment variables

The README is the source of truth for the REST and WebSocket contract the Android client builds against.

## Known limitations of v1 (documented, not oversights)
- **Single instance.** Session registry, call state and ring timers are in memory. The scaling path (Redis pub/sub routing, call state in Redis) is described in the README.
- **One active session per user.** A new connection replaces the old one. This follows from multi-device being out of scope.
- **Real FCM delivery and a real coturn relay need external accounts and infrastructure.** The code is complete and tested, but end-to-end delivery depends on a Firebase project and a TURN server.

## Explicitly deferred to v2 (do not build unless asked)
- Group text chat
- Contact sync via phone book. The hash-then-match design is already decided: the client hashes phone numbers with SHA-256 before upload, the server matches them against precomputed hashes of registered users, and raw contacts never leave the device or get stored server-side.
- Media messages (images, voice notes, files)
- A public read-only profile lookup (`GET /users/{id}`): described in earlier docs, never built

## Explicitly out of scope (a conscious cut, not a gap)
- **Group audio/video calls.** These need SFU media-server infrastructure (e.g. mediasoup, Janus, LiveKit), a fundamentally different architecture from 1:1 peer-to-peer signaling.
- **Multi-device support** (the single-active-session model is fine)
- **Message edit, delete-for-everyone, reactions, reply-to-message.** Polish features, not core-skill-proving, cut to protect the timeline.

## Non-negotiable constraints
- Do not reintroduce Go or Kotlin anywhere in this backend; the point of the project is to prove Java/Spring depth.
- Do not silently expand scope beyond this document. If something deferred or out of scope seems trivial to add while working nearby, note it or ask; don't just build it.
