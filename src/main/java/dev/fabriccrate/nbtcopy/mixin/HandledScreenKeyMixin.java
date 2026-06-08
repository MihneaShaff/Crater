package dev.fabriccrate.nbtcopy.mixin;

import dev.fabriccrate.nbtcopy.FabricCrateClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(HandledScreen.class)
public class HandledScreenKeyMixin {
    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void fabriccrate$copyHoveredItem(int keyCode, int scanCode, int modifiers, CallbackInfoReturnable<Boolean> cir) {
        if (FabricCrateClient.handleScreenCopyKey(keyCode, scanCode)) {
            cir.setReturnValue(true);
        }
    }
}
