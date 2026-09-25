package coconut.mixin;

import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Den Sprint-Stand sofort melden statt erst mit dem naechsten Bewegungspaket. */
@Mixin(ClientPlayerEntity.class)
public interface ClientPlayerEntityAccessor {
    @Invoker("sendSprintingPacket")
    void coconut$sendSprintingPacket();
}
