package blockphone.mod;

import blockphone.common.Proto;
import blockphone.plugin.Hub;
import blockphone.plugin.TestWeb;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.joml.Vector3f;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Spielt einmal alles durch: Nachricht, Apps, eingehender und ausgehender Videoanruf. */
public final class PhoneTest implements FabricClientGameTest {
    static final class Bot implements Hub.Endpoint {
        final List<byte[]> got = new CopyOnWriteArrayList<>();

        @Override
        public void send(byte[] f) {
            got.add(f);
        }

        long count(byte type) {
            return got.stream().filter(f -> f[0] == type).count();
        }

        boolean has(String part) {
            return got.stream().anyMatch(f -> f[0] == Proto.JSON && new String(f, StandardCharsets.UTF_8).contains(part));
        }
    }

    private Hub hub;
    private ClientGameTestContext ctx;

    @Override
    public void runTest(ClientGameTestContext context) {
        ctx = context;
        try {
            if (Boolean.getBoolean("blockphone.paper")) {
                paper();
                return;
            }
            Path data = Files.createTempDirectory("blockphone").resolve("data.json");
            hub = new Hub(data, System::currentTimeMillis);
            for (String s : List.of("Alex", "Mara", "Tom_1987")) hub.know(s, s, "");
            var player = new AtomicReference<Hub.Endpoint>();
            ServerPlayNetworking.registerGlobalReceiver(Net.Frame.TYPE, (f, c) -> {
                if (player.get() != null) {
                    hub.receive(player.get(), f.data());
                    return;
                }
                String id = c.player().getUUID().toString();
                hub.know(id, "Player", "");
                player.set(b -> ServerPlayNetworking.send(c.player(), new Net.Frame(b)));
                hub.join(id, player.get());
            });
            run();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Gegen einen laufenden Paper-Server auf 127.0.0.1:25599, an dem "Alex" als Smartphone hängt. */
    private void paper() {
        String alex = "00000000-0000-0000-0000-000000000001", address = "127.0.0.1:25599";
        ctx.runOnClient(mc -> ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(address),
                new ServerData("Paper", address, ServerData.Type.OTHER), false, null));
        ctx.waitFor(mc -> Phone.joined(), 1200);
        ctx.waitTicks(60);
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("phone"));
        ctx.waitTicks(20);
        ctx.takeScreenshot("paper-code");
        int messages = ctx.computeOnClient(mc -> Phone.messages.size()), calls = ctx.computeOnClient(mc -> Phone.calls.size());
        System.out.println("MESSUNG gespeichert: Nachrichten=" + messages + " Anrufe=" + calls);
        ctx.runOnClient(mc -> Phone.dial(alex, true));
        ctx.waitFor(mc -> Phone.call != Phone.CallState.NONE);
        ctx.runOnClient(mc -> {
            Phone.muted = true;
            Media.microphone();
        });
        ctx.waitFor(mc -> Phone.call == Phone.CallState.ACTIVE && Phone.remoteFrame != null && Phone.messages.size() == messages + 1);
        ctx.waitTicks(200);
        ctx.takeScreenshot("paper-gespraech");
        ctx.runOnClient(mc -> Phone.hangup());
        ctx.waitFor(mc -> Phone.call == Phone.CallState.NONE);
        check(mc -> Phone.calls.size() == calls + 1, "Anruf im Verlauf");
        ctx.runOnClient(mc -> mc.disconnectFromWorld(net.minecraft.network.chat.Component.literal("Test")));
        ctx.waitFor(mc -> mc.level == null && !Phone.joined());
        ctx.setScreen(TitleScreen::new);
    }

