// Adresse des Relays, siehe relay/.
const RELAY = "wss://blockphone.blockphone-relay.workers.dev";
const JSON_ = 0, AUDIO = 1, VIDEO = 2, REEL = 3, MAX_VIDEO = 30000, FPS = 10, MAX_MEMBERS = 8;
const $ = id => document.getElementById(id);
const store = { get: k => localStorage.getItem("blockphone." + k), set: (k, v) => localStorage.setItem("blockphone." + k, v) };

let ws, me, retry = 0, wanted = false;
let contacts = new Map(), messages = [], calls = [], read = {};
let view = "pair", peer = "";
let call = null; // {state, members, video, since, muted, speaker, camera, front, title, reason}
let picking = null; // ausgewählte Freunde für einen Gruppenanruf

// Verbindung

function validAddress(a) {
  try {
    const u = new URL(a);
    return u.protocol === "wss:" || u.protocol === "ws:" && ["localhost", "127.0.0.1"].includes(u.hostname);
  } catch { return false; }
}

function connect(login) {
  wanted = true;
  const s = ws = new WebSocket(store.get("relay") || RELAY);
  s.binaryType = "arraybuffer";
  s.onopen = () => sendJson(login ?? { token: store.get("token") });
  s.onmessage = ({ data }) => {
    if (s !== ws || typeof data === "string") return;
    const f = new Uint8Array(data);
    if (f[0] === JSON_) handle(JSON.parse(new TextDecoder().decode(f.subarray(1))));
    else if (f[0] === REEL) receiveClip(f);
    else if (call?.state !== "active") return;
    else if (f[0] === AUDIO) audio?.speaker.port.postMessage(f.slice(1));
    else if (f[0] === VIDEO) drawRemote(f[1], f.slice(2));
  };
  s.onclose = e => {
    if (s !== ws) return;
    if (call && call.state !== "ended") endCall("lost");
    if (e.code === 4001) {
      localStorage.removeItem("blockphone.token");
      wanted = false;
      show("pair");
      toast("Der Code ist falsch oder abgelaufen. Hol dir im Spiel einen neuen.");
    } else if (!wanted) return;
    else if (!store.get("token")) {
      toast("Das Relay ist nicht erreichbar.");
      wanted = false;
    } else {
      toast("Keine Verbindung, neuer Versuch …");
      setTimeout(() => s === ws && wanted && connect(), Math.min(30000, 1000 * 2 ** retry++));
    }
  };
}

function sendFrame(type, body) {
  if (ws?.readyState !== WebSocket.OPEN) return;
  const f = new Uint8Array(body.length + 1);
  f[0] = type;
  f.set(body, 1);
  ws.send(f);
}
// Hält die Leitung offen. Das Relay antwortet, ohne dafür aufzuwachen.
setInterval(() => ws?.readyState === WebSocket.OPEN && ws.send("ping"), 30000);
const sendJson = o => sendFrame(JSON_, new TextEncoder().encode(JSON.stringify(o)));

function handle(o) {
  switch (o.op) {
    case "paired": store.set("token", o.token); return;
    case "welcome":
      retry = 0;
      $("toast").hidden = true;
      ({ messages, calls, read } = o);
      me = o.me.id;
      contacts = new Map(o.contacts.map(c => [c.id, c]));
      if (view === "pair") show("home");
      if (view === "reels") sendJson({ op: "reels" });
      break;
    case "contact": {
      const c = o.contact, was = contacts.get(c.id)?.status;
      contacts.set(c.id, c);
      if (c.status === "incoming" && was !== "incoming") toast("möchte dein Freund sein", () => show("friends"), c.name);
      if (c.status === "friend" && was === "outgoing") toast("ist jetzt dein Freund", () => openChat(c.id), c.name);
      break;
    }
    case "uncontact":
      contacts.delete(o.id);
      picking?.delete(o.id);
      if (reels) { reels = reels.filter(r => r.by.id !== o.id); reelAt = Math.max(0, Math.min(reelAt, reels.length - 1)); }
      if (view === "chat" && peer === o.id) show("chats");
      break;
    case "msg":
      messages.push(o.msg);
      if (o.msg.from === me) break;
      if (view === "chat" && peer === o.msg.from && !document.hidden) markRead();
      else { toast(o.msg.text, () => openChat(o.msg.from), name(o.msg.from)); beep(1200, 0.12); }
      break;
    case "read": read[o.peer] = o.time; break;
    case "log": calls.push(o.call); break;
    case "call": updateCall(o); break;
    case "ended": endCall(o.reason, o.names.join(", ")); break;
    case "reels": case "reel": case "unreel": case "comments": handleReels(o); break;
    case "notice": toast(o.text); break;
  }
  render();
}

