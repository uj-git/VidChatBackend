// REST end-to-end suite: auth, profile, device token, contacts, messages, presence, ICE servers.
import { http, registerAndLogin, uniquePhone, RUN_ID, createRecorder, pass, fail, check } from './lib.mjs';

const { test, save } = createRecorder('rest');
const brief = (r) => `${r.status} ${r.text.slice(0, 160)}`;

const A = await registerAndLogin('a');
const B = await registerAndLogin('b');
const C = await registerAndLogin('c');

// ---------- Auth ----------

await test('Register user A and B', async () => check(
  A.reg.status === 201 && B.reg.status === 201 && !!A.reg.json.token && A.reg.json.profileComplete === false,
  `A: ${A.reg.status} userId=${A.reg.json.userId}; B: ${B.reg.status} userId=${B.reg.json.userId}; token issued, profileComplete=false`,
));

await test('Login by username', async () => check(A.login.status === 200 && !!A.login.json.token, `POST /auth/login {identifier: username} -> ${A.login.status}`));

await test('Login by phone number', async () => {
  const r = await http('POST', '/auth/login', { body: { identifier: B.phoneNumber, password: B.password } });
  return check(r.status === 200 && r.json?.phoneNumber === B.phoneNumber, `identifier=phone -> ${brief(r)}`);
});

await test('Login with wrong password (negative)', async () => {
  const r = await http('POST', '/auth/login', { body: { identifier: A.username, password: 'wrongpass123' } });
  return check(r.status === 401, brief(r));
});

await test('Login with unknown user (negative)', async () => {
  const r = await http('POST', '/auth/login', { body: { identifier: 'nobody_' + RUN_ID, password: 'whatever123' } });
  return check(r.status === 401 && r.json?.error === 'Invalid credentials', brief(r), 'Same message as wrong password: no user enumeration via login');
});

await test('Duplicate register: same phone (negative)', async () => {
  const r = await http('POST', '/auth/register', { body: { phoneNumber: A.phoneNumber, username: 'dup_' + RUN_ID, password: 'Passw0rd!e2e' } });
  return check(r.status === 400 && /Phone number already registered/.test(r.text), brief(r));
});

await test('Duplicate register: same username (negative)', async () => {
  const r = await http('POST', '/auth/register', { body: { phoneNumber: uniquePhone(), username: A.username, password: 'Passw0rd!e2e' } });
  return check(r.status === 400 && /Username already taken/.test(r.text), brief(r));
});

await test('Register validation: bad phone / short password / bad username (negative)', async () => {
  const r = await http('POST', '/auth/register', { body: { phoneNumber: 'abc', username: 'a!', password: 'short' } });
  const fields = Object.keys(r.json ?? {}).sort().join(',');
  return check(r.status === 400 && fields === 'password,phoneNumber,username', `${r.status} field errors: ${fields}`);
});

await test('Register with 16-char phone (+ and 15 digits) (edge)', async () => {
  // regex ^\+?[0-9]{10,15}$ allows 16 chars total, but the users.phone_number column is length 15
  const phone = '+1' + String(Date.now()).padStart(14, '0').slice(-14);
  const r = await http('POST', '/auth/register', { body: { phoneNumber: phone, username: 'long_' + RUN_ID, password: 'Passw0rd!e2e' } });
  if (r.status === 201) return pass(`${phone} (${phone.length} chars) -> 201`);
  if (r.status === 400) return pass(`${phone} -> ${brief(r)}`, 'Rejected cleanly');
  return fail(`${phone} (${phone.length} chars) -> ${brief(r)}`,
    'Validation regex allows 16 chars but DB column is varchar(15). The DB exception is unhandled, and because /error is not permitted in SecurityConfig the client sees 401 Unauthorized instead of a 400/500');
});

