package blockphone.mod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.*;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

public final class BlockphoneClient implements ClientModInitializer {
    private static final KeyMapping.Category KEYS =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("blockphone", "main"));
    static final KeyMapping OPEN = key("open", GLFW.GLFW_KEY_H);
    static final KeyMapping ACCEPT = key("accept", GLFW.GLFW_KEY_J);
    static final KeyMapping DECLINE = key("decline", GLFW.GLFW_KEY_N);

    private static KeyMapping key(String name, int code) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping("key.blockphone." + name, code, KEYS));
    }

    @Override
    public void onInitializeClient() {
        Net.init();
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> mc.execute(Phone::reset));
        ClientTickEvents.END_CLIENT_TICK.register(BlockphoneClient::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("blockphone", "banner"), (g, delta) -> banner(g));
    }

    private static void tick(Minecraft mc) {
        if (mc.player == null) return;
        Phone.tick();
        while (OPEN.consumeClick()) open(mc);
        while (ACCEPT.consumeClick()) Phone.accept();
        while (DECLINE.consumeClick()) Phone.hangup();
    }

    private static void open(Minecraft mc) {
        if (!Phone.joined()) {
            mc.player.sendOverlayMessage(Component.literal("Auf diesem Server ist Blockphone nicht installiert"));
            return;
        }
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        if (Phone.banner != null && !Phone.banner.peer().isEmpty() && !Phone.inCall()) Phone.chat(Phone.banner.peer());
        Phone.banner = null;
        mc.gui.setScreen(new PhoneScreen());
    }

    private static String fit(Font font, String s, int width) {
        return font.width(s) <= width ? s : font.plainSubstrByWidth(s, width - 6) + "…";
    }

    /** Hinweis oben, solange das Handy nicht bedient wird. */
    private static void banner(GuiGraphicsExtractor g) {
        if (Phone.open) return;
        String title, text;
        if (Phone.call == Phone.CallState.RINGING) {
            title = Phone.name(Phone.peer) + (Phone.video ? " · Videoanruf" : " · Anruf");
            text = "[" + ACCEPT.getTranslatedKeyMessage().getString() + "] Annehmen   ["
                    + DECLINE.getTranslatedKeyMessage().getString() + "] Ablehnen";
        } else if (Phone.banner != null) {
            title = Phone.banner.title();
            text = Phone.banner.text();
        } else return;
        Font font = Minecraft.getInstance().font;
        int w = 200, x = (g.guiWidth() - w) / 2, y = 6;
        g.fill(x + 1, y, x + w - 1, y + 30, 0xe01c1f27);
        g.fill(x, y + 1, x + w, y + 29, 0xe01c1f27);
        g.fill(x + 6, y + 7, x + 8, y + 23, 0xff35c46a);
        g.text(font, fit(font, title, w - 22), x + 14, y + 6, 0xffffffff, false);
        g.text(font, fit(font, text, w - 22), x + 14, y + 17, 0xffb9bfcc, false);
    }
}
