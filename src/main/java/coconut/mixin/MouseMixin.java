package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.input.MouseScrollEvent;
import coconut.util.misc.input.Input;
import coconut.util.misc.input.KeyAction;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.Mouse;
import net.minecraft.client.gui.Click;
import net.minecraft.client.input.MouseInput;
import net.minecraft.client.util.Window;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mouse.class)
public abstract class MouseMixin {
    @Shadow
    @Final
    private MinecraftClient client;

    @Shadow
    public abstract double getScaledX(Window window);

    @Shadow
    public abstract double getScaledY(Window window);

    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void onMouseButton(long window, MouseInput mouseInput, int action, CallbackInfo ci) {
        Input.setButtonState(mouseInput.button(), action != 0);
        Click click = new Click(this.getScaledX(this.client.getWindow()), this.getScaledY(this.client.getWindow()), mouseInput);
        if (Coconut.EVENTS.post(MouseClickEvent.get(click, KeyAction.get(action))).isCancelled()) {
            ci.cancel();
        }
    }

    @Inject(method = "onMouseScroll", at = @At("HEAD"), cancellable = true)
    private void onMouseScroll(long window, double horizontal, double vertical, CallbackInfo info) {
        if (Coconut.EVENTS.post(MouseScrollEvent.get(vertical)).isCancelled()) {
            info.cancel();
        }
    }
}
