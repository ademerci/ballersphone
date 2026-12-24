package blockphone.plugin;

import blockphone.common.Proto;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class WebServerTest {
    @TempDir Path dir;
    Hub hub;
    WebServer server;
    int port;

    @BeforeEach
    void start() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        hub = new Hub(dir.resolve("data.json"), System::currentTimeMillis);
        hub.know("a", "A", "");
        server = new WebServer(new InetSocketAddress("127.0.0.1", port), hub, Logger.getLogger("test"));
        server.start();
    }

    @AfterEach
    void stop() throws Exception {
        server.stop(500);
    }

    /** Meldet sich an und liefert die ersten Antworten; "CLOSE code" beim Rauswurf. */
    BlockingQueue<String> login(String json) throws Exception {
        BlockingQueue<String> got = new LinkedBlockingQueue<>();
        WebSocket ws = null;
        for (int i = 0; ws == null; i++) {
            try {
                ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + port), new WebSocket.Listener() {
                    public CompletionStage<?> onBinary(WebSocket w, ByteBuffer b, boolean last) {
                        got.add(StandardCharsets.UTF_8.decode(b).toString());
                        w.request(1);
                        return null;
                    }

                    public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                        got.add("CLOSE " + code);
                        return null;
                    }
                }).get(5, TimeUnit.SECONDS);
            } catch (ExecutionException notYetListening) {
                if (i > 20) throw notYetListening;
                Thread.sleep(50);
            }
        }
        ws.sendBinary(ByteBuffer.wrap(Proto.frame(Proto.JSON, json.getBytes(StandardCharsets.UTF_8))), true).join();
        return got;
    }

    @Test
    void pairsWithCodeThenLogsInWithToken() throws Exception {
        var got = login("{\"code\":\"" + hub.newCode("a") + "\"}");
        String paired = got.poll(5, TimeUnit.SECONDS);
        assertTrue(paired.contains("paired"), paired);
        assertTrue(got.poll(5, TimeUnit.SECONDS).contains("welcome"));
        String token = paired.replaceAll(".*\"token\":\"([^\"]+)\".*", "$1").strip();
        assertTrue(login("{\"token\":\"" + token + "\"}").poll(5, TimeUnit.SECONDS).contains("welcome"));
    }

    @Test
    void rejectsWrongLogin() throws Exception {
        for (String s : new String[] {"{\"code\":\"FALSCH\"}", "{\"token\":\"x\"}", "{}", "kein json"})
            assertEquals("CLOSE 4001", login(s).poll(5, TimeUnit.SECONDS));
    }
}
