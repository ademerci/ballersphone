package blockphone.plugin;

import blockphone.common.Proto;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * Vermittelt Nachrichten und Anrufe. Kennt weder Bukkit noch WebSocket, damit es testbar bleibt.
 * shortcut: ein Lock für alles, reicht für einige hundert Nutzer; darüber Anrufe getrennt sperren.
 */
public final class Hub {
    /** Ein verbundenes Gerät: das Spiel oder ein Smartphone. */
    public interface Endpoint {
        void send(byte[] frame);
    }

    static final class User {
        String name = "", skin = "";
    }

    record Msg(String from, String to, String text, long time) {}

    record CallLog(String from, String to, boolean video, long time, int seconds, String result) {}

    static final class State {
        Map<String, User> users = new LinkedHashMap<>();
        List<Msg> messages = new ArrayList<>();
        List<CallLog> calls = new ArrayList<>();
        /** SHA-256 des Tokens -> Nutzer. Das Token selbst wird nie gespeichert. */
        Map<String, String> tokens = new HashMap<>();
        /** "leser|absender" -> Zeitpunkt der letzten gelesenen Nachricht. */
        Map<String, Long> read = new HashMap<>();
    }

    private static final class Call {
        final String from, to;
        final boolean video;
        final long created;
        final Endpoint fromEnd;
        Endpoint toEnd;
        long answered;

        Call(String from, String to, boolean video, long created, Endpoint fromEnd) {
            this.from = from;
            this.to = to;
            this.video = video;
            this.created = created;
            this.fromEnd = fromEnd;
        }
    }

    private static final class Session {
        final String user;
        long lastVideo;
        long windowStart;
        int inWindow;

        Session(String user) {
            this.user = user;
        }
    }

    private record Code(String user, long expires) {}

    static final int KEEP_MESSAGES = 20_000, KEEP_CALLS = 5_000, SEND_MESSAGES = 300, SEND_CALLS = 50;
    static final long RING_MS = 30_000, CODE_MS = 300_000, MIN_VIDEO_GAP_MS = 50;
    static final int MAX_JSON_PER_SECOND = 20;
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final Path file;
    private final LongSupplier clock;
    private final Gson gson = new Gson();
    private final SecureRandom random = new SecureRandom();
    private final Map<Endpoint, Session> sessions = new IdentityHashMap<>();
    private final Map<String, Call> calls = new HashMap<>();
    private final Map<String, Code> codes = new HashMap<>();
    private final State state;
    private boolean dirty;

    public Hub(Path file, LongSupplier clock) throws IOException {
        this.file = file;
        this.clock = clock;
        State loaded = Files.exists(file) ? gson.fromJson(Files.readString(file), State.class) : null;
        state = loaded == null ? new State() : loaded;
    }

    public void save() throws IOException {
        String json;
        synchronized (this) {
            if (!dirty) return;
            json = gson.toJson(state);
            dirty = false;
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(tmp, json);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            synchronized (this) {
                dirty = true;
            }
            throw e;
        }
    }

    /** Trägt einen Spieler ein, damit ihn alle im Adressbuch sehen. */
    public synchronized void know(String id, String name, String skin) {
        // Neu einfügen hält die zuletzt gesehenen Spieler am Ende, siehe contacts().
        state.users.remove(id);
        User u = new User();
        u.name = name;
        u.skin = skin;
        state.users.put(id, u);
        dirty = true;
        broadcastContact(id);
    }

    public synchronized void join(String user, Endpoint e) {
        if (!state.users.containsKey(user)) throw new IllegalArgumentException("unknown user");
        sessions.put(e, new Session(user));
        JsonObject o = op("welcome");
        o.addProperty("me", user);
        o.add("contacts", contacts());
        o.add("messages", gson.toJsonTree(last(state.messages.stream()
                .filter(m -> m.from.equals(user) || m.to.equals(user)).toList(), SEND_MESSAGES)));
        o.add("calls", gson.toJsonTree(last(state.calls.stream()
                .filter(c -> c.from.equals(user) || c.to.equals(user)).toList(), SEND_CALLS)));
        JsonObject read = new JsonObject();
        state.read.forEach((k, v) -> {
            if (k.startsWith(user + "|")) read.addProperty(k.substring(user.length() + 1), v);
        });
        o.add("read", read);
        send(e, o);
        broadcastContact(user);
        Call c = calls.get(user);
        if (c != null && c.to.equals(user) && c.toEnd == null) send(e, ring(c));
    }

    public synchronized void leave(Endpoint e) {
        Session s = sessions.remove(e);
        if (s == null) return;
        Call c = calls.get(s.user);
        if (c != null) {
            boolean ringingLastDevice = c.toEnd == null && s.user.equals(c.to) && !online(c.to);
            if (e == c.fromEnd || e == c.toEnd || ringingLastDevice) end(c, "lost");
        }
        broadcastContact(s.user);
    }

