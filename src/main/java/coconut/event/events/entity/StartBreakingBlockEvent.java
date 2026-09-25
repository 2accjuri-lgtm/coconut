package coconut.event.events.entity;

import coconut.event.Cancellable;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** Der erste Schlag auf einen Block - abbrechbar, dann faengt das Abbauen gar nicht erst an. */
public class StartBreakingBlockEvent extends Cancellable {
    private static final StartBreakingBlockEvent INSTANCE = new StartBreakingBlockEvent();

    public BlockPos blockPos;
    public Direction direction;

    public static StartBreakingBlockEvent get(BlockPos blockPos, Direction direction) {
        INSTANCE.setCancelled(false);
        INSTANCE.blockPos = blockPos;
        INSTANCE.direction = direction;
        return INSTANCE;
    }
}
