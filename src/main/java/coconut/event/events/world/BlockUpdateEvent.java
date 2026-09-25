package coconut.event.events.world;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;

public class BlockUpdateEvent {
    private static final BlockUpdateEvent INSTANCE = new BlockUpdateEvent();

    /**
     * Gesetzt vom ClientWorldMixin, solange der Server eine Vorhersage des Clients berichtigt
     * (bestaetigt er einen Klick nicht, kommt der alte Block zurueck).
     */
    public static boolean correcting;

    public BlockPos pos;
    public BlockState oldState;
    public BlockState newState;

    /** Das Update nimmt eine Vorhersage zurueck - es hat niemand etwas abgebaut oder gesetzt. */
    public boolean correction;

    public static BlockUpdateEvent get(BlockPos pos, BlockState oldState, BlockState newState) {
        INSTANCE.pos = pos;
        INSTANCE.oldState = oldState;
        INSTANCE.newState = newState;
        INSTANCE.correction = correcting;
        return INSTANCE;
    }
}