await test('Concurrent duplicate register (race)', async () => {
  const body = { phoneNumber: uniquePhone(), username: 'race_' + RUN_ID, password: 'Passw0rd!e2e' };
  const rs = await Promise.all([1, 2, 3].map(() => http('POST', '/auth/register', { body })));
  const statuses = rs.map((r) => r.status).sort();
  const created = statuses.filter((s) => s === 201).length;
  // losers get 400 (lost at the existsBy check) or 409 (lost at the DB unique constraint); never 401/500
  if (created === 1 && statuses.every((s) => s === 201 || s === 400 || s === 409)) return pass(`statuses ${statuses.join(',')}`);
  return fail(`3 parallel identical registers -> statuses ${statuses.join(',')}`,
    'Exactly one 201 expected, losers 400/409');
});

// ---------- Auth guard ----------

await test('No token on protected endpoint (negative)', async () => {
  const r = await http('GET', '/users/me');
  return check(r.status === 401, brief(r));
});

await test('Garbage / tampered token (negative)', async () => {
  const r1 = await http('GET', '/users/me', { rawToken: 'Bearer not.a.jwt' });
  const tampered = A.token.slice(0, -4) + (A.token.endsWith('AAAA') ? 'BBBB' : 'AAAA');
  const r2 = await http('GET', '/users/me', { token: tampered });
  return check(r1.status === 401 && r2.status === 401, `garbage -> ${r1.status}; tampered signature -> ${r2.status}`);
});

// ---------- Profile ----------

await test('GET /users/me', async () => {
  const r = await http('GET', '/users/me', { token: A.token });
  return check(r.status === 200 && r.json?.phoneNumber === A.phoneNumber && r.json?.username === A.username && !('password' in (r.json ?? {})),
    brief(r), 'No password hash in response');
});

await test('PUT /users/me (update profile)', async () => {
  const body = { email: `a_${RUN_ID}@e2e.test`, displayName: 'Alice E2E' };
  const r = await http('PUT', '/users/me', { token: A.token, body });
  const again = await http('GET', '/users/me', { token: A.token });
  const relogin = await http('POST', '/auth/login', { body: { identifier: A.username, password: A.password } });
  return check(r.status === 200 && again.json?.displayName === 'Alice E2E' && relogin.json?.profileComplete === true,
    `PUT -> ${r.status}; GET shows displayName=${again.json?.displayName}; login now profileComplete=${relogin.json?.profileComplete}`);
});

await test('PUT /users/me with email owned by another user (negative)', async () => {
  const r = await http('PUT', '/users/me', { token: B.token, body: { email: `a_${RUN_ID}@e2e.test`, displayName: 'Bob' } });
  return check(r.status === 400 && /Email already in use/.test(r.text), brief(r));
});

await test('PUT /users/me validation (negative)', async () => {
  const r = await http('PUT', '/users/me', { token: B.token, body: { email: 'not-an-email', displayName: '' } });
  return check(r.status === 400, brief(r));
});

await test('PUT /users/me/device-token', async () => {
  const ok = await http('PUT', '/users/me/device-token', { token: B.token, body: { deviceToken: 'e2e-fake-fcm-token' } });
  const blank = await http('PUT', '/users/me/device-token', { token: B.token, body: { deviceToken: '' } });
  const cleared = await http('DELETE', '/users/me/device-token', { token: B.token });
  const unauth = await http('DELETE', '/users/me/device-token');
  return check(ok.status === 204 && blank.status === 400 && cleared.status === 204 && unauth.status === 401,
    `valid -> ${ok.status}; blank -> ${blank.status}; DELETE (logout) -> ${cleared.status}; DELETE without token -> ${unauth.status}`,
    'Without FIREBASE_CREDENTIALS_PATH pushes are logged as [PUSH-STUB], not sent');
});

// ---------- Contacts ----------

let contactAB;
await test('Add contact (by phone, username)', async () => {
  const r1 = await http('POST', '/contacts', { token: A.token, body: { identifier: B.phoneNumber } });
  const r2 = await http('POST', '/contacts', { token: A.token, body: { identifier: C.username } });
  contactAB = r1.json?.contactId;
  return check(r1.status === 201 && r2.status === 201 && r1.json?.blocked === false && r1.json?.favorite === false,
    `by phone -> ${r1.status} contactId=${contactAB}; by username -> ${r2.status}`);
});

