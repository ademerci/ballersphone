package blockphone.mod;

import blockphone.common.Proto;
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
import java.util.concurrent.*;

/** Mikrofon, Lautsprecher und JPEG-Bilder. Das Mikrofon ist nur im Gespräch und ohne Stummschaltung offen. */
final class Media {
    private static final AudioFormat FORMAT = new AudioFormat(Proto.SAMPLE_RATE, 16, 1, true, false);
    private static final int CHUNK = Proto.SAMPLE_RATE / 25;
    private static final int MAX_DELAY_BYTES = Proto.SAMPLE_RATE * 2 / 2;
    // Je ein Thread; ist er beschäftigt, fällt das Bild weg, statt sich aufzustauen.
    private static final ExecutorService ENCODER = worker("encode"), DECODER = worker("decode");
    private static volatile Thread mic;
    private static SourceDataLine out;

    private Media() {}

    private static ExecutorService worker(String name) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), r -> {
            Thread t = new Thread(r, "blockphone-" + name);
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
    }

    static void start() {
        stop();
        try {
            out = AudioSystem.getSourceDataLine(FORMAT);
            out.open(FORMAT, MAX_DELAY_BYTES);
            out.start();
        } catch (LineUnavailableException | IllegalArgumentException e) {
            out = null;
            LoggerFactory.getLogger("blockphone").warn("Keine Tonausgabe", e);
        }
        microphone();
    }

    /** Stumm heißt: Mikrofon wirklich zu, nicht nur nichts gesendet. */
    static void microphone() {
        mic = null;
        if (Phone.muted || Phone.call != Phone.CallState.ACTIVE) return;
        Thread t = new Thread(Media::record, "blockphone-mic");
        t.setDaemon(true);
        mic = t;
        t.start();
    }

    static void stop() {
        mic = null;
        if (out != null) {
            out.close();
            out = null;
        }
    }

    private static void record() {
        Minecraft mc = Minecraft.getInstance();
        try (TargetDataLine line = AudioSystem.getTargetDataLine(FORMAT)) {
            line.open(FORMAT, CHUNK * 8);
            line.start();
            byte[] pcm = new byte[CHUNK * 2];
            while (mic == Thread.currentThread()) {
                line.read(pcm, 0, pcm.length);
                byte[] mu = new byte[CHUNK];
                for (int i = 0; i < CHUNK; i++)
                    mu[i] = Proto.toMulaw((short) (pcm[2 * i] & 0xff | pcm[2 * i + 1] << 8));
                mc.execute(() -> {
                    if (Phone.call == Phone.CallState.ACTIVE) Net.send(Proto.AUDIO, mu);
                });
            }
        } catch (LineUnavailableException | IllegalArgumentException e) {
            LoggerFactory.getLogger("blockphone").warn("Kein Mikrofon", e);
            mc.execute(() -> {
                Phone.muted = true;
                Phone.sendState();
            });
        }
    }

    static void play(byte[] frame, boolean loud) {
        if (out == null) return;
        byte[] pcm = new byte[(frame.length - 1) * 2];
        for (int i = 1; i < frame.length; i++) {
            int s = Proto.fromMulaw(frame[i]);
            if (!loud) s /= 4;
            pcm[2 * i - 2] = (byte) s;
            pcm[2 * i - 1] = (byte) (s >> 8);
        }
        // Nie blockieren: läuft der Puffer voll, wird Ton verworfen statt immer später gespielt.
        if (out.available() >= pcm.length) out.write(pcm, 0, pcm.length);
    }

    static void encodeAndSend(BufferedImage img) {
        ENCODER.execute(() -> {
            try {
                byte[] jpg = jpeg(img);
                Minecraft.getInstance().execute(() -> {
                    if (jpg != null && Phone.sendsVideo() && Phone.call == Phone.CallState.ACTIVE) Net.send(Proto.VIDEO, jpg);
                });
            } catch (IOException e) {
                LoggerFactory.getLogger("blockphone").warn("Bild nicht kodierbar", e);
            }
        });
    }

    static byte[] jpeg(BufferedImage img) throws IOException {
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
            if (bytes.size() <= Proto.MAX_VIDEO) return bytes.toByteArray();
        }
        return null;
    }

    static void decode(byte[] frame) {
        DECODER.execute(() -> {
            try {
                BufferedImage img = readJpeg(frame, 1);
                Minecraft.getInstance().execute(() -> {
                    if (img == null || Phone.call != Phone.CallState.ACTIVE || !Phone.peerCamera) return;
                    Phone.remoteFrame = img;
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
