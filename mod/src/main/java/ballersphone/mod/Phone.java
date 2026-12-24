package ballersphone.mod;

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
import java.util.stream.Collectors;

/** Zustand des Handys. Wird nur auf dem Client-Thread verändert. */
public final class Phone {
    record Contact(String id, String name, String skin, String status, boolean online) {
        boolean friend() {
            return status.equals("friend");
        }
    }

    record Msg(String from, String to, String text, long time) {}

    record Peer(String id, String name) {}

    record CallLog(List<Peer> with, boolean video, boolean out, long time, int seconds, String result) {}

    record Member(String id, String name, String skin, boolean by, int slot, boolean ringing, boolean camera, boolean muted) {}

    record Banner(String title, String text, String peer, long until) {}

    enum Page { HOME, CALLS, CHATS, CHAT, FRIENDS, PICK, LINK, CALL, RECENTS, REELS, COMMENTS, RECORD, MIC }

    enum CallState { NONE, OUTGOING, RINGING, ACTIVE, ENDED }

    private static final Gson GSON = new Gson();
    static final Map<String, Contact> contacts = new LinkedHashMap<>();
    static final List<Msg> messages = new ArrayList<>();
    static final List<CallLog> calls = new ArrayList<>();
    static final Map<String, Long> read = new HashMap<>();
    static final Set<String> picked = new LinkedHashSet<>();
    static String me = "", chatPeer = "", draft = "", linkCode = "";
    static Page page = Page.HOME;
    static Banner banner;
    static double scroll;