await test('Add contact by email', async () => {
  const r = await http('POST', '/contacts', { token: B.token, body: { identifier: `a_${RUN_ID}@e2e.test` } });
  return check(r.status === 201 && r.json?.phoneNumber === A.phoneNumber, brief(r));
});

await test('Add contact negatives: self / duplicate / unknown', async () => {
  const self = await http('POST', '/contacts', { token: A.token, body: { identifier: A.phoneNumber } });
  const dup = await http('POST', '/contacts', { token: A.token, body: { identifier: B.username } });
  const unknown = await http('POST', '/contacts', { token: A.token, body: { identifier: 'ghost_' + RUN_ID } });
  return check(self.status === 400 && dup.status === 400 && unknown.status === 400,
    `self -> ${self.status}; duplicate -> ${dup.status}; unknown -> ${unknown.status}`,
    'Unknown identifier is 400 not 404; error text has a typo "phone number. or email"');
});

await test('List contacts', async () => {
  const r = await http('GET', '/contacts', { token: A.token });
  const phones = (r.json ?? []).map((c) => c.phoneNumber).sort();
  return check(r.status === 200 && phones.length === 2 && phones.includes(B.phoneNumber) && phones.includes(C.phoneNumber),
    `${r.status} -> ${phones.length} contacts`);
});

await test('Toggle favourite (twice)', async () => {
  const r1 = await http('PATCH', `/contacts/${contactAB}/favourite`, { token: A.token });
  const r2 = await http('PATCH', `/contacts/${contactAB}/favourite`, { token: A.token });
  return check(r1.json?.favorite === true && r2.json?.favorite === false, `favorite: ${r1.json?.favorite} -> ${r2.json?.favorite}`,
    'Path is /favourite (British) while the field is "favorite": easy client mismatch');
});

await test('Toggle block (twice)', async () => {
  const r1 = await http('PATCH', `/contacts/${contactAB}/block`, { token: A.token });
  const r2 = await http('PATCH', `/contacts/${contactAB}/block`, { token: A.token });
  return check(r1.json?.blocked === true && r2.json?.blocked === false, `blocked: ${r1.json?.blocked} -> ${r2.json?.blocked}`);
});

await test("IDOR: B favourite/block/delete A's contact ID (negative)", async () => {
  const fav = await http('PATCH', `/contacts/${contactAB}/favourite`, { token: B.token });
  const blk = await http('PATCH', `/contacts/${contactAB}/block`, { token: B.token });
  const del = await http('DELETE', `/contacts/${contactAB}`, { token: B.token });
  const still = await http('GET', '/contacts', { token: A.token });
  const intact = (still.json ?? []).find((c) => c.contactId === contactAB);
  return check([fav, blk, del].every((r) => r.status === 400) && intact && !intact.favorite && !intact.blocked,
    `fav -> ${fav.status}, block -> ${blk.status}, delete -> ${del.status}; A's contact unchanged`,
    'Rejected as 400 "does not belong to you"; 403/404 would be more conventional, and the distinct message from "Contact not found" lets a caller probe which IDs exist');
});

await test('Contact ID that does not exist / non-numeric (negative)', async () => {
  const r1 = await http('PATCH', '/contacts/99999999/block', { token: A.token });
  const r2 = await http('PATCH', '/contacts/abc/block', { token: A.token });
  return check(r1.status === 400 && (r2.status === 400 || r2.status === 404),
    `missing id -> ${brief(r1)}; non-numeric -> ${r2.status}`,
    r2.status >= 500 ? 'non-numeric id produces a 5xx' : '');
});

await test('Remove contact', async () => {
  const add = await http('POST', '/contacts', { token: C.token, body: { identifier: A.username } });
  const del = await http('DELETE', `/contacts/${add.json?.contactId}`, { token: C.token });
  const list = await http('GET', '/contacts', { token: C.token });
  const again = await http('DELETE', `/contacts/${add.json?.contactId}`, { token: C.token });
  return check(del.status === 204 && (list.json ?? []).length === 0 && again.status === 400,
    `delete -> ${del.status}; list after -> ${(list.json ?? []).length}; delete again -> ${again.status}`);
});

