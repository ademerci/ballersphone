package ballersphone.mod;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.client.Minecraft;
import org.joml.Vector3f;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;

/** Spielt gegen das echte Relay alles durch: Freunde, Nachricht, Videoanruf, Gruppenanruf. */
public final class PhoneTest implements FabricClientGameTest {
    private ClientGameTestContext ctx;
    private Relay relay;

    @Override
    public void runTest(ClientGameTestContext context) {
        ctx = context;
        try (Relay r = new Relay(Path.of(System.getProperty("ballersphone.relay")))) {
            relay = r;
            Files.writeString(Files.createDirectories(Path.of("config")).resolve("ballersphone-relay.txt"), "ws://" + Relay.HOST);
            Net.identity = r.identity(1, "Player");
            ctx.runOnClient(mc -> Net.init());
            run();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void run() throws Exception {
        // Mit -Pweb echtes Gelände statt flacher Welt, damit fehlende Chunks auffallen würden.
        try (var world = ctx.worldBuilder().setUseConsistentSettings(!Boolean.getBoolean("ballersphone.web")).create()) {
            world.getServer().runCommand("time set 2000");
            world.getServer().runCommand("give @a diamond_sword");
            ctx.waitFor(mc -> Phone.joined());
            ctx.waitTicks(100);
            Relay.Bot alex = relay.new Bot(2, "Alex"), mara = relay.new Bot(3, "Mara");
            String me = Relay.id(1);
            alex.op("{\"op\":\"add\",\"name\":\"player\"}");
            ctx.waitFor(mc -> Phone.banner != null);
            ctx.getInput().pressKey(BallersPhoneClient.OPEN);
            ctx.waitFor(mc -> Phone.open);
            ctx.waitTicks(20);
            ctx.takeScreenshot("00-startseite");
            click(20 + 2 * 59 + 26, PhoneUi.H - 104);
            check(mc -> Phone.page == Phone.Page.FRIENDS, "Freunde");
            ctx.getInput().typeChars("Mara");
            ctx.waitTicks(5);
            ctx.takeScreenshot("01-freunde");
            click(PhoneUi.W - 30, PhoneUi.TOP + 60);
            ctx.waitFor(mc -> Phone.contacts.size() == 2);
            mara.op("{\"op\":\"accept_contact\",\"id\":\"" + me + "\"}");
            ctx.waitFor(mc -> Phone.contacts.get(Relay.id(3)).friend());
            ctx.waitTicks(5);
            ctx.runOnClient(mc -> Net.send("accept_contact", "id", Relay.id(2)));
            ctx.waitFor(mc -> Phone.contacts.get(Relay.id(2)).friend());
            ctx.takeScreenshot("02-befreundet");
            ctx.runOnClient(mc -> mc.gui.screen().onClose());
            ctx.waitTicks(110);

            alex.op("{\"op\":\"msg\",\"to\":\"" + me + "\",\"text\":\"Hey, bist du schon an der Basis? Ich hab Diamanten gefunden\"}");
            ctx.waitFor(mc -> Phone.banner != null);
            ctx.waitTicks(3);
            ctx.takeScreenshot("01-hinweis");

            System.out.println("MESSUNG fps ohne Kamera=" + ctx.computeOnClient(Minecraft::getFps));
            ctx.getInput().pressKey(BallersPhoneClient.OPEN);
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
            click(20 + 26, PhoneUi.H - 104);
            check(mc -> Phone.page == Phone.Page.CALLS, "Telefon");
            ctx.waitTicks(5);
            ctx.takeScreenshot("04-telefon");
            click(PhoneUi.W - 36, PhoneUi.H - 18);
            check(mc -> Phone.page == Phone.Page.RECENTS, "Letzte Apps");
            ctx.waitTicks(5);
            ctx.takeScreenshot("05-letzte-apps");
            ctx.runOnClient(mc -> mc.gui.screen().onClose());
            ctx.waitTicks(20);

            alex.op("{\"op\":\"call\",\"to\":[\"" + me + "\"],\"video\":true}");
            ctx.waitFor(mc -> Phone.call == Phone.CallState.RINGING);
            ctx.waitTicks(20);
            ctx.takeScreenshot("06-klingelt");
            // Im Test bleibt das Mikrofon des Rechners zu.
            ctx.runOnClient(mc -> Phone.muted = true);
            ctx.getInput().pressKey(BallersPhoneClient.ACCEPT);
            ctx.waitFor(mc -> Phone.call == Phone.CallState.ACTIVE);
            for (int i = 0; i < 40; i++) {
                alex.send(Proto.VIDEO, Media.jpeg(testImage(i), Proto.MAX_VIDEO));
                alex.send(Proto.AUDIO, silence());
                ctx.waitTicks(2);
            }
            check(mc -> !Phone.frames.isEmpty() && PhoneCamera.preview != null, "Bilder in beide Richtungen");
            ctx.takeScreenshot("07-im-gespraech-laufend");
            long before = alex.count(Proto.VIDEO), t = System.nanoTime();
            ctx.waitTicks(60);
            double seconds = (System.nanoTime() - t) / 1e9;
            byte[] shot = alex.got.stream().filter(f -> f[0] == Proto.VIDEO).reduce((a, b) -> b).orElseThrow();
            Files.write(Path.of("screenshots", "selfie.jpg"), java.util.Arrays.copyOfRange(shot, 2, shot.length));
            System.out.printf("MESSUNG Bilder/s=%.1f Bytes=%d fps=%d%n",
                    (alex.count(Proto.VIDEO) - before) / seconds, shot.length, ctx.computeOnClient(Minecraft::getFps));
            ctx.getInput().pressKey(BallersPhoneClient.OPEN);
            ctx.waitTicks(20);
            ctx.takeScreenshot("08-im-gespraech-offen");
            click(col(2), PhoneUi.H - 155);
            ctx.waitFor(mc -> !Phone.camera);
            ctx.waitFor(mc -> alex.last("\"camera\":false") != null);
            click(col(3), PhoneUi.H - 85);
            ctx.waitFor(mc -> Phone.call == Phone.CallState.ENDED);
            ctx.waitTicks(3);
            ctx.takeScreenshot("09-beendet");
            ctx.waitFor(mc -> Phone.call == Phone.CallState.NONE);
            check(mc -> Phone.calls.size() == 1, "Anruf im Verlauf");

            ctx.runOnClient(mc -> Phone.dial(List.of(Relay.id(2)), true));
            ctx.waitFor(mc -> Phone.call == Phone.CallState.OUTGOING && PhoneCamera.preview != null);
            ctx.waitTicks(10);
            ctx.takeScreenshot("10-ausgehend");
            alex.op("{\"op\":\"hangup\"}");
            ctx.waitFor(mc -> Phone.call == Phone.CallState.NONE);
            check(mc -> mc.options.getCameraType().isFirstPerson() && mc.gameRenderer.mainRenderTarget().width == mc.getWindow().getWidth(),
                    "Kamera zurückgesetzt");

            group(alex, mara);
            reels(alex);
            // Beim Verlassen des Servers bleibt die Verbindung zum Relay bestehen.
            check(mc -> Phone.joined(), "verbunden");
            if (Boolean.getBoolean("ballersphone.web")) web(alex, mara);
        }
        ctx.waitTicks(40);
        check(mc -> mc.level == null && Phone.joined() && Phone.contacts.size() == 2, "Relay überlebt den Serverwechsel");
    }

    private static double col(int i) {
        return PhoneUi.W / 2.0 + (i - 1.5) * 58;
    }

    /** Gruppenanruf über die Auswahl im Handy, mit Bild von allen und Gehen eines Teilnehmers. */
    private void group(Relay.Bot alex, Relay.Bot mara) throws Exception {
        if (!ctx.computeOnClient(mc -> Phone.open)) ctx.getInput().pressKey(BallersPhoneClient.OPEN);
        ctx.waitFor(mc -> Phone.open);
        ctx.runOnClient(mc -> Phone.go(Phone.Page.PICK));
        ctx.waitTicks(15);
        click(120, PhoneUi.TOP + 44 + 30);
        click(120, PhoneUi.TOP + 44 + 76);
        ctx.waitTicks(5);
        ctx.takeScreenshot("11-auswahl");
        check(mc -> Phone.picked.size() == 2, "Auswahl");
        click(PhoneUi.W - 60, PhoneUi.BOTTOM - 25);
        ctx.waitFor(mc -> Phone.call == Phone.CallState.OUTGOING);
        ctx.runOnClient(mc -> Phone.muted = true);
        alex.op("{\"op\":\"accept\"}");
        ctx.waitFor(mc -> Phone.call == Phone.CallState.ACTIVE);
        ctx.waitTicks(10);
        ctx.takeScreenshot("12-gruppe-klingelt");
        mara.op("{\"op\":\"accept\"}");
        ctx.waitFor(mc -> Phone.members.stream().noneMatch(Phone.Member::ringing));
        long before = mara.count(Proto.VIDEO), t = System.nanoTime();
        for (int i = 0; i < 40; i++) {
            alex.send(Proto.VIDEO, Media.jpeg(testImage(i), Proto.MAX_VIDEO));
            mara.send(Proto.VIDEO, Media.jpeg(testImage(40 - i), Proto.MAX_VIDEO));
            mara.send(Proto.AUDIO, silence());
            ctx.waitTicks(2);
        }
        double seconds = (System.nanoTime() - t) / 1e9;
        check(mc -> Phone.frames.size() == 2, "Bild von beiden");
        byte[] shot = mara.got.stream().filter(f -> f[0] == Proto.VIDEO).reduce((a, b) -> b).orElseThrow();
        System.out.printf("MESSUNG Gruppe Bilder/s=%.1f Bytes=%d fps=%d%n", (mara.count(Proto.VIDEO) - before) / seconds, shot.length, ctx.computeOnClient(Minecraft::getFps));
        ctx.takeScreenshot("13-gruppe");
        alex.op("{\"op\":\"hangup\"}");
        ctx.waitFor(mc -> Phone.members.size() == 1 && Phone.frames.size() == 1);
        ctx.waitTicks(5);
        ctx.takeScreenshot("14-einer-weg");
        click(col(3), PhoneUi.H - 85);
        ctx.waitFor(mc -> Phone.call == Phone.CallState.NONE);
        ctx.runOnClient(mc -> Phone.go(Phone.Page.CALLS));
        ctx.waitTicks(5);
        ctx.takeScreenshot("15-verlauf");
        ctx.runOnClient(mc -> mc.gui.screen().onClose());
        ctx.waitTicks(10);
    }

    /** Reel eines Freundes ansehen, liken, kommentieren; dann ein eigenes aufnehmen und posten. */
    private void reels(Relay.Bot alex) throws Exception {
        List<byte[]> frames = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) frames.add(Media.jpeg(testImage(i * 2), Reels.MAX_FRAME));
        post(alex, "Meine neue Burg ist fertig, kommt vorbei und schaut sie euch an!", new Reels.Clip(frames, silence(), 2000));
        ctx.waitFor(mc -> Phone.banner != null && Phone.banner.text().contains("Reel"));
        ctx.getInput().pressKey(BallersPhoneClient.OPEN);
        ctx.waitFor(mc -> Phone.open);
        ctx.runOnClient(mc -> Phone.go(Phone.Page.HOME));
        ctx.waitTicks(20);
        ctx.takeScreenshot("20-startseite");
        ctx.runOnClient(mc -> Media.selectMic("Altes Headset"));
        click(20 + 59 + 26, PhoneUi.H - 104 - 88);
        check(mc -> Phone.page == Phone.Page.MIC, "Mikrofon-Seite");
        ctx.waitTicks(20);
        ctx.takeScreenshot("30-mikrofon-fehlt");
        // Zweite Zeile: das erste angeschlossene Mikrofon, ohne eins das fehlende.
        String second = ctx.computeOnClient(mc -> Media.mics.isEmpty() ? "Altes Headset" : Media.mics.getFirst());
        click(120, PhoneUi.TOP + 44 + 66);
        check(mc -> Media.micName.equals(second), "Mikrofon gewählt");
        if (!Files.readString(Path.of("config", "ballersphone-mic.txt")).equals(second)) throw new AssertionError("Mikrofon nicht gespeichert");
        ctx.takeScreenshot("31-mikrofon");
        click(120, PhoneUi.TOP + 44 + 20);
        check(mc -> Media.micName.isEmpty(), "Standard gewählt");
        ctx.runOnClient(mc -> Phone.go(Phone.Page.HOME));
        ctx.waitTicks(3);
        click(20 + 26, PhoneUi.H - 104 - 88);
        ctx.waitFor(mc -> Phone.page == Phone.Page.REELS && Reels.shown != null);
        click(PhoneUi.W - 25, PhoneUi.H - 218);
        ctx.waitFor(mc -> Reels.current().liked() && Reels.current().likes() == 1);
        ctx.waitTicks(5);
        ctx.takeScreenshot("21-reel");
        click(PhoneUi.W - 25, PhoneUi.H - 168);
        check(mc -> Phone.page == Phone.Page.COMMENTS, "Kommentare");
        ctx.getInput().typeChars("Sieht richtig gut aus");
        ctx.waitTicks(3);
        ctx.takeScreenshot("22-kommentar");
        click(PhoneUi.W - 29, PhoneUi.BOTTOM - 17);
        ctx.waitFor(mc -> Reels.comments.size() == 1);
        ctx.waitTicks(3);
        ctx.takeScreenshot("23-kommentare");
        ctx.runOnClient(mc -> Phone.go(Phone.Page.REELS));
        ctx.waitTicks(3);
        check(mc -> Reels.current().comments() == 1, "Kommentar gezählt");
        click(PhoneUi.W - 30, PhoneUi.TOP + 22);
        ctx.waitFor(mc -> Phone.page == Phone.Page.RECORD && PhoneCamera.preview != null);
        ctx.runOnClient(mc -> Phone.muted = true); // Im Test bleibt das Mikrofon des Rechners zu.
        ctx.waitTicks(10);
        ctx.takeScreenshot("24-aufnehmen");
        click(PhoneUi.W / 2.0, PhoneUi.H - 90);
        check(mc -> Reels.running(), "Aufnahme läuft");
        ctx.waitTicks(10);
        ctx.takeScreenshot("25-aufnahme");
        ctx.runOnClient(mc -> mc.gui.screen().onClose());
        ctx.waitTicks(40);
        ctx.takeScreenshot("26-aufnahme-laufend");
        ctx.getInput().pressKey(BallersPhoneClient.DECLINE);
        ctx.waitFor(mc -> Reels.recorded != null);
        System.out.println("MESSUNG Reel " + ctx.computeOnClient(mc -> Reels.recorded.frames().size() + " Bilder, " + Reels.recorded.ms() + " ms, " + Reels.recorded.pack().length + " Bytes"));
        ctx.waitTicks(20);
        ctx.takeScreenshot("27-hand-ohne-handy");
        ctx.getInput().pressKey(BallersPhoneClient.OPEN);
        ctx.waitFor(mc -> Phone.open && Reels.shown != null);
        ctx.getInput().typeChars("Mein erstes Reel");
        ctx.waitTicks(20);
        ctx.takeScreenshot("28-posten");
        byte[] mine = ctx.computeOnClient(mc -> Reels.recorded.pack());
        click(PhoneUi.W - 60, PhoneUi.BOTTOM - 25);
        ctx.waitFor(mc -> Phone.page == Phone.Page.REELS && Reels.feed.size() == 2 && Reels.shown != null);
        ctx.waitTicks(5);
        ctx.takeScreenshot("29-gepostet");
        long id = alex.last("Mein erstes Reel").getAsJsonObject("reel").get("id").getAsLong();
        alex.op("{\"op\":\"reel_get\",\"id\":" + id + "}");
        ctx.waitFor(mc -> alex.count(Proto.REEL) == 1);
        byte[] got = alex.got.stream().filter(f -> f[0] == Proto.REEL).findFirst().orElseThrow();
        if (!java.util.Arrays.equals(mine, java.util.Arrays.copyOfRange(got, 5, got.length))) throw new AssertionError("Reel kommt verändert an");
        if (Boolean.getBoolean("ballersphone.web")) {
            ctx.runOnClient(mc -> mc.gui.screen().onClose());
            return;
        }
        click(PhoneUi.W - 25, PhoneUi.H - 118);
        click(PhoneUi.W - 25, PhoneUi.H - 118);
        ctx.waitFor(mc -> Reels.feed.size() == 1);
        ctx.runOnClient(mc -> mc.gui.screen().onClose());
        ctx.waitTicks(10);
    }

    private static void post(Relay.Bot bot, String caption, Reels.Clip clip) {
        byte[] text = caption.getBytes(StandardCharsets.UTF_8), body = clip.pack();
        bot.send(Proto.REEL, java.nio.ByteBuffer.allocate(2 + text.length + body.length).putShort((short) text.length).put(text).put(body).array());
    }

    /** Hält das Spiel offen und nimmt Befehle aus web-test/do an, damit die Web-App gegen die echte Mod läuft. */
    private void web(Relay.Bot alex, Relay.Bot mara) throws Exception {
        Path dir = Files.createDirectories(Path.of("web-test")), todo = dir.resolve("do");
        Files.deleteIfExists(todo);
        mara.op("{\"op\":\"add\",\"name\":\"Alex\"}");
        alex.op("{\"op\":\"add\",\"name\":\"Mara\"}");
        mara.op("{\"op\":\"link\"}");
        Files.writeString(dir.resolve("code.txt"), mara.await("\"code\"").get("code").getAsString());
        for (int i = 0; i < 2400; i++) {
            ctx.waitTicks(5);
            alex.send(Proto.VIDEO, Media.jpeg(testImage(i), Proto.MAX_VIDEO));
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
                case "alex" -> alex.op("{\"op\":\"accept\"}");
                case "hangup" -> ctx.runOnClient(mc -> Phone.hangup());
                case "dial" -> ctx.runOnClient(mc -> Phone.dial(List.of(Relay.id(2), Relay.id(3)), true));
                default -> ctx.takeScreenshot("web-" + cmd);
            }
        }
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
