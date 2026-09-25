package coconut.mixin;

import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Entity-ID und Art der Interaktion stehen im Paket sonst nirgends offen. */
@Mixin(PlayerInteractEntityC2SPacket.class)
public interface PlayerInteractEntityC2SPacketAccessor {
    @Accessor("entityId")
    int coconut$getEntityId();

    @Accessor("type")
    PlayerInteractEntityC2SPacket.InteractTypeHandler coconut$getType();
}