// ---------- Messages / presence / ICE (REST side; the WS suite exercises them with live data) ----------

await test('GET /messages/{peer} (empty conversation)', async () => {
  const r = await http('GET', `/messages/${encodeURIComponent(B.phoneNumber)}`, { token: A.token });
  return check(r.status === 200 && Array.isArray(r.json), brief(r), 'Populated history is verified in the WS suite');
});

await test('GET /messages/{peer} pagination params are validated', async () => {
  const peer = encodeURIComponent(B.phoneNumber);
  const ok = await http('GET', `/messages/${peer}?page=0&size=10&since=2020-01-01T00:00:00Z`, { token: A.token });
  const badSize = await http('GET', `/messages/${peer}?size=0`, { token: A.token });
  const tooBig = await http('GET', `/messages/${peer}?size=5000`, { token: A.token });
  const badSince = await http('GET', `/messages/${peer}?since=yesterday`, { token: A.token });
  return check(ok.status === 200 && badSize.status === 400 && tooBig.status === 400 && badSince.status === 400,
    `valid -> ${ok.status}; size=0 -> ${badSize.status}; size=5000 -> ${tooBig.status}; since=yesterday -> ${badSince.status}`,
    'Paging over real data is covered in the WS suite');
});

await test('GET /messages/{peer} with no token (negative)', async () => {
  const r = await http('GET', `/messages/${encodeURIComponent(B.phoneNumber)}`);
  return check(r.status === 401, brief(r));
});

await test('GET /presence/{phone} is limited to your own contacts', async () => {
  const r = await http('GET', `/presence/${encodeURIComponent(B.phoneNumber)}`, { token: A.token }); // B is A's contact
  const self = await http('GET', `/presence/${encodeURIComponent(A.phoneNumber)}`, { token: A.token });
  const nonContact = await http('GET', `/presence/${encodeURIComponent(A.phoneNumber)}`, { token: C.token });
  const stranger = await http('GET', `/presence/${encodeURIComponent('+910000000000')}`, { token: A.token });
  return check(r.status === 200 && r.json?.online === false && 'lastSeenAt' in (r.json ?? {})
      && self.status === 200 && nonContact.status === 403 && stranger.status === 403,
    `contact -> ${brief(r)}; self -> ${self.status}; registered non-contact -> ${nonContact.status}; unregistered -> ${stranger.status}`);
});

await test('Unhandled errors are not masked as 401', async () => {
  const err = await http('GET', '/error');
  const missing = await http('GET', '/no-such-endpoint', { token: A.token });
  const badJson = await fetch(`${process.env.BASE_URL ?? 'http://localhost:8080'}/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{not json' });
  return check(err.status !== 401 && missing.status === 404 && badJson.status === 400,
    `GET /error -> ${err.status}; unknown path -> ${missing.status}; malformed JSON body -> ${badJson.status}`);
});

await test('GET /calls/ice-servers', async () => {
  const r = await http('GET', '/calls/ice-servers', { token: A.token });
  const urls = (r.json?.iceServers ?? []).flatMap((s) => s.urls ?? []);
  const unauth = await http('GET', '/calls/ice-servers');
  const turn = (r.json?.iceServers ?? []).find((s) => (s.urls ?? []).some((u) => /^turns?:/.test(u)));
  // with TURN_URLS + TURN_SECRET set the TURN entry must carry "<expiry>:<phone>" credentials; without them, STUN only
  const turnOk = turn ? turn.username?.endsWith(`:${A.phoneNumber}`) && !!turn.credential && r.json.ttlSeconds > 0 : r.json?.ttlSeconds === null;
  return check(r.status === 200 && urls.some((u) => u.startsWith('stun:')) && turnOk && unauth.status === 401,
    `${r.status} urls=${JSON.stringify(urls)}; TURN ${turn ? `username=${turn.username}` : 'not configured'}; no token -> ${unauth.status}`);
});

save();
