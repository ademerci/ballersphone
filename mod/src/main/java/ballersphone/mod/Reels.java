package ballersphone.mod;

import ballersphone.mod.Phone.*;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reels aufnehmen, posten und ansehen. Wird nur auf dem Client-Thread verändert. */
final class Reels {
    static final int MAX_MS = 15_000, MAX_FRAME = 10_500;

    record By(String id, String name, String skin) {}

    record Info(long id, By by, String caption, long time, int seconds, int likes, int comments, boolean liked) {}

    record Comment(By by, String text, long time) {}

    /** Bilder als JPEG und Ton als µ-law. Aufbau der Bytes wie clipMs in relay/src/worker.js. */
    record Clip(List<byte[]> frames, byte[] audio, int ms) {
        byte[] pack() {
            ByteBuffer b = ByteBuffer.allocate(5 + frames.stream().mapToInt(f -> f.length + 2).sum() + audio.length);
            b.put((byte) 1).putShort((short) frames.size()).putShort((short) ms);
            for (byte[] f : frames) b.putShort((short) f.length).put(f);
            return b.put(audio).array();
        }

        static Clip unpack(ByteBuffer b) {
            if (b.get() != 1) throw new IllegalArgumentException("Unbekanntes Format");
            int n = b.getShort() & 0xffff, ms = b.getShort() & 0xffff;
            if (n == 0 || ms < 300) throw new IllegalArgumentException("Leeres Reel");
            List<byte[]> frames = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                byte[] f = new byte[b.getShort() & 0xffff];
                b.get(f);
                frames.add(f);
            }
            byte[] audio = new byte[b.remaining()];
            b.get(audio);
            return new Clip(frames, audio, ms);
        }
    }

    private static final Gson GSON = new Gson();
    static final List<Info> feed = new ArrayList<>();
    static final List<Comment> comments = new ArrayList<>();
    static boolean loaded, paused, posting;
    static long deleting;
    static int at;
    private static final Map<Long, Clip> CLIPS = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Clip> e) {
            return size() > 8;
        }
    };

    static Clip recorded;
    private static List<byte[]> frames;
    private static ByteArrayOutputStream audio;
    private static long started;

    static BufferedImage shown;
    private static Clip playing;
    private static long playedFrom;
    private static int frame;
    private static long moved, asked;

    private Reels() {}

    static void reset() {
        if (running()) stop();
        feed.clear();
        comments.clear();
        CLIPS.clear();
        loaded = posting = false;
        at = 0;
    }

    static void forget(String user) {
        feed.removeIf(r -> r.by.id().equals(user));
        at = Math.clamp(at, 0, Math.max(0, feed.size() - 1));
        fetch();
    }

    static Info current() {
        return at < feed.size() ? feed.get(at) : null;
    }

    static void open() {
        loaded = paused = false;
        Net.send("reels");
    }

    static void move(int by) {
        long now = System.currentTimeMillis();
        if (now - moved < 250 || at + by < 0 || at + by >= feed.size()) return;
        moved = now;
        at += by;
        deleting = 0;
        paused = false;
        fetch();
    }

    /** Holt das aktuelle Reel und danach schon das nächste. */
    private static void fetch() {
        asked = System.currentTimeMillis();
        for (int i = at; i < Math.min(at + 2, feed.size()); i++)
            if (!CLIPS.containsKey(feed.get(i).id)) {
                Net.send("reel_get", "id", feed.get(i).id);
                return;
            }
    }

    static void receive(byte[] f) {
        try {
            ByteBuffer b = ByteBuffer.wrap(f, 1, f.length - 1);
            long id = b.getInt() & 0xffffffffL;
            CLIPS.put(id, Clip.unpack(b));
            fetch();
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger("ballersphone").warn("Reel nicht lesbar", e);
        }
    }

    static void handle(JsonObject o) {
        switch (o.get("op").getAsString()) {
            case "reels" -> {
                feed.clear();
                o.getAsJsonArray("reels").forEach(r -> add(GSON.fromJson(r, Info.class), feed.size()));
                loaded = true;
                at = 0;
                fetch();
            }
            case "reel" -> {
                Info r = GSON.fromJson(o.get("reel"), Info.class);
                for (int i = 0; i < feed.size(); i++)
                    if (feed.get(i).id == r.id) {
                        feed.set(i, r);
                        return;
                    }
                if (!o.get("fresh").getAsBoolean()) return;
                boolean mine = r.by.id().equals(Phone.me);
                if (!feed.isEmpty() && !mine) at++; // Das gerade gezeigte Reel bleibt stehen.
                add(r, 0);
                if (!mine) {
                    Phone.notice(r.by.name(), "hat ein Reel gepostet", "");
                } else if (posting) {
                    posting = false;
                    recorded = null;
                    at = 0;
                    if (Phone.page == Page.RECORD) Phone.go(Page.REELS);
                }
                fetch();
            }
            case "unreel" -> {
                long id = o.get("id").getAsLong();
                for (int i = 0; i < feed.size(); i++)
                    if (feed.get(i).id == id) {
                        feed.remove(i);
                        if (i < at || at >= feed.size()) at = Math.max(0, at - 1);
                        break;
                    }
                CLIPS.remove(id);
                fetch();
            }
            default -> {
                if (current() == null || current().id != o.get("id").getAsLong()) return;
                comments.clear();
                o.getAsJsonArray("comments").forEach(c -> {
                    Comment x = GSON.fromJson(c, Comment.class);
                    comments.add(x);
                    Faces.load(x.by.id(), x.by.skin());
                });
            }
        }
    }

    private static void add(Info r, int index) {
        feed.add(index, r);
        Faces.load(r.by.id(), r.by.skin());
    }

    static void like() {
        Info r = current();
        if (r != null) Net.send("like", "id", r.id, "on", !r.liked);
    }

    static void openComments() {
        comments.clear();
        Net.send("comments", "id", current().id);
        Phone.go(Page.COMMENTS);
    }

    static void comment(String text) {
        if (current() != null) Net.send("comment", "id", current().id, "text", text);
    }

    /** Löscht erst beim zweiten Klick. */
    static void delete() {
        long id = current().id;
        if (deleting == id) Net.send("reel_delete", "id", id);
        else deleting = id;
    }

    // Aufnahme

    static boolean running() {
        return frames != null;
    }

    /** Braucht gerade die Kamera, für die Vorschau oder die Aufnahme. */
    static boolean filming() {
        return running() || Phone.open && Phone.page == Page.RECORD && recorded == null && !Phone.inCall();
    }

    static long recordedMs() {
        return System.currentTimeMillis() - started;
    }

    static void camera() {
        if (recorded != null) return;
        PhoneCamera.preview = null;
        Phone.muted = false;
        Phone.frontCamera = true;
    }

    static void record() {
        if (Phone.inCall()) {
            Phone.notice("Reels", "Während eines Anrufs geht keine Aufnahme", "");
            return;
        }
        frames = new ArrayList<>();
        audio = new ByteArrayOutputStream();
        started = System.currentTimeMillis();
        Media.microphone();
    }

    static void frame(byte[] jpg) {
        if (running()) frames.add(jpg);
    }

    static void sound(byte[] mulaw) {
        if (running()) audio.writeBytes(mulaw);
    }

    static void stop() {
        int ms = (int) Math.min(recordedMs(), MAX_MS);
        List<byte[]> got = frames;
        frames = null;
        Media.microphone();
        if (ms < 1000 || got.isEmpty()) return;
        byte[] sound = audio.toByteArray();
        recorded = new Clip(got, Arrays.copyOf(sound, Math.min(sound.length, ms * Proto.SAMPLE_RATE / 1000)), ms);
        if (!Phone.open) Phone.notice("Reel fertig", "[" + BallersPhoneClient.OPEN.getTranslatedKeyMessage().getString() + "] Ansehen und posten", "");
        Phone.dirty = true;
    }

    static void discard() {
        recorded = null;
        posting = false;
        Phone.go(Page.RECORD);
    }

    static void post(String caption) {
        if (recorded == null || posting) return;
        byte[] text = caption.getBytes(StandardCharsets.UTF_8), clip = recorded.pack();
        posting = true;
        Net.send(Proto.REEL, ByteBuffer.allocate(2 + text.length + clip.length).putShort((short) text.length).put(text).put(clip).array());
    }

    // Wiedergabe

    /** Was gerade laufen soll, oder null. */
    private static Clip wanted() {
        if (!Phone.open || Phone.inCall()) return null;
        if (Phone.page == Page.RECORD) return recorded;
        return Phone.page == Page.REELS && current() != null && !paused ? CLIPS.get(current().id) : null;
    }

    static void tick() {
        if (running() && recordedMs() >= MAX_MS) stop();
        Clip want = wanted();
        long now = System.currentTimeMillis();
        if (Phone.page == Page.REELS && current() != null && !CLIPS.containsKey(current().id) && now - asked > 3000) fetch();
        if (want != playing || want != null && now - playedFrom >= want.ms) {
            if (want != playing && !paused) shown = null;
            playing = want;
            playedFrom = now;
            frame = -1;
            Media.sound(want == null ? null : want.audio);
        }
        if (want == null) return;
        int i = (int) Math.min(want.frames.size() - 1, (now - playedFrom) * want.frames.size() / want.ms);
        if (i == frame) return;
        frame = i;
        Media.decodeReel(want.frames.get(i), img -> {
            if (playing != want) return;
            shown = img;
            Phone.dirty = true;
        });
    }
}
