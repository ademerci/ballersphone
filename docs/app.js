const JSON_ = 0, AUDIO = 1, VIDEO = 2, MAX_VIDEO = 30000, W = 240, H = 480, FPS = 12;
const $ = id => document.getElementById(id);
const store = { get: k => localStorage.getItem("blockphone." + k), set: (k, v) => localStorage.setItem("blockphone." + k, v) };

let ws, me, retry = 0, wanted = false;
let contacts = new Map(), messages = [], calls = [], read = {};
let view = "pair", tab = "chats", peer = "";
let call = null; // {state, peer, video, since, muted, speaker, camera, front, peerCamera, peerMuted, reason}

// Verbindung

function validAddress(a) {
  try {
    const u = new URL(a);
    return u.protocol === "wss:" || u.protocol === "ws:" && ["localhost", "127.0.0.1"].includes(u.hostname);
  } catch { return false; }
}

function connect(login) {
  wanted = true;
  const s = ws = new WebSocket(store.get("address"));
  s.binaryType = "arraybuffer";
  s.onopen = () => sendJson(login ?? { token: store.get("token") });
  s.onmessage = ({ data }) => {
    if (s !== ws) return;
    const f = new Uint8Array(data);
    if (f[0] === JSON_) handle(JSON.parse(new TextDecoder().decode(f.subarray(1))));
    else if (call?.state !== "active") return;
    else if (f[0] === AUDIO) audio?.speaker.port.postMessage(f.slice(1));
    else if (f[0] === VIDEO) drawRemote(f.slice(1));
  };
  s.onclose = e => {
    if (s !== ws) return;
    if (call) endCall("lost");
    if (e.code === 4001) {
      localStorage.removeItem("blockphone.token");
      wanted = false;
      show("pair");
      toast("Der Code ist falsch oder abgelaufen. Hol dir im Spiel einen neuen.");
    } else if (!wanted) return;
    else if (!store.get("token")) {
      toast("Keine Verbindung zum Server. Prüfe die Adresse.");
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
const sendJson = o => sendFrame(JSON_, new TextEncoder().encode(JSON.stringify(o)));

function handle(o) {
  switch (o.op) {
    case "paired": store.set("token", o.token); return;
    case "welcome":
      retry = 0;
      $("toast").hidden = true;
      ({ me, messages, calls, read } = o);
      contacts = new Map(o.contacts.map(c => [c.id, c]));
      if (view === "pair") show("lists");
      break;
    case "contact": contacts.set(o.contact.id, o.contact); break;
    case "msg":
      messages.push(o.msg);
      if (o.msg.from === me) break;
      if (view === "chat" && peer === o.msg.from && !document.hidden) markRead();
      else { toast(`${name(o.msg.from)}: ${o.msg.text}`, () => openChat(o.msg.from)); beep(1200, 0.12); }
      break;
    case "read": read[o.peer] = o.time; break;
    case "log": calls.push(o.call); break;
    case "calling": startCall("outgoing", o); break;
    case "ring": startCall("ringing", o); break;
    case "connected":
      startCall("active", o);
      sendState();
      if (!audio?.mic && !call.muted) { call.muted = true; sendState(); toast("Kein Zugriff auf das Mikrofon. Erlaube es in den Browser-Einstellungen."); }
      break;
    case "state": Object.assign(call ?? {}, { peerCamera: o.camera, peerMuted: o.muted }); break;
    case "ended": endCall(o.reason, o.peer); break;
    case "notice": toast(o.text); break;
  }
  render();
}

// Anruf

function startCall(state, o) {
  if (!call || call.state === "ended") {
    call = { muted: false, speaker: true, camera: o.video, front: true };
    if (audio?.gain) audio.gain.gain.value = 1;
  }
  Object.assign(call, { state, peer: o.peer, video: o.video, since: Date.now(), peerCamera: o.video, peerMuted: false });
  $("remote").hidden = true;
  show("call");
  if (state === "ringing") navigator.vibrate?.([400, 300, 400, 300, 400]);
  if (state === "outgoing") openMedia();
  if (state === "active") navigator.wakeLock?.request("screen").then(l => lock = l, () => {});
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
    if (mine.video && mine.camera) await openCamera();
  } catch (e) {
    console.warn(e);
  }
  if (call !== mine || mine.state === "ended") closeMedia();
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

function endCall(reason, who) {
  navigator.vibrate?.(0);
  closeMedia();
  call ??= { peer: who };
  const ended = call;
  Object.assign(ended, { state: "ended", reason });
  if (reason !== "elsewhere") beep(400, 0.3);
  show("call");
  setTimeout(() => { if (call === ended) { call = null; if (view === "call") show("lists"); render(); } }, 2500);
}

function sendState() {
  if (call?.state === "active") sendJson({ op: "state", camera: call.video && call.camera, muted: call.muted });
}

const shot = Object.assign(document.createElement("canvas"), { width: W, height: H });

function cover(ctx, src, sw, sh, w, h) {
  const s = Math.max(w / sw, h / sh);
  ctx.drawImage(src, (w - sw * s) / 2, (h - sh * s) / 2, sw * s, sh * s);
}

setInterval(async () => {
  const v = $("local");
  // Ist die Leitung zu langsam, lieber Bilder auslassen als Verzögerung aufbauen.
  if (busy || call?.state !== "active" || !stream || !v.videoWidth || ws.bufferedAmount > 40000) return;
  busy = true;
  cover(shot.getContext("2d"), v, v.videoWidth, v.videoHeight, W, H);
  for (const q of [0.6, 0.35, 0.15]) {
    const blob = await new Promise(r => shot.toBlob(r, "image/jpeg", q));
    if (blob && blob.size <= MAX_VIDEO) { sendFrame(VIDEO, new Uint8Array(await blob.arrayBuffer())); break; }
  }
  busy = false;
}, 1000 / FPS);

let decoding = false;
async function drawRemote(jpg) {
  if (decoding) return;
  decoding = true;
  try {
    const img = await createImageBitmap(new Blob([jpg], { type: "image/jpeg" }));
    const c = $("remote");
    if (call?.state === "active" && call.peerCamera && img.width <= 1024 && img.height <= 1024) {
      if (c.width !== img.width || c.height !== img.height) { c.width = img.width; c.height = img.height; }
      c.getContext("2d").drawImage(img, 0, 0);
      if (c.hidden) { c.hidden = false; render(); }
    }
    img.close();
  } catch { /* kaputtes Bild überspringen */ } finally { decoding = false; }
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

// Oberfläche

const name = id => contacts.get(id)?.name ?? "Unbekannt";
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

function icon(id, label, onclick) {
  const b = el("button", { className: "icon", onclick });
  b.setAttribute("aria-label", label);
  b.innerHTML = `<svg><use href="#${id}"/></svg>`;
  return b;
}

function face(id, status) {
  const c = contacts.get(id), n = name(id);
  const e = el("div", { className: "face " + (status ? c?.online ? "online" : "offline" : "") }, n[0].toUpperCase());
  e.style.background = `hsl(${[...id].reduce((h, x) => h * 31 + x.charCodeAt(0) | 0, 7) & 255} 40% 48%)`;
  if (/^https:\/\/textures\.minecraft\.net\/texture\/[0-9a-f]+$/.test(c?.skin ?? ""))
    for (const x of [1, 5]) {
      const i = el("i");
      i.style.backgroundImage = `url(${c.skin})`;
      i.style.backgroundPosition = `${x / 7 * 100}% ${1 / 7 * 100}%`;
      e.append(i);
    }
  return e;
}

function show(v) {
  view = v;
  for (const id of ["pair", "lists", "chat", "call"]) $(id).hidden = id !== v;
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

function dial(id, video) {
  if (call && call.state !== "ended") return;
  unlockAudio();
  sendJson({ op: "call", to: id, video });
}

function render() {
  const talking = call && call.state !== "ended" && view !== "call";
  document.body.classList.toggle("incall", !!talking);
  $("returnCall").hidden = !talking;
  if (talking) $("returnCall").textContent = `${name(call.peer)} · Zurück zum Anruf`;
  if (view === "lists") tab === "chats" ? renderChats() : renderCalls();
  if (view === "chat") renderChat();
  if (view === "call" && call) renderCall();
}

function people() {
  return [...contacts.values()].filter(c => c.id !== me).sort((a, b) => b.online - a.online || a.name.localeCompare(b.name));
}

function lists(title, items) {
  $("listTitle").textContent = title;
  document.querySelectorAll("nav button").forEach(b => b.dataset.tab === tab ? b.setAttribute("aria-current", "page") : b.removeAttribute("aria-current"));
  $("list").replaceChildren(...items.length ? items : [el("li", { className: "head" }, "Noch ist kein anderer Spieler da.")]);
}

function renderChats() {
  const last = new Map(messages.map(m => [other(m), m]));
  lists("Nachrichten", people().sort((a, b) => (last.get(b.id)?.time ?? 0) - (last.get(a.id)?.time ?? 0)).map(c => {
    const m = last.get(c.id);
    return el("li", { className: isUnread(c.id) ? "unread" : "" }, el("button", { className: "row", onclick: () => openChat(c.id) },
      face(c.id, true), el("div", { className: "main" }, el("b", {}, c.name), el("span", {}, m?.text ?? "Schreib die erste Nachricht")),
      el("time", {}, m ? when(m.time) : "")));
  }));
}

function renderCalls() {
  const rows = people().map(c => el("li", {}, face(c.id, true),
    el("div", { className: "main" }, el("b", {}, c.name), el("span", {}, c.online ? "online" : "offline")),
    icon("phone", `${c.name} anrufen`, () => dial(c.id, false)), icon("video", `Videoanruf mit ${c.name}`, () => dial(c.id, true))));
  if (calls.length) rows.push(el("li", { className: "head" }, "Verlauf"));
  for (const c of calls.slice().reverse()) {
    const out = c.from === me, done = c.result === "done";
    const what = (out ? "Ausgehend" : done ? "Eingehend" : "Verpasst") + (c.video ? " · Video" : "") + (done ? " · " + clock(c.seconds) : "");
    rows.push(el("li", { className: !out && !done ? "missed" : "" }, el("button", { className: "row", onclick: () => dial(other(c), c.video) },
      face(other(c)), el("div", { className: "main" }, el("b", {}, name(other(c))), el("span", {}, what)), el("time", {}, when(c.time)))));
  }
  lists("Telefon", rows);
}

function renderChat() {
  $("chatName").textContent = name(peer);
  const box = $("bubbles"), atEnd = box.scrollHeight - box.scrollTop - box.clientHeight < 80;
  box.replaceChildren(...messages.filter(m => other(m) === peer).map(m =>
    el("li", { className: m.from === me ? "own" : "" }, m.text, el("time", {}, when(m.time)))));
  if (atEnd) box.scrollTop = 1e9;
}

const REASONS = { busy: "Besetzt", offline: "Nicht erreichbar", declined: "Anruf abgelehnt", missed: "Keine Antwort", elsewhere: "Auf anderem Gerät angenommen", lost: "Verbindung getrennt" };

function renderCall() {
  const s = call.state, live = s === "active" || s === "outgoing";
  $("callName").textContent = name(call.peer);
  $("callState").textContent = {
    outgoing: "Klingelt …",
    ringing: call.video ? "Eingehender Videoanruf" : "Eingehender Anruf",
    active: clock(Math.floor((Date.now() - call.since) / 1000)) + (call.peerMuted ? " · stummgeschaltet" : ""),
    ended: REASONS[call.reason] ?? "Anruf beendet",
  }[s];
  if (s !== "active" || !call.peerCamera) $("remote").hidden = true;
  const big = s === "outgoing";
  $("local").hidden = !live || !stream;
  $("local").classList.toggle("big", big);
  $("local").classList.toggle("mirror", call.front);
  const noPicture = $("remote").hidden && !(big && stream);
  if ($("callFace").dataset.id !== (noPicture ? call.peer : "")) {
    $("callFace").dataset.id = noPicture ? call.peer : "";
    $("callFace").replaceChildren(...noPicture ? [face(call.peer)] : []);
  }
  $("ringing").hidden = s !== "ringing";
  $("active").hidden = !live;
  $("mic-b").setAttribute("aria-pressed", !call.muted);
  $("speaker-b").setAttribute("aria-pressed", call.speaker);
  $("camera-b").setAttribute("aria-pressed", !!(call.video && call.camera));
  $("camera-b").disabled = $("flip-b").disabled = !call.video;
}

let toastTimer;
function toast(text, onclick = null) {
  $("toast").textContent = text;
  $("toast").onclick = () => { $("toast").hidden = true; onclick?.(); };
  $("toast").hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $("toast").hidden = true, 5000);
}

// Bedienung

$("pairForm").onsubmit = e => {
  e.preventDefault();
  const a = $("address").value.trim();
  if (!validAddress(a)) return toast("Die Serveradresse muss mit wss:// beginnen.");
  store.set("address", a);
  localStorage.removeItem("blockphone.token");
  connect({ code: $("code").value.replace(/\s/g, "") });
};
$("unpair").onclick = () => {
  if (!confirm("Dieses Smartphone vom Spiel trennen?")) return;
  wanted = false;
  localStorage.removeItem("blockphone.token");
  ws.close();
  show("pair");
};
document.querySelectorAll("nav button").forEach(b => b.onclick = () => { tab = b.dataset.tab; render(); });
$("chatBack").onclick = () => show("lists");
$("chatCall").onclick = () => dial(peer, false);
$("chatVideo").onclick = () => dial(peer, true);
$("sendForm").onsubmit = e => {
  e.preventDefault();
  const text = $("text").value.trim();
  if (!text) return;
  if (ws?.readyState !== WebSocket.OPEN) return toast("Keine Verbindung. Die Nachricht wurde nicht gesendet.");
  sendJson({ op: "msg", to: peer, text });
  $("text").value = "";
  $("bubbles").scrollTop = 1e9;
};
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
$("msg-b").onclick = () => openChat(call.peer);
$("returnCall").onclick = () => show("call");
document.addEventListener("pointerdown", unlockAudio);
document.addEventListener("visibilitychange", () => { if (!document.hidden && view === "chat") markRead(); });

// Start: ein Link aus dem Spiel füllt das Formular vor, gekoppelt wird erst auf Tippen.
const [linkAddress, linkCode] = decodeURIComponent(location.hash.slice(1)).split("|");
if (location.hash) history.replaceState(null, "", location.pathname);
$("address").value = linkAddress || store.get("address") || "";
if (linkCode) $("code").value = linkCode;
else if (store.get("token")) connect();
if (linkCode || !store.get("token")) show("pair");
