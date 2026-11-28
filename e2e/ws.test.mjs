// WebSocket end-to-end suite: chat, receipts, typing, presence, reconnect, and call signaling,
// using real concurrent clients against /ws/chat?token=...
import { randomUUID } from 'node:crypto';
import {
  http, registerAndLogin, connect, handshakeStatus, redis, redisPresence, sleep,
  createRecorder, pass, fail, partial, check,
} from './lib.mjs';

const { test, save } = createRecorder('ws');
const SETTLE = 400; // let afterConnectionEstablished/Closed finish server-side

const A = await registerAndLogin('wsa');
const B = await registerAndLogin('wsb');
const C = await registerAndLogin('wsc');
// presence is contacts-only: B watches A in the presence/reconnect/block tests
await http('POST', '/contacts', { token: B.token, body: { identifier: A.phoneNumber } });

const is = (type, extra = {}) => (m) => m.type === type && Object.entries(extra).every(([k, v]) => m[k] === v);
const history = async (self, peer) =>
  (await http('GET', `/messages/${encodeURIComponent(peer.phoneNumber)}?size=200`, { token: self.token })).json ?? [];
const restPresence = async (viewer, phone) =>
  (await http('GET', `/presence/${encodeURIComponent(phone)}`, { token: viewer.token })).json;
const fmt = (m) => (m ? JSON.stringify({ type: m.type, from: m.senderPhoneNumber, to: m.recipientPhoneNumber, id: m.id, callId: m.callId, payload: m.payload }) : 'nothing');

// ---------- Handshake ----------

await test('WS handshake: no token / bad token rejected (negative)', async () => {
  const none = await handshakeStatus('');
  const bad = await handshakeStatus('?token=garbage');
  return check(none === 401 && bad === 401, `no token -> ${none}; bad token -> ${bad}`);
});

await test('WS handshake: valid token accepted', async () => {
  const s = await connect('A', A.token);
  await s.close();
  return pass('101 Switching Protocols');
});

// ---------- Chat ----------

let liveMsgId;
await test('CHAT A->B live: B receives, A gets DELIVERED, persisted', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const clientId = randomUUID();
  a.send({ type: 'CHAT', id: clientId, recipientPhoneNumber: B.phoneNumber, payload: 'hello B (live)', senderPhoneNumber: '+910000000001' });
  const sent = await a.waitFor(is('SENT', { id: clientId }));
  const got = await b.waitFor(is('CHAT', { payload: 'hello B (live)' }));
  const ack = await a.waitFor(is('DELIVERED'));
  liveMsgId = got?.id;
  const hist = await history(A, B);
  const stored = hist.find((m) => m.id === got?.id);
  await a.close(); await b.close();
  const ok = !!sent && got?.id === clientId && got.senderPhoneNumber === A.phoneNumber && ack?.id === clientId && stored?.status === 'DELIVERED';
  return check(ok,
    `A got SENT for its own id=${!!sent}; B got ${fmt(got)}; A got ${fmt(ack)}; Mongo status=${stored?.status}`,
    got?.senderPhoneNumber === A.phoneNumber ? 'Spoofed senderPhoneNumber in the payload was overwritten by the server (correct)' : 'SENDER SPOOFING POSSIBLE');
});

await test('GET /messages/{peer} is symmetric and scoped to participants', async () => {
  const fromA = await history(A, B);
  const fromB = await history(B, A);
  const fromC = await history(C, B); // C is not part of A<->B
  return check(fromA.some((m) => m.id === liveMsgId) && fromB.some((m) => m.id === liveMsgId) && !fromC.some((m) => m.id === liveMsgId),
    `A sees ${fromA.length}, B sees ${fromB.length}, C(/messages/B) sees ${fromC.length} of A<->B`);
});

await test('CHAT to offline B: saved, then behaviour on B reconnect', async () => {
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  a.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: B.phoneNumber, payload: 'while you were away' });
  const noAck = await a.expectNone(is('DELIVERED'), 1200);
  const before = (await history(A, B)).find((m) => m.payload === 'while you were away');
  const b = await connect('B', B.token);
  const pushed = await b.waitFor(is('CHAT', { payload: 'while you were away' }), 2000);
  const lateAck = await a.waitFor(is('DELIVERED'), 1000);
  const after = (await history(B, A)).find((m) => m.payload === 'while you were away');
  await a.close(); await b.close();
  if (!before) return fail('Message to offline user was not persisted');
  const evidence = `no DELIVERED to A while offline=${noAck}; stored status=${before.status}; on B reconnect: pushed=${!!pushed}, late DELIVERED to A=${!!lateAck}, status after=${after?.status}; B can fetch it via GET /messages=${!!after}`;
  return check(!!pushed && !!lateAck && lateAck.id === pushed.id && after?.status === 'DELIVERED', evidence);
});

