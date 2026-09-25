package coconut.mixin;

import coconut.module.Modules;
import coconut.modules.player.NameProtect;
import net.minecraft.text.CharacterVisitor;
import net.minecraft.text.TextVisitFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Jeder gezeichnete Text wird hier in Zeichen zerlegt - Chat, Tabliste, Namensschilder,
 * Scoreboard, Menues. Genau hier tauscht {@link NameProtect} die Namen aus, bevor
 * gezeichnet oder vermessen wird.
 */
@Mixin(TextVisitFactory.class)
public abstract class TextVisitFactoryMixin {
    @ModifyVariable(
        method = "visitFormatted(Ljava/lang/String;ILnet/minecraft/text/Style;Lnet/minecraft/text/Style;Lnet/minecraft/text/CharacterVisitor;)Z",
        at = @At("HEAD"),
        argsOnly = true,
        ordinal = 0
    )
    private static String replaceNames(String text) {
        if (!Modules.isReady()) return text;

        NameProtect module = Modules.get(NameProtect.class);
        return module != null && module.isActive() ? module.replace(text) : text;
    }

    /** Gestalteter Clan: die Zeichen zwischen den Rahmen bekommen Farbe und Fett (siehe {@link NameProtect#wrap}). */
    @ModifyVariable(
        method = "visitFormatted(Ljava/lang/String;ILnet/minecraft/text/Style;Lnet/minecraft/text/Style;Lnet/minecraft/text/CharacterVisitor;)Z",
        at = @At("HEAD"),
        argsOnly = true,
        ordinal = 0
    )
    private static CharacterVisitor styleClan(CharacterVisitor visitor) {
        if (!Modules.isReady()) return visitor;

        NameProtect module = Modules.get(NameProtect.class);
        return module != null && module.stylesClan() ? module.wrap(visitor) : visitor;
    }
}
