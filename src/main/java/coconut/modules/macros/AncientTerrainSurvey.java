package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** Small local sample used to interpret path choices and coverage in the diagnostics. */
final class AncientTerrainSurvey {
    private static final int RADIUS = 4;
    private static final int STEP = 2;
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    enum Cell { OPEN, ROCK, SOLID, LAVA, FLUID, UNLOADED }

    private AncientTerrainSurvey() {}

    static Map<String, Object> sample(BlockPos feet, Function<BlockPos, Cell> classify, Predicate<BlockPos> safeStand) {
        int[] counts = new int[Cell.values().length];
        int safe = 0;
        int inBand = 0;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -RADIUS; dx <= RADIUS; dx += STEP) {
                for (int dz = -RADIUS; dz <= RADIUS; dz += STEP) {
                    BlockPos cell = feet.add(dx, dy, dz);
                    Cell kind = classify.apply(cell);
                    counts[kind.ordinal()]++;
                    if (kind == Cell.OPEN && safeStand.test(cell)) {
                        safe++;
                        if (AncientRockSearch.preferredDistance(cell.getY()) == 0) inBand++;
                    }
                }
            }
        }
        var directions = new LinkedHashMap<String, String>();
        for (Direction side : HORIZONTAL) {
            var column = new StringBuilder(9);
            for (int depth = 1; depth <= 3; depth++) {
                BlockPos cell = feet.offset(side, depth);
                for (int dy = -1; dy <= 1; dy++) column.append(symbol(classify.apply(cell.up(dy))));
            }
            directions.put(side.asString(), column.toString());
        }
        return Map.of("open", counts[Cell.OPEN.ordinal()], "rock", counts[Cell.ROCK.ordinal()],
            "solid", counts[Cell.SOLID.ordinal()], "lava", counts[Cell.LAVA.ordinal()],
            "other_fluid", counts[Cell.FLUID.ordinal()], "unloaded", counts[Cell.UNLOADED.ordinal()],
            "safe_stands", safe, "safe_in_band", inBand, "directions", directions);
    }

    private static char symbol(Cell cell) {
        return switch (cell) {
            case OPEN -> '.';
            case ROCK -> 'r';
            case SOLID -> '#';
            case LAVA -> 'l';
            case FLUID -> 'f';
            case UNLOADED -> '?';
        };
    }
}
