package ballersphone.mod;

/** Rahmenformat wie in relay/src/worker.js: 1 Byte Typ, dann der Inhalt. Vom Relay kommt vor Ton und Bild der Platz des Absenders. */
final class Proto {
    static final byte JSON = 0, AUDIO = 1, VIDEO = 2, REEL = 3;
    static final int MAX_VIDEO = 30_000, MAX_TEXT = 500, MAX_CAPTION = 200, MAX_MEMBERS = 8, SAMPLE_RATE = 16_000;

    private Proto() {}

    static byte[] frame(byte type, byte[] body) {
        byte[] out = new byte[body.length + 1];
        out[0] = type;
        System.arraycopy(body, 0, out, 1, body.length);
        return out;
    }

    /** G.711 µ-law: halbiert 16-Bit-Ton auf 8 Bit, ohne Bibliothek. */
    static byte toMulaw(short pcm) {
        int sign = pcm < 0 ? 0x80 : 0;
        int s = Math.min(Math.abs((int) pcm), 32635) + 132;
        int exp = 24 - Integer.numberOfLeadingZeros(s);
        return (byte) ~(sign | exp << 4 | s >> exp + 3 & 15);
    }

    static short fromMulaw(byte b) {
        int u = ~b & 0xff;
        int s = ((u & 15) << 3) + 132 << (u >> 4 & 7);
        return (short) ((u & 0x80) != 0 ? 132 - s : s - 132);
    }
}