    public synchronized void receive(Endpoint e, byte[] frame) {
        Session s = sessions.get(e);
        if (s == null || frame.length < 2) return;
        int size = frame.length - 1;
        switch (frame[0]) {
            case Proto.AUDIO -> {
                if (size <= Proto.MAX_AUDIO) forward(s.user, e, frame);
            }
            case Proto.VIDEO -> {
                long now = clock.getAsLong();
                if (size > Proto.MAX_VIDEO || now - s.lastVideo < MIN_VIDEO_GAP_MS) return;
                s.lastVideo = now;
                forward(s.user, e, frame);
            }
            case Proto.JSON -> {
                if (size > Proto.MAX_JSON || !allowed(s)) return;
                try {
                    handle(s.user, e, JsonParser.parseString(
                            new String(frame, 1, size, StandardCharsets.UTF_8)).getAsJsonObject());
                } catch (RuntimeException bad) {
                    error(e, "Ungültige Anfrage");
                }
            }
            default -> { }
        }
    }

    private boolean allowed(Session s) {
        long now = clock.getAsLong();
        if (now - s.windowStart >= 1000) {
            s.windowStart = now;
            s.inWindow = 0;
        }
        return ++s.inWindow <= MAX_JSON_PER_SECOND;
    }

    private void handle(String me, Endpoint e, JsonObject o) {
        switch (o.get("op").getAsString()) {
            case "msg" -> message(me, e, o.get("to").getAsString(), o.get("text").getAsString().strip());
            case "read" -> {
                String peer = o.get("peer").getAsString();
                if (!state.users.containsKey(peer)) return;
                state.read.put(me + "|" + peer, clock.getAsLong());
                dirty = true;
                JsonObject r = op("read");
                r.addProperty("peer", peer);
                r.addProperty("time", clock.getAsLong());
                toUser(me, r);
            }
            case "call" -> call(me, e, o.get("to").getAsString(), o.get("video").getAsBoolean());
            case "accept" -> accept(me, e);
            case "hangup" -> {
                Call c = calls.get(me);
                if (c == null) return;
                // Ein zweites Gerät darf ein laufendes Gespräch nicht beenden.
                boolean mine = c.answered == 0 ? me.equals(c.to) || e == c.fromEnd : e == c.fromEnd || e == c.toEnd;
                if (mine) end(c, c.answered > 0 ? "done" : me.equals(c.to) ? "declined" : "missed");
            }
            case "state" -> {
                Endpoint other = peer(me, e);
                if (other == null) return;
                JsonObject r = op("state");
                r.addProperty("camera", o.get("camera").getAsBoolean());
                r.addProperty("muted", o.get("muted").getAsBoolean());
                send(other, r);
            }
            case "link" -> {
                JsonObject r = op("code");
                r.addProperty("code", newCode(me));
                send(e, r);
            }
            case "unlink" -> {
                state.tokens.values().removeIf(me::equals);
                dirty = true;
                error(e, "Alle Smartphones wurden getrennt");
            }
            default -> error(e, "Unbekannte Anfrage");
        }
    }

    private void message(String me, Endpoint e, String to, String text) {
        if (text.isEmpty() || me.equals(to)) return;
        if (text.length() > Proto.MAX_TEXT || !state.users.containsKey(to)) {
            error(e, "Nachricht konnte nicht gesendet werden");
            return;
        }
        Msg m = new Msg(me, to, text, clock.getAsLong());
        state.messages.add(m);
        trim(state.messages, KEEP_MESSAGES);
        dirty = true;
        JsonObject o = op("msg");
        o.add("msg", gson.toJsonTree(m));
        toUser(me, o);
        toUser(to, o);
    }

    private void call(String me, Endpoint e, String to, boolean video) {
        if (me.equals(to) || !state.users.containsKey(to)) return;
        if (calls.containsKey(me)) {
            error(e, "Du telefonierst schon");
            return;
        }
        Call c = new Call(me, to, video, clock.getAsLong(), e);
        if (calls.containsKey(to) || !online(to)) {
            log(c, "missed");
            JsonObject r = op("ended");
            r.addProperty("reason", calls.containsKey(to) ? "busy" : "offline");
            r.addProperty("peer", to);
            send(e, r);
            return;
        }
        calls.put(me, c);
        calls.put(to, c);
        JsonObject r = op("calling");
        r.addProperty("peer", to);
        r.addProperty("video", video);
        send(e, r);
        toUser(to, ring(c));
    }

    private void accept(String me, Endpoint e) {
        Call c = calls.get(me);
        if (c == null || !c.to.equals(me) || c.toEnd != null) return;
        c.toEnd = e;
        c.answered = clock.getAsLong();
        send(c.fromEnd, connected(c, c.to));
        send(e, connected(c, c.from));
        // Die übrigen Geräte des Angerufenen hören auf zu klingeln.
        JsonObject r = op("ended");
        r.addProperty("reason", "elsewhere");
        r.addProperty("peer", c.from);
        sessions.forEach((x, s) -> {
            if (s.user.equals(me) && x != e) send(x, r);
        });
    }

