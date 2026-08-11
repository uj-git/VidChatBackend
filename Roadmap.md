# VidChat — Build Roadmap

The order below isn't arbitrary — chat is built *before* calling specifically because several pieces chat needs are exact prerequisites for calling, not parallel work. Building them once, for chat, and reusing them for calling avoids duplicating infrastructure. Don't reorder this without understanding why each step feeds the next.

## Phase A — Real-time chat (build this first, completely, before touching calling)

### A1. Session registry
An in-memory map (`ConcurrentHashMap<String phoneNumber, WebSocketSession>`), populated in `afterConnectionEstablished`, removed in `afterConnectionClosed`. This is the foundational piece — without it, there's no way to look up "which connection belongs to this specific other user" to route anything to them. **This exact registry will be reused as-is for call signaling in Phase B — don't build a chat-specific version and a separate calling-specific version.**

### A2. Message protocol
Define a JSON message shape with at least a `type` field (e.g., `"chat"`, later `"typing"`, `"delivered"`, `"seen"`), a `recipientId`/`recipientPhoneNumber`, and a `payload`. Decide this shape deliberately — it's the contract the Android client will be built against.

### A3. Routing
When a message arrives, look up the recipient in the session registry (A1) and forward the payload to *that* session specifically — not broadcast to all connected sessions. This exact routing pattern is what call signaling (offer/answer/ICE) will reuse in Phase B with a different payload shape.

### A4. Message persistence (MongoDB)
Persist sent messages so chat history survives reconnects/app restarts. This is genuinely chat-specific — calling doesn't need message persistence in the same way (call *events* might be logged later, but that's a v2 concern, not required for calling to function).

### A5. Typing indicators
Built on top of A3's routing — a lightweight message type, no persistence needed (ephemeral, not meaningful after the fact).

### A6. Delivered / Seen receipts
Two-state tracking per message — delivered (reached recipient's device/session) and seen (recipient actually viewed it). Needs its own event types routed the same way as A3.

### A7. Presence (Redis)
Online/offline status and last-seen timestamp. Naturally plugs into the same connect/disconnect lifecycle hooks already used for the session registry (A1) — a good example of one lifecycle event feeding multiple features.

## Phase B — 1:1 audio/video calling (only after Phase A is complete and tested)

Read `PRD.md` for the reminder that **audio/video media itself never touches the backend** — the backend's job is entirely signaling (helping two clients exchange the metadata needed to establish a direct peer-to-peer connection), not media relay.

### B1. Signaling message types, routed via the Phase A3 mechanism
`call-request`, `call-accept`, `call-reject`, `offer`, `answer`, `ice-candidate`, `call-end` — same routing pattern as chat messages, different payload shapes. If A1–A3 were built generically (not hardcoded to "chat only"), this phase should require very little new routing infrastructure.

### B2. Call state tracking
An in-memory map tracking active/ringing calls (e.g., keyed by a generated call ID, holding both participants' identities and current state). Needed to prevent double-ringing, stray "answer" messages for already-ended calls, etc. This is the one genuinely new piece of infrastructure in this phase — not a reuse of chat's plumbing.

### B3. STUN/TURN configuration endpoint
`GET /calls/ice-servers` (or similar) — returns the STUN/TURN server list the client should use for NAT traversal. Requires either self-hosting (e.g., `coturn`) or a managed provider (Twilio, Xirsys have low-cost tiers). Easy to forget, and its absence causes calls to mysteriously fail across real-world networks while working fine on the same WiFi — a classic WebRTC gotcha worth testing for explicitly, not just assuming same-network testing is sufficient.

### B4. Disconnect-during-call handling
`afterConnectionClosed` needs to check (via B2's state) whether the disconnecting session was in an active call, and if so, notify the other participant and clean up the call state.

### B5. Push notifications for incoming calls (and messages)
FCM integration for waking a backgrounded app on an incoming call/message. Deliberately sequenced **last** — get the core signaling flow working with both clients in the foreground first, then layer notifications on top, rather than debugging two new systems (signaling + push) simultaneously.

## What "done" looks like for each phase
Don't consider a phase complete based on code review alone — each phase should be validated the same way Auth/Profile/Contacts were: real requests/connections from at least two distinct authenticated clients, positive and negative cases both confirmed, before moving to the next phase.
