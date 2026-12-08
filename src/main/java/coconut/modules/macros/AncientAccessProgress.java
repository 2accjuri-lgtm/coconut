package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.Set;

/** Remembers relocation endpoints until excavating confirms new coverage. */
final class AncientAccessProgress {
    private static final int MAX_DRY_ACCESS_STEPS = 64;

    private final Set<BlockPos> entrances = new HashSet<>();
    private long coverage;
    private int steps;

    void update(long revealed) {
        if (revealed == coverage) return;
        reset(revealed);
    }

    void reset(long revealed) {
        coverage = revealed;
        entrances.clear();
        steps = 0;
    }

    void departed(BlockPos from, BlockPos to, int waypoints) {
        entrances.add(from.toImmutable());
        entrances.add(to.toImmutable());
        steps += waypoints;
    }

    boolean canApproach(BlockPos entrance) {
        return steps < MAX_DRY_ACCESS_STEPS && !entrances.contains(entrance);
    }
}