await test('Several offline messages are replayed in send order on connect', async () => {
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const ids = [randomUUID(), randomUUID(), randomUUID()];
  for (const [i, id] of ids.entries()) {
    a.send({ type: 'CHAT', id, recipientPhoneNumber: B.phoneNumber, payload: `queued ${i}` });
    await a.waitFor(is('SENT', { id }));
  }
  const b = await connect('B', B.token);
  const got = [];
  for (let i = 0; i < ids.length; i++) got.push(await b.waitFor(is('CHAT'), 2000));
  const acks = [];
  for (let i = 0; i < ids.length; i++) acks.push(await a.waitFor(is('DELIVERED'), 2000));
  await a.close(); await b.close();
  return check(got.map((m) => m?.id).join() === ids.join() && acks.every(Boolean),
    `replayed ids in order=${got.map((m) => m?.id).join() === ids.join()}; DELIVERED acks to A=${acks.filter(Boolean).length}/${ids.length}`);
});

await test('Idempotent retry: same id from same sender is re-acked, not re-delivered', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const id = randomUUID();
  a.send({ type: 'CHAT', id, recipientPhoneNumber: B.phoneNumber, payload: 'retry me' });
  await a.waitFor(is('SENT', { id }));
  const first = await b.waitFor(is('CHAT', { id }));
  a.send({ type: 'CHAT', id, recipientPhoneNumber: B.phoneNumber, payload: 'retry me' });
  const reAck = await a.waitFor(is('SENT', { id }));
  const noDuplicate = await b.expectNone(is('CHAT', { id }), 800);
  const stored = (await history(A, B)).filter((m) => m.id === id);
  await a.close(); await b.close();
  return check(!!first && !!reAck && noDuplicate && stored.length === 1,
    `first delivered=${!!first}; retry re-acked SENT=${!!reAck}; B got it again=${!noDuplicate}; stored copies=${stored.length}`);
});

await test('Reusing another sender\'s message id is rejected (negative)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  const c = await connect('C', C.token);
  await sleep(SETTLE);
  const id = randomUUID();
  a.send({ type: 'CHAT', id, recipientPhoneNumber: B.phoneNumber, payload: 'original' });
  await b.waitFor(is('CHAT', { id }));
  c.send({ type: 'CHAT', id, recipientPhoneNumber: B.phoneNumber, payload: 'hijack' });
  const hijacked = await b.waitFor(is('CHAT', { payload: 'hijack' }), 800);
  const stored = (await history(A, B)).find((m) => m.id === id);
  await a.close(); await b.close(); await c.close();
  return check(!hijacked && stored?.payload === 'original' && stored?.senderPhoneNumber === A.phoneNumber,
    `hijack delivered=${!!hijacked}; stored message still from A with payload "${stored?.payload}"`);
});

await test('CHAT without a UUID id is rejected (negative)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  a.send({ type: 'CHAT', recipientPhoneNumber: B.phoneNumber, payload: 'no id' });
  a.send({ type: 'CHAT', id: 'not-a-uuid', recipientPhoneNumber: B.phoneNumber, payload: 'bad id' });
  const leaked = await b.waitFor((m) => m.type === 'CHAT' && /no id|bad id/.test(m.payload ?? ''), 800);
  const persisted = (await history(A, B)).some((m) => /^(no id|bad id)$/.test(m.payload ?? ''));
  await a.close(); await b.close();
  return check(!leaked && !persisted, `delivered=${!!leaked}; persisted=${persisted}`);
});

await test('GET /messages pages newest first and honours since', async () => {
  const peer = encodeURIComponent(B.phoneNumber);
  const all = await history(A, B);
  const page0 = (await http('GET', `/messages/${peer}?page=0&size=2`, { token: A.token })).json ?? [];
  const page1 = (await http('GET', `/messages/${peer}?page=1&size=2`, { token: A.token })).json ?? [];
  const since = all.length > 1
    ? (await http('GET', `/messages/${peer}?since=${encodeURIComponent(all[1].sentAt)}`, { token: A.token })).json ?? []
    : [];
  const newestFirst = all.every((m, i) => i === 0 || Date.parse(all[i - 1].sentAt) >= Date.parse(m.sentAt));
  return check(all.length >= 3 && newestFirst
      && page0.map((m) => m.id).join() === all.slice(0, 2).map((m) => m.id).join()
      && page1.map((m) => m.id).join() === all.slice(2, 4).map((m) => m.id).join()
      && since.map((m) => m.id).join() === all[0].id,
    `total=${all.length}, newest first=${newestFirst}; page0/page1 match the full list; since=<2nd newest> returned ${since.length}`);
});

