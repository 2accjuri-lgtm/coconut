package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.game.OpenScreenEvent;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Bildschirmwechsel - seit 26.1 verwaltet {@link Gui} den offenen Screen, nicht mehr Minecraft. */
@Mixin(Gui.class)
public abstract class GuiMixin {
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void onSetScreen(Screen screen, CallbackInfo info) {
        if (Coconut.EVENTS.post(OpenScreenEvent.get(screen)).isCancelled()) info.cancel();
    }
}
