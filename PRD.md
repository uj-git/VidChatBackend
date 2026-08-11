# VidChat — Product Requirements Document

## What this is
A WhatsApp-style real-time chat + calling backend, built as a personal resume project to demonstrate backend engineering depth — deliberately in **Java/Spring Boot**, not Go (the developer's day job stack) or Kotlin (their Android day-to-day), specifically to prove ecosystem breadth. Stack: Java 21, Spring Boot 3.5.16, PostgreSQL (relational), MongoDB (planned, chat messages), Redis (planned, presence).

## Identity model
- **Phone number** is the primary identifier (WhatsApp-style), required + unique.
- **Username** is mandatory at registration, immutable after (no "change username" endpoint exists yet — would need its own explicit design if added).
- **Email** and **displayName** are optional, filled in later via profile completion (`PUT /users/me`).
- Login accepts phone number **or** username via a single `identifier` field.
- Auth is **password-based** for now (not OTP) — see `Decisions.md` for why, and how the architecture keeps an OTP swap feasible later without this being a red herring for Claude Code to "helpfully" implement unprompted.

## v1 Scope — what a complete v1 looks like

### Already built and tested (do not rebuild from scratch — read the actual code first)
- Auth: register, login (phone or username)
- Profile: get/update own profile, get another user's profile by ID
- Contacts: add (by username/phone/email), list, favorite, block, remove — all ownership-checked
- WebSocket connection layer: JWT validated at handshake, identity attached to session — but **no message routing or persistence yet**, just connect/echo/disconnect logging

### Still to build, in this order (see `Roadmap.md` for the reasoning behind the order)
1. Session registry (identity → active WebSocketSession)
2. Real-time text messaging: routed to a specific recipient, persisted (MongoDB)
3. Typing indicators
4. Delivered / Seen receipts
5. Presence (online/offline, last seen) — Redis
6. 1:1 audio call (WebRTC signaling: offer/answer/ICE candidate relay)
7. 1:1 video call (same signaling infrastructure, different media constraints — client-side, not a backend distinction)
8. STUN/TURN server config endpoint (`GET /calls/ice-servers`)
9. Disconnect-during-call handling (notify peer, clean up call state)
10. Push notifications for incoming messages/calls when app is backgrounded (FCM)

## Explicitly deferred to v2 (not v1 — do not build unless asked)
- Group text chat
- Contact sync via phone book (hash-then-match design already decided: client hashes phone numbers with SHA-256 before upload, server matches against precomputed hashes of registered users, raw contacts never leave the device or get stored server-side)
- Media messages (images, voice notes, files)

## Explicitly out of scope (not deferred — a conscious cut, not a gap)
- **Group audio/video calls** — would require SFU media server infrastructure (e.g., mediasoup/Janus/LiveKit), a fundamentally different architecture from 1:1 peer-to-peer signaling. Documented as a known limitation, not silently missing.
- Multi-device support (single active session model is fine)
- Message edit, delete-for-everyone, reactions, reply-to-message — polish features, not core-skill-proving, cut deliberately to protect timeline

## Non-negotiable constraints for whoever builds the rest of this
- Do not reintroduce Go or Kotlin anywhere in this backend — the entire point of this project is to prove Java/Spring depth as a distinct skill from the other two.
- Do not silently expand scope beyond this document. If something in "deferred" or "out of scope" seems trivial to add while working nearby, don't — ask or note it, don't just do it.
