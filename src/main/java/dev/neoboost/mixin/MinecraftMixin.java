package dev.neoboost.mixin;

import dev.neoboost.NeoBoost;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Times every frame (runTick runs once per presented frame, including the vsync/limiter wait). */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void neoboost$frame(boolean advanceGameTime, CallbackInfo ci) {
        NeoBoost.onFrame(System.nanoTime());
    }
}
