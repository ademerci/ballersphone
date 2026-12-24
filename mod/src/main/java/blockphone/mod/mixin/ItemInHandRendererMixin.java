package blockphone.mod.mixin;

import blockphone.mod.PhoneModel;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
abstract class ItemInHandRendererMixin {
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
    private void blockphone$phone(float partial, PoseStack pose, SubmitNodeCollector out, LocalPlayer player,
                                  int light, CallbackInfo ci) {
        if (PhoneModel.submit(pose, out, player, light)) ci.cancel();
    }
}