    private void run() throws Exception {
        // Mit -Pweb echtes Gelände statt flacher Welt, damit fehlende Chunks auffallen würden.
        try (var world = ctx.worldBuilder().setUseConsistentSettings(!Boolean.getBoolean("blockphone.web")).create()) {
            world.getServer().runCommand("time set 2000");
            ctx.waitFor(mc -> Phone.joined());
            ctx.waitTicks(100);
            Bot alex = new Bot();
            hub.join("Alex", alex);
            String me = ctx.computeOnClient(mc -> Phone.me);

            op(alex, "{op:msg,to:'" + me + "',text:'Hey, bist du schon an der Basis? Ich hab Diamanten gefunden'}");
            ctx.waitFor(mc -> Phone.banner != null);
            ctx.waitTicks(3);
            ctx.takeScreenshot("01-hinweis");

            System.out.println("MESSUNG fps ohne Kamera=" + ctx.computeOnClient(Minecraft::getFps));
            ctx.getInput().pressKey(BlockphoneClient.OPEN);
            ctx.waitFor(mc -> Phone.open && Phone.page == Phone.Page.CHAT);
            ctx.waitTicks(20);
            ctx.getInput().typeChars("Bin gleich da!");
            ctx.waitTicks(5);
            ctx.takeScreenshot("02-chat");
            click(PhoneUi.W - 36, PhoneUi.H - 51);
            ctx.waitFor(mc -> Phone.messages.size() == 2);
            click(PhoneUi.W / 2.0, PhoneUi.H - 16);
            check(mc -> Phone.page == Phone.Page.HOME, "Startseite");
            ctx.waitTicks(5);
            ctx.takeScreenshot("03-startseite");
            click(61, PhoneUi.H - 104);
            check(mc -> Phone.page == Phone.Page.CALLS, "Telefon");
            ctx.waitTicks(5);
            ctx.takeScreenshot("04-telefon");
            click(PhoneUi.W - 36, PhoneUi.H - 18);
            check(mc -> Phone.page == Phone.Page.RECENTS, "Letzte Apps");
            ctx.waitTicks(5);
            ctx.takeScreenshot("05-letzte-apps");
            ctx.runOnClient(mc -> mc.gui.screen().onClose());
            ctx.waitTicks(20);

            op(alex, "{op:call,to:'" + me + "',video:true}");
            ctx.waitFor(mc -> Phone.call == Phone.CallState.RINGING);
            ctx.waitTicks(20);
            ctx.takeScreenshot("06-klingelt");
            // Im Test bleibt das Mikrofon des Rechners zu.
            ctx.runOnClient(mc -> Phone.muted = true);
            ctx.getInput().pressKey(BlockphoneClient.ACCEPT);
            ctx.waitFor(mc -> Phone.call == Phone.CallState.ACTIVE);
            for (int i = 0; i < 40; i++) {
                hub.receive(alex, Proto.frame(Proto.VIDEO, Media.jpeg(testImage(i))));
                hub.receive(alex, Proto.frame(Proto.AUDIO, silence()));
                ctx.waitTicks(2);
            }
            check(mc -> Phone.remoteFrame != null && PhoneCamera.preview != null, "Bilder in beide Richtungen");
            ctx.takeScreenshot("07-im-gespraech-laufend");
            long before = alex.count(Proto.VIDEO), t = System.nanoTime();
            ctx.waitTicks(60);
            double seconds = (System.nanoTime() - t) / 1e9;
            byte[] shot = alex.got.stream().filter(f -> f[0] == Proto.VIDEO).reduce((a, b) -> b).orElseThrow();
            Files.write(Path.of("screenshots", "selfie.jpg"), java.util.Arrays.copyOfRange(shot, 1, shot.length));
            System.out.printf("MESSUNG Bilder/s=%.1f Bytes=%d fps=%d%n",
                    (alex.count(Proto.VIDEO) - before) / seconds, shot.length, ctx.computeOnClient(Minecraft::getFps));
            ctx.getInput().pressKey(BlockphoneClient.OPEN);
            ctx.waitTicks(20);
            ctx.takeScreenshot("08-im-gespraech-offen");
            click(PhoneUi.W / 2.0 + 72, PhoneUi.H - 155);
            ctx.waitFor(mc -> !Phone.camera);
            ctx.waitFor(mc -> alex.has("\"camera\":false"));
            click(PhoneUi.W / 2.0 + 72, PhoneUi.H - 85);
            ctx.waitFor(mc -> Phone.call == Phone.CallState.ENDED);
            ctx.waitTicks(3);
            ctx.takeScreenshot("09-beendet");
            ctx.waitFor(mc -> Phone.call == Phone.CallState.NONE);
            check(mc -> Phone.calls.size() == 1, "Anruf im Verlauf");

            ctx.runOnClient(mc -> Phone.dial("Alex", true));
            ctx.waitFor(mc -> Phone.call == Phone.CallState.OUTGOING && PhoneCamera.preview != null);
            ctx.waitTicks(10);
            ctx.takeScreenshot("10-ausgehend");
            op(alex, "{op:hangup}");
            ctx.waitFor(mc -> Phone.call == Phone.CallState.NONE);
            check(mc -> mc.options.getCameraType().isFirstPerson() && mc.gameRenderer.mainRenderTarget().width == mc.getWindow().getWidth(),
                    "Kamera zurückgesetzt");

            if (Boolean.getBoolean("blockphone.web")) web();
        }
    }

