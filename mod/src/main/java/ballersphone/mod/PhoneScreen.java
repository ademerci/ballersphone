package ballersphone.mod;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Gibt Maus und Tastatur an das Handy, das weiter in der Welt gezeichnet wird. */
final class PhoneScreen extends Screen {
    PhoneScreen() {
        super(Component.literal("BallersPhone"));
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
        if (Phone.page == Phone.Page.REELS) Reels.move(dy < 0 ? 1 : -1);
        Phone.scroll = Math.max(0, Phone.scroll + (Phone.page == Phone.Page.CHAT ? dy : -dy) * 30);
        Phone.dirty = true;
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        boolean typing = Phone.typing();
        if (!typing && BallersPhoneClient.OPEN.matches(e)) {
            onClose();
            return true;
        }
        if (!typing && BallersPhoneClient.ACCEPT.matches(e)) Phone.accept();
        if (!typing && BallersPhoneClient.DECLINE.matches(e)) BallersPhoneClient.decline();
        if (Phone.page == Phone.Page.REELS && e.key() == GLFW.GLFW_KEY_DOWN) Reels.move(1);
        if (Phone.page == Phone.Page.REELS && e.key() == GLFW.GLFW_KEY_UP) Reels.move(-1);
        if (typing && e.key() == GLFW.GLFW_KEY_BACKSPACE && !Phone.draft.isEmpty())
            Phone.draft = Phone.draft.substring(0, Phone.draft.offsetByCodePoints(Phone.draft.length(), -1));
        if (typing && e.isPaste()) type(minecraft.keyboardHandler.getClipboard());
        if (typing && e.isConfirmation() && e.key() != GLFW.GLFW_KEY_SPACE) Phone.submit();
        Phone.dirty = true;
        return super.keyPressed(e);
    }

    @Override
    public boolean charTyped(CharacterEvent e) {
        if (!Phone.typing() || !e.isAllowedChatCharacter()) return false;
        type(e.codepointAsString());
        return true;
    }

    private static void type(String s) {
        String text = Phone.draft + s.replaceAll("\\p{Cntrl}+", " ");
        Phone.draft = text.substring(0, Math.min(text.length(), Phone.page == Phone.Page.CHAT ? Proto.MAX_TEXT : Proto.MAX_CAPTION));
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