await test('TYPING relay A->B (not persisted)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const countBefore = (await history(A, B)).length;
  a.send({ type: 'TYPING', recipientPhoneNumber: B.phoneNumber, payload: 'true' });
  const got = await b.waitFor(is('TYPING'));
  await sleep(200);
  const countAfter = (await history(A, B)).length;
  await a.close(); await b.close();
  return check(got?.senderPhoneNumber === A.phoneNumber && countAfter === countBefore,
    `B got ${fmt(got)}; history count ${countBefore} -> ${countAfter}`);
});

await test('SEEN from B reaches A, status -> SEEN', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  a.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: B.phoneNumber, payload: 'please read' });
  const msg = await b.waitFor(is('CHAT', { payload: 'please read' }));
  // recipientPhoneNumber deliberately wrong (C): server should route to the stored sender, not trust this
  b.send({ type: 'SEEN', id: msg.id, recipientPhoneNumber: C.phoneNumber });
  const seen = await a.waitFor(is('SEEN', { id: msg.id }));
  const stored = (await history(A, B)).find((m) => m.id === msg.id);
  await a.close(); await b.close();
  return check(seen?.senderPhoneNumber === B.phoneNumber && stored?.status === 'SEEN',
    `A got ${fmt(seen)}; Mongo status=${stored?.status}`, 'Routed to the stored sender even though the client named C as recipient');
});

await test('SEEN by non-recipient is rejected (sender itself, and third party C)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  const c = await connect('C', C.token);
  await sleep(SETTLE);
  a.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: B.phoneNumber, payload: 'not for C' });
  const msg = await b.waitFor(is('CHAT', { payload: 'not for C' }));
  await a.waitFor(is('DELIVERED'));
  c.send({ type: 'SEEN', id: msg.id, recipientPhoneNumber: A.phoneNumber });
  a.send({ type: 'SEEN', id: msg.id, recipientPhoneNumber: B.phoneNumber });
  c.send({ type: 'SEEN', id: 'does-not-exist', recipientPhoneNumber: A.phoneNumber });
  const noAckToA = await a.expectNone(is('SEEN'), 1200);
  const errC = [await c.waitFor(is('ERROR', { payload: 'SEEN_REJECTED' }), 800), await c.waitFor(is('ERROR', { payload: 'SEEN_REJECTED' }), 800)];
  const errA = await a.waitFor(is('ERROR', { payload: 'SEEN_REJECTED', id: msg.id }), 800);
  const stored = (await history(A, B)).find((m) => m.id === msg.id);
  // the sessions must survive the rejected frames
  c.send({ type: 'TYPING', recipientPhoneNumber: A.phoneNumber });
  const cStillAlive = !!(await a.waitFor(is('TYPING', { senderPhoneNumber: C.phoneNumber })));
  await a.close(); await b.close(); await c.close();
  return check(noAckToA && stored?.status === 'DELIVERED' && cStillAlive && errC.every(Boolean) && !!errA,
    `no SEEN reached A=${noAckToA}; status stayed ${stored?.status}; ERROR SEEN_REJECTED to C=${errC.filter(Boolean).length}/2, to A=${!!errA}; sockets alive=${cStillAlive}`);
});

await test('DELIVERED sent by a client is ignored (negative)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  b.send({ type: 'DELIVERED', id: liveMsgId, recipientPhoneNumber: A.phoneNumber });
  const none = await a.expectNone(is('DELIVERED'), 1000);
  const err = await b.waitFor(is('ERROR', { payload: 'SERVER_GENERATED_ONLY', id: liveMsgId }), 500);
  await a.close(); await b.close();
  return check(none && !!err, `forged DELIVERED reached A=${!none}; B got ERROR SERVER_GENERATED_ONLY=${!!err}`);
});

