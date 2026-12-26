package ballersphone.mod;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

/** Das Handy in der Hand: Körper, Bildschirmtextur und Umrechnung der Maus auf den Bildschirm. */
public final class PhoneModel {
    private static final Identifier SCREEN = Identifier.fromNamespaceAndPath("ballersphone", "dynamic/screen");
    private static final Identifier BODY = Identifier.fromNamespaceAndPath("ballersphone", "dynamic/body");
    static final float HEIGHT = 0.8f, WIDTH = HEIGHT * PhoneUi.W / PhoneUi.H;
    private static final float DEPTH = 0.035f, RADIUS = WIDTH * PhoneUi.RADIUS / PhoneUi.W;
    private static final int CORNER = 6;
    private static final int METAL = 0xffe9b824; // Sonnengelb wie die Hauptfarbe der Oberfläche

    private static Texture screen;
    static final Matrix4f last = new Matrix4f();
    private static float shown, opened;
    private static long lastNanos, lastPaint;

    private PhoneModel() {}

    private static final class Texture extends DynamicTexture {
        Texture(String name, int w, int h) {
            super(() -> name, w, h, true);
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }

    public static boolean held() {
        return shown >= 0.01f;
    }

    /** Zeichnet das Handy in der Nebenhand. */
    public static void submit(PoseStack pose, SubmitNodeCollector out, LocalPlayer player, int light) {
        long now = System.nanoTime();
        float dt = Math.min(0.1f, (now - lastNanos) / 1e9f);
        lastNanos = now;
        float ease = 1 - (float) Math.exp(-dt * 11);
        shown += ((Phone.visible() ? 1 : 0) - shown) * ease;
        opened += ((Phone.open ? 1 : 0) - opened) * ease;
        if (!held()) return;
        updateTexture(now);

        pose.pushPose();
        float o = opened, down = (1 - shown) * 1.5f;
        var window = Minecraft.getInstance().getWindow();
        float aspect = (float) window.getWidth() / window.getHeight();
        int side = player.getMainArm() == HumanoidArm.RIGHT ? -1 : 1;
        // Seitlich neben der Schnellleiste, in schmalen Fenstern weiter innen statt abgeschnitten.
        float held = Math.min(0.8f, 0.73f * aspect - 0.24f), used = Math.min(0.6f, 0.5f * aspect - 0.2f);
        pose.translate(side * (held * (1 - o) + used * o), -0.17f * (1 - o) - down, -1.05f * (1 - o) - 0.72f * o);
        pose.mulPose(Axis.YP.rotationDegrees(side * (-14 * (1 - o) - 3 * o)));
        pose.mulPose(Axis.XP.rotationDegrees(-6 * (1 - o) - 40 * (1 - shown)));
        last.set(RenderSystem.getModelViewStack()).mul(pose.last().pose());

        out.submitCustomGeometry(pose, RenderTypes.entitySolid(BODY), (p, v) -> body(p, v, light));
        out.submitCustomGeometry(pose, RenderTypes.text(SCREEN), (p, v) -> {
            float x = WIDTH / 2, y = HEIGHT / 2, z = 0.0015f;
            corner(p, v, -x, y, z, 0, 0);
            corner(p, v, -x, -y, z, 0, 1);
            corner(p, v, x, -y, z, 1, 1);
            corner(p, v, x, y, z, 1, 0);
        });
        if (!player.isInvisible()) hand(pose, out, player, light, side);
        pose.popPose();
    }

    private static void corner(PoseStack.Pose p, VertexConsumer v, float x, float y, float z, float u, float w) {
        v.addVertex(p, x, y, z).setColor(-1).setUv(u, w).setLight(LightCoordsUtil.FULL_BRIGHT);
    }

    private static void hand(PoseStack pose, SubmitNodeCollector out, LocalPlayer player, int light, int side) {
        Minecraft mc = Minecraft.getInstance();
        pose.pushPose();
        pose.translate(side * 0.25f, -0.62f, -0.12f);
        pose.mulPose(Axis.ZP.rotationDegrees(side * 24));
        pose.scale(0.72f, 0.72f, 0.72f);
        pose.translate(side * 0.3125f, 0, 0);
        var renderer = mc.getEntityRenderDispatcher().getPlayerRenderer(player);
        Identifier skin = player.getSkin().body().texturePath();
        if (side > 0) renderer.renderRightHand(pose, out, light, skin, player.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE));
        else renderer.renderLeftHand(pose, out, light, skin, player.isModelPartShown(PlayerModelPart.LEFT_SLEEVE));
        pose.popPose();
    }

