package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Predicate;

final class AncientMiningPlan {
    private static final double INPUT_DEAD_ZONE = 0.1;
    private static final double DIAGONAL_RATIO = Math.sqrt(2) - 1;

    private AncientMiningPlan() {}

    record TunnelInput(int forward, int sideways) {}

    static TunnelInput tunnelInput(double forward, double sideways) {
        int f = Math.abs(forward) > INPUT_DEAD_ZONE && Math.abs(forward) >= Math.abs(sideways) * DIAGONAL_RATIO
            ? (int) Math.signum(forward) : 0;
        int s = Math.abs(sideways) > INPUT_DEAD_ZONE && Math.abs(sideways) >= Math.abs(forward) * DIAGONAL_RATIO
            ? (int) Math.signum(sideways) : 0;
        return new TunnelInput(f, s);
    }

    static boolean straightContinuation(BlockPos previous, BlockPos current, BlockPos next) {
        return previous != null && next != null && previous.getY() == current.getY() && next.getY() == current.getY()
            && current.getManhattanDistance(previous) == 1 && current.getManhattanDistance(next) == 1
            && current.getX() - previous.getX() == next.getX() - current.getX()
            && current.getZ() - previous.getZ() == next.getZ() - current.getZ();
    }

    static boolean onTunnelCenterline(BlockPos previous, BlockPos current, Vec3d position) {
        double lateral = previous.getX() == current.getX()
            ? position.x - current.getX() - 0.5 : position.z - current.getZ() - 0.5;
        return Math.abs(lateral) <= 0.27;
    }

    static int diggingEffort(float hardness, boolean pickaxeMineable) {
        if (hardness >= 3 || hardness > 0.1f && !pickaxeMineable) return 4;
        return hardness >= 1 ? 2 : 1;
    }

    static boolean canAdvanceWhileMining(BlockPos feet, BlockPos next, Predicate<BlockPos> clear,
                                         Predicate<BlockPos> supported) {
        return next.getY() == feet.getY() && next.getManhattanDistance(feet) <= 1
            && supported.test(next) && clear.test(next) && clear.test(next.up());
    }

    static boolean canPushIntoWall(BlockPos feet, BlockPos next, Predicate<BlockPos> safe) {
        return next.getY() == feet.getY() && next.getManhattanDistance(feet) == 1
            && safe.test(next);
    }

    static boolean canSwitchTunnelHit(BlockPos next, BlockPos target, BlockPos hit, int progressTicks, boolean switched) {
        return next != null && hit != null && progressTicks == 0 && !switched && !target.equals(hit)
            && (target.equals(next) || target.equals(next.up())) && (hit.equals(next) || hit.equals(next.up()));
    }

    static Vec3d tunnelSweepPoint(BlockPos column, Direction forward, int step) {
        double angle = (step & 7) * Math.PI / 4;
        Direction sideways = forward.rotateYClockwise();
        double lateral = 0.66 * Math.cos(angle);
        return Vec3d.ofBottomCenter(column).add(
            lateral * sideways.getOffsetX() - 0.52 * forward.getOffsetX(),
            1 + 0.62 * Math.sin(angle),
            lateral * sideways.getOffsetZ() - 0.52 * forward.getOffsetZ());
    }

    static boolean isSweepSide(BlockPos column, Direction forward, BlockPos hit) {
        Direction sideways = forward.rotateYClockwise();
        BlockPos atFootHeight = new BlockPos(hit.getX(), column.getY(), hit.getZ());
        return hit.getY() >= column.getY() && hit.getY() <= column.getY() + 1
            && (atFootHeight.equals(column.offset(sideways)) || atFootHeight.equals(column.offset(sideways.getOpposite())));
    }

    static int sweepDepth(BlockPos feet, Direction heading, BlockPos block, int maxDepth) {
        int dx = block.getX() - feet.getX();
        int dz = block.getZ() - feet.getZ();
        int depth = dx * heading.getOffsetX() + dz * heading.getOffsetZ();
        int width = Math.abs(dx * heading.getOffsetZ() - dz * heading.getOffsetX());
        int height = block.getY() - feet.getY();
        if (depth < 0 || depth > maxDepth || width > 1 || height < 0 || height > 2) return -1;
        if (height == 2 && width == 0 || width == 1 && height <= 1) return depth;
        return -1;
    }

    static boolean safeArea(BlockPos center, Direction.Axis axis, Predicate<BlockPos> safe) {
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                BlockPos pos = switch (axis) {
                    case X -> center.add(0, a, b);
                    case Y -> center.add(a, 0, b);
                    case Z -> center.add(a, b, 0);
                };
                if (!safe.test(pos)) return false;
            }
        }
        return true;
    }

    record AreaBreak(BlockPos center, Direction.Axis axis, long expiresAt) {
        boolean awaits(BlockPos pos, long now) {
            if (now >= expiresAt || pos.equals(center)) return false;
            int dx = pos.getX() - center.getX();
            int dy = pos.getY() - center.getY();
            int dz = pos.getZ() - center.getZ();
            return Math.abs(dx) <= 1 && Math.abs(dy) <= 1 && Math.abs(dz) <= 1 && axis.choose(dx, dy, dz) == 0;
        }
    }

    static long areaWaitNanos(int pingMillis) {
        return Math.clamp((long) pingMillis + 35, 50L, 200L) * 1_000_000L;
    }

    static BlockPos entry(Box box, BlockPos feet, int preferredY) {
        return new BlockPos(
            Math.clamp(feet.getX(), (int) box.minX, (int) box.maxX - 1),
            Math.clamp(preferredY, (int) box.minY, (int) box.maxY - 2),
            Math.clamp(feet.getZ(), (int) box.minZ, (int) box.maxZ - 1));
    }

    static Set<BlockPos> entrances(Box box, BlockPos feet, int preferredY) {
        BlockPos near = entry(box, feet, feet.getY());
        int preferred = entry(box, feet, preferredY).getY();
        Set<BlockPos> cells = new LinkedHashSet<>();
        for (int y : new int[] {near.getY(), preferred}) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos cell = new BlockPos(near.getX() + dx, y, near.getZ() + dz);
                    if (containsStand(box, cell)) cells.add(cell);
                }
            }
        }
        return cells;
    }

    static boolean containsBlock(Box box, BlockPos pos) {
        return pos.getX() >= box.minX && pos.getX() < box.maxX
            && pos.getY() >= box.minY && pos.getY() < box.maxY
            && pos.getZ() >= box.minZ && pos.getZ() < box.maxZ;
    }

    static boolean containsStand(Box box, BlockPos feet) {
        return containsBlock(box, feet) && feet.getY() + 1 < box.maxY;
    }

    static double distanceScore(Box box, BlockPos feet) {
        double sizeTieBreak = Math.min(0.9, box.getLengthX() * box.getLengthZ() / 2048);
        return feet.getManhattanDistance(entry(box, feet, feet.getY())) - sizeTieBreak;
    }
}