// Anruf

/** Das Relay schickt nach jeder Änderung den ganzen Anruf. */
function updateCall(o) {
  const fresh = !call || call.state === "ended", old = fresh ? "" : call.state;
  if (fresh) {
    call = { muted: false, speaker: true, camera: o.video, front: true };
    if (audio?.gain) audio.gain.gain.value = 1;
    picking = null;
    document.querySelectorAll(".tile").forEach(t => t.remove());
  }
  Object.assign(call, { state: o.state, video: o.video, members: o.members });
  if (fresh) show("call");
  if (o.state === old) return;
  call.since = Date.now() - o.seconds * 1000;
  if (o.state === "ringing") navigator.vibrate?.([400, 300, 400, 300, 400]);
  if (o.state === "outgoing") openMedia();
  if (o.state === "active") {
    sendState();
    navigator.wakeLock?.request("screen").then(l => lock = l, () => {});
  }
}

let lock, audio, stream, busy = false;

/** Muss aus einem Tippen heraus beginnen, sonst sperrt der Browser den Ton. */
async function unlockAudio() {
  if (!audio) {
    const ctx = new AudioContext();
    audio = { ctx, ready: ctx.audioWorklet.addModule("audio.js").then(() => {
      audio.speaker = new AudioWorkletNode(ctx, "speaker", { numberOfInputs: 0, outputChannelCount: [1] });
      audio.gain = ctx.createGain();
      audio.speaker.connect(audio.gain).connect(ctx.destination);
    }) };
  }
  if (audio.ctx.state !== "running") audio.ctx.resume();
  return audio.ready;
}

async function openMedia() {
  const mine = call;
  try {
    await unlockAudio();
    if (!audio.mic) await openMic(mine);
    if (mine.camera) await openCamera();
  } catch (e) {
    console.warn(e);
  }
  if (call !== mine || mine.state === "ended") closeMedia();
  else sendState();
  render();
}

async function openMic(mine) {
  try {
    const s = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
    const source = audio.ctx.createMediaStreamSource(s), node = new AudioWorkletNode(audio.ctx, "mic", { numberOfOutputs: 0 });
    source.connect(node);
    node.port.onmessage = ({ data }) => { if (call?.state === "active" && !call.muted) sendFrame(AUDIO, data); };
    audio.mic = { s, source };
    setMicTracks();
  } catch (e) {
    mine.muted = true;
    toast("Kein Zugriff auf das Mikrofon. Erlaube es in den Browser-Einstellungen.");
  }
}

function setMicTracks() {
  audio?.mic?.s.getTracks().forEach(t => t.enabled = !call.muted);
}

async function openCamera() {
  closeCamera();
  const mine = call;
  try {
    const s = await navigator.mediaDevices.getUserMedia({ video: { facingMode: mine.front ? "user" : "environment", width: { ideal: 640 }, height: { ideal: 480 } } });
    if (call !== mine || !mine.camera || mine.state === "ended") return s.getTracks().forEach(t => t.stop());
    stream = s;
    $("local").srcObject = s;
  } catch (e) {
    mine.camera = false;
    sendState();
    toast("Kein Zugriff auf die Kamera. Erlaube sie in den Browser-Einstellungen.");
  }
}

function closeCamera() {
  stream?.getTracks().forEach(t => t.stop());
  stream = $("local").srcObject = null;
}

function closeMedia() {
  closeCamera();
  audio?.mic?.s.getTracks().forEach(t => t.stop());
  audio?.mic?.source.disconnect();
  if (audio) audio.mic = null;
  lock?.release();
  lock = null;
}

function endCall(reason, names) {
  navigator.vibrate?.(0);
  closeMedia();
  call ??= { members: [] };
  const ended = call;
  Object.assign(ended, { state: "ended", reason, title: names || title(), members: [] });
  if (reason !== "elsewhere") beep(400, 0.3);
  show("call");
  setTimeout(() => { if (call === ended) { call = null; if (view === "call") show("home"); render(); } }, 2500);
}