    /** Hält das Spiel offen und nimmt Befehle aus web-test/do an, damit die Web-App gegen die echte Mod läuft. */
    private void web() throws Exception {
        Path dir = Files.createDirectories(Path.of("web-test")), todo = dir.resolve("do");
        Files.deleteIfExists(todo);
        try (var server = TestWeb.start(hub)) {
            Files.writeString(dir.resolve("code.txt"), hub.newCode("Mara"));
            for (int i = 0; i < 1200; i++) {
                ctx.waitTicks(10);
                hub.tick();
                if (!Files.exists(todo)) continue;
                String cmd = Files.readString(todo).strip();
                Files.delete(todo);
                switch (cmd) {
                    case "stop" -> {
                        return;
                    }
                    case "accept" -> ctx.runOnClient(mc -> {
                        Phone.muted = true;
                        Phone.accept();
                    });
                    case "hangup" -> ctx.runOnClient(mc -> Phone.hangup());
                    case "dial" -> ctx.runOnClient(mc -> Phone.dial("Mara", true));
                    case "code" -> Files.writeString(dir.resolve("code.txt"), hub.newCode("Mara"));
                    default -> ctx.takeScreenshot("web-" + cmd);
                }
            }
        }
    }

    private void op(Bot b, String json) {
        hub.receive(b, Proto.frame(Proto.JSON, json.getBytes(StandardCharsets.UTF_8)));
    }

    private void check(java.util.function.Predicate<Minecraft> p, String what) {
        ctx.waitTicks(2);
        if (!ctx.computeOnClient(p::test)) throw new AssertionError(what);
    }

    /** Klickt mit der echten Maus auf einen Punkt des Handys im 3D-Raum. */
    private void click(double x, double y) {
        double[] at = ctx.computeOnClient(mc -> {
            Vector3f v = PhoneModel.last.transformPosition(new Vector3f(
                    (float) (x / PhoneUi.W - 0.5) * PhoneModel.WIDTH, (float) (0.5 - y / PhoneUi.H) * PhoneModel.HEIGHT, 0));
            double t = Math.tan(Math.toRadians(mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState.hudFov) / 2);
            double w = mc.getWindow().getScreenWidth(), h = mc.getWindow().getScreenHeight();
            return new double[] {(v.x / -v.z / t / (w / h) + 1) / 2 * w, (1 - v.y / -v.z / t) / 2 * h};
        });
        ctx.getInput().setCursorPos(at[0], at[1]);
        ctx.waitTick();
        ctx.getInput().pressMouse(0);
        ctx.waitTick();
    }

    private static byte[] silence() {
        byte[] b = new byte[640];
        java.util.Arrays.fill(b, (byte) 0xff);
        return b;
    }

    private static BufferedImage testImage(int i) {
        BufferedImage img = new BufferedImage(240, 480, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(0xe0a060), 240, 480, new Color(0x406080)));
        g.fillRect(0, 0, 240, 480);
        g.setColor(Color.WHITE);
        g.fillOval(70 + i % 40, 180, 80, 80);
        g.dispose();
        return img;
    }
}
