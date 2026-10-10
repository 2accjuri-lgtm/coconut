package coconut.mixin;

import java.util.Map;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil.Key;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {
    @Accessor("KEYS_BY_ID")
    static Map<String, KeyBinding> getKeysById() {
        return null;
    }

    @Accessor("boundKey")
    Key coconut$getKey();

    @Accessor("timesPressed")
    int coconut$getTimesPressed();

    @Accessor("timesPressed")
    void coconut$setTimesPressed(int i);

    /** Der echte Tastenzustand - ohne isPressed/isDown, das andere Mods umleiten koennen. */
    @Accessor("pressed")
    boolean coconut$isDownRaw();

    @Invoker("reset")
    void coconut$invokeReset();
}
