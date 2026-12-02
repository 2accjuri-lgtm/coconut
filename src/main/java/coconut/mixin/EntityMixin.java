package coconut.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import coconut.Coconut;
import coconut.module.Modules;
import coconut.modules.render.AntiInvis;
import coconut.modules.render.EntityESP;
import coconut.modules.render.EspBase;
import coconut.modules.render.Freecam;
import coconut.modules.render.Freelook;
import coconut.modules.render.PlayerESP;
import coconut.util.Utils;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Unsichtbare Entities sichtbar machen und die Maus im Freecam abfangen. */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @ModifyReturnValue(method = "isInvisibleTo(Lnet/minecraft/entity/player/PlayerEntity;)Z", at = @At("RETURN"))
    private boolean isInvisibleToCanceller(boolean original) {
        if (!original || !Utils.canUpdate()) return original;

        Entity self = (Entity) (Object) this;

        // Sich selbst sieht man auch unsichtbar - durchscheinend, so wie man es gewohnt ist.
        // Voll sichtbar wird daraus erst mit Anti Invis, das zusaetzlich isInvisible umdreht.
        if (self == Coconut.mc.player) return false;

        AntiInvis antiInvis = Modules.get(AntiInvis.class);
        if (antiInvis != null && antiInvis.shows(self)) return false;

        return coconut$drawnByEsp(self) ? false : original;
    }

    /**
     * Ohne das hier bleibt es beim durchscheinenden Modell: der Renderer waehlt seine
     * Ebene nach {@code isInvisible}, nicht nach {@code isInvisibleTo}.
     */
    @ModifyReturnValue(method = "isInvisible", at = @At("RETURN"))
    private boolean coconut$isInvisible(boolean original) {
        if (!original || !Utils.canUpdate()) return original;

        Entity self = (Entity) (Object) this;
        AntiInvis antiInvis = Modules.get(AntiInvis.class);

        return antiInvis != null && antiInvis.shows(self) ? false : original;
    }

    /** Fun Visuals: Farbe des Vanilla-Umrisses fuer die Umriss-/Glitzer-Chams. */
    @com.llamalad7.mixinextras.injector.ModifyReturnValue(method = "getTeamColorValue", at = @At("RETURN"))
    private int coconut$visualsOutline(int original) {
        if (!Utils.canUpdate()) return original;
        coconut.modules.fun.FunVisuals visuals = Modules.get(coconut.modules.fun.FunVisuals.class);
        if (visuals == null || !visuals.isActive()) return original;
        int c = visuals.outlineColor((Entity) (Object) this);
        return c >= 0 ? c : original;
    }

    /** Ein ESP, das diese Entity ohnehin anmalt, will sie auch sehen. */
    @Unique
    private static boolean coconut$drawnByEsp(Entity entity) {
        for (EspBase esp : new EspBase[] {Modules.get(PlayerESP.class), Modules.get(EntityESP.class), Modules.get(coconut.modules.render.CustomESP.class)}) {
            if (esp != null && esp.isActive() && !esp.shouldSkip(entity)) return true;
        }

        return false;
    }

    @Inject(method = "changeLookDirection", at = @At("HEAD"), cancellable = true)
    private void updateChangeLookDirection(double cursorDeltaX, double cursorDeltaY, CallbackInfo ci) {
        if ((Object) this != Coconut.mc.player) return;

        Freecam freecam = Modules.get(Freecam.class);
        if (freecam != null && freecam.isActive()) {
            freecam.changeLookDirection(cursorDeltaX * 0.15, cursorDeltaY * 0.15);
            ci.cancel();
            return;
        }

        Freelook freelook = Modules.get(Freelook.class);
        if (freelook != null && freelook.isActive()) {
            freelook.changeLookDirection(cursorDeltaX * 0.15, cursorDeltaY * 0.15);
            ci.cancel();
        }
    }
}
