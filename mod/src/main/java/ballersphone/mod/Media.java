package ballersphone.mod;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.LoggerFactory;

import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.sound.sampled.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Mikrofon, Lautsprecher und JPEG-Bilder. Das Mikrofon ist nur im Gespräch oder bei einer Reel-Aufnahme und ohne Stummschaltung offen. */
final class Media {
    private static final AudioFormat FORMAT = new AudioFormat(Proto.SAMPLE_RATE, 16, 1, true, false);
    private static final int CHUNK = Proto.SAMPLE_RATE * 80 / 1000, STEP = CHUNK / 4;
    // Je ein Thread; ist er beschäftigt, fällt das Bild weg, statt sich aufzustauen.
    private static final ExecutorService ENCODER = worker("encode", 1), DECODER = worker("decode", Proto.MAX_MEMBERS);
    private static volatile Thread mic;
    private static volatile Thread mixer;
    private static final Map<Integer, Voice> VOICES = new HashMap<>();

    private static final Path MIC_FILE = FabricLoader.getInstance().getConfigDir().resolve("ballersphone-mic.txt");
    private static final DataLine.Info MIC_LINE = new DataLine.Info(TargetDataLine.class, FORMAT);
    /** Gewähltes Mikrofon, leer für das Standardgerät von Windows. */
    static volatile String micName = "";
    static List<String> mics = List.of();

    static {
        try {
            if (Files.exists(MIC_FILE)) micName = Files.readString(MIC_FILE); // ohne strip: Windows kürzt Namen, auch mit Leerzeichen am Ende
        } catch (IOException e) {
            LoggerFactory.getLogger("ballersphone").warn("Mikrofon-Auswahl nicht lesbar", e);
        }
    }

    private Media() {}

    /** Sucht die Mikrofone neben dem Spiel her, damit nichts ruckelt. */
    static void findMics() {
        Thread t = new Thread(() -> {
            // "Primärer Soundaufnahmetreiber" ist nur ein anderer Name für das Standardgerät.
            List<String> found = Arrays.stream(AudioSystem.getMixerInfo()).filter(m -> AudioSystem.getMixer(m).isLineSupported(MIC_LINE))
                    .map(Mixer.Info::getName).filter(n -> !n.startsWith("Prim")).distinct().toList();
            Minecraft.getInstance().execute(() -> {
                mics = found;
                Phone.dirty = true;
            });
        }, "ballersphone-mics");
        t.setDaemon(true);
        t.start();
    }

    static void selectMic(String name) {
        micName = name;
        try {
            Files.writeString(MIC_FILE, name);
        } catch (IOException e) {
            LoggerFactory.getLogger("ballersphone").warn("Mikrofon-Auswahl nicht gespeichert", e);
        }
        microphone();
    }

    /** Das gewählte Mikrofon; ist es nicht angeschlossen, das Standardgerät. */
    private static TargetDataLine micLine() throws LineUnavailableException {
        for (Mixer.Info m : AudioSystem.getMixerInfo())
            if (m.getName().equals(micName) && AudioSystem.getMixer(m).isLineSupported(MIC_LINE)) return AudioSystem.getTargetDataLine(FORMAT, m);
        return AudioSystem.getTargetDataLine(FORMAT);
    }

    private static ExecutorService worker(String name, int queue) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(queue), r -> {
            Thread t = new Thread(r, "ballersphone-" + name);
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
    }

    static void start() {
        stop();
        Thread t = new Thread(Media::mix, "ballersphone-speaker");
        t.setDaemon(true);
        mixer = t;
        t.start();
        microphone();
    }

    /** Stumm heißt: Mikrofon wirklich zu, nicht nur nichts gesendet. */
    static void microphone() {
        mic = null;
        if (Phone.muted || Phone.call != Phone.CallState.ACTIVE && !Reels.running()) return;
        Thread t = new Thread(Media::record, "ballersphone-mic");
        t.setDaemon(true);
        mic = t;
        t.start();
    }

