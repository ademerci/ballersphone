// Prüft die Vermittlung in Cloudflares echter Laufzeit (workerd), gestartet über wrangler dev.
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createSign, generateKeyPairSync } from "node:crypto";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { readProfile } from "./src/auth.js";

const PORT = 8795, HOST = `127.0.0.1:${PORT}`;
const mojang = generateKeyPairSync("rsa", { modulusLength: 2048 }), spki = k => k.publicKey.export({ type: "spki", format: "der" });
const sign = (key, alg, data) => createSign(alg).update(data).sign(key.privateKey, "base64");
let server;

before(async () => {
  server = spawn(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "dev", "--port", PORT, "--ip", "127.0.0.1", "--persist-to", mkdtempSync(join(tmpdir(), "bp-")),
    "--var", `TEST_KEY:${spki(mojang).toString("base64")}`], { stdio: ["ignore", "pipe", "pipe"], env: { ...process.env, WRANGLER_SEND_METRICS: "false", CI: "1" } });
  let log = "";
  await new Promise((ok, fail) => {
    const see = d => { log += d; if (log.includes("Ready on")) ok(); };
    server.stdout.on("data", see);
    server.stderr.on("data", see);
    server.on("exit", () => fail(new Error(log)));
  });
});
after(() => { server.removeAllListeners("exit"); server.kill(); });

class Dev {
  got = []; frames = []; closed = null;
  async open() {
    this.ws = new WebSocket(`ws://${HOST}`);
    this.ws.binaryType = "arraybuffer";
    this.ws.onmessage = e => {
      const f = new Uint8Array(e.data);
      f[0] ? this.frames.push(f) : this.got.push(JSON.parse(new TextDecoder().decode(f.subarray(1))));
    };
    this.ws.onclose = e => this.closed = e.code;
    this.nonce = (await this.next("challenge")).nonce;
    return this;
  }
  async wait(f, what) {
    for (let i = 0; i < 300; i++) { const r = f(); if (r) return r; await new Promise(r => setTimeout(r, 10)); }
    throw new Error("Zeit abgelaufen: " + what + " " + JSON.stringify(this.got.slice(-3)));
  }
  /** Nächste noch nicht gelesene Nachricht dieser Art, frühere werden übersprungen. */
  next(op, ok = () => true) {
    return this.wait(() => { const i = this.got.findIndex(o => o.op === op && ok(o)); return i >= 0 && this.got.splice(0, i + 1).pop(); }, op);
  }
  send(o) { this.ws.send(Buffer.concat([Buffer.from([0]), Buffer.from(JSON.stringify(o))])); return this; }
  media(type, n = 10) { this.ws.send(Buffer.concat([Buffer.from([type]), Buffer.alloc(n, 7)])); }
}

const id = n => n.toString(16).padStart(32, "0");
function identity(n, name, dev, { host = HOST, time = Date.now(), signer = mojang } = {}) {
  const own = generateKeyPairSync("rsa", { modulusLength: 2048 }), expires = Date.now() + 1e6;
  const value = Buffer.from(JSON.stringify({ timestamp: time, profileId: id(n), profileName: name, textures: {} })).toString("base64");
  const head = Buffer.alloc(24);
  Buffer.from(id(n), "hex").copy(head);
  head.writeBigInt64BE(BigInt(expires), 16);
  return { value, signature: sign(signer, "RSA-SHA1", value), key: spki(own).toString("base64"), expires,
    keySignature: sign(signer, "RSA-SHA1", Buffer.concat([head, spki(own)])), proof: sign(own, "RSA-SHA256", `blockphone-login\n${host}\n${dev.nonce}`) };
}
async function join_(n, name) {
  const d = await new Dev().open();
  d.send(identity(n, name, d));
  d.welcome = await d.next("welcome");
  return d;
}
async function befriend(a, b, name, aId) {
  a.send({ op: "add", name });
  await b.next("contact", o => o.contact.id === aId && o.contact.status === "incoming");
  b.send({ op: "accept_contact", id: aId });
  await a.next("contact", o => o.contact.status === "friend");
}
const settle = () => new Promise(r => setTimeout(r, 150));

test("erkennt Mojangs echte Signatur und keine veränderte", async () => {
  const r = await fetch("https://sessionserver.mojang.com/session/minecraft/profile/069a79f444e94726a5befca90e38aaf5?unsigned=false");
  const p = (await r.json()).properties[0];
  assert.equal((await readProfile(p.value, p.signature)).name, "Notch");
  assert.equal(await readProfile(p.value.replace("e", "f"), p.signature), null);
});

test("weist falsche Anmeldungen ab", async () => {
  const stranger = generateKeyPairSync("rsa", { modulusLength: 2048 });
  for (const make of [d => identity(90, "X", d, { signer: stranger }), d => identity(90, "X", d, { host: "fremd.example" }), d => identity(90, "X", d, { time: 0 }),
    d => ({ ...identity(90, "X", d), proof: identity(90, "X", d).proof }), () => ({ code: "FALSCH" }), () => ({ token: "x" }), () => ({}), () => null]) {
    const d = await new Dev().open();
    d.send(make(d));
    assert.equal(await d.wait(() => d.closed, "Rauswurf"), 4001);
  }
});

