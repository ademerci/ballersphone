package blockphone.mod;

import blockphone.common.Proto;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Gibt Maus und Tastatur an das Handy, das weiter in der Welt gezeichnet wird. */
final class PhoneScreen extends Screen {
    PhoneScreen() {
        super(Component.literal("Blockphone"));
        Phone.open = true;
        Phone.dirty = true;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float partial) {}

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubled) {
        double[] at = PhoneModel.pick(e.x() / width, e.y() / height);
        if (at == null) onClose();
        else PhoneUi.click(at[0], at[1]);
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double dx, double dy) {
        Phone.scroll = Math.max(0, Phone.scroll + (Phone.page == Phone.Page.CHAT ? dy : -dy) * 30);
        Phone.dirty = true;
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        boolean typing = Phone.page == Phone.Page.CHAT;
        if (!typing && BlockphoneClient.OPEN.matches(e)) {
            onClose();
            return true;
        }
        if (!typing && BlockphoneClient.ACCEPT.matches(e)) Phone.accept();
        if (!typing && BlockphoneClient.DECLINE.matches(e)) Phone.hangup();
        if (typing && e.key() == GLFW.GLFW_KEY_BACKSPACE && !Phone.draft.isEmpty())
            Phone.draft = Phone.draft.substring(0, Phone.draft.offsetByCodePoints(Phone.draft.length(), -1));
        if (typing && e.isPaste()) type(minecraft.keyboardHandler.getClipboard());
        if (typing && e.isConfirmation() && e.key() != GLFW.GLFW_KEY_SPACE) Phone.sendDraft();
        Phone.dirty = true;
        return super.keyPressed(e);
    }

    @Override
    public boolean charTyped(CharacterEvent e) {
        if (Phone.page != Phone.Page.CHAT || !e.isAllowedChatCharacter()) return false;
        type(e.codepointAsString());
        return true;
    }

    private static void type(String s) {
        String text = Phone.draft + s.replaceAll("\\p{Cntrl}+", " ");
        Phone.draft = text.length() > Proto.MAX_TEXT ? text.substring(0, Proto.MAX_TEXT) : text;
        Phone.dirty = true;
    }

    @Override
    public void removed() {
        Phone.open = false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