    static void stop() {
        mic = mixer = null;
        synchronized (VOICES) {
            VOICES.clear();
        }
    }

    private static void record() {
        Minecraft mc = Minecraft.getInstance();
        try (TargetDataLine line = micLine()) {
            line.open(FORMAT, CHUNK * 4);
            line.start();
            byte[] pcm = new byte[CHUNK * 2];
            while (mic == Thread.currentThread()) {
                line.read(pcm, 0, pcm.length);
                byte[] mu = new byte[CHUNK];
                for (int i = 0; i < CHUNK; i++)
                    mu[i] = Proto.toMulaw((short) (pcm[2 * i] & 0xff | pcm[2 * i + 1] << 8));
                mc.execute(() -> {
                    if (Phone.call == Phone.CallState.ACTIVE) Net.send(Proto.AUDIO, mu);
                    else Reels.sound(mu);
                });
            }
        } catch (LineUnavailableException | IllegalArgumentException e) {
            LoggerFactory.getLogger("ballersphone").warn("Kein Mikrofon", e);
            mc.execute(() -> {
                Phone.muted = true;
                Phone.sendState();
            });
        }
    }

    /** Puffer einer Stimme. Beginnt erst mit etwas Vorrat, das überbrückt schwankende Laufzeiten. */
    private static final class Voice {
        final short[] ring = new short[Proto.SAMPLE_RATE];
        long read, write;
        boolean playing;

        boolean ready() {
            long stock = write - read;
            if (stock > CHUNK * 5) read = write - CHUNK * 2; // aufholen statt immer später spielen
            playing = playing ? stock >= STEP : stock >= CHUNK * 3 / 2;
            return playing;
        }
    }

    static void play(byte[] f) {
        synchronized (VOICES) {
            Voice v = VOICES.computeIfAbsent((int) f[1], k -> new Voice());
            for (int i = 2; i < f.length; i++) v.ring[(int) (v.write++ % v.ring.length)] = Proto.fromMulaw(f[i]);
        }
    }

    private static void mix() {
        try (SourceDataLine line = AudioSystem.getSourceDataLine(FORMAT)) {
            line.open(FORMAT, CHUNK * 2 * 3 / 2);
            line.start();
            byte[] pcm = new byte[STEP * 2];
            while (mixer == Thread.currentThread()) {
                int[] sum = new int[STEP];
                synchronized (VOICES) {
                    for (Voice v : VOICES.values())
                        if (v.ready()) for (int i = 0; i < STEP; i++) sum[i] += v.ring[(int) (v.read++ % v.ring.length)];
                }
                for (int i = 0; i < STEP; i++) {
                    int s = Math.clamp(Phone.speaker ? sum[i] : sum[i] / 4, Short.MIN_VALUE, Short.MAX_VALUE);
                    pcm[2 * i] = (byte) s;
                    pcm[2 * i + 1] = (byte) (s >> 8);
                }
                line.write(pcm, 0, pcm.length); // wartet, bis Platz ist, und gibt so den Takt vor
            }
        } catch (LineUnavailableException | IllegalArgumentException e) {
            LoggerFactory.getLogger("ballersphone").warn("Keine Tonausgabe", e);
        }
    }

    static void encodeAndSend(BufferedImage full, boolean small) {
        ENCODER.execute(() -> {
            try {
                BufferedImage img = full;
                if (small) {
                    img = new BufferedImage(full.getWidth() * 2 / 3, full.getHeight() * 2 / 3, BufferedImage.TYPE_INT_RGB);
                    var g = img.createGraphics();
                    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(full, 0, 0, img.getWidth(), img.getHeight(), null);
                    g.dispose();
                }
                byte[] jpg = jpeg(img, Proto.MAX_VIDEO);
                Minecraft.getInstance().execute(() -> {
                    if (jpg != null && Phone.sendsVideo() && Phone.call == Phone.CallState.ACTIVE) Net.send(Proto.VIDEO, jpg);
                });
            } catch (IOException e) {
                LoggerFactory.getLogger("ballersphone").warn("Bild nicht kodierbar", e);
            }
        });
    }