await test('Malformed frames do not kill the socket', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const noRecipientId = randomUUID();
  a.ws.send('not json');
  a.send({ type: 'NOT_A_TYPE', recipientPhoneNumber: B.phoneNumber, callId: 'x1' });
  a.send({ type: 'CHAT', id: noRecipientId, payload: 'no recipient' });
  a.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: B.phoneNumber, payload: 'still alive' });
  const got = await b.waitFor(is('CHAT', { payload: 'still alive' }));
  const errs = [
    await a.waitFor(is('ERROR', { payload: 'MALFORMED_FRAME' }), 500),
    await a.waitFor(is('ERROR', { payload: 'UNKNOWN_TYPE', callId: 'x1' }), 500),
    await a.waitFor(is('ERROR', { payload: 'MISSING_RECIPIENT', id: noRecipientId }), 500),
  ];
  const aAlive = !a.closed;
  await a.close(); await b.close();
  return check(!!got && aAlive && errs.every(Boolean),
    `follow-up CHAT delivered=${!!got}; sender socket still open=${aAlive}; ERROR frames (malformed, unknown type, missing recipient)=${errs.map((e) => !!e).join(',')}`);
});

await test('CHAT to a non-existent phone number', async () => {
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const id = randomUUID();
  a.send({ type: 'CHAT', id, recipientPhoneNumber: '+910000000999', payload: 'into the void' });
  const err = await a.waitFor(is('ERROR', { id }), 1000);
  const self = randomUUID();
  a.send({ type: 'CHAT', id: self, recipientPhoneNumber: A.phoneNumber, payload: 'note to self' });
  const selfErr = await a.waitFor(is('ERROR', { id: self }), 1000);
  const hist = (await http('GET', `/messages/${encodeURIComponent('+910000000999')}`, { token: A.token })).json ?? [];
  const noSent = await a.expectNone(is('SENT', { id }), 300);
  await a.close();
  return check(err?.payload === 'UNKNOWN_RECIPIENT' && selfErr?.payload === 'SELF_RECIPIENT' && hist.length === 0 && noSent,
    `unregistered -> ${fmt(err)}; to self -> ${selfErr?.payload}; persisted=${hist.length}; SENT=${!noSent}`);
});

await test('CHAT with empty / huge payload', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const emptyId = randomUUID();
  a.send({ type: 'CHAT', id: emptyId, recipientPhoneNumber: B.phoneNumber });
  const emptyErr = await a.waitFor(is('ERROR', { id: emptyId }), 1000);
  const bigId = randomUUID();
  a.send({ type: 'CHAT', id: bigId, recipientPhoneNumber: B.phoneNumber, payload: 'x'.repeat(200_000) });
  const bigErr = await a.waitFor(is('ERROR', { id: bigId }), 2000);
  const delivered = await b.waitFor(is('CHAT'), 300);
  // the oversized frame must not have killed the connection
  a.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: B.phoneNumber, payload: 'after big' });
  const after = await b.waitFor(is('CHAT', { payload: 'after big' }), 1500);
  // SDP offers are often > 8 KB (Tomcat's default buffer): a 20 KB payload must get through
  const sdpId = randomUUID();
  a.send({ type: 'CHAT', id: sdpId, recipientPhoneNumber: B.phoneNumber, payload: 'y'.repeat(20_000) });
  const mid = await b.waitFor(is('CHAT', { id: sdpId }), 1500);
  await a.close(); await b.close();
  return check(emptyErr?.payload === 'MISSING_PAYLOAD' && bigErr?.payload === 'PAYLOAD_TOO_LARGE' && !delivered && !!after && !!mid,
    `null payload -> ${emptyErr?.payload}; 200 KB -> ${bigErr?.payload}; socket alive after=${!!after}; 20 KB delivered=${!!mid}`);
});

// ---------- Presence ----------

await test('Presence online/offline in Redis', async () => {
  const before = await redisPresence(A.phoneNumber);
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const during = await redisPresence(A.phoneNumber);
  let ttl = null;
  try { ttl = await redis('TTL', `presence:online:${A.phoneNumber}`); } catch { /* redis not reachable */ }
  const restDuring = await restPresence(B, A.phoneNumber);
  await a.close();
  await sleep(SETTLE);
  const after = await redisPresence(A.phoneNumber);
  const restAfter = await restPresence(B, A.phoneNumber);
  const redisOk = during.source === 'redis'
    ? during.online === true && after.online === false && !!after.lastSeen
    : null;
  const restOk = restDuring?.online === true && restAfter?.online === false && !!restAfter?.lastSeenAt;
  const evidence = `${during.source}: online during=${during.online} (TTL ${ttl}s), after=${after.online}, lastseen=${after.lastSeen}; REST: during=${restDuring?.online}, after=${restAfter?.online}, lastSeenAt=${restAfter?.lastSeenAt}`;
  if (redisOk === null) return restOk ? partial(evidence, 'Redis not reachable directly; verified through GET /presence only') : fail(evidence);
  // the online key must expire on its own (refreshed by the server heartbeat), so a crashed server can't leave users online forever
  return check(redisOk && restOk && ttl > 0, evidence);
});

