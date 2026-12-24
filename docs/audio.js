// Läuft im Audio-Thread. Leitung: 16 kHz mono, G.711 µ-law, wie blockphone.common.Proto.
const RATE = 16000, CHUNK = 640;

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

registerProcessor("speaker", class extends AudioWorkletProcessor {
  buf = new Float32Array(RATE); read = 0; write = 0; playing = false;
  constructor() {
    super();
    this.port.onmessage = ({ data }) => {
      for (const b of data) this.buf[this.write++ % RATE] = fromMulaw(b);
      // Mehr als 400 ms Rückstand: aufholen statt immer später spielen.
      if (this.write - this.read > RATE * 0.4) this.read = this.write - RATE * 0.12;
    };
  }
  process(_, [[ch]]) {
    // Erst nach 80 ms Vorrat beginnen, das überbrückt schwankende Laufzeiten.
    if (!this.playing) this.playing = this.write - this.read >= RATE * 0.08;
    for (let i = 0; i < ch.length; i++) {
      if (!this.playing || this.write - this.read < 2) { this.playing = false; ch[i] = 0; continue; }
      const k = Math.floor(this.read), f = this.read - k;
      ch[i] = this.buf[k % RATE] * (1 - f) + this.buf[(k + 1) % RATE] * f;
      this.read += RATE / sampleRate;
    }
    return true;
  }
});
