package coconut.mixin;

import coconut.Coconut;
import coconut.event.events.input.KeyEvent;
import coconut.util.misc.input.Input;
import coconut.util.misc.input.KeyAction;
import net.minecraft.client.Keyboard;
import net.minecraft.client.input.KeyInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tastendruecke melden und den Zustand der Modifier mitfuehren. */
@Mixin(Keyboard.class)
public abstract class KeyboardMixin {
    @Inject(method = "onKey", at = @At("HEAD"), cancellable = true)
    public void onKey(long window, int action, KeyInput input, CallbackInfo ci) {
        if (input.key() == -1) return;

        int modifiers = input.modifiers();
        if (action == 1) modifiers |= Input.getModifier(input.key());
        else if (action == 0) modifiers &= ~Input.getModifier(input.key());

        Input.setKeyState(input.key(), action != 0);

        KeyEvent event = KeyEvent.get(new KeyInput(input.key(), input.scancode(), modifiers), KeyAction.get(action));
        if (Coconut.EVENTS.post(event).isCancelled()) ci.cancel();
    }
}
