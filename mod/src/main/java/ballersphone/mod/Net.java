package ballersphone.mod;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.authlib.properties.Property;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Signature;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Verbindung zum Relay, unabhängig vom Minecraft-Server. Bleibt auch beim Serverwechsel bestehen. */
final class Net {
    private static final Logger LOG = LoggerFactory.getLogger("ballersphone");
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final int MAX_FRAME = 4 << 20;

    interface Identity {
        /** Anmeldedaten samt Unterschrift unter "blockphone-login", Rechnername und Zufallszahl. */
        JsonObject prove(String host, String nonce) throws Exception;
    }

    static Identity identity = Net::minecraftAccount;
    static String problem = "Verbindung wird aufgebaut …";
    private static URI relay;
    private static Link link;
    private static long nextTry, delay = 1000;

    private Net() {}

    /** Eigenes Relay: Adresse in config/ballersphone-relay.txt, sonst gilt die eingebaute. */
    static void init() {
        Path own = FabricLoader.getInstance().getConfigDir().resolve("ballersphone-relay.txt");
        try (InputStream in = Net.class.getResourceAsStream("/ballersphone-relay.txt")) {
            String a = (Files.exists(own) ? Files.readString(own) : new String(in.readAllBytes(), StandardCharsets.UTF_8)).strip();
            URI u = URI.create(a);
            boolean local = "ws".equals(u.getScheme()) && ("127.0.0.1".equals(u.getHost()) || "localhost".equals(u.getHost()));
            if ("wss".equals(u.getScheme()) || local) relay = u;
        } catch (IOException | IllegalArgumentException e) {
            LOG.error("Relay-Adresse nicht lesbar", e);
        }
        if (relay == null) problem = "Es ist kein Relay eingestellt (config/ballersphone-relay.txt)";
    }

    static void tick() {
        long now = System.currentTimeMillis();
        if (relay == null) return;
        if (link != null) {
            link.tick(now);
        } else if (now >= nextTry) {
            link = new Link();
            Link mine = link;
            HTTP.newWebSocketBuilder().buildAsync(relay, mine).whenComplete((ws, e) -> onClient(() -> {
                if (e != null) lost(mine, "Relay nicht erreichbar");
                else if (link != mine) ws.abort();
            }));
        }
    }

    private static void onClient(Runnable r) {
        Minecraft.getInstance().execute(r);
    }

    private static void lost(Link l, String why) {
        if (link != l) return;
        link = null;
        problem = why;
        nextTry = System.currentTimeMillis() + delay;
        delay = Math.min(delay * 2, 60_000);
        Phone.reset();
    }

    static void welcomed() {
        delay = 1000;
    }

    static void send(byte type, byte[] body) {
        if (link != null) link.send(Proto.frame(type, body));
    }

    /** send("msg", "to", id, "text", text) */
    static void send(String op, Object... pairs) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        for (int i = 0; i < pairs.length; i += 2) o.add((String) pairs[i], GSON.toJsonTree(pairs[i + 1]));
        send(Proto.JSON, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void login(String nonce) {
        Link mine = link;
        CompletableFuture.supplyAsync(() -> {
            try {
                return identity.prove(relay.getRawAuthority(), nonce);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).whenComplete((o, e) -> onClient(() -> {
            if (link != mine) return;
            if (e == null) {
                mine.send(Proto.frame(Proto.JSON, o.toString().getBytes(StandardCharsets.UTF_8)));
            } else {
                LOG.warn("Anmeldung nicht möglich", e);
                mine.ws.abort();
                lost(mine, "Anmeldung nicht möglich. Du brauchst einen echten Minecraft-Account");
            }
        }));
    }

    /**
     * Beweist den Account mit dem Zertifikat, das Mojang auch für signierte Chatnachrichten ausstellt.
     * Weder das Zugangstoken noch der private Schlüssel verlassen den Rechner.
     */
    private static JsonObject minecraftAccount(String host, String nonce) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        var pair = mc.getProfileKeyPairManager().prepareKeyPair().join().orElseThrow();
        var result = mc.services().sessionService().fetchProfile(mc.getUser().getProfileId(), true);
        Property p = result.profile().properties().get("textures").iterator().next();
        var cert = pair.publicKey().data();
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(pair.privateKey());
        s.update(("blockphone-login\n" + host + "\n" + nonce).getBytes(StandardCharsets.UTF_8));
        Base64.Encoder b64 = Base64.getEncoder();
        JsonObject o = new JsonObject();
        o.addProperty("value", p.value());
        o.addProperty("signature", p.signature());
        o.addProperty("key", b64.encodeToString(cert.key().getEncoded()));
        o.addProperty("expires", cert.expiresAt().toEpochMilli());
        o.addProperty("keySignature", b64.encodeToString(cert.keySignature()));
        o.addProperty("proof", b64.encodeToString(s.sign()));
        return o;
    }

    private static final class Link implements WebSocket.Listener {
        private final ByteArrayOutputStream part = new ByteArrayOutputStream();
        private volatile WebSocket ws;
        private volatile long heard = System.currentTimeMillis();
        private long pinged = heard;
        private CompletableFuture<?> last = CompletableFuture.completedFuture(null);
        private int waiting;

        /** Java erlaubt nur eine Sendung zur Zeit, darum hintereinander. Bilder fallen bei Stau weg. */
        synchronized void send(byte[] f) {
            if (ws == null || f[0] == Proto.VIDEO && waiting > 3 || f[0] == Proto.AUDIO && waiting > 12) return;
            queue(() -> ws.sendBinary(ByteBuffer.wrap(f), true));
        }

        private synchronized void queue(java.util.function.Supplier<CompletableFuture<WebSocket>> next) {
            waiting++;
            last = last.thenCompose(x -> next.get()).whenComplete((x, e) -> {
                synchronized (this) {
                    waiting--;
                }
            });
        }

        void tick(long now) {
            if (now - heard > 75_000) {
                if (ws != null) ws.abort();
                lost(this, "Verbindung zum Relay verloren");
            } else if (ws != null && now - pinged > 30_000) {
                pinged = now;
                queue(() -> ws.sendText("ping", true));
            }
        }

        @Override
        public void onOpen(WebSocket w) {
            ws = w;
            w.request(1);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket w, ByteBuffer b, boolean end) {
            heard = System.currentTimeMillis();
            byte[] chunk = new byte[b.remaining()];
            b.get(chunk);
            part.writeBytes(chunk);
            if (part.size() > MAX_FRAME) {
                w.abort();
                onClient(() -> lost(this, "Relay antwortet nicht wie erwartet"));
                return null;
            }
            if (end) {
                byte[] f = part.toByteArray();
                part.reset();
                onClient(() -> {
                    if (link == this) Phone.receive(f);
                });
            }
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence s, boolean end) {
            heard = System.currentTimeMillis();
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
            onClient(() -> lost(this, code == 4001 ? "Das Relay hat die Anmeldung abgelehnt" : "Verbindung zum Relay getrennt"));
            return null;
        }

        @Override
        public void onError(WebSocket w, Throwable e) {
            LOG.info("Relay getrennt: {}", e.toString());
            onClient(() -> lost(this, "Verbindung zum Relay verloren"));
        }
    }
}
