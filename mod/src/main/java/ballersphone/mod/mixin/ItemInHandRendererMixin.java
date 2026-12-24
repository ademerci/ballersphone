package ballersphone.mod.mixin;

import ballersphone.mod.PhoneModel;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
abstract class ItemInHandRendererMixin {
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"))
    private void ballersphone$phone(float partial, PoseStack pose, SubmitNodeCollector out, LocalPlayer player,
                                  int light, CallbackInfo ci) {
        PhoneModel.submit(pose, out, player, light);
    }

    /** Die Nebenhand hält das Handy, die Haupthand bleibt wie immer. */
    @Inject(method = "submitArmWithItem", at = @At("HEAD"), cancellable = true)
    private void ballersphone$offHand(AbstractClientPlayer player, float partial, float xRot, InteractionHand hand, float attack, ItemStack item,
                                    float height, PoseStack pose, SubmitNodeCollector out, int light, CallbackInfo ci) {
        if (hand == InteractionHand.OFF_HAND && PhoneModel.held()) ci.cancel();
    }
}