function sendState() {
  if (call?.state === "active") sendJson({ op: "state", camera: call.camera, muted: call.muted });
}

const shot = document.createElement("canvas");
let turn = 0;

function cover(ctx, src, sw, sh, w, h) {
  const s = Math.max(w / sw, h / sh);
  ctx.drawImage(src, (w - sw * s) / 2, (h - sh * s) / 2, sw * s, sh * s);
}

setInterval(async () => {
  const v = $("local");
  // Ist die Leitung zu langsam, lieber Bilder auslassen als Verzögerung aufbauen.
  if (busy || call?.state !== "active" || !stream || !v.videoWidth || ws.bufferedAmount > 40000) return;
  const group = call.members.length > 1;
  // In Gruppen seltener und kleiner, weil jeder alle anderen Bilder empfangen muss.
  if (group && ++turn % 2) return;
  busy = true;
  shot.width = group ? 160 : 240;
  shot.height = shot.width * 2;
  cover(shot.getContext("2d"), v, v.videoWidth, v.videoHeight, shot.width, shot.height);
  for (const q of [0.6, 0.35, 0.15]) {
    const blob = await new Promise(r => shot.toBlob(r, "image/jpeg", q));
    if (blob && blob.size <= MAX_VIDEO) { sendFrame(VIDEO, new Uint8Array(await blob.arrayBuffer())); break; }
  }
  busy = false;
}, 1000 / FPS);

const decoding = new Set();
async function drawRemote(slot, jpg) {
  if (decoding.has(slot)) return;
  decoding.add(slot);
  try {
    const img = await createImageBitmap(new Blob([jpg], { type: "image/jpeg" }));
    const m = call?.state === "active" && call.members.find(m => m.slot === slot && m.camera), c = m && tile(m).querySelector("canvas");
    if (c && img.width <= 1024 && img.height <= 1024) {
      if (c.width !== img.width || c.height !== img.height) { c.width = img.width; c.height = img.height; }
      c.getContext("2d").drawImage(img, 0, 0);
      if (c.hidden) { c.hidden = false; render(); }
    }
    img.close();
  } catch { /* kaputtes Bild überspringen */ } finally { decoding.delete(slot); }
}

function beep(freq, seconds) {
  if (audio?.ctx.state !== "running") return;
  const o = audio.ctx.createOscillator(), g = audio.ctx.createGain(), t = audio.ctx.currentTime;
  o.frequency.value = freq;
  g.gain.setValueAtTime(0.15, t);
  g.gain.exponentialRampToValueAtTime(0.001, t + seconds);
  o.connect(g).connect(audio.ctx.destination);
  o.start(t);
  o.stop(t + seconds);
}

setInterval(() => {
  if (call?.state === "ringing") { beep(880, 0.4); setTimeout(() => beep(1100, 0.4), 250); }
  if (call?.state === "outgoing") beep(440, 0.6);
}, 2000);
setInterval(() => call && renderCall(), 1000);

// Reels. Aufbau der Videobytes wie clipMs in relay/src/worker.js.

let reels = null, reelAt = 0, reelPaused = false, comments = [];
let playing = null, playedFrom = 0, reelFrame = -1, reelBusy = false, reelSound = null, reelMoved = 0, reelAsked = 0;
const clips = new Map();
const reel = () => reels?.[reelAt];

/** Holt das aktuelle Reel und danach schon das nächste. */
function fetchClip() {
  reelAsked = Date.now();
  const r = reels.slice(reelAt, reelAt + 2).find(r => !clips.has(r.id));
  if (r) sendJson({ op: "reel_get", id: r.id });
}

function receiveClip(f) {
  const v = new DataView(f.buffer), n = v.getUint16(6), frames = [];
  let at = 10;
  for (let i = 0; i < n; i++) {
    const len = v.getUint16(at);
    frames.push(f.subarray(at + 2, at += 2 + len));
  }
  clips.set(v.getUint32(1), { ms: Math.max(300, v.getUint16(8)), frames, audio: f.subarray(at) });
  if (clips.size > 8) clips.delete(clips.keys().next().value);
  fetchClip();
}