    /** Abgerundeter Quader: Vorder- und Rückseite als Fächer, Rand als umlaufender Streifen. */
    private static void body(PoseStack.Pose p, VertexConsumer v, int light) {
        int n = CORNER * 4;
        float[] x = new float[n], y = new float[n], nx = new float[n], ny = new float[n];
        for (int i = 0; i < n; i++) {
            int q = i / CORNER;
            double a = Math.PI / 2 * (q + (double) (i % CORNER) / (CORNER - 1));
            nx[i] = (float) Math.cos(a);
            ny[i] = (float) Math.sin(a);
            x[i] = (q == 0 || q == 3 ? 1 : -1) * (WIDTH / 2 - RADIUS) + nx[i] * RADIUS;
            y[i] = (q < 2 ? 1 : -1) * (HEIGHT / 2 - RADIUS) + ny[i] * RADIUS;
        }
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            vertex(p, v, x[i], y[i], 0, nx[i], ny[i], 0, light);
            vertex(p, v, x[i], y[i], -DEPTH, nx[i], ny[i], 0, light);
            vertex(p, v, x[j], y[j], -DEPTH, nx[j], ny[j], 0, light);
            vertex(p, v, x[j], y[j], 0, nx[j], ny[j], 0, light);
            vertex(p, v, 0, 0, 0, 0, 0, 1, light);
            vertex(p, v, x[i], y[i], 0, 0, 0, 1, light);
            vertex(p, v, x[j], y[j], 0, 0, 0, 1, light);
            vertex(p, v, 0, 0, 0, 0, 0, 1, light);
            vertex(p, v, 0, 0, -DEPTH, 0, 0, -1, light);
            vertex(p, v, x[j], y[j], -DEPTH, 0, 0, -1, light);
            vertex(p, v, x[i], y[i], -DEPTH, 0, 0, -1, light);
            vertex(p, v, 0, 0, -DEPTH, 0, 0, -1, light);
        }
    }

    private static void vertex(PoseStack.Pose p, VertexConsumer v, float x, float y, float z,
                               float nx, float ny, float nz, int light) {
        v.addVertex(p, x, y, z).setColor(METAL).setUv(0.5f, 0.5f).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light).setNormal(p, nx, ny, nz);
    }

    private static void updateTexture(long now) {
        if (screen == null) {
            var textures = Minecraft.getInstance().getTextureManager();
            screen = new Texture("BallersPhone", PhoneUi.PX_W, PhoneUi.PX_H);
            textures.register(SCREEN, screen);
            Texture body = new Texture("BallersPhone Gehäuse", 1, 1);
            body.getPixels().setPixel(0, 0, -1);
            body.upload();
            textures.register(BODY, body);
        }
        // Höchstens 20 Bilder pro Sekunde neu zeichnen, die Welt läuft unabhängig davon weiter.
        if (!Phone.dirty || now - lastPaint < 50_000_000L) return;
        Phone.dirty = false;
        lastPaint = now;
        int[] argb = PhoneUi.paint();
        NativeImage px = screen.getPixels();
        for (int i = 0; i < argb.length; i++) argb[i] = Integer.reverseBytes(Integer.rotateLeft(argb[i], 8));
        MemoryUtil.memIntBuffer(px.getPointer(), argb.length).put(argb);
        screen.upload();
    }

    /** Fensterposition (0..1) auf Handy-Koordinaten, oder null neben dem Handy. */
    static double[] pick(double u, double v) {
        Minecraft mc = Minecraft.getInstance();
        var cam = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        double t = Math.tan(Math.toRadians(cam.hudFov) / 2);
        double aspect = (double) mc.getWindow().getWidth() / mc.getWindow().getHeight();
        Matrix4f inv = new Matrix4f(last).invert();
        Vector3f from = inv.transformPosition(new Vector3f());
        Vector3f dir = inv.transformDirection(new Vector3f((float) ((2 * u - 1) * t * aspect), (float) ((1 - 2 * v) * t), -1));
        float s = -from.z / dir.z;
        double x = ((from.x + dir.x * s) / WIDTH + 0.5) * PhoneUi.W;
        double y = (0.5 - (from.y + dir.y * s) / HEIGHT) * PhoneUi.H;
        return x < 0 || y < 0 || x > PhoneUi.W || y > PhoneUi.H ? null : new double[] {x, y};
    }
}
