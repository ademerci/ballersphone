package blockphone.plugin;

import blockphone.common.Proto;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.WebsocketNotConnectedException;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.protocols.Protocol;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Verbindet Smartphones. TLS übernimmt ein Tunnel oder Proxy davor. */
final class WebServer extends WebSocketServer {
    private static final int MAX_FRAME = 64 * 1024;
    private final Hub hub;
    private final Logger log;

    /** Hängt an jeder Verbindung; vor der Anmeldung ist joined false. */
    private static final class Device implements Hub.Endpoint {
        final WebSocket ws;
        volatile boolean joined;

        Device(WebSocket ws) {
            this.ws = ws;
        }

        @Override
        public void send(byte[] frame) {
            // Bilder fallen weg, wenn das Handy nicht hinterherkommt; sonst wächst die Verzögerung.
            if (!ws.isOpen() || frame[0] == Proto.VIDEO && ws.hasBufferedData()) return;
            try {
                ws.send(frame);
            } catch (WebsocketNotConnectedException gone) {
                // Zwischen Prüfung und Senden getrennt; onClose räumt auf.
            }
        }
    }

    WebServer(InetSocketAddress address, Hub hub, Logger log) {
        super(address, List.of(new Draft_6455(List.of(), List.of(new Protocol("")), MAX_FRAME)));
        this.hub = hub;
        this.log = log;
        setReuseAddr(true);
        setConnectionLostTimeout(30);
    }

    @Override
    public void onOpen(WebSocket ws, ClientHandshake h) {
        ws.setAttachment(new Device(ws));
    }

    @Override
    public void onMessage(WebSocket ws, ByteBuffer data) {
        byte[] frame = new byte[data.remaining()];
        data.get(frame);
        Device d = ws.getAttachment();
        if (d.joined) hub.receive(d, frame);
        else login(d, frame);
    }

    private void login(Device d, byte[] frame) {
        try {
            JsonObject o = JsonParser.parseString(
                    new String(frame, 1, frame.length - 1, StandardCharsets.UTF_8)).getAsJsonObject();
            String token = o.has("code") ? hub.pair(o.get("code").getAsString()) : o.get("token").getAsString();
            String user = token == null ? null : hub.userOf(token);
            if (user != null) {
                if (o.has("code")) {
                    JsonObject r = Hub.op("paired");
                    r.addProperty("token", token);
                    Hub.send(d, r);
                }
                d.joined = true;
                hub.join(user, d);
                return;
            }
        } catch (RuntimeException ignored) {
            // Unlesbare Anmeldung zählt wie eine falsche.
        }
        // Ein Versuch je Verbindung, das bremst Durchprobieren.
        d.ws.close(4001, "login");
    }

    @Override
    public void onMessage(WebSocket ws, String text) {
        ws.close(1003, "binary only");
    }

    @Override
    public void onClose(WebSocket ws, int code, String reason, boolean remote) {
        Device d = ws.getAttachment();
        if (d != null) hub.leave(d);
    }

    @Override
    public void onError(WebSocket ws, Exception e) {
        if (ws == null) log.log(Level.SEVERE, "Der Smartphone-Zugang ist ausgefallen", e);
    }

    @Override
    public void onStart() {
        log.info("Smartphone-Zugang lauscht auf " + getAddress());
    }
}
