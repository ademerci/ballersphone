// Läuft im Audio-Thread. Leitung: 16 kHz mono, G.711 µ-law, wie Proto.java in der Mod.
const RATE = 16000, CHUNK = 1280;

function toMulaw(x) {
  const pcm = Math.max(-32768, Math.min(32767, Math.round(x * 32767)));
  const s = Math.min(Math.abs(pcm), 32635) + 132, exp = 24 - Math.clz32(s);
  return ~((pcm < 0 ? 0x80 : 0) | exp << 4 | s >> exp + 3 & 15) & 0xff;
}

function fromMulaw(b) {
  const u = ~b & 0xff, s = ((u & 15) << 3) + 132 << (u >> 4 & 7);
  return (u & 0x80 ? 132 - s : s - 132) / 32768;
}

// Mittelt auf 16 kHz herunter, das dämpft zugleich zu hohe Töne.
registerProcessor("mic", class extends AudioWorkletProcessor {
  out = new Uint8Array(CHUNK); n = 0; sum = 0; count = 0; phase = 0;
  process([input]) {
    for (const x of input[0] ?? []) {
      this.sum += x; this.count++; this.phase += RATE / sampleRate;
      if (this.phase < 1) continue;
      this.phase -= 1;
      this.out[this.n++] = toMulaw(this.sum / this.count);
      this.sum = this.count = 0;
      if (this.n === CHUNK) { this.port.postMessage(this.out.slice()); this.n = 0; }
    }
    return true;
  }
});

/** Puffer einer Stimme. */
class Voice {
  buf = new Float32Array(RATE); read = 0; write = 0; playing = false;
  add(data) {
    for (const b of data) this.buf[this.write++ % RATE] = fromMulaw(b);
    // Mehr als 400 ms Rückstand: aufholen statt immer später spielen.
    if (this.write - this.read > RATE * 0.4) this.read = this.write - RATE * 0.16;
  }
  next() {
    // Erst nach 120 ms Vorrat beginnen, das überbrückt schwankende Laufzeiten.
    if (!this.playing) this.playing = this.write - this.read >= RATE * 0.12;
    if (!this.playing || this.write - this.read < 2) { this.playing = false; return 0; }
    const k = Math.floor(this.read), f = this.read - k;
    this.read += RATE / sampleRate;
    return this.buf[k % RATE] * (1 - f) + this.buf[(k + 1) % RATE] * f;
  }
}

registerProcessor("speaker", class extends AudioWorkletProcessor {
  voices = new Map();
  constructor() {
    super();
    // Erstes Byte ist der Platz des Sprechers im Gespräch.
    this.port.onmessage = ({ data }) => {
      if (!this.voices.has(data[0])) this.voices.set(data[0], new Voice());
      this.voices.get(data[0]).add(data.subarray(1));
    };
  }
  process(_, [[ch]]) {
    for (let i = 0; i < ch.length; i++) {
      let x = 0;
      for (const v of this.voices.values()) x += v.next();
      ch[i] = Math.max(-1, Math.min(1, x));
    }
    return true;
  }
});