    static CallState call = CallState.NONE;
    static List<Member> members = List.of();
    /** Letztes Bild je Platz im Gespräch. */
    static final Map<Integer, BufferedImage> frames = new HashMap<>();
    static String endTitle = "", endReason = "";
    static boolean video, muted, speaker, camera, frontCamera;
    static long since;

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
        return open || call != CallState.NONE || Reels.running();
    }

    static boolean typing() {
        return page == Page.CHAT || page == Page.FRIENDS || page == Page.COMMENTS || page == Page.RECORD && Reels.recorded != null;
    }

    static String name(String id) {
        Contact c = contacts.get(id);
        return c == null ? "Unbekannt" : c.name;
    }

    static String callTitle() {
        return call == CallState.ENDED ? endTitle : members.stream().map(Member::name).collect(Collectors.joining(", "));
    }

    static void reset() {
        Media.stop();
        Reels.reset();
        contacts.clear();
        messages.clear();
        calls.clear();
        read.clear();
        picked.clear();
        frames.clear();
        members = List.of();
        me = chatPeer = draft = linkCode = "";
        page = Page.HOME;
        call = CallState.NONE;
        banner = null;
        dirty = true;
    }

    static void tick() {
        ticks++;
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
        Reels.tick();
        // In Gruppen seltener und kleiner, weil jeder alle anderen Bilder empfangen muss.
        if ((sendsVideo() || Reels.filming()) && ticks % (group() ? 4 : 2) == 0) PhoneCamera.capture();
    }

    static boolean group() {
        return members.size() > 1;
    }

    static boolean sendsVideo() {
        return camera && (call == CallState.ACTIVE || call == CallState.OUTGOING);
    }

    static void receive(byte[] f) {
        if (f.length < 2) return;
        if (f[0] == Proto.JSON)
            handle(JsonParser.parseString(new String(f, 1, f.length - 1, StandardCharsets.UTF_8)).getAsJsonObject());
        else if (f[0] == Proto.REEL) Reels.receive(f);
        else if (call == CallState.ACTIVE && f[0] == Proto.AUDIO) Media.play(f);
        else if (call == CallState.ACTIVE && f[0] == Proto.VIDEO) Media.decode(f);
    }

    private static void handle(JsonObject o) {
        dirty = true;
        switch (o.get("op").getAsString()) {
            case "challenge" -> Net.login(o.get("nonce").getAsString());
            case "welcome" -> {
                reset();
                Net.welcomed();
                me = o.getAsJsonObject("me").get("id").getAsString();
                o.getAsJsonArray("contacts").forEach(c -> put(GSON.fromJson(c, Contact.class)));
                o.getAsJsonArray("messages").forEach(m -> messages.add(GSON.fromJson(m, Msg.class)));
                o.getAsJsonArray("calls").forEach(c -> calls.add(GSON.fromJson(c, CallLog.class)));
                o.getAsJsonObject("read").asMap().forEach((k, v) -> read.put(k, v.getAsLong()));
            }
            case "contact" -> {
                Contact c = GSON.fromJson(o.get("contact"), Contact.class), old = contacts.get(c.id);
                put(c);
                String was = old == null ? "" : old.status;
                if (c.status.equals("incoming") && !was.equals("incoming")) notice(c.name, "möchte dein Freund sein", "");
                if (c.friend() && was.equals("outgoing")) notice(c.name, "ist jetzt dein Freund", c.id);
            }
            case "uncontact" -> {
                String id = o.get("id").getAsString();
                contacts.remove(id);
                Reels.forget(id);
                picked.remove(id);
                if (page == Page.CHAT && chatPeer.equals(id)) go(Page.CHATS);
            }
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
            case "call" -> call(o);
            case "ended" -> {
                Media.stop();
                String names = String.join(", ", GSON.fromJson(o.get("names"), String[].class));
                endTitle = names.isEmpty() ? callTitle() : names;
                endReason = o.get("reason").getAsString();
                call = CallState.ENDED;
                members = List.of();
                frames.clear();
                since = System.currentTimeMillis();
                go(Page.CALL);
                sound(SoundEvents.NOTE_BLOCK_PLING, 0.5f);
            }
            case "code" -> linkCode = o.get("code").getAsString();
            case "reels", "reel", "unreel", "comments" -> Reels.handle(o);
            case "notice" -> {
                Reels.posting = false;
                notice("BallersPhone", o.get("text").getAsString(), "");
            }
            default -> { }
        }
    }

    private static void put(Contact c) {
        contacts.put(c.id, c);
        Faces.load(c.id, c.skin);
    }

    /** Das Relay schickt nach jeder Änderung den ganzen Anruf. */
    private static void call(JsonObject o) {
        CallState next = CallState.valueOf(o.get("state").getAsString().toUpperCase(Locale.ROOT)), old = call;
        members = List.of(GSON.fromJson(o.get("members"), Member[].class));
        members.forEach(m -> Faces.load(m.id, m.skin));
        frames.keySet().removeIf(slot -> members.stream().noneMatch(m -> m.slot == slot && m.camera));
        video = o.get("video").getAsBoolean();
        boolean fresh = !inCall();
        call = next;
        if (fresh) {
            if (Reels.running()) Reels.stop();
            muted = false;
            speaker = frontCamera = true;
            camera = video;
            frames.clear();
            PhoneCamera.preview = null;
            go(Page.CALL);
        }
        if (next != old) since = System.currentTimeMillis() - o.get("seconds").getAsLong() * 1000;
        if (next == CallState.ACTIVE && old != CallState.ACTIVE) {
            Media.start();
            sendState();
        }
    }

    static void notice(String title, String text, String peer) {
        banner = new Banner(title, text, peer, System.currentTimeMillis() + 5000);
    }

    static void go(Page p) {
        if (page != p) PhoneUi.remember(page);
        Page from = page;
        page = p;
        scroll = 0;
        draft = "";
        dirty = true;
        if (p == Page.PICK) picked.clear();
        if (p == Page.REELS && from != Page.COMMENTS) Reels.open();
        if (p == Page.RECORD) Reels.camera();
        if (p == Page.MIC) Media.findMics();
        if (p == Page.LINK) {
            linkCode = "";
            Net.send("link");
        }
    }

    static void chat(String id) {
        chatPeer = id;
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

    static void submit() {
        if (page == Page.RECORD) {
            Reels.post(draft.strip());
            return;
        }
        if (!draft.isBlank()) {
            if (page == Page.CHAT) Net.send("msg", "to", chatPeer, "text", draft.strip());
            else if (page == Page.COMMENTS) Reels.comment(draft.strip());
            else if (page == Page.FRIENDS) Net.send("add", "name", draft.strip());
        }
        draft = "";
        dirty = true;
    }

    /** Ruft an oder holt die Freunde in den laufenden Anruf. */
    static void dial(Collection<String> ids, boolean withVideo) {
        if (ids.isEmpty()) return;
        Net.send("call", "to", ids, "video", withVideo);
        if (inCall()) go(Page.CALL);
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
        Net.send("state", "camera", camera, "muted", muted);
    }

    static void sound(Holder<SoundEvent> s, float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(s, pitch));
    }
}
