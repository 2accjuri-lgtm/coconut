package coconut.iface;

import net.minecraft.util.math.BlockPos;

public interface IClientPlayerInteractionManager {
    void coconut$syncSelected();

    /** Der Block, an dem du gerade abbaust - nur gueltig, solange {@code isBreakingBlock()}. */
    BlockPos coconut$breakingPos();
}