// ---------- Reconnect ----------

await test('Reconnect: A connects twice, OLD socket closes -> A still reachable/online?', async () => {
  const b = await connect('B', B.token);
  const a1 = await connect('A1', A.token);
  await sleep(SETTLE);
  const a2 = await connect('A2', A.token);
  await sleep(SETTLE);

  b.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: A.phoneNumber, payload: 'both open' });
  const toNew = await a2.waitFor(is('CHAT', { payload: 'both open' }), 1500);
  const toOld = await a1.waitFor(is('CHAT', { payload: 'both open' }), 300);
  await b.waitFor(is('DELIVERED'), 800); // consume the ack for 'both open' so it can't be mistaken for the next one

  await a1.close();
  await sleep(SETTLE);
  const presence = await redisPresence(A.phoneNumber);
  const rest = await restPresence(B, A.phoneNumber);
  b.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: A.phoneNumber, payload: 'after old closed' });
  const afterClose = await a2.waitFor(is('CHAT', { payload: 'after old closed' }), 1500);
  const bAck = await b.waitFor(is('DELIVERED'), 800);
  const stored = (await history(B, A)).find((m) => m.payload === 'after old closed');
  const a2Open = !a2.closed;
  await a2.close(); await b.close();

  const evidence = `while both open: new socket got msg=${!!toNew}, old got msg=${!!toOld}. After closing OLD: new socket still open=${a2Open}, received B's msg=${!!afterClose}, B got DELIVERED=${!!bAck}, stored status=${stored?.status}, Redis online=${presence.online}, REST online=${rest?.online}`;
  if (afterClose && rest?.online) return pass(evidence);
  return fail(evidence,
    'Closing the old socket runs afterConnectionClosed, which removes the registry entry by phone number (not by session) and deletes the presence key, so the live new socket is orphaned: A looks offline and silently stops receiving messages/calls until it reconnects again.');
});

// ---------- Calls ----------

await test('Call happy path: REQUEST -> ACCEPT -> OFFER/ANSWER/ICE -> END', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  const steps = [];
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId, payload: 'video' });
  const ring = await b.waitFor(is('CALL_REQUEST', { callId })); steps.push(`ring:${!!ring && ring.senderPhoneNumber === A.phoneNumber}`);
  b.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: A.phoneNumber, callId });
  const acc = await a.waitFor(is('CALL_ACCEPT', { callId })); steps.push(`accept:${!!acc}`);
  a.send({ type: 'OFFER', recipientPhoneNumber: B.phoneNumber, callId, payload: 'v=0 sdp-offer' });
  const off = await b.waitFor(is('OFFER', { callId })); steps.push(`offer:${off?.payload === 'v=0 sdp-offer'}`);
  b.send({ type: 'ANSWER', recipientPhoneNumber: A.phoneNumber, callId, payload: 'v=0 sdp-answer' });
  const ans = await a.waitFor(is('ANSWER', { callId })); steps.push(`answer:${ans?.payload === 'v=0 sdp-answer'}`);
  a.send({ type: 'ICE_CANDIDATE', recipientPhoneNumber: B.phoneNumber, callId, payload: 'cand-a' });
  b.send({ type: 'ICE_CANDIDATE', recipientPhoneNumber: A.phoneNumber, callId, payload: 'cand-b' });
  const iceB = await b.waitFor(is('ICE_CANDIDATE', { callId, payload: 'cand-a' }));
  const iceA = await a.waitFor(is('ICE_CANDIDATE', { callId, payload: 'cand-b' })); steps.push(`ice:${!!iceA && !!iceB}`);
  a.send({ type: 'CALL_END', recipientPhoneNumber: B.phoneNumber, callId, payload: 'hangup' });
  const end = await b.waitFor(is('CALL_END', { callId })); steps.push(`end:${!!end}`);
  b.send({ type: 'ICE_CANDIDATE', recipientPhoneNumber: A.phoneNumber, callId, payload: 'late' });
  const lateIgnored = await a.expectNone(is('ICE_CANDIDATE', { callId }), 800); steps.push(`post-end signal dropped:${lateIgnored}`);
  const noChatPersisted = !(await history(A, B)).some((m) => m.type !== 'CHAT');
  await a.close(); await b.close();
  return check(steps.every((s) => s.endsWith('true')) && noChatPersisted, steps.join(', ') + `; signaling not persisted=${noChatPersisted}`);
});

