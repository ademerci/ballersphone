package blockphone.plugin;

import blockphone.common.Proto;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HubTest {
    static final class Dev implements Hub.Endpoint {
        final List<byte[]> got = new ArrayList<>();

        public void send(byte[] f) {
            got.add(f);
        }

        JsonObject last(String op) {
            for (int i = got.size() - 1; i >= 0; i--) {
                byte[] f = got.get(i);
                if (f[0] != Proto.JSON) continue;
                JsonObject o = JsonParser.parseString(new String(f, 1, f.length - 1, StandardCharsets.UTF_8)).getAsJsonObject();
                if (o.get("op").getAsString().equals(op)) return o;
            }
            return null;
        }

        long count(byte type) {
            return got.stream().filter(f -> f[0] == type).count();
        }

        String ended() {
            JsonObject o = last("ended");
            return o == null ? null : o.get("reason").getAsString();
        }
    }

    @TempDir Path dir;
    long now = 1_000_000;
    Hub hub;
    Dev a = new Dev(), b = new Dev(), b2 = new Dev(), c = new Dev();

    @BeforeEach
    void setUp() throws Exception {
        hub = open();
        for (String u : List.of("a", "b", "c")) hub.know(u, u.toUpperCase(), "");
        hub.join("a", a);
        hub.join("b", b);
        hub.join("b", b2);
        hub.join("c", c);
    }

    Hub open() throws Exception {
        return new Hub(dir.resolve("data.json"), () -> now);
    }

    void op(Dev d, String json) {
        hub.receive(d, Proto.frame(Proto.JSON, json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void messagesReachAllDevicesOfBothSidesOnlyAndSurviveRestart() throws Exception {
        op(a, "{op:msg,to:b,text:'  hi '}");
        for (Dev d : List.of(a, b, b2)) assertEquals("hi", d.last("msg").getAsJsonObject("msg").get("text").getAsString());
        assertNull(c.last("msg"));
        hub.save();
        hub = open();
        Dev again = new Dev();
        hub.join("b", again);
        assertEquals(1, again.last("welcome").getAsJsonArray("messages").size());
        Dev stranger = new Dev();
        hub.join("c", stranger);
        assertEquals(0, stranger.last("welcome").getAsJsonArray("messages").size());
    }

    @Test
    void mediaGoesOnlyBetweenTheTwoDevicesInTheCall() {
        op(a, "{op:call,to:b,video:true}");
        hub.receive(a, Proto.frame(Proto.VIDEO, new byte[10]));
        assertEquals(0, b.count(Proto.VIDEO), "kein Bild vor dem Annehmen");
        op(b2, "{op:accept}");
        assertEquals("elsewhere", b.ended());
        now += 100;
        hub.receive(a, Proto.frame(Proto.VIDEO, new byte[10]));
        hub.receive(b, Proto.frame(Proto.AUDIO, new byte[10]));
        hub.receive(c, Proto.frame(Proto.AUDIO, new byte[10]));
        hub.receive(b2, Proto.frame(Proto.AUDIO, new byte[10]));
        assertEquals(1, b2.count(Proto.VIDEO));
        assertEquals(0, b.count(Proto.VIDEO));
        assertEquals(1, a.count(Proto.AUDIO), "nur das Gerät im Gespräch");
        op(b, "{op:hangup}");
        assertNull(a.ended(), "anderes Gerät darf nicht auflegen");
        now += 5000;
        op(b2, "{op:hangup}");
        assertEquals("done", a.ended());
        assertEquals(5, a.last("log").getAsJsonObject("call").get("seconds").getAsInt());
    }

    @Test
    void ringTimeoutBusyOfflineAndDisconnect() {
        op(a, "{op:call,to:b,video:false}");
        op(c, "{op:call,to:b,video:false}");
        assertEquals("busy", c.ended());
        now += Hub.RING_MS;
        hub.tick();
        assertEquals("missed", a.ended());
        assertEquals("missed", b.ended());
        op(a, "{op:call,to:c,video:false}");
        op(c, "{op:accept}");
        hub.leave(c);
        assertEquals("lost", a.ended());
        op(a, "{op:call,to:c,video:false}");
        assertEquals("offline", a.ended());
        op(a, "{op:call,to:b,video:false}");
        op(b, "{op:hangup}");
        assertEquals("declined", a.ended());
    }

    @Test
    void codesWorkOnceExpireAndTokensAreNotStored() throws Exception {
        assertNull(hub.idOf("fremd"));
        String code = hub.newCode(hub.idOf("A"));
        String token = hub.pair(code.toLowerCase());
        assertEquals("a", hub.userOf(token));
        assertNull(hub.pair(code));
        String late = hub.newCode("a");
        now += Hub.CODE_MS + 1;
        assertNull(hub.pair(late));
        hub.save();
        assertFalse(Files.readString(dir.resolve("data.json")).contains(token));
        op(a, "{op:unlink}");
        assertNull(hub.userOf(token));
    }

    @Test
    void badInputAndFloodAreHarmless() {
        op(a, "kein json");
        op(a, "{}");
        hub.receive(a, new byte[0]);
        op(a, "{op:msg,to:nobody,text:x}");
        op(a, "{op:msg,to:b,text:'" + "x".repeat(501) + "'}");
        assertNull(b.last("msg"));
        now += 1000;
        for (int i = 0; i < 100; i++) op(a, "{op:msg,to:b,text:x}");
        long got = b.got.stream().filter(f -> new String(f, StandardCharsets.UTF_8).contains("\"op\":\"msg\"")).count();
        assertEquals(Hub.MAX_JSON_PER_SECOND, got);
    }

    @Test
    void mulawRoundTrip() {
        for (int s = Short.MIN_VALUE; s <= Short.MAX_VALUE; s += 7) {
            int back = Proto.fromMulaw(Proto.toMulaw((short) s));
            assertTrue(Math.abs(back - s) <= Math.max(8, Math.abs(s) / 16 + 140 / 16), s + " -> " + back);
        }
    }
}