function handleReels(o) {
  if (o.op === "comments") { if (reel()?.id === o.id) comments = o.comments; return; }
  if (o.op === "reels") { reels = o.reels; reelAt = 0; return fetchClip(); }
  if (!reels) {
    if (o.fresh && o.reel.by.id !== me) toast("hat ein Reel gepostet", openReels, o.reel.by.name);
    return;
  }
  const i = reels.findIndex(r => r.id === (o.id ?? o.reel.id));
  if (o.op === "unreel") {
    if (i < 0) return;
    reels.splice(i, 1);
    if (i < reelAt || reelAt >= reels.length) reelAt = Math.max(0, reelAt - 1);
    if (view === "comments" && !reel()) show("reels");
  } else if (i >= 0) reels[i] = o.reel;
  else if (o.fresh) {
    if (reels.length) reelAt++; // Das gerade gezeigte Reel bleibt stehen.
    reels.unshift(o.reel);
    if (o.reel.by.id !== me) toast("hat ein Reel gepostet", openReels, o.reel.by.name);
  }
  fetchClip();
}

function openReels() {
  unlockAudio();
  reels = null;
  reelPaused = false;
  show("reels");
  sendJson({ op: "reels" });
}

function moveReel(by) {
  if (Date.now() - reelMoved < 250 || !reels?.[reelAt + by]) return;
  reelMoved = Date.now();
  reelAt += by;
  reelPaused = false;
  fetchClip();
  render();
}

function fromMulaw(b) {
  const u = ~b & 0xff, s = ((u & 15) << 3) + 132 << (u >> 4 & 7);
  return (u & 0x80 ? 132 - s : s - 132) / 32768;
}

function playSound(clip) {
  reelSound?.stop();
  reelSound = null;
  if (!clip?.audio.length || !audio) return;
  const b = audio.ctx.createBuffer(1, clip.audio.length, 16000);
  b.getChannelData(0).set(Float32Array.from(clip.audio, fromMulaw));
  reelSound = audio.ctx.createBufferSource();
  reelSound.buffer = b;
  reelSound.connect(audio.ctx.destination);
  reelSound.start();
}

setInterval(async () => {
  const now = Date.now(), want = view === "reels" && !document.hidden && !reelPaused && !talking() && clips.get(reel()?.id) || null;
  if (view === "reels" && reel() && !clips.has(reel().id) && now - reelAsked > 3000) fetchClip();
  if (want !== playing || want && now - playedFrom >= want.ms) {
    if (want !== playing && !reelPaused) $("film").hidden = true;
    playing = want;
    playedFrom = now;
    reelFrame = -1;
    playSound(want);
  }
  const i = want && Math.min(want.frames.length - 1, Math.floor((now - playedFrom) * want.frames.length / want.ms));
  if (!want || reelBusy || i === reelFrame) return;
  reelBusy = true;
  reelFrame = i;
  try {
    const img = await createImageBitmap(new Blob([want.frames[i]], { type: "image/jpeg" })), c = $("film");
    if (playing === want && img.width <= 1024 && img.height <= 1024) {
      if (c.width !== img.width || c.height !== img.height) { c.width = img.width; c.height = img.height; }
      c.getContext("2d").drawImage(img, 0, 0);
      if (c.hidden) { c.hidden = false; render(); }
    }
    img.close();
  } catch { /* kaputtes Bild überspringen */ } finally { reelBusy = false; }
}, 50);

// Oberfläche