await test('Call signaling requires recipientPhoneNumber even when the server ignores it', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  await b.waitFor(is('CALL_REQUEST', { callId }));
  b.send({ type: 'CALL_ACCEPT', callId }); // no recipient: the callee is derived from call state anyway
  const acc = await a.waitFor(is('CALL_ACCEPT', { callId }), 1000);
  a.send({ type: 'CALL_END', recipientPhoneNumber: B.phoneNumber, callId });
  await a.close(); await b.close();
  return check(!!acc, `CALL_ACCEPT without recipientPhoneNumber relayed to the caller=${!!acc}`, 'The peer is derived from CallState');
});

await test('Call reject', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  await b.waitFor(is('CALL_REQUEST', { callId }));
  a.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: B.phoneNumber, callId }); // caller accepting own call
  const selfAccept = await b.expectNone(is('CALL_ACCEPT', { callId }), 700);
  b.send({ type: 'CALL_REJECT', recipientPhoneNumber: A.phoneNumber, callId });
  const rej = await a.waitFor(is('CALL_REJECT', { callId }));
  a.send({ type: 'OFFER', recipientPhoneNumber: B.phoneNumber, callId, payload: 'sdp' });
  const offerDropped = await b.expectNone(is('OFFER', { callId }), 700);
  await a.close(); await b.close();
  return check(selfAccept && !!rej && offerDropped,
    `caller self-accept blocked=${selfAccept}; A got CALL_REJECT=${!!rej}; OFFER after reject dropped=${offerDropped}`);
});

await test('Call to offline callee keeps ringing and is replayed when the callee connects', async () => {
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: C.phoneNumber, callId, payload: 'audio' });
  const noEarlyEnd = await a.expectNone(is('CALL_END', { callId }), 800);
  const c = await connect('C', C.token); // e.g. woken by the call push
  const replayed = await c.waitFor(is('CALL_REQUEST', { callId }), 1500);
  c.send({ type: 'CALL_ACCEPT', callId });
  const accepted = await a.waitFor(is('CALL_ACCEPT', { callId }), 1500);
  a.send({ type: 'CALL_END', callId });
  await c.waitFor(is('CALL_END', { callId }), 1000);
  await a.close(); await c.close();
  return check(noEarlyEnd && replayed?.senderPhoneNumber === A.phoneNumber && replayed?.payload === 'audio' && !!accepted,
    `no immediate CALL_END=${noEarlyEnd}; replay on connect=${fmt(replayed)}; accept reached A=${!!accepted}`,
    'Push stub logs [PUSH-STUB] for the offline callee (real FCM needs FIREBASE_CREDENTIALS_PATH)');
});

await test('Call to offline callee that never connects ends as "missed"', async () => {
  const timeoutMs = Number(process.env.RING_TIMEOUT_SECONDS ?? 45) * 1000;
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: C.phoneNumber, callId });
  const missed = await a.waitFor(is('CALL_END', { callId }), timeoutMs + 2000);
  await a.close();
  // C connecting afterwards must not be rung for the dead call
  const c = await connect('C', C.token);
  const staleRing = await c.waitFor(is('CALL_REQUEST', { callId }), 600);
  await c.close();
  return check(missed?.payload === 'missed' && !staleRing, `A got ${fmt(missed)}; stale ring after timeout=${!!staleRing}`);
});

await test('Mid-call disconnect: other side gets CALL_END, state cleaned', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  await b.waitFor(is('CALL_REQUEST', { callId }));
  b.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: A.phoneNumber, callId });
  await a.waitFor(is('CALL_ACCEPT', { callId }));
  await b.close();
  const end = await a.waitFor(is('CALL_END', { callId }));
  // ringing-phase disconnect by the caller
  const b2 = await connect('B', B.token);
  await sleep(SETTLE);
  const callId2 = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId: callId2 });
  await b2.waitFor(is('CALL_REQUEST', { callId: callId2 }));
  await a.close();
  const end2 = await b2.waitFor(is('CALL_END', { callId: callId2 }));
  await b2.close();
  return check(end?.payload === 'peer disconnected' && !!end2,
    `active call: A got ${fmt(end)}; ringing call, caller dropped: B got CALL_END=${!!end2}`);
});

