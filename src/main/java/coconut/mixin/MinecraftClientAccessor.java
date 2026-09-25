package coconut.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Schlag- und Benutzen-Abklingzeit und der Vanilla-Linksklick - fuer {@code Utils.leftClick()}. */
@Mixin(MinecraftClient.class)
public interface MinecraftClientAccessor {
    @Accessor("attackCooldown")
    int coconut$getAttackCooldown();

    @Accessor("attackCooldown")
    void coconut$setAttackCooldown(int cooldown);

    @Accessor("itemUseCooldown")
    void coconut$setItemUseCooldown(int cooldown);

    @Invoker("doAttack")
    boolean coconut$leftClick();
}
