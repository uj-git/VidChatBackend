// Shared helpers for the VidChat end-to-end tests. No dependency on the backend's source code:
// everything goes over HTTP, WebSocket, or a raw Redis socket, the same way a real client would.
import WebSocket from 'ws';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const BASE = process.env.BASE_URL ?? 'http://localhost:8080';
export const WS_BASE = BASE.replace(/^http/, 'ws');
export const REDIS_HOST = process.env.REDIS_HOST ?? '127.0.0.1';
export const REDIS_PORT = Number(process.env.REDIS_PORT ?? 6379);

const HERE = path.dirname(fileURLToPath(import.meta.url));
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export const RUN_ID = Date.now().toString().slice(-8);
let phoneSeq = 0;

// 13 chars ("+9198" + 8 digits): passes the register regex and fits the 15-char column
export function uniquePhone() {
  phoneSeq += 1;
  return '+9198' + String((Number(RUN_ID) + phoneSeq * 7919) % 1e8).padStart(8, '0');
}

export async function http(method, urlPath, { token, body, rawToken } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (rawToken !== undefined) headers.Authorization = rawToken;
  const res = await fetch(BASE + urlPath, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { /* non-JSON body */ }
  return { status: res.status, json, text };
}

export async function registerAndLogin(tag) {
  const user = { phoneNumber: uniquePhone(), username: `e2e_${tag}_${RUN_ID}`, password: 'Passw0rd!e2e' };
  const reg = await http('POST', '/auth/register', { body: user });
  if (reg.status !== 201) throw new Error(`register ${tag} failed: ${reg.status} ${reg.text}`);
  const login = await http('POST', '/auth/login', { body: { identifier: user.username, password: user.password } });
  if (login.status !== 200) throw new Error(`login ${tag} failed: ${login.status} ${login.text}`);
  return { ...user, tag, token: login.json.token, userId: login.json.userId, reg, login };
}

// ---------- WebSocket client with a consumable inbox ----------

export class WsClient {
  constructor(name, token) {
    this.name = name;
    this.token = token;
    this.inbox = [];
    this.waiters = [];
    this.closed = false;
  }

  open() {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(`${WS_BASE}/ws/chat?token=${encodeURIComponent(this.token)}`);
      this.ws = ws;
      ws.on('open', () => resolve(this));
      ws.on('unexpected-response', (_req, res) => reject(new Error(`handshake HTTP ${res.statusCode}`)));
      ws.on('error', (e) => reject(e));
      ws.on('close', () => { this.closed = true; });
      ws.on('message', (data) => {
        let msg;
        try { msg = JSON.parse(data.toString()); } catch { msg = { raw: data.toString() }; }
        this.inbox.push(msg);
        this.#drain();
      });
    });
  }

  #drain() {
    for (const w of [...this.waiters]) {
      const idx = this.inbox.findIndex(w.pred);
      if (idx >= 0) {
        const [msg] = this.inbox.splice(idx, 1);
        clearTimeout(w.timer);
        this.waiters.splice(this.waiters.indexOf(w), 1);
        w.resolve(msg);
      }
    }
  }

  send(obj) { this.ws.send(JSON.stringify(obj)); }

  // Resolves with the first matching message (buffered or future); null on timeout.
  waitFor(pred, ms = 3000) {
    return new Promise((resolve) => {
      const w = { pred, resolve };
      w.timer = setTimeout(() => {
        this.waiters.splice(this.waiters.indexOf(w), 1);
        resolve(null);
      }, ms);
      this.waiters.push(w);
      this.#drain();
    });
  }

  // True when nothing matching arrives within `ms`.
  async expectNone(pred, ms = 1000) {
    return (await this.waitFor(pred, ms)) === null;
  }

  clear() { this.inbox.length = 0; }

  close() {
    return new Promise((resolve) => {
      if (this.closed || !this.ws) return resolve();
      // linger so the server's afterConnectionClosed finishes before the next test reconnects this user;
      // otherwise a late cleanup can unregister the *next* socket (see the reconnect test)
      this.ws.once('close', () => setTimeout(resolve, 300));
      this.ws.close();
    });
  }
}