await test('Non-participant cannot inject into a call (negative)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  const c = await connect('C', C.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  await b.waitFor(is('CALL_REQUEST', { callId }));
  c.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: A.phoneNumber, callId });
  c.send({ type: 'OFFER', recipientPhoneNumber: B.phoneNumber, callId, payload: 'evil sdp' });
  c.send({ type: 'CALL_END', recipientPhoneNumber: B.phoneNumber, callId });
  c.send({ type: 'CALL_REQUEST', recipientPhoneNumber: A.phoneNumber, callId }); // hijack existing callId
  const cErrors = [];
  for (let i = 0; i < 4; i++) cErrors.push((await c.waitFor(is('ERROR', { callId }), 800))?.payload);
  const aClean = await a.expectNone((m) => m.callId === callId, 900);
  const bClean = await b.expectNone((m) => m.callId === callId, 300);
  b.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: A.phoneNumber, callId });
  const stillWorks = await a.waitFor(is('CALL_ACCEPT', { callId }));
  a.send({ type: 'CALL_END', recipientPhoneNumber: B.phoneNumber, callId });
  await a.close(); await b.close(); await c.close();
  const expected = ['CALL_NOT_FOUND', 'CALL_NOT_FOUND', 'CALL_NOT_FOUND', 'CALL_ID_IN_USE'];
  return check(aClean && bClean && !!stillWorks && cErrors.join() === expected.join(),
    `nothing from C reached A=${aClean} or B=${bClean}; real call unaffected=${!!stillWorks}; C got ERRORs ${cErrors.join(',')}`);
});

await test('Calling yourself (negative)', async () => {
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: A.phoneNumber, callId });
  const selfRing = await a.waitFor(is('CALL_REQUEST', { callId }), 1000);
  const selfErr = await a.waitFor(is('ERROR', { callId }), 500);
  let selfAccepted = null;
  if (selfRing) {
    a.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: A.phoneNumber, callId });
    selfAccepted = await a.waitFor(is('CALL_ACCEPT', { callId }), 800);
    a.send({ type: 'CALL_END', recipientPhoneNumber: A.phoneNumber, callId });
  }
  await a.close();
  return selfRing
    ? fail(`A received its own CALL_REQUEST; self CALL_ACCEPT relayed=${!!selfAccepted}`, 'No caller != callee check: a self-call is registered, rings yourself, and can be accepted')
    : check(selfErr?.payload === 'SELF_RECIPIENT', `self call not rung; A got ${fmt(selfErr)}`);
});

await test('Call to an unregistered number is an ERROR', async () => {
  const a = await connect('A', A.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: '+910000000999', callId });
  const err = await a.waitFor(is('ERROR', { callId }), 1000);
  await a.close();
  return check(err?.payload === 'UNKNOWN_RECIPIENT', `A got ${fmt(err)}`);
});

await test('Unanswered call times out as "missed" for both sides', async () => {
  const timeoutMs = Number(process.env.RING_TIMEOUT_SECONDS ?? 45) * 1000;
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  const ring = await b.waitFor(is('CALL_REQUEST', { callId }));
  const early = await a.expectNone(is('CALL_END', { callId }), Math.min(1000, timeoutMs / 2));
  const missedA = await a.waitFor(is('CALL_END', { callId }), timeoutMs + 2000);
  const missedB = await b.waitFor(is('CALL_END', { callId }), 1000);
  b.send({ type: 'CALL_ACCEPT', callId }); // too late: the call is gone
  const lateAccept = await a.expectNone(is('CALL_ACCEPT', { callId }), 600);
  await a.close(); await b.close();
  return check(!!ring && early && missedA?.payload === 'missed' && missedB?.payload === 'missed' && lateAccept,
    `B rung=${!!ring}; no early end=${early}; after ~${timeoutMs / 1000}s A got ${fmt(missedA)}, B got ${fmt(missedB)}; late accept ignored=${lateAccept}`);
});