    /** Beendet Anrufe, die zu lange klingeln. Einmal pro Sekunde aufrufen. */
    public synchronized void tick() {
        long now = clock.getAsLong();
        for (Call c : new HashSet<>(calls.values()))
            if (c.answered == 0 && now - c.created >= RING_MS) end(c, "missed");
        codes.values().removeIf(c -> c.expires < now);
    }

    private void end(Call c, String reason) {
        calls.remove(c.from, c);
        calls.remove(c.to, c);
        log(c, c.answered > 0 ? "done" : reason.equals("lost") ? "missed" : reason);
        sessions.forEach((x, s) -> {
            boolean inCall = x == c.fromEnd || x == c.toEnd || c.toEnd == null && s.user.equals(c.to);
            if (!inCall) return;
            JsonObject r = op("ended");
            r.addProperty("reason", reason);
            r.addProperty("peer", s.user.equals(c.from) ? c.to : c.from);
            send(x, r);
        });
    }

    private void log(Call c, String result) {
        int seconds = c.answered == 0 ? 0 : (int) ((clock.getAsLong() - c.answered) / 1000);
        CallLog l = new CallLog(c.from, c.to, c.video, c.created, seconds, result);
        state.calls.add(l);
        trim(state.calls, KEEP_CALLS);
        dirty = true;
        JsonObject o = op("log");
        o.add("call", gson.toJsonTree(l));
        toUser(c.from, o);
        toUser(c.to, o);
    }

    /** Ton und Bild gehen nur an das Gerät, das wirklich im Gespräch ist. */
    private void forward(String me, Endpoint from, byte[] frame) {
        Endpoint other = peer(me, from);
        if (other != null) other.send(frame);
    }

    private Endpoint peer(String me, Endpoint e) {
        Call c = calls.get(me);
        if (c == null || c.answered == 0) return null;
        return e == c.fromEnd ? c.toEnd : e == c.toEnd ? c.fromEnd : null;
    }

    /** Bei gleichem Namen zählt, wer zuletzt da war; null, wenn unbekannt. */
    public synchronized String idOf(String name) {
        String id = null;
        for (var e : state.users.entrySet()) if (e.getValue().name.equalsIgnoreCase(name)) id = e.getKey();
        return id;
    }

    public synchronized String newCode(String user) {
        codes.values().removeIf(c -> c.user.equals(user));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) b.append(CODE_CHARS.charAt(random.nextInt(CODE_CHARS.length())));
        codes.put(b.toString(), new Code(user, clock.getAsLong() + CODE_MS));
        return b.toString();
    }

    /** Tauscht einen Einmal-Code gegen ein dauerhaftes Token, oder null. */
    public synchronized String pair(String code) {
        Code c = codes.remove(code.strip().toUpperCase(Locale.ROOT));
        if (c == null || c.expires < clock.getAsLong()) return null;
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        state.tokens.put(hash(token), c.user);
        dirty = true;
        return token;
    }

    public synchronized String userOf(String token) {
        return state.tokens.get(hash(token));
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean online(String user) {
        return sessions.values().stream().anyMatch(s -> s.user.equals(user));
    }

    /** shortcut: nur die 1000 zuletzt gesehenen Spieler, darüber braucht es eine Suche auf dem Server. */
    private JsonArray contacts() {
        JsonArray a = new JsonArray();
        last(List.copyOf(state.users.keySet()), 1000).forEach(id -> a.add(contact(id)));
        return a;
    }

    private JsonObject contact(String id) {
        User u = state.users.get(id);
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", u.name);
        o.addProperty("skin", u.skin);
        o.addProperty("online", online(id));
        return o;
    }

    private void broadcastContact(String id) {
        JsonObject o = op("contact");
        o.add("contact", contact(id));
        sessions.keySet().forEach(e -> send(e, o));
    }

    private JsonObject ring(Call c) {
        JsonObject o = op("ring");
        o.addProperty("peer", c.from);
        o.addProperty("video", c.video);
        return o;
    }

    private JsonObject connected(Call c, String peer) {
        JsonObject o = op("connected");
        o.addProperty("peer", peer);
        o.addProperty("video", c.video);
        return o;
    }

    private void toUser(String user, JsonObject o) {
        sessions.forEach((e, s) -> {
            if (s.user.equals(user)) send(e, o);
        });
    }

    private static void error(Endpoint e, String text) {
        JsonObject o = op("notice");
        o.addProperty("text", text);
        send(e, o);
    }

    static JsonObject op(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("op", name);
        return o;
    }

    static void send(Endpoint e, JsonObject o) {
        e.send(Proto.frame(Proto.JSON, o.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static <T> List<T> last(List<T> l, int n) {
        return l.subList(Math.max(0, l.size() - n), l.size());
    }

    private static void trim(List<?> l, int max) {
        if (l.size() > max) l.subList(0, l.size() - max).clear();
    }
}
