package blockphone.mod;

import blockphone.common.Proto;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Zustand des Handys. Wird nur auf dem Client-Thread verändert. */
public final class Phone {
    record Contact(String id, String name, String skin, boolean online) {}

    record Msg(String from, String to, String text, long time) {}

    record CallLog(String from, String to, boolean video, long time, int seconds, String result) {}

    record Banner(String title, String text, String peer, long until) {}

    enum Page { HOME, CALLS, CHATS, CHAT, LINK, CALL, RECENTS }

    enum CallState { NONE, OUTGOING, RINGING, ACTIVE, ENDED }

    private static final Gson GSON = new Gson();
    static final Map<String, Contact> contacts = new LinkedHashMap<>();
    static final List<Msg> messages = new ArrayList<>();
    static final List<CallLog> calls = new ArrayList<>();
    static final Map<String, Long> read = new HashMap<>();
    static String me = "", chatPeer = "", draft = "", linkCode = "";
    static Page page = Page.HOME;
    static Banner banner;
    static double scroll;

    static CallState call = CallState.NONE;
    static String peer = "", endReason = "";
    static boolean video, muted, speaker, camera, frontCamera, peerCamera, peerMuted;
    static long since;
    static BufferedImage remoteFrame;

    static boolean open;
    static boolean dirty = true;
    private static int ticks;

    private Phone() {}

    static boolean joined() {
        return !me.isEmpty();
    }

    static boolean inCall() {
        return call == CallState.OUTGOING || call == CallState.RINGING || call == CallState.ACTIVE;
    }

    /** Sichtbar in der Hand, auch ohne geöffnete Bedienung. */
    static boolean visible() {
        return open || call != CallState.NONE;
    }

    static String name(String id) {
        Contact c = contacts.get(id);
        return c == null ? "Unbekannt" : c.name;
    }

    static void reset() {
        Media.stop();
        contacts.clear();
        messages.clear();
        calls.clear();
        read.clear();
        me = chatPeer = draft = linkCode = "";
        page = Page.HOME;
        call = CallState.NONE;
        banner = null;
        remoteFrame = null;
        dirty = true;
    }

    static void tick() {
        ticks++;
        if (!joined() && ticks % 40 == 0 && Net.available()) Net.send("hello");
        if (call == CallState.RINGING && ticks % 30 == 0) sound(SoundEvents.NOTE_BLOCK_CHIME, 1.2f);
        if (call == CallState.OUTGOING && ticks % 50 == 0) sound(SoundEvents.NOTE_BLOCK_PLING, 0.7f);
        if (call == CallState.ENDED && System.currentTimeMillis() - since > 2500) {
            call = CallState.NONE;
            if (page == Page.CALL) go(Page.CALLS);
        }
        if (banner != null && banner.until < System.currentTimeMillis()) {
            banner = null;
            dirty = true;
        }
        if (ticks % 10 == 0) dirty = true;
        if (sendsVideo() && ticks % 2 == 0) PhoneCamera.capture();
    }

    static boolean sendsVideo() {
        return video && camera && (call == CallState.ACTIVE || call == CallState.OUTGOING);
    }

    static void receive(byte[] f) {
        if (f.length < 2) return;
        if (f[0] == Proto.AUDIO && call == CallState.ACTIVE) Media.play(f, speaker);
        else if (f[0] == Proto.VIDEO && call == CallState.ACTIVE) Media.decode(f);
        else if (f[0] == Proto.JSON)
            handle(JsonParser.parseString(new String(f, 1, f.length - 1, StandardCharsets.UTF_8)).getAsJsonObject());
    }

