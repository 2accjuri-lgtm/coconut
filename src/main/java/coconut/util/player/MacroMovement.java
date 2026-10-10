package coconut.util.player;

import coconut.mixin.InputAccessor;
import coconut.mixin.KeyBindingAccessor;
import coconut.module.Modules;
import coconut.modules.macros.AutoMiner;
import coconut.modules.macros.Farmer;
import net.minecraft.client.input.Input;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.math.Vec2f;

/**
 * Auto Miner / Farmer laufen, indem sie die Bewegungstasten "druecken". Mods wie Snap Tap (snappy_tappy),
 * Sprint-Fixes oder Tasten-Mods werten die Bewegung selbst aus oder ersetzen die Eingabe ganz - dann
 * bewegte sich der Spieler nicht. Solange ein Makro laeuft, wird die Bewegung deshalb unmittelbar bevor
 * der Spieler sie uebernimmt neu aus den gedrueckten Tasten gebildet (aus dem Feld selbst, nicht ueber
 * isPressed, das andere Mods umleiten koennen) - genau wie Vanilla es tut.
 */
public final class MacroMovement {
    private MacroMovement() {}

    public static boolean active() {
        return Modules.isActive(AutoMiner.class) || Modules.isActive(Farmer.class);
    }

    public static void apply(Input input, GameOptions o) {
        boolean forward = down(o.forwardKey), back = down(o.backKey), left = down(o.leftKey), right = down(o.rightKey);
        input.playerInput = new PlayerInput(forward, back, left, right, down(o.jumpKey), down(o.sneakKey), down(o.sprintKey));
        float f = forward == back ? 0 : forward ? 1 : -1;
        float s = left == right ? 0 : left ? 1 : -1;
        ((InputAccessor) input).coconut$setMovementVector(new Vec2f(s, f).normalize());
    }

    private static boolean down(KeyBinding key) {
        return ((KeyBindingAccessor) key).coconut$isDownRaw();
    }
}
