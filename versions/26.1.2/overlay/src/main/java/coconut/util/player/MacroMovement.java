package coconut.util.player;

import coconut.mixin.ClientInputAccessor;
import coconut.mixin.KeyBindingAccessor;
import coconut.module.Modules;
import coconut.modules.macros.AutoMiner;
import coconut.modules.macros.Farmer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.player.ClientInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;

/**
 * Auto Miner / Farmer laufen, indem sie die Bewegungstasten "druecken". Mods wie Snap Tap (snappy_tappy),
 * Sprint-Fixes oder Tasten-Mods werten die Bewegung selbst aus oder ersetzen die Eingabe ganz - dann
 * bewegte sich der Spieler nicht. Solange ein Makro laeuft, wird die Bewegung deshalb unmittelbar bevor
 * der Spieler sie uebernimmt neu aus den gedrueckten Tasten gebildet (aus dem Feld selbst, nicht ueber
 * isDown, das andere Mods umleiten koennen) - genau wie Vanilla es tut.
 */
public final class MacroMovement {
    private MacroMovement() {}

    public static boolean active() {
        return Modules.isActive(AutoMiner.class) || Farmer.activeFarmer() != null;
    }

    public static void apply(ClientInput input, Options o) {
        boolean forward = down(o.keyUp), back = down(o.keyDown), left = down(o.keyLeft), right = down(o.keyRight);
        input.keyPresses = new Input(forward, back, left, right, down(o.keyJump), down(o.keyShift), down(o.keySprint));
        float f = forward == back ? 0 : forward ? 1 : -1;
        float s = left == right ? 0 : left ? 1 : -1;
        ((ClientInputAccessor) input).coconut$setMoveVector(new Vec2(s, f).normalized());
    }

    private static boolean down(KeyMapping key) {
        return ((KeyBindingAccessor) key).coconut$isDownRaw();
    }
}
