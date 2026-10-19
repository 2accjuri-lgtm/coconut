package coconut.mixin;

import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Den Sprint-Stand sofort melden statt erst mit dem naechsten Bewegungspaket. */
@Mixin(ClientPlayerEntity.class)
public interface ClientPlayerEntityAccessor {
    @Invoker("sendSprintingPacket")
    void coconut$sendSprintingPacket();

    /** Blick, den der Server zuletzt bekommen hat. */
    @Accessor("lastYawClient")
    float coconut$lastYawClient();

    @Accessor("lastPitchClient")
    float coconut$lastPitchClient();
}
