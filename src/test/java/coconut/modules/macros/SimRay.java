package coconut.modules.macros;

import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/** Sichtstrahl durch das Blockgitter (volle Wuerfel als Umriss), wie {@code World.raycast} mit OUTLINE. */
final class SimRay {
    interface Solid {
        boolean at(int x, int y, int z);
    }

    private SimRay() {}

    static BlockHitResult cast(Vec3d a, Vec3d b, Solid solid) {
        double dx = b.x - a.x, dy = b.y - a.y, dz = b.z - a.z;
        int x = MathHelper.floor(a.x), y = MathHelper.floor(a.y), z = MathHelper.floor(a.z);
        if (solid.at(x, y, z)) return new BlockHitResult(a, major(-dx, -dy, -dz), new BlockPos(x, y, z), true);
        int stepX = (int) Math.signum(dx), stepY = (int) Math.signum(dy), stepZ = (int) Math.signum(dz);
        double tDeltaX = stepX == 0 ? Double.MAX_VALUE : 1 / Math.abs(dx);
        double tDeltaY = stepY == 0 ? Double.MAX_VALUE : 1 / Math.abs(dy);
        double tDeltaZ = stepZ == 0 ? Double.MAX_VALUE : 1 / Math.abs(dz);
        double tMaxX = stepX == 0 ? Double.MAX_VALUE : (stepX > 0 ? x + 1 - a.x : a.x - x) * tDeltaX;
        double tMaxY = stepY == 0 ? Double.MAX_VALUE : (stepY > 0 ? y + 1 - a.y : a.y - y) * tDeltaY;
        double tMaxZ = stepZ == 0 ? Double.MAX_VALUE : (stepZ > 0 ? z + 1 - a.z : a.z - z) * tDeltaZ;
        while (true) {
            double t;
            Direction side;
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                t = tMaxX;
                x += stepX;
                tMaxX += tDeltaX;
                side = stepX > 0 ? Direction.WEST : Direction.EAST;
            } else if (tMaxY <= tMaxZ) {
                t = tMaxY;
                y += stepY;
                tMaxY += tDeltaY;
                side = stepY > 0 ? Direction.DOWN : Direction.UP;
            } else {
                t = tMaxZ;
                z += stepZ;
                tMaxZ += tDeltaZ;
                side = stepZ > 0 ? Direction.NORTH : Direction.SOUTH;
            }
            if (t > 1) return BlockHitResult.createMissed(b, major(dx, dy, dz), BlockPos.ofFloored(b));
            if (solid.at(x, y, z)) return new BlockHitResult(new Vec3d(a.x + dx * t, a.y + dy * t, a.z + dz * t), side, new BlockPos(x, y, z), false);
        }
    }

    private static Direction major(double dx, double dy, double dz) {
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ax >= ay && ax >= az) return dx >= 0 ? Direction.EAST : Direction.WEST;
        if (ay >= az) return dy >= 0 ? Direction.UP : Direction.DOWN;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }
}