await test('Second call while callee is busy (negative)', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  const c = await connect('C', C.token);
  await sleep(SETTLE);
  const call1 = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId: call1 });
  await b.waitFor(is('CALL_REQUEST', { callId: call1 }));
  b.send({ type: 'CALL_ACCEPT', recipientPhoneNumber: A.phoneNumber, callId: call1 });
  await a.waitFor(is('CALL_ACCEPT', { callId: call1 }));

  const call2 = randomUUID();
  c.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId: call2 });
  const secondRing = await b.waitFor(is('CALL_REQUEST', { callId: call2 }), 1000);
  const busySignal = await c.waitFor((m) => m.callId === call2 && (m.type === 'CALL_REJECT' || m.type === 'CALL_END'), 500);

  // B drops: does cleanup notify both A (call1) and C (call2)?
  await b.close();
  const endA = await a.waitFor(is('CALL_END', { callId: call1 }), 1500);
  const endC = await c.waitFor(is('CALL_END', { callId: call2 }), 1500);
  // whichever call was not cleaned up is still in the registry: probe it by trying to relay on it
  const b2 = await connect('B', B.token);
  await sleep(SETTLE);
  let orphan = 'none';
  for (const [peer, id] of [[a, call1], [c, call2]]) {
    b2.send({ type: 'ICE_CANDIDATE', recipientPhoneNumber: 'x', callId: id, payload: 'probe' });
    if (await peer.waitFor(is('ICE_CANDIDATE', { callId: id }), 600)) orphan = id === call1 ? 'call1 (A<->B)' : 'call2 (C->B)';
  }
  await a.close(); await b2.close(); await c.close();

  const evidence = `second ring reached busy B=${!!secondRing}; C got ${fmt(busySignal)}; after B disconnect: A got CALL_END=${!!endA}; orphaned call still relaying=${orphan}`;
  return check(!secondRing && busySignal?.type === 'CALL_REJECT' && busySignal?.payload === 'busy' && !!endA && orphan === 'none', evidence);
});

await test('Duplicate callId rejected', async () => {
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  const callId = randomUUID();
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  await b.waitFor(is('CALL_REQUEST', { callId }));
  a.send({ type: 'CALL_REQUEST', recipientPhoneNumber: B.phoneNumber, callId });
  const dup = await b.expectNone(is('CALL_REQUEST', { callId }), 800);
  a.send({ type: 'CALL_END', recipientPhoneNumber: B.phoneNumber, callId });
  await a.close(); await b.close();
  return check(dup, `second CALL_REQUEST with same callId suppressed=${dup}`);
});

// ---------- Blocking ----------

await test('Blocked user messaging / calling the blocker (negative)', async () => {
  // A blocks B
  const add = await http('POST', '/contacts', { token: A.token, body: { identifier: B.phoneNumber } });
  const blk = await http('PATCH', `/contacts/${add.json?.contactId}/block`, { token: A.token });
  const a = await connect('A', A.token);
  const b = await connect('B', B.token);
  await sleep(SETTLE);
  b.send({ type: 'CHAT', id: randomUUID(), recipientPhoneNumber: A.phoneNumber, payload: 'you blocked me?' });
  const looksSent = await b.waitFor(is('SENT'), 1200); // the blocked sender sees an ordinary SENT ack...
  const neverDelivered = await b.expectNone(is('DELIVERED'), 600); // ...that never becomes DELIVERED
  const chat = await a.waitFor(is('CHAT', { payload: 'you blocked me?' }), 600);
  const persisted = (await history(A, B)).some((m) => m.payload === 'you blocked me?');
  b.send({ type: 'TYPING', recipientPhoneNumber: A.phoneNumber });
  const typing = await a.waitFor(is('TYPING', { senderPhoneNumber: B.phoneNumber }), 800);
  const callId = randomUUID();
  b.send({ type: 'CALL_REQUEST', recipientPhoneNumber: A.phoneNumber, callId });
  const ring = await a.waitFor(is('CALL_REQUEST', { callId }), 1200);
  // what an unavailable callee produces: no answer, then CALL_END "missed" at the ring timeout
  const callerView = await b.waitFor(is('CALL_END', { callId }), Number(process.env.RING_TIMEOUT_SECONDS ?? 45) * 1000 + 2000);
  const pres = await restPresence(B, A.phoneNumber);
  await a.close(); await b.close();
  const evidence = `blocked=${blk.json?.blocked}; B->A CHAT: B got SENT=${!!looksSent}, never DELIVERED=${neverDelivered}, A received=${!!chat}, persisted=${persisted}; TYPING delivered=${!!typing}; CALL_REQUEST rang A=${!!ring}, B saw CALL_END "${callerView?.payload}"; B sees A online=${pres?.online} lastSeenAt=${pres?.lastSeenAt}`;
  const hidden = pres?.online === false && pres?.lastSeenAt == null;
  return check(!!looksSent && neverDelivered && !chat && !persisted && !typing && !ring && callerView?.payload === 'missed' && hidden,
    evidence, 'Blocking is silent: the blocked user sees exactly what an offline user would produce');
});

save();
process.exit(0);
