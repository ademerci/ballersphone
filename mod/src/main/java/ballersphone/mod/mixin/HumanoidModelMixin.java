package ballersphone.mod.mixin;

import ballersphone.mod.PhoneCamera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(HumanoidModel.class)
abstract class HumanoidModelMixin {
    @Shadow @Final public ModelPart head;
    @Shadow @Final public ModelPart rightArm;
    @Shadow @Final public ModelPart leftArm;

    /** Im Selfie streckt man selbst den Arm mit dem Handy zur Kamera. Gilt hier auch für die Ärmel der Rüstung. */
    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V", at = @At("TAIL"))
    private void ballersphone$selfie(HumanoidRenderState state, CallbackInfo ci) {
        var player = Minecraft.getInstance().player;
        if (!PhoneCamera.capturing || player == null || !(state instanceof AvatarRenderState a) || a.id != player.getId()) return;
        boolean left = state.mainArm == HumanoidArm.RIGHT;
        ModelPart arm = left ? leftArm : rightArm;
        arm.xRot = -Mth.HALF_PI + head.xRot + 0.15f;
        arm.yRot = head.yRot + (left ? 0.25f : -0.25f);
        arm.zRot = 0;
        // Was sonst in dieser Hand liegt, etwa ein Schild, hinge vor der Linse.
        (left ? state.leftHandItemState : state.rightHandItemState).clear();
    }
}