const person = id => contacts.get(id) ?? comments.find(c => c.by.id === id)?.by ?? call?.members.find(m => m.id === id);
const name = id => person(id)?.name ?? "Unbekannt";
const title = () => call.title ?? call.members.map(m => m.name).join(", ");
const other = x => x.from === me ? x.to : x.from;
const isUnread = id => id !== me && messages.some(m => m.from === id && m.time > (read[id] ?? 0));
const clock = s => `${s >= 3600 ? Math.floor(s / 3600) + ":" + String(Math.floor(s / 60) % 60).padStart(2, "0") : Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;

function when(ms) {
  const d = new Date(ms), today = d.toDateString() === new Date().toDateString();
  return d.toLocaleString("de", today ? { hour: "2-digit", minute: "2-digit" } : { day: "2-digit", month: "2-digit" });
}

/** Baut Elemente nur über textContent: Namen und Nachrichten stammen von anderen Spielern. */
function el(tag, props = {}, ...kids) {
  const e = Object.assign(document.createElement(tag), props);
  e.append(...kids);
  return e;
}

function icon(id) {
  const t = document.createElement("template");
  t.innerHTML = `<svg><use href="#${id}"/></svg>`;
  return t.content;
}

function round(id, label, onclick, className = "") {
  const b = el("button", { className: "rnd " + className, onclick }, icon(id));
  b.setAttribute("aria-label", label);
  return b;
}

/** Das Gesicht aus dem Skin, beide Ebenen; ohne Skin der Anfangsbuchstabe. */
function face(id, status) {
  const c = person(id), n = name(id), skin = c?.skin ?? "";
  const e = el("div", { className: "face " + (status ? c?.online ? "online" : "offline" : "") }, n[0].toUpperCase());
  e.style.background = `hsl(${[...id].reduce((h, x) => h * 31 + x.charCodeAt(0) | 0, 7) & 255} 40% 48%)`;
  if (/^https:\/\/textures\.minecraft\.net\/texture\/[0-9a-f]+$/.test(skin))
    for (const x of [1, 5]) {
      const i = el("i");
      i.style.backgroundImage = `url(${skin})`;
      i.style.backgroundPosition = `${x / 7 * 100}% ${1 / 7 * 100}%`;
      e.append(i);
    }
  return e;
}

const main = (title, sub) => el("div", { className: "main" }, el("b", {}, title), el("span", {}, sub));
const presence = c => c.online ? "online" : "offline";

function show(v) {
  view = v;
  if (v !== "pick") picking = null;
  for (const m of document.querySelectorAll("main")) m.hidden = m.id !== v;
  render();
}

function openChat(id) {
  peer = id;
  show("chat");
  markRead();
  $("bubbles").scrollTop = 1e9;
}

function markRead() {
  if (isUnread(peer)) sendJson({ op: "read", peer });
}

/** Ruft an oder holt die Freunde in den laufenden Anruf. */
function dial(ids, video) {
  if (!ids.length) return;
  unlockAudio();
  sendJson({ op: "call", to: ids, video });
  if (talking()) show("call");
}

function render() {
  const back = talking() && view !== "call";
  document.body.classList.toggle("incall", !!back);
  $("returnCall").hidden = !back;
  if (back) $("returnCall").textContent = `${title()} · Zurück zum Anruf`;
  ({ home: renderHome, calls: renderCalls, chats: renderChats, friends: renderFriends, reels: renderReels, comments: renderComments, pick: renderPick, chat: renderChat, call: () => call && renderCall() })[view]?.();
}

const byName = (a, b) => a.name.localeCompare(b.name);
const friends = () => [...contacts.values()].filter(c => c.status === "friend").sort((a, b) => b.online - a.online || byName(a, b));
const lonely = () => el("li", { className: "empty" }, "Füge zuerst Freunde hinzu.");

function renderHome() {
  const now = new Date();
  $("clock").textContent = now.toLocaleTimeString("de", { hour: "2-digit", minute: "2-digit" });
  $("date").textContent = now.toLocaleDateString("de", { weekday: "long", day: "numeric", month: "long" });
  badge("openChats", friends().filter(c => isUnread(c.id)).length);
  badge("openFriends", [...contacts.values()].filter(c => c.status === "incoming").length);
}

function badge(id, n) {
  const e = $(id).querySelector("em");
  e.textContent = Math.min(n, 99);
  e.hidden = !n;
}

function renderCalls() {
  $("group").disabled = friends().length < 2;
  const rows = friends().map(c => el("li", { className: "row" }, face(c.id, true), main(c.name, presence(c)),
    round("phone", `${c.name} anrufen`, () => dial([c.id], false)), round("video", `Videoanruf mit ${c.name}`, () => dial([c.id], true))));
  if (!rows.length) rows.push(lonely());
  if (calls.length) rows.push(el("li", { className: "head" }, "Verlauf"));
  for (const c of calls.slice().reverse()) {
    const done = c.result === "done";
    const what = (c.out ? "Ausgehend" : done ? "Eingehend" : "Verpasst") + (c.video ? " · Video" : "") + (done ? " · " + clock(c.seconds) : "");
    rows.push(el("li", {}, el("button", { className: "row" + (c.out || done ? "" : " missed"), onclick: () => dial(c.with.map(p => p.id), c.video) },
      main(c.with.map(p => p.name).join(", "), what), el("time", {}, when(c.time)))));
  }
  $("callList").replaceChildren(...rows);
}

function renderChats() {
  const last = new Map(messages.map(m => [other(m), m]));
  const rows = friends().sort((a, b) => (last.get(b.id)?.time ?? 0) - (last.get(a.id)?.time ?? 0)).map(c => {
    const m = last.get(c.id);
    return el("li", {}, el("button", { className: "row" + (isUnread(c.id) ? " unread" : ""), onclick: () => openChat(c.id) },
      face(c.id, true), main(c.name, m?.text ?? "Schreib die erste Nachricht"), el("time", {}, m ? when(m.time) : "")));
  });
  $("chatList").replaceChildren(...rows.length ? rows : [lonely()]);
}

function renderFriends() {
  const state = { friend: presence, incoming: () => "möchte dein Freund sein", outgoing: () => "angefragt" };
  const rows = [...contacts.values()].sort((a, b) => (b.status === "incoming") - (a.status === "incoming") || byName(a, b)).map(c => el("li", { className: "row" },
    face(c.id), main(c.name, state[c.status](c)),
    ...c.status === "incoming" ? [round("plus", `Anfrage von ${c.name} annehmen`, () => sendJson({ op: "accept_contact", id: c.id }), "ok")] : [],
    round("x", `${c.name} entfernen`, () => confirm(`${c.name} entfernen?`) && sendJson({ op: "remove", id: c.id }), "del")));
  $("friendList").replaceChildren(...rows.length ? rows : [el("li", { className: "empty" }, "Gib den Minecraft-Namen ein. Ihr könnt euch anrufen und schreiben, sobald ihr euch gegenseitig hinzugefügt habt.")]);
}

const talking = () => call && call.state !== "ended";

/** Freunde auswählen, für einen Gruppenanruf oder zum Dazuholen. */
function renderPick() {
  const adding = talking(), inside = adding ? call.members : [], free = MAX_MEMBERS - 1 - inside.length;
  for (const m of inside) picking.delete(m.id);
  const rows = friends().filter(c => !inside.some(m => m.id === c.id)).map(c => {
    const b = el("button", { className: "row", onclick: () => { picking.delete(c.id) || picking.size < free && picking.add(c.id); render(); } },
      face(c.id), main(c.name, presence(c)), el("span", { className: "dot" }, icon("check")));
    b.setAttribute("aria-pressed", picking.has(c.id));
    return el("li", {}, b);
  });
  $("pickList").replaceChildren(...rows.length ? rows : [el("li", { className: "empty" }, "Keine weiteren Freunde.")]);
  $("pickName").textContent = adding ? "Dazuholen" : "Gruppenanruf";
  $("pickCall").textContent = `${adding ? "Hinzufügen" : "Anruf"} (${picking.size})`;
  $("pickVideo").textContent = `Video (${picking.size})`;
  $("pickVideo").hidden = !!adding;
  $("pickCall").disabled = $("pickVideo").disabled = !picking.size;
}

function openPick() {
  picking = new Set();
  show("pick");
}

function renderChat() {
  $("chatName").textContent = name(peer);
  const box = $("bubbles"), atEnd = box.scrollHeight - box.scrollTop - box.clientHeight < 80;
  box.replaceChildren(...messages.filter(m => other(m) === peer).map(m =>
    el("li", { className: m.from === me ? "own" : "" }, el("p", {}, m.text), el("time", {}, when(m.time)))));
  if (atEnd) box.scrollTop = 1e9;
}

function renderReels() {
  const r = reel();
  $("reelInfo").hidden = $("reelSide").hidden = $("stage").hidden = !r;
  if (!r) $("film").hidden = true;
  $("reelHint").textContent = !reels ? "Lädt …" : !r ? "Noch keine Reels. Aufnehmen kannst du sie im Spiel auf dem Handy." : talking() ? "Reels pausieren im Anruf" : $("film").hidden ? "Lädt …" : "";
  if (!r) return;
  const [who, time, caption] = $("reelInfo").children;
  who.textContent = r.by.id === me ? "Du" : r.by.name;
  time.textContent = when(r.time);
  caption.textContent = r.caption;
  $("stage").firstChild.toggleAttribute("hidden", !reelPaused);
  $("stage").setAttribute("aria-label", reelPaused ? "Abspielen" : "Pause");
  $("like").setAttribute("aria-pressed", r.liked);
  $("like").lastChild.textContent = r.likes;
  $("openComments").lastChild.textContent = r.comments;
  $("dropReel").hidden = r.by.id !== me;
}

function renderComments() {
  const rows = comments.map(c => el("li", { className: "row" }, face(c.by.id), el("div", { className: "main" }, el("b", {}, c.by.id === me ? "Du" : c.by.name), el("p", {}, c.text)), el("time", {}, when(c.time))));
  $("commentList").replaceChildren(...rows.length ? rows : [el("li", { className: "empty" }, "Schreib den ersten Kommentar.")]);
}

const REASONS = { busy: "Besetzt", offline: "Nicht erreichbar", declined: "Anruf abgelehnt", missed: "Keine Antwort", elsewhere: "Auf anderem Gerät angenommen", lost: "Verbindung getrennt" };

function tile(m) {
  let t = [...$("tiles").children].find(t => t.dataset.id === m.id);
  if (!t) {
    t = el("div", { className: "tile" }, el("canvas", { hidden: true }), face(m.id), el("p"));
    t.dataset.id = m.id;
    $("local").before(t);
  }
  return t;
}

function renderCall() {
  const s = call.state, live = s === "active" || s === "outgoing";
  $("callName").textContent = title();
  $("callState").textContent = {
    outgoing: "Klingelt …",
    ringing: call.video ? "Eingehender Videoanruf" : "Eingehender Anruf",
    active: clock(Math.floor((Date.now() - call.since) / 1000)) + (call.members.length === 1 && call.members[0].muted ? " · stummgeschaltet" : ""),
    ended: REASONS[call.reason] ?? "Anruf beendet",
  }[s];
  for (const t of document.querySelectorAll(".tile")) if (!call.members.some(m => m.id === t.dataset.id)) t.remove();
  for (const m of call.members) {
    const t = tile(m), c = t.querySelector("canvas");
    if (s !== "active" || !m.camera) c.hidden = true;
    t.querySelector(".face").hidden = !c.hidden;
    t.querySelector("p").textContent = m.name + (m.ringing ? " · klingelt" : m.muted ? " · stumm" : "");
  }
  const big = s === "outgoing";
  $("tiles").classList.toggle("group", s === "active" && call.members.length > 1);
  $("tiles").classList.toggle("self", big && !!stream);
  $("call").classList.toggle("grouped", s === "active" && call.members.length > 1);
  // Über einem Bild braucht die Schrift einen dunklen Verlauf.
  $("call").classList.toggle("filmed", big ? !!stream : call.members.length === 1 && !$("tiles").querySelector("canvas")?.hidden);
  $("local").hidden = !live || !stream;
  $("local").classList.toggle("big", big);
  $("local").classList.toggle("mirror", call.front);
  $("ringing").hidden = s !== "ringing";
  $("active").hidden = !live;
  $("mic-b").setAttribute("aria-pressed", !call.muted);
  $("mic-b").querySelector("use").setAttribute("href", call.muted ? "#micoff" : "#mic");
  $("speaker-b").setAttribute("aria-pressed", call.speaker);
  $("camera-b").setAttribute("aria-pressed", !!call.camera);
}

let toastTimer;
function toast(text, onclick = null, title = "BallersPhone") {
  $("toast").firstChild.textContent = title;
  $("toast").lastChild.textContent = text;
  $("toast").onclick = () => { $("toast").hidden = true; onclick?.(); };
  $("toast").hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $("toast").hidden = true, 5000);
}

// Bedienung

$("pairForm").onsubmit = e => {
  e.preventDefault();
  const a = $("address").value.trim();
  if (!validAddress(a)) return toast("Die Relay-Adresse muss mit wss:// beginnen.");
  store.set("relay", a === RELAY ? "" : a); // nur ein eigenes merken, damit eine neue Standardadresse überall ankommt
  localStorage.removeItem("blockphone.token");
  connect({ code: $("code").value.replace(/\s/g, "") });
};
$("code").oninput = e => e.target.value = e.target.value.replace(/\s/g, "").slice(0, 8);
$("unpair").onclick = () => {
  if (!confirm("Dieses Smartphone vom Spiel trennen?")) return;
  wanted = false;
  localStorage.removeItem("blockphone.token");
  ws.close();
  show("pair");
};
$("openCalls").onclick = () => show("calls");
$("openChats").onclick = () => show("chats");
$("openFriends").onclick = () => show("friends");
document.querySelectorAll(".back").forEach(b => b.onclick = () => show(view === "comments" ? "reels" : view === "chat" ? "chats" : view === "pick" ? talking() ? "call" : "calls" : "home"));
$("openReels").onclick = openReels;
let swipe = null;
$("stage").onpointerdown = e => { delete $("stage").dataset.swiped; swipe = e.clientY; $("stage").setPointerCapture(e.pointerId); };
$("stage").onpointerup = e => {
  const by = swipe === null ? 0 : swipe - e.clientY;
  swipe = null;
  if (Math.abs(by) > 40) { reelMoved = 0; moveReel(Math.sign(by)); $("stage").dataset.swiped = 1; }
};
$("stage").onclick = () => {
  if ($("stage").dataset.swiped) return delete $("stage").dataset.swiped;
  unlockAudio();
  reelPaused = !reelPaused;
  render();
};
$("stage").onwheel = e => moveReel(Math.sign(e.deltaY));
addEventListener("keydown", e => {
  const by = { ArrowDown: 1, ArrowUp: -1 }[e.key];
  if (by && view === "reels") { e.preventDefault(); moveReel(by); }
});
$("like").onclick = () => sendJson({ op: "like", id: reel().id, on: !reel().liked });
$("openComments").onclick = () => { comments = []; sendJson({ op: "comments", id: reel().id }); show("comments"); };
$("dropReel").onclick = () => confirm("Dieses Reel löschen?") && sendJson({ op: "reel_delete", id: reel().id });
$("commentForm").onsubmit = e => {
  e.preventDefault();
  const text = $("comment").value.trim();
  if (!text) return;
  sendJson({ op: "comment", id: reel().id, text });
  $("comment").value = "";
};
$("group").onclick = $("add-b").onclick = openPick;
setInterval(() => view === "home" && renderHome(), 5000);
$("chatCall").onclick = () => dial([peer], false);
$("chatVideo").onclick = () => dial([peer], true);
$("sendForm").onsubmit = e => {
  e.preventDefault();
  const text = $("text").value.trim();
  if (!text) return;
  if (ws?.readyState !== WebSocket.OPEN) return toast("Keine Verbindung. Die Nachricht wurde nicht gesendet.");
  sendJson({ op: "msg", to: peer, text });
  $("text").value = "";
  $("bubbles").scrollTop = 1e9;
};
$("addForm").onsubmit = e => {
  e.preventDefault();
  sendJson({ op: "add", name: $("friend").value.trim() });
  $("friend").value = "";
};
$("pickCall").onclick = () => dial([...picking], !!call?.video);
$("pickVideo").onclick = () => dial([...picking], true);
$("accept").onclick = async () => {
  $("accept").disabled = true;
  await openMedia();
  $("accept").disabled = false;
  if (call?.state === "ringing") sendJson({ op: "accept" });
};
$("decline").onclick = $("hangup").onclick = () => sendJson({ op: "hangup" });
$("mic-b").onclick = async () => {
  call.muted = !call.muted;
  if (!call.muted && !audio?.mic) await openMic(call);
  setMicTracks(); sendState(); render();
};
$("speaker-b").onclick = () => { call.speaker = !call.speaker; if (audio?.gain) audio.gain.gain.value = call.speaker ? 1 : 0.25; render(); };
$("camera-b").onclick = async () => { call.camera = !call.camera; call.camera ? await openCamera() : closeCamera(); sendState(); render(); };
$("flip-b").onclick = async () => { call.front = !call.front; if (call.camera) await openCamera(); render(); };
$("msg-b").onclick = () => {
  const [m, more] = call.members;
  if (!more && contacts.get(m.id)?.status === "friend") return openChat(m.id);
  show("chats");
};
$("returnCall").onclick = () => show("call");
document.addEventListener("pointerdown", unlockAudio);
document.addEventListener("visibilitychange", () => { if (!document.hidden && view === "chat") markRead(); });

// Start: ein Link aus dem Spiel füllt das Formular vor, gekoppelt wird erst auf Tippen.
const [linkAddress, linkCode] = decodeURIComponent(location.hash.slice(1)).split("|");
if (location.hash) history.replaceState(null, "", location.pathname);
$("address").value = linkAddress || store.get("relay") || RELAY;
$("own").open = $("address").value !== RELAY || !RELAY;
if (linkCode) $("code").value = linkCode;
else if (store.get("token")) connect();
if (linkCode || !store.get("token")) show("pair");
