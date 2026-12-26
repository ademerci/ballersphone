package ballersphone.mod.mixin;

import ballersphone.mod.PhoneCamera;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
abstract class CameraMixin {
    /** Selfie auf Armlänge statt vier Blöcke entfernt. */
    @ModifyVariable(method = "getMaxZoom", at = @At("HEAD"), argsOnly = true)
    private float ballersphone$armLength(float distance) {
        return PhoneCamera.capturing ? 0.75f : distance;
    }

    @Inject(method = "calculateFov", at = @At("HEAD"), cancellable = true)
    private void ballersphone$fov(float partial, CallbackInfoReturnable<Float> cir) {
        if (PhoneCamera.capturing) cir.setReturnValue(130f);
    }
}
