import { DurableObject } from "cloudflare:workers";
import { verifyPlayer } from "./auth.js";

const JSON_ = 0, AUDIO = 1, VIDEO = 2;
const MAX = { [JSON_]: 16_384, [AUDIO]: 4_096, [VIDEO]: 30_000 };
const MAX_TEXT = 500, MAX_MEMBERS = 8, MAX_CONTACTS = 200;
const RING_MS = 30_000, LOGIN_MS = 15_000, CODE_MS = 300_000;
const CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

export default {
  fetch(request, env) {
    if (request.headers.get("Upgrade") !== "websocket") return new Response("Blockphone-Vermittlung läuft.\n");
    // shortcut: ein Objekt für alle, reicht für etwa 20 bis 30 gleichzeitige Gespräche; darüber je Anruf ein eigenes.
    return env.HUB.get(env.HUB.idFromName("hub"), { locationHint: "weur" }).fetch(request);
  },
};

const random = n => crypto.getRandomValues(new Uint8Array(n));
const hex = b => [...b].map(x => x.toString(16).padStart(2, "0")).join("");
const sha256 = async s => hex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s))));
const seconds = since => since ? Math.floor((Date.now() - since) / 1000) : 0;

export class Hub extends DurableObject {
  sockets = new Map(); // sid -> ws
  info = new Map(); // ws -> {sid, user, nonce, host, opened, window, count, json}

  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS users(id TEXT PRIMARY KEY, name TEXT, skin TEXT, seen INTEGER);
      CREATE INDEX IF NOT EXISTS users_name ON users(name COLLATE NOCASE);
      CREATE TABLE IF NOT EXISTS contacts(owner TEXT, other TEXT, PRIMARY KEY(owner, other)) WITHOUT ROWID;
      CREATE INDEX IF NOT EXISTS contacts_other ON contacts(other);
      CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY, sender TEXT, target TEXT, text TEXT, time INTEGER);
      CREATE INDEX IF NOT EXISTS messages_sender ON messages(sender);
      CREATE INDEX IF NOT EXISTS messages_target ON messages(target);
      CREATE TABLE IF NOT EXISTS reads(user TEXT, peer TEXT, time INTEGER, PRIMARY KEY(user, peer)) WITHOUT ROWID;
      CREATE TABLE IF NOT EXISTS calllog(id INTEGER PRIMARY KEY, user TEXT, data TEXT);
      CREATE INDEX IF NOT EXISTS calllog_user ON calllog(user);
      CREATE TABLE IF NOT EXISTS tokens(hash TEXT PRIMARY KEY, user TEXT);
      CREATE TABLE IF NOT EXISTS codes(code TEXT PRIMARY KEY, user TEXT, expires INTEGER);
      CREATE TABLE IF NOT EXISTS state(key TEXT PRIMARY KEY, value TEXT);`);
    // Schläft das Objekt ein, bleiben die Verbindungen offen; hier wird ihr Zustand wiederhergestellt.
    for (const ws of ctx.getWebSockets()) {
      const s = ws.deserializeAttachment();
      this.info.set(ws, s);
      this.sockets.set(s.sid, ws);
    }
    this.calls = JSON.parse(this.row("SELECT value FROM state WHERE key = 'calls'")?.value ?? "[]");
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  row(q, ...args) { return this.sql.exec(q, ...args).toArray()[0]; }
  rows(q, ...args) { return this.sql.exec(q, ...args).toArray(); }

  async fetch(request) {
    const [client, ws] = Object.values(new WebSocketPair());
    const s = { sid: hex(random(8)), nonce: hex(random(24)), host: new URL(request.url).host, opened: Date.now() };
    this.ctx.acceptWebSocket(ws);
    ws.serializeAttachment(s);
    this.info.set(ws, s);
    this.sockets.set(s.sid, ws);
    this.send(ws, { op: "challenge", nonce: s.nonce });
    await this.wake(LOGIN_MS);
    return new Response(null, { status: 101, webSocket: client });
  }

  async wake(ms) {
    const at = Date.now() + ms, next = await this.ctx.storage.getAlarm();
    if (next === null || next > at) await this.ctx.storage.setAlarm(at);
  }

  async alarm() {
    const now = Date.now();
    let next = Infinity;
    for (const [ws, s] of [...this.info]) {
      if (s.user) continue;
      if (now - s.opened >= LOGIN_MS) this.drop(ws, 4001, "login");
      else next = Math.min(next, s.opened + LOGIN_MS - now);
    }
    for (const call of [...this.calls])
      for (const [id, m] of Object.entries(call.members)) {
        if (m.state !== "ringing") continue;
        if (now - m.rang >= RING_MS) this.leave(call, id, "missed");
        else next = Math.min(next, m.rang + RING_MS - now);
      }
    this.sql.exec("DELETE FROM codes WHERE expires < ?", now);
    if (next < Infinity) await this.wake(next);
  }

  async webSocketMessage(ws, data) {
    const s = this.info.get(ws);
    if (!s || typeof data === "string") return;
    const f = new Uint8Array(data), type = f[0];
    if (f.length < 2 || !(f.length <= MAX[type] + 1)) return;
    if (!s.user) {
      if (type !== JSON_ || s.tried) return;
      s.tried = true; // Ein Versuch je Verbindung, das bremst Durchprobieren.
      try {
        if (await this.login(ws, s, JSON.parse(new TextDecoder().decode(f.subarray(1))))) return;
      } catch (e) {
        console.log("Anmeldung unlesbar:", e.message);
      }
      return this.drop(ws, 4001, "login");
    }
    const now = Date.now();
    if (now - (s.window ?? 0) >= 1000) Object.assign(s, { window: now, count: 0, json: 0 });
    if (++s.count > 60 || type === JSON_ && ++s.json > 20) return;
    if (type !== JSON_) return this.media(s, f);
    try {
      this.handle(ws, s.user, JSON.parse(new TextDecoder().decode(f.subarray(1))));
    } catch (e) {
      console.log("Ungültige Anfrage:", e.message);
      this.notice(ws, "Ungültige Anfrage");
    }
  }

  webSocketClose(ws) { this.drop(ws); }
  webSocketError(ws) { this.drop(ws); }

  drop(ws, code, reason) {
    const s = this.info.get(ws);
    this.info.delete(ws);
    if (s) this.sockets.delete(s.sid);
    try { ws.close(code, reason); } catch { /* schon zu */ }
    if (!s?.user) return;
    const call = this.callOf(s.user), m = call?.members[s.user];
    if (m && (m.sid === s.sid || m.state === "ringing" && !this.online(s.user))) this.leave(call, s.user, m.state === "ringing" ? "missed" : "lost");
    if (!this.online(s.user)) this.announce(s.user);
  }

  // Anmeldung

  async login(ws, s, o) {
    let user;
    if (typeof o.code === "string") {
      const code = o.code.trim().toUpperCase();
      const c = this.row("DELETE FROM codes WHERE code = ? RETURNING user, expires", code);
      if (!c || c.expires < Date.now()) return false;
      const token = hex(random(32));
      this.sql.exec("INSERT INTO tokens VALUES(?, ?)", await sha256(token), c.user);
      this.send(ws, { op: "paired", token });
      user = c.user;
    } else if (typeof o.token === "string") {
      user = this.row("SELECT user FROM tokens WHERE hash = ?", await sha256(o.token))?.user;
    } else {
      const p = await verifyPlayer(o, s.nonce, s.host, this.env.TEST_KEY);
      if (p) {
        user = p.id;
        this.sql.exec("INSERT INTO users VALUES(?1, ?2, ?3, ?4) ON CONFLICT(id) DO UPDATE SET name = ?2, skin = ?3, seen = ?4", p.id, p.name, p.skin, Date.now());
      }
    }
    if (!user || !this.info.has(ws)) return false;
    s.user = user;
    ws.serializeAttachment(s);
    this.send(ws, {
      op: "welcome", me: this.person(user), relay: s.host,
      contacts: this.rows("SELECT other AS id FROM contacts WHERE owner = ?1 UNION SELECT owner FROM contacts WHERE other = ?1", user).map(c => this.contact(user, c.id)),
      messages: this.rows("SELECT sender AS 'from', target AS 'to', text, time FROM (SELECT * FROM messages WHERE sender = ?1 OR target = ?1 ORDER BY id DESC LIMIT 300) ORDER BY id", user),
      calls: this.rows("SELECT data FROM (SELECT * FROM calllog WHERE user = ? ORDER BY id DESC LIMIT 50) ORDER BY id", user).map(r => JSON.parse(r.data)),
      read: Object.fromEntries(this.rows("SELECT peer, time FROM reads WHERE user = ?", user).map(r => [r.peer, r.time])),
    });
    this.announce(user);
    const call = this.callOf(user);
    if (call?.members[user].state === "ringing") this.send(ws, this.snapshot(call, user));
    return true;
  }

  handle(ws, me, o) {
    const now = Date.now();
    switch (o.op) {
      case "add": return this.add(ws, me, String(o.name).trim());
      case "accept_contact": return this.befriend(ws, me, String(o.id));
      case "remove": {
        const id = String(o.id);
        this.sql.exec("DELETE FROM contacts WHERE owner = ?1 AND other = ?2 OR owner = ?2 AND other = ?1", me, id);
        this.toUser(me, { op: "uncontact", id });
        this.toUser(id, { op: "uncontact", id: me });
        return;
      }
      case "msg": {
        const text = String(o.text).trim(), to = String(o.to);
        if (!text || text.length > MAX_TEXT || !this.friends(me, to)) return this.notice(ws, "Nachricht konnte nicht gesendet werden");
        this.sql.exec("INSERT INTO messages(sender, target, text, time) VALUES(?, ?, ?, ?)", me, to, text, now);
        const msg = { op: "msg", msg: { from: me, to, text, time: now } };
        this.toUser(me, msg);
        return this.toUser(to, msg);
      }
      case "read": {
        const peer = String(o.peer);
        if (!this.friends(me, peer)) return;
        this.sql.exec("INSERT OR REPLACE INTO reads VALUES(?, ?, ?)", me, peer, now);
        return this.toUser(me, { op: "read", peer, time: now });
      }
      case "link": {
        const code = [...random(8)].map(b => CODE_CHARS[b & 31]).join("");
        this.sql.exec("DELETE FROM codes WHERE user = ?", me);
        this.sql.exec("INSERT INTO codes VALUES(?, ?, ?)", code, me, now + CODE_MS);
        return this.send(ws, { op: "code", code });
      }
      case "unlink":
        this.sql.exec("DELETE FROM tokens WHERE user = ?", me);
        for (const [x, s] of [...this.info]) if (s.user === me && x !== ws) this.drop(x, 4001, "login");
        return this.notice(ws, "Alle Smartphones wurden getrennt");
      case "call": return this.call(ws, me, o.to, !!o.video);
      case "accept": return this.accept(ws, me);
      case "hangup": {
        const call = this.callOf(me), m = call?.members[me];
        // Ein zweites Gerät darf ein laufendes Gespräch nicht beenden.
        if (m && (m.state === "ringing" || m.sid === this.info.get(ws).sid)) this.leave(call, me, m.state === "ringing" ? "declined" : m.since ? "done" : "missed");
        return;
      }
      case "state": {
        const call = this.callOf(me), m = call?.members[me];
        if (m?.sid !== this.info.get(ws).sid) return;
        m.camera = !!o.camera;
        m.muted = !!o.muted;
        return this.update(call);
      }
      default: this.notice(ws, "Unbekannte Anfrage. Ist deine Version aktuell?");
    }
  }

  // Kontakte

  person(id) {
    const u = this.row("SELECT name, skin FROM users WHERE id = ?", id);
    return { id, name: u?.name ?? "Unbekannt", skin: u?.skin ?? "" };
  }

  added(a, b) { return !!this.row("SELECT 1 FROM contacts WHERE owner = ? AND other = ?", a, b); }
  friends(a, b) { return this.added(a, b) && this.added(b, a); }
  online(user) { for (const s of this.info.values()) if (s.user === user) return true; return false; }

  contact(me, id) {
    const mine = this.added(me, id), theirs = this.added(id, me), status = mine && theirs ? "friend" : mine ? "outgoing" : "incoming";
    // Wer noch kein Freund ist, erfährt nicht, ob jemand online ist.
    return { ...this.person(id), status, online: status === "friend" && this.online(id) };
  }

  add(ws, me, name) {
    const u = this.row("SELECT id FROM users WHERE name = ? COLLATE NOCASE ORDER BY seen DESC LIMIT 1", name);
    if (!u) return this.notice(ws, `${name.slice(0, 16)} nutzt Blockphone noch nicht`);
    if (u.id !== me) this.befriend(ws, me, u.id);
  }

  befriend(ws, me, id) {
    if (!this.row("SELECT 1 FROM users WHERE id = ?", id) || id === me) return;
    if (this.row("SELECT count(*) AS n FROM contacts WHERE owner = ?", me).n >= MAX_CONTACTS) return this.notice(ws, "Deine Kontaktliste ist voll");
    this.sql.exec("INSERT OR IGNORE INTO contacts VALUES(?, ?)", me, id);
    this.toUser(me, { op: "contact", contact: this.contact(me, id) });
    this.toUser(id, { op: "contact", contact: this.contact(id, me) });
  }

  announce(user) {
    const online = new Set([...this.info.values()].map(s => s.user));
    for (const { other } of this.rows("SELECT other FROM contacts WHERE owner = ?", user))
      if (online.has(other) && this.friends(user, other)) this.toUser(other, { op: "contact", contact: this.contact(other, user) });
  }

  // Anrufe

  callOf(user) { return this.calls.find(c => c.members[user]); }

  /** Startet einen Anruf oder holt weitere Freunde in den laufenden. */
  call(ws, me, to, video) {
    const s = this.info.get(ws);
    const ids = [...new Set(Array.isArray(to) ? to.map(String) : [])].filter(id => id !== me && this.friends(me, id));
    let call = this.callOf(me);
    if (call && call.members[me].sid !== s.sid) return this.notice(ws, "Du telefonierst schon");
    if (!ids.length) return;
    const size = call ? Object.keys(call.members).length : 1;
    if (size + ids.length > MAX_MEMBERS) return this.notice(ws, `Höchstens ${MAX_MEMBERS} Personen in einem Anruf`);
    const now = Date.now(), fresh = !call;
    call ??= { video, by: me, all: {}, members: { [me]: { state: "in", sid: s.sid, slot: 0, camera: video, muted: false } } };
    const add = [], missing = [];
    for (const id of ids) {
      if (call.members[id]) continue;
      (this.online(id) && !this.callOf(id) ? add : missing).push(id);
    }
    call.all[me] = this.person(me).name;
    for (const id of [...add, ...missing]) call.all[id] = this.person(id).name;
    for (const id of missing) this.log(call, id, { result: "missed" });
    if (fresh && !add.length) {
      this.log(call, me, { result: "missed" });
      const busy = ids.some(id => this.online(id));
      return this.send(ws, { op: "ended", reason: busy ? "busy" : "offline", names: ids.map(id => call.all[id]) });
    }
    if (missing.length) this.notice(ws, `Nicht erreichbar: ${missing.map(id => call.all[id]).join(", ")}`);
    for (const id of add) {
      const used = Object.values(call.members).map(m => m.slot);
      call.members[id] = { state: "ringing", rang: now, slot: [0, 1, 2, 3, 4, 5, 6, 7].find(n => !used.includes(n)), camera: call.video, muted: false };
    }
    if (fresh) this.calls.push(call);
    this.update(call);
    this.ctx.waitUntil(this.wake(RING_MS));
  }

  accept(ws, me) {
    const call = this.callOf(me), m = call?.members[me], sid = this.info.get(ws).sid;
    if (m?.state !== "ringing") return;
    Object.assign(m, { state: "in", sid });
    for (const x of Object.values(call.members)) if (x.state === "in") x.since ??= Date.now();
    for (const [x, s] of this.info) if (s.user === me && s.sid !== sid) this.send(x, { op: "ended", reason: "elsewhere", names: [] });
    this.update(call);
  }

  leave(call, user, reason) {
    const m = call.members[user];
    delete call.members[user];
    this.log(call, user, { result: m.since ? "done" : reason === "lost" ? "missed" : reason, seconds: seconds(m.since) });
    const ended = { op: "ended", reason, names: Object.entries(call.all).filter(([id]) => id !== user).map(([, n]) => n) };
    if (m.state === "in") this.send(this.sockets.get(m.sid), ended);
    else this.toUser(user, ended);
    const left = Object.entries(call.members), inside = left.filter(([, x]) => x.state === "in");
    if (inside.length > 1 || inside.length === 1 && left.length > 1) return this.update(call);
    // Allein ist es kein Gespräch mehr.
    if (left.length) return this.leave(call, (inside[0] ?? left[0])[0], inside.length ? inside[0][1].since && reason !== "lost" ? "done" : reason : "missed");
    this.calls = this.calls.filter(c => c !== call);
    this.save();
  }

  log(call, user, extra) {
    const others = Object.entries(call.all).filter(([id]) => id !== user).map(([id, name]) => ({ id, name }));
    const entry = { with: others, video: call.video, out: call.by === user, time: Date.now(), seconds: 0, ...extra };
    this.sql.exec("INSERT INTO calllog(user, data) VALUES(?, ?)", user, JSON.stringify(entry));
    this.toUser(user, { op: "log", call: entry });
  }

  /** Der Anruf aus Sicht eines Teilnehmers. */
  snapshot(call, user) {
    const m = call.members[user], others = Object.entries(call.members).filter(([id]) => id !== user);
    return {
      op: "call", video: call.video, seconds: seconds(m.since),
      state: m.state === "ringing" ? "ringing" : others.some(([, x]) => x.state === "in") ? "active" : "outgoing",
      members: others.map(([id, x]) => ({ ...this.person(id), by: call.by === id, slot: x.slot, ringing: x.state === "ringing", camera: x.camera, muted: x.muted })),
    };
  }

  update(call) {
    this.save();
    for (const [id, m] of Object.entries(call.members)) {
      const o = this.snapshot(call, id);
      if (m.state === "in") this.send(this.sockets.get(m.sid), o);
      else this.toUser(id, o);
    }
  }

  save() { this.sql.exec("INSERT OR REPLACE INTO state VALUES('calls', ?)", JSON.stringify(this.calls)); }

  /** Ton und Bild gehen nur an Geräte im selben Gespräch, mit dem Platz des Absenders als zweitem Byte. */
  media(s, f) {
    const call = this.callOf(s.user), m = call?.members[s.user];
    if (m?.sid !== s.sid) return;
    const out = new Uint8Array(f.length + 1);
    out[0] = f[0];
    out[1] = m.slot;
    out.set(f.subarray(1), 2);
    for (const x of Object.values(call.members))
      if (x !== m && x.state === "in") this.raw(this.sockets.get(x.sid), out);
  }

  // Senden

  raw(ws, bytes) {
    try { ws?.send(bytes); } catch { /* gerade getrennt, webSocketClose räumt auf */ }
  }

  send(ws, o) {
    const body = new TextEncoder().encode(JSON.stringify(o)), f = new Uint8Array(body.length + 1);
    f.set(body, 1);
    this.raw(ws, f);
  }

  toUser(user, o) { for (const [ws, s] of this.info) if (s.user === user) this.send(ws, o); }
  notice(ws, text) { this.send(ws, { op: "notice", text }); }
}