test("Freunde, Nachrichten und Smartphone-Kopplung", async () => {
  const a = await join_(1, "Anna"), b = await join_(2, "Ben"), c = await join_(3, "Cem");
  a.send({ op: "msg", to: id(2), text: "zu früh" }).send({ op: "call", to: [id(2)], video: false });
  await a.next("notice");
  a.send({ op: "add", name: "Niemand" });
  assert.match((await a.next("notice")).text, /noch nicht/);
  await befriend(a, b, "ben", id(1));
  a.send({ op: "msg", to: id(2), text: " hi " });
  assert.equal((await b.next("msg")).msg.text, "hi");
  a.send({ op: "link" });
  const { code } = await a.next("code"), phone = await new Dev().open();
  phone.send({ code: code.toLowerCase() });
  const { token } = await phone.next("paired"), w = await phone.next("welcome");
  assert.equal(w.me.name, "Anna");
  assert.equal(w.messages.length, 1);
  assert.equal(w.contacts[0].online, true);
  const again = await new Dev().open();
  again.send({ code });
  assert.equal(await again.wait(() => again.closed, "Code nur einmal"), 4001);
  a.send({ op: "unlink" });
  assert.equal(await phone.wait(() => phone.closed, "Trennen"), 4001);
  const old = await new Dev().open();
  old.send({ token });
  assert.equal(await old.wait(() => old.closed, "altes Token"), 4001);
  await settle();
  assert.ok(!c.got.some(o => ["msg", "call", "contact"].includes(o.op)), "Fremde erfahren nichts");
  a.send({ op: "remove", id: id(2) });
  await b.next("uncontact");
});

test("Gruppenanruf mit Nachholen, Auflegen und Abbruch", async () => {
  const names = ["Dora", "Emil", "Finn", "Gina"], [d, e, f, g] = await Promise.all(names.map((n, i) => join_(11 + i, n)));
  for (const [x, n] of [[e, "Emil"], [f, "Finn"], [g, "Gina"]]) await befriend(d, x, n, id(11));
  d.send({ op: "call", to: [id(12), id(13)], video: true });
  assert.equal((await d.next("call")).state, "outgoing");
  assert.equal((await e.next("call")).members.length, 2);
  await f.next("call");
  d.media(2);
  e.send({ op: "accept" });
  await d.next("call", o => o.state === "active");
  f.send({ op: "accept" });
  await d.next("call", o => o.members.every(m => !m.ringing));
  await e.next("call", o => o.members.every(m => !m.ringing));
  assert.equal(e.frames.length, 0, "kein Bild vor dem Annehmen");
  e.media(2); e.media(1, 1280); g.media(1);
  await d.wait(() => d.frames.length === 2, "Bild und Ton");
  await f.wait(() => f.frames.length === 2, "Bild und Ton");
  const slot = d.frames[0][1];
  assert.equal(d.frames[0].length, 12);
  // Emil und Finn sind nicht befreundet, dürfen im selben Anruf aber sprechen.
  e.send({ op: "state", camera: false, muted: true });
  const seen = (await f.next("call", o => o.members.some(m => m.muted))).members.find(m => m.id === id(12));
  assert.deepEqual([seen.name, seen.slot, seen.camera], ["Emil", slot, false]);
  d.send({ op: "call", to: [id(14)], video: true });
  await g.next("call");
  g.send({ op: "accept" });
  await e.next("call", o => o.members.length === 3);
  d.send({ op: "hangup" });
  assert.equal((await d.next("ended")).reason, "done");
  await e.next("call", o => o.members.length === 2);
  f.ws.close();
  await e.next("call", o => o.members.length === 1);
  g.send({ op: "hangup" });
  assert.equal((await e.next("ended")).reason, "done");
  d.send({ op: "call", to: [id(12)], video: false });
  await e.next("call");
  e.send({ op: "hangup" });
  assert.equal((await d.next("ended")).reason, "declined");
  d.send({ op: "call", to: [id(13)], video: false });
  assert.equal((await d.next("ended")).reason, "offline");
  const again = await join_(12, "Emil");
  assert.equal(again.welcome.calls.length, 2);
  assert.equal(again.welcome.calls[0].with.length, 3);
});

test("klingelt höchstens 30 Sekunden und übersteht Müll", { timeout: 45_000 }, async () => {
  const h = await join_(21, "Hana"), i = await join_(22, "Ida");
  await befriend(h, i, "Ida", id(21));
  h.ws.send(Buffer.from([0, 1, 2])); h.ws.send(Buffer.alloc(0)); h.ws.send(Buffer.from([9, 9])); h.ws.send("text"); h.media(2, 40_000);
  h.send({ op: "call", to: "kaputt" }).send({ op: "call" }).send({ op: "msg" });
  h.send({ op: "call", to: [id(22)], video: false });
  await i.next("call");
  const t = Date.now();
  while (!h.got.some(o => o.op === "ended")) { assert.ok(Date.now() - t < 36_000); await settle(); }
  assert.equal(h.got.find(o => o.op === "ended").reason, "missed");
  assert.equal((await i.next("ended")).reason, "missed");
});
