package ballersphone.mod;

import ballersphone.mod.mixin.GameRendererAccessor;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.*;
import net.minecraft.client.renderer.GameRenderer;

import java.awt.image.BufferedImage;

/** Handykamera: rendert die Welt ein zweites Mal, klein und aus Sicht des Handys. */
public final class PhoneCamera {
    static final int W = 240, H = 480;
    public static boolean capturing;
    static BufferedImage preview;
    private static RenderTarget target;

    private PhoneCamera() {}

    /** Ablauf wie Minecrafts eigener Panorama-Screenshot; alles Geänderte wird danach zurückgesetzt. */
    static void capture() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || !mc.isGameLoadFinished() || mc.getWindow().isMinimized()) return;
        if (target == null) target = new TextureTarget("BallersPhone Kamera", W, H, true, GpuFormat.RGBA8_UNORM);
        GameRenderer gr = mc.gameRenderer;
        Window window = mc.getWindow();
        RenderTarget main = gr.mainRenderTarget();
        CameraType type = mc.options.getCameraType();
        int w = window.getWidth(), h = window.getHeight();
        capturing = true;
        try {
            gr.setRenderBlockOutline(false);
            gr.mainCamera().enablePanoramicMode();
            mc.options.setCameraType(Phone.frontCamera ? CameraType.THIRD_PERSON_FRONT : CameraType.FIRST_PERSON);
            window.setWidth(W);
            window.setHeight(H);
            ((GameRendererAccessor) gr).ballersphone$setMainRenderTarget(target);
            gr.update(DeltaTracker.ONE);
            gr.extract(DeltaTracker.ONE, true);
            gr.renderLevel(DeltaTracker.ONE);
            Screenshot.takeScreenshot(target, PhoneCamera::finish);
        } finally {
            ((GameRendererAccessor) gr).ballersphone$setMainRenderTarget(main);
            window.setWidth(w);
            window.setHeight(h);
            mc.options.setCameraType(type);
            gr.mainCamera().disablePanoramicMode();
            gr.setRenderBlockOutline(true);
            capturing = false;
        }
    }

    private static void finish(NativeImage shot) {
        try (shot) {
            if (!Phone.sendsVideo() && !Reels.filming()) return;
            BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            img.setRGB(0, 0, W, H, shot.getPixels(), 0, W);
            preview = img;
            Phone.dirty = true;
            if (Phone.sendsVideo()) Media.encodeAndSend(img, Phone.group());
            else if (Reels.running()) Media.encodeReel(img);
        }
    }
}