export async function connect(name, token) {
  return new WsClient(name, token).open();
}

// Raw handshake attempt that reports the HTTP status instead of throwing.
export function handshakeStatus(query) {
  return new Promise((resolve) => {
    const ws = new WebSocket(`${WS_BASE}/ws/chat${query}`);
    ws.on('open', () => { ws.close(); resolve(101); });
    ws.on('unexpected-response', (_req, res) => resolve(res.statusCode));
    ws.on('error', (e) => resolve(`error: ${e.message}`));
  });
}

// ---------- Minimal Redis client (RESP over a raw socket, no extra dependency) ----------

export function redis(...args) {
  return new Promise((resolve, reject) => {
    const sock = net.createConnection({ host: REDIS_HOST, port: REDIS_PORT });
    let buf = '';
    sock.setTimeout(2000, () => { sock.destroy(); reject(new Error('redis timeout')); });
    sock.on('error', reject);
    sock.on('connect', () => {
      sock.write(`*${args.length}\r\n` + args.map((a) => `$${Buffer.byteLength(a)}\r\n${a}\r\n`).join(''));
    });
    sock.on('data', (d) => {
      buf += d.toString();
      const type = buf[0];
      const lineEnd = buf.indexOf('\r\n');
      if (lineEnd < 0) return;
      const head = buf.slice(1, lineEnd);
      if (type === ':') { sock.end(); resolve(Number(head)); }
      else if (type === '+') { sock.end(); resolve(head); }
      else if (type === '-') { sock.end(); reject(new Error(head)); }
      else if (type === '$') {
        const len = Number(head);
        if (len < 0) { sock.end(); resolve(null); return; }
        if (buf.length >= lineEnd + 2 + len) { sock.end(); resolve(buf.slice(lineEnd + 2, lineEnd + 2 + len)); }
      }
    });
  });
}

export async function redisPresence(phone) {
  try {
    const online = await redis('EXISTS', `presence:online:${phone}`);
    const lastSeen = await redis('GET', `presence:lastseen:${phone}`);
    return { online: online === 1, lastSeen, source: 'redis' };
  } catch (e) {
    return { online: null, lastSeen: null, source: `redis unavailable (${e.message})` };
  }
}

// ---------- Result recording ----------

export function createRecorder(suite) {
  const results = [];
  async function test(feature, fn) {
    let r;
    try {
      r = await fn();
    } catch (e) {
      r = { result: 'FAIL', evidence: `threw: ${e.message}`, notes: 'test aborted by exception' };
    }
    const row = { suite, feature, result: r.result, evidence: r.evidence ?? '', notes: r.notes ?? '' };
    results.push(row);
    const mark = { PASS: '\x1b[32mPASS\x1b[0m', FAIL: '\x1b[31mFAIL\x1b[0m', PARTIAL: '\x1b[33mPARTIAL\x1b[0m' }[row.result] ?? row.result;
    console.log(`${mark}  ${feature}\n      ${row.evidence}${row.notes ? `\n      note: ${row.notes}` : ''}`);
    return row;
  }
  function save() {
    const dir = path.join(HERE, 'results');
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, `${suite}.json`), JSON.stringify(results, null, 2));
    const counts = results.reduce((acc, r) => ({ ...acc, [r.result]: (acc[r.result] ?? 0) + 1 }), {});
    console.log(`\n${suite}: ${JSON.stringify(counts)} -> results/${suite}.json`);
  }
  return { test, save, results };
}

export const pass = (evidence, notes) => ({ result: 'PASS', evidence, notes });
export const fail = (evidence, notes) => ({ result: 'FAIL', evidence, notes });
export const partial = (evidence, notes) => ({ result: 'PARTIAL', evidence, notes });
export const check = (ok, evidence, notes) => ({ result: ok ? 'PASS' : 'FAIL', evidence, notes });
