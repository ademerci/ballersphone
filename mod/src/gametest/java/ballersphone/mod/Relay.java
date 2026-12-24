package ballersphone.mod;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** Das echte Relay in Cloudflares Laufzeit (wrangler dev) mit eigenem Prüfschlüssel statt dem von Mojang. */
final class Relay implements AutoCloseable {
    static final String HOST = "127.0.0.1:8796";
    private final KeyPair mojang = keys();
    private final Process process;

    Relay(Path dir) throws Exception {
        process = new ProcessBuilder("node", "node_modules/wrangler/bin/wrangler.js", "dev", "--ip", "127.0.0.1", "--port", "8796",
                "--persist-to", Files.createTempDirectory("ballersphone").toString(), "--var", "TEST_KEY:" + b64(mojang.getPublic().getEncoded()))
                .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(Path.of("relay.log").toFile()).start();
        Runtime.getRuntime().addShutdownHook(new Thread(this::close)); // auch nach einem Absturz
        for (int i = 0; !Files.readString(Path.of("relay.log")).contains("Ready on"); i++) {
            if (i > 300 || !process.isAlive()) throw new IllegalStateException("Relay startet nicht, siehe relay.log");
            Thread.sleep(100);
        }
    }

    @Override
    public void close() {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
    }

    static String id(int n) {
        return "%032x".formatted(n);
    }

    Net.Identity identity(int n, String name) {
        return (host, nonce) -> {
            KeyPair own = keys();
            long now = System.currentTimeMillis(), expires = now + 1_000_000;
            String value = b64("{\"timestamp\":%d,\"profileId\":\"%s\",\"profileName\":\"%s\",\"textures\":{}}".formatted(now, id(n), name).getBytes());
            byte[] spki = own.getPublic().getEncoded();
            JsonObject o = new JsonObject();
            o.addProperty("value", value);
            o.addProperty("signature", sign("SHA1withRSA", mojang, value.getBytes()));
            o.addProperty("key", b64(spki));
            o.addProperty("expires", expires);
            o.addProperty("keySignature", sign("SHA1withRSA", mojang, ByteBuffer.allocate(24 + spki.length).putLong(0).putLong(n).putLong(expires).put(spki).array()));
            o.addProperty("proof", sign("SHA256withRSA", own, ("blockphone-login\n" + host + "\n" + nonce).getBytes()));
            return o;
        };
    }

    private static KeyPair keys() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    private static String sign(String algorithm, KeyPair key, byte[] data) throws GeneralSecurityException {
        Signature s = Signature.getInstance(algorithm);
        s.initSign(key.getPrivate());
        s.update(data);
        return b64(s.sign());
    }

    /** Ein weiterer Spieler, der am Relay hängt. */
    final class Bot implements WebSocket.Listener {
        final List<byte[]> got = new CopyOnWriteArrayList<>();
        private final ByteArrayOutputStream part = new ByteArrayOutputStream();
        private final WebSocket ws;

        Bot(int n, String name) throws Exception {
            ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://" + HOST), this).get(10, TimeUnit.SECONDS);
            JsonObject c = await("\"challenge\"");
            op(identity(n, name).prove(HOST, c.get("nonce").getAsString()).toString());
            await("\"welcome\"");
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket w, ByteBuffer b, boolean end) {
            byte[] chunk = new byte[b.remaining()];
            b.get(chunk);
            part.writeBytes(chunk);
            if (end) {
                got.add(part.toByteArray());
                part.reset();
            }
            w.request(1);
            return null;
        }

        synchronized void send(byte type, byte[] body) {
            ws.sendBinary(ByteBuffer.wrap(Proto.frame(type, body)), true).join();
        }

        void op(String json) {
            send(Proto.JSON, json.getBytes(StandardCharsets.UTF_8));
        }

        long count(byte type) {
            return got.stream().filter(f -> f[0] == type).count();
        }

        JsonObject last(String part) {
            return got.stream().filter(f -> f[0] == Proto.JSON).map(f -> new String(f, 1, f.length - 1, StandardCharsets.UTF_8))
                    .filter(s -> s.contains(part)).reduce((a, b) -> b).map(s -> JsonParser.parseString(s).getAsJsonObject()).orElse(null);
        }

        JsonObject await(String part) throws InterruptedException {
            for (int i = 0; i < 500; i++) {
                JsonObject o = last(part);
                if (o != null) return o;
                Thread.sleep(10);
            }
            throw new AssertionError("Bot wartet vergeblich auf " + part);
        }
    }
}