    private static void handle(JsonObject o) {
        dirty = true;
        switch (o.get("op").getAsString()) {
            case "welcome" -> {
                reset();
                me = o.get("me").getAsString();
                o.getAsJsonArray("contacts").forEach(c -> put(GSON.fromJson(c, Contact.class)));
                o.getAsJsonArray("messages").forEach(m -> messages.add(GSON.fromJson(m, Msg.class)));
                o.getAsJsonArray("calls").forEach(c -> calls.add(GSON.fromJson(c, CallLog.class)));
                o.getAsJsonObject("read").asMap().forEach((k, v) -> read.put(k, v.getAsLong()));
            }
            case "contact" -> put(GSON.fromJson(o.get("contact"), Contact.class));
            case "msg" -> {
                Msg m = GSON.fromJson(o.get("msg"), Msg.class);
                messages.add(m);
                if (m.from.equals(me)) return;
                if (open && page == Page.CHAT && chatPeer.equals(m.from)) {
                    markRead();
                } else {
                    notice(name(m.from), m.text, m.from);
                    sound(SoundEvents.NOTE_BLOCK_BELL, 1.5f);
                }
            }
            case "read" -> read.put(o.get("peer").getAsString(), o.get("time").getAsLong());
            case "log" -> calls.add(GSON.fromJson(o.get("call"), CallLog.class));
            case "calling" -> start(CallState.OUTGOING, o);
            case "ring" -> start(CallState.RINGING, o);
            case "connected" -> {
                start(CallState.ACTIVE, o);
                Media.start();
                sendState();
            }
            case "state" -> {
                peerCamera = o.get("camera").getAsBoolean();
                peerMuted = o.get("muted").getAsBoolean();
                if (!peerCamera) remoteFrame = null;
            }
            case "ended" -> {
                Media.stop();
                peer = o.get("peer").getAsString();
                endReason = o.get("reason").getAsString();
                call = CallState.ENDED;
                since = System.currentTimeMillis();
                go(Page.CALL);
                sound(SoundEvents.NOTE_BLOCK_PLING, 0.5f);
            }
            case "code" -> linkCode = o.get("code").getAsString();
            case "notice" -> notice("Blockphone", o.get("text").getAsString(), "");
            default -> { }
        }
    }

    private static void put(Contact c) {
        contacts.put(c.id, c);
        Faces.load(c.id, c.skin);
    }

    private static void start(CallState state, JsonObject o) {
        boolean fresh = !inCall();
        call = state;
        peer = o.get("peer").getAsString();
        video = o.get("video").getAsBoolean();
        since = System.currentTimeMillis();
        if (fresh) {
            muted = false;
            speaker = frontCamera = true;
            camera = video;
            remoteFrame = null;
            PhoneCamera.preview = null;
        }
        peerCamera = video;
        peerMuted = false;
        go(Page.CALL);
    }

    private static void notice(String title, String text, String peer) {
        banner = new Banner(title, text, peer, System.currentTimeMillis() + 5000);
    }

    static void go(Page p) {
        if (page != p) PhoneUi.remember(page);
        page = p;
        scroll = 0;
        dirty = true;
        if (p == Page.LINK) {
            linkCode = "";
            Net.send("link");
        }
    }

    static void chat(String id) {
        chatPeer = id;
        draft = "";
        go(Page.CHAT);
        markRead();
    }

    static void markRead() {
        if (unread(chatPeer)) Net.send("read", "peer", chatPeer);
    }

    static boolean unread(String id) {
        long seen = read.getOrDefault(id, 0L);
        return !id.equals(me) && messages.stream().anyMatch(m -> m.from.equals(id) && m.time > seen);
    }

    static void sendDraft() {
        if (!draft.isBlank()) Net.send("msg", "to", chatPeer, "text", draft.strip());
        draft = "";
        dirty = true;
    }

    static void dial(String id, boolean withVideo) {
        if (!inCall()) Net.send("call", "to", id, "video", withVideo);
    }

    static void accept() {
        if (call == CallState.RINGING) Net.send("accept");
    }

    static void hangup() {
        if (inCall()) Net.send("hangup");
    }

    static void sendState() {
        if (!camera) PhoneCamera.preview = null;
        dirty = true;
        Net.send("state", "camera", video && camera, "muted", muted);
    }

    static void sound(Holder<SoundEvent> s, float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(s, pitch));
    }
}
