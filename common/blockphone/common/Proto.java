package blockphone.common;

/** Rahmenformat für Mod, Plugin und Web-App: 1 Byte Typ, danach der Inhalt. */
public final class Proto {
    public static final String NAMESPACE = "blockphone", PATH = "main";
    public static final byte JSON = 0, AUDIO = 1, VIDEO = 2;
    /** Minecraft lässt vom Client höchstens 32767 Byte je Nachricht zu. */
    public static final int MAX_VIDEO = 30_000;
    public static final int MAX_AUDIO = 2_048;
    public static final int MAX_JSON = 8_192;
    public static final int MAX_TEXT = 500;
    public static final int SAMPLE_RATE = 16_000;

    private Proto() {}

    public static byte[] frame(byte type, byte[] body) {
        byte[] out = new byte[body.length + 1];
        out[0] = type;
        System.arraycopy(body, 0, out, 1, body.length);
        return out;
    }

    /** G.711 µ-law: halbiert 16-Bit-Ton auf 8 Bit, ohne Bibliothek. */
    public static byte toMulaw(short pcm) {
        int sign = pcm < 0 ? 0x80 : 0;
        int s = Math.min(Math.abs((int) pcm), 32635) + 132;
        int exp = 24 - Integer.numberOfLeadingZeros(s);
        return (byte) ~(sign | exp << 4 | s >> exp + 3 & 15);
    }

    public static short fromMulaw(byte b) {
        int u = ~b & 0xff;
        int s = ((u & 15) << 3) + 132 << (u >> 4 & 7);
        return (short) ((u & 0x80) != 0 ? 132 - s : s - 132);
    }
}