    static void encodeReel(BufferedImage img) {
        ENCODER.execute(() -> {
            try {
                byte[] jpg = jpeg(img, Reels.MAX_FRAME);
                if (jpg != null) Minecraft.getInstance().execute(() -> Reels.frame(jpg));
            } catch (IOException e) {
                LoggerFactory.getLogger("ballersphone").warn("Bild nicht kodierbar", e);
            }
        });
    }

    static void decodeReel(byte[] jpg, java.util.function.Consumer<BufferedImage> then) {
        DECODER.execute(() -> {
            try {
                BufferedImage img = readJpeg(jpg, 0);
                if (img != null) Minecraft.getInstance().execute(() -> then.accept(img));
            } catch (IOException | RuntimeException e) {
                // Kaputtes Bild: überspringen.
            }
        });
    }

    private static volatile Thread clip;

    /** Spielt den Ton eines Reels einmal ab; null hält an. */
    static void sound(byte[] mulaw) {
        clip = null;
        if (mulaw == null || mulaw.length == 0) return;
        Thread t = new Thread(() -> {
            try (SourceDataLine line = AudioSystem.getSourceDataLine(FORMAT)) {
                line.open(FORMAT, CHUNK * 3);
                line.start();
                byte[] pcm = new byte[STEP * 2];
                for (int at = 0; at < mulaw.length && clip == Thread.currentThread(); at += STEP) {
                    for (int i = 0; i < STEP; i++) {
                        int s = at + i < mulaw.length ? Proto.fromMulaw(mulaw[at + i]) : 0;
                        pcm[2 * i] = (byte) s;
                        pcm[2 * i + 1] = (byte) (s >> 8);
                    }
                    line.write(pcm, 0, pcm.length);
                }
                if (clip == Thread.currentThread()) line.drain();
            } catch (LineUnavailableException | IllegalArgumentException e) {
                LoggerFactory.getLogger("ballersphone").warn("Keine Tonausgabe", e);
            }
        }, "ballersphone-reel");
        t.setDaemon(true);
        clip = t;
        t.start();
    }

    static byte[] jpeg(BufferedImage img, int max) throws IOException {
        for (float quality = 0.6f; quality > 0.1f; quality -= 0.2f) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(Proto.MAX_VIDEO);
            ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
            try (ImageOutputStream o = new javax.imageio.stream.MemoryCacheImageOutputStream(bytes)) {
                ImageWriteParam p = w.getDefaultWriteParam();
                p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(quality);
                w.setOutput(o);
                w.write(null, new IIOImage(img, null, null), p);
            } finally {
                w.dispose();
            }
            if (bytes.size() <= max) return bytes.toByteArray();
        }
        return null;
    }

    static void decode(byte[] frame) {
        DECODER.execute(() -> {
            try {
                BufferedImage img = readJpeg(frame, 2);
                Minecraft.getInstance().execute(() -> {
                    if (img == null || Phone.members.stream().noneMatch(m -> m.slot() == frame[1] && m.camera())) return;
                    Phone.frames.put((int) frame[1], img);
                    Phone.dirty = true;
                });
            } catch (IOException | RuntimeException e) {
                // Kaputtes Bild der Gegenseite: überspringen.
            }
        });
    }

    /** Prüft erst die Maße: 30 KB JPEG können sonst Gigabyte an Speicher anfordern. */
    static BufferedImage readJpeg(byte[] data, int offset) throws IOException {
        ImageReader r = ImageIO.getImageReadersByFormatName("jpeg").next();
        try (ImageInputStream in = new javax.imageio.stream.MemoryCacheImageInputStream(
                new ByteArrayInputStream(data, offset, data.length - offset))) {
            r.setInput(in, true, true);
            return r.getWidth(0) > 1024 || r.getHeight(0) > 1024 ? null : r.read(0);
        } finally {
            r.dispose();
        }
    }
}
