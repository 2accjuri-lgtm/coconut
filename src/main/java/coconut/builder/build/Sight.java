package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Sichtpruefungen, wie sie ein Anti-Cheat (z.B. Grim) serverseitig macht: Eine
 * Flaeche darf nur angeklickt werden, wenn sie zum Auge zeigt und der Blickstrahl
 * vom Auge bis zum Klickpunkt durch keinen anderen Block geht.
 */
public final class Sight {
    private Sight() {}

    /**
     * Waehrend einer Pruefung "gedacht weg": fuer die Blickstrahlen sind diese Bloecke Luft (siehe
     * {@link PlacementSolver#accessPlan}). Sonst null - dann zaehlt nur die echte Welt.
     */
    static Set<BlockPos> ghost;

    static boolean isGhost(BlockPos p) {
        return ghost != null && ghost.contains(p);
    }

    /** Wie {@code world.raycast}, nur mit den {@link #ghost}-Bloecken als Luft. */
    static BlockHitResult cast(World world, RaycastContext ctx) {
        if (ghost == null) return world.raycast(ctx);
        Set<BlockPos> g = ghost;
        return BlockView.raycast(ctx.getStart(), ctx.getEnd(), ctx, (c, pos) -> {
            if (g.contains(pos)) return null;
            BlockState st = world.getBlockState(pos);
            return world.raycastBlock(c.getStart(), c.getEnd(), pos, c.getBlockShape(st, world, pos), st);
        }, c -> {
            Vec3d d = c.getStart().subtract(c.getEnd());
            return BlockHitResult.createMissed(c.getEnd(), Direction.getFacing(d.x, d.y, d.z), BlockPos.ofFloored(c.getEnd()));
        });
    }

    /**
     * Welche {@link #ghost}-Bloecke schneidet der Blick vom Auge zum Klickpunkt {@code point} (samt der
     * leicht verschobenen Strahlen aus {@link #stable})? Genau die muessten fuer diesen Klick weg.
     */
    static Set<BlockPos> ghostsCrossed(World world, Entity viewer, Vec3d eye, Vec3d point, Direction side) {
        Set<BlockPos> out = new HashSet<>();
        if (ghost == null) return out;
        Set<BlockPos> g = ghost;
        double[][] offs = {{0, 0}, {JITTER, 0}, {-JITTER, 0}, {0, JITTER}, {0, -JITTER}};
        for (double[] o : offs) {
            Vec3d q = switch (side.getAxis()) {
                case X -> point.add(0, o[0], o[1]);
                case Y -> point.add(o[0], 0, o[1]);
                case Z -> point.add(o[0], o[1], 0);
            };
            RaycastContext ctx = new RaycastContext(eye, q, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, viewer);
            BlockView.raycast(eye, q, ctx, (c, pos) -> {
                if (g.contains(pos)) {
                    BlockState st = world.getBlockState(pos);
                    if (world.raycastBlock(eye, q, pos, c.getBlockShape(st, world, pos), st) != null) out.add(pos.toImmutable());
                }
                return null;
            }, c -> null);
        }
        return out;
    }

    /** Klickpunkte auf einer Flaeche: Mitte zuerst, dann naeher an den Raendern. */
    static final double[][] FACE_POINTS = {
        {0.5, 0.5}, {0.25, 0.5}, {0.75, 0.5}, {0.5, 0.25}, {0.5, 0.75},
        {0.2, 0.2}, {0.8, 0.2}, {0.2, 0.8}, {0.8, 0.8}
    };

    /** Zeigt die Flaeche {@code face} des Blocks {@code pos} zum Auge? */
    static boolean faceVisible(Vec3d eye, BlockPos pos, Direction face) {
        Vec3d n = Vec3d.of(face.getVector());
        Vec3d onPlane = Vec3d.ofCenter(pos).add(n.multiply(0.5));
        return eye.subtract(onPlane).dotProduct(n) > 0.05;
    }

    /** Punkt auf der Flaeche {@code face} von {@code pos}, (a, b) jeweils 0..1 ueber die Flaeche. */
    static Vec3d facePoint(BlockPos pos, Direction face, double a, double b) {
        Vec3d c = Vec3d.ofCenter(pos).add(Vec3d.of(face.getVector()).multiply(0.5));
        double u = a - 0.5, v = b - 0.5;
        return switch (face.getAxis()) {
            case X -> c.add(0, u, v);
            case Y -> c.add(u, 0, v);
            case Z -> c.add(u, v, 0);
        };
    }

    /**
     * Blickstrahl vom Auge Richtung {@code point} (auf der Blockgrenze), deutlich darueber
     * hinaus: niedrigere Bloecke (Kiste, Stufe, Teppich) haben ihre Flaeche unterhalb der
     * Grenze - bei flachem Blickwinkel liegt die erst gut einen Block weiter entlang des Strahls.
     */
    static BlockHitResult ray(World world, Entity viewer, Vec3d eye, Vec3d point) {
        Vec3d dir = point.subtract(eye);
        double len = dir.length();
        Vec3d end = len < 1e-6 ? point : point.add(dir.multiply(1.5 / len));
        return cast(world, new RaycastContext(eye, end, RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE, viewer));
    }

    /**
     * Ist die Strecke Auge -> {@code point} frei? Fuer Stellen, an denen noch kein Block
     * steht (z.B. ein geplanter Hilfsblock): nichts darf vorher im Weg sein.
     */
    static boolean clearTo(World world, Entity viewer, Vec3d eye, Vec3d point) {
        BlockHitResult hit = cast(world, new RaycastContext(eye, point, RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE, viewer));
        return hit.getType() == HitResult.Type.MISS
            || hit.getPos().squaredDistanceTo(eye) >= point.squaredDistanceTo(eye) - 1e-4;
    }

    private static final double JITTER = 0.05;

    /**
     * Liegt der Treffer so, dass auch leicht daneben gezielte Strahlen denselben Block
     * auf derselben Flaeche treffen? An Kanten (z.B. Stufe einer Treppe) kippt sonst
     * durch Rundung die Flaeche - der Server saehe dann einen anderen Klick.
     */
    static boolean stable(World world, Entity viewer, Vec3d eye, BlockHitResult hit) {
        Direction side = hit.getSide();
        Vec3d p = hit.getPos();
        double[][] offs = {{JITTER, 0}, {-JITTER, 0}, {0, JITTER}, {0, -JITTER}};
        for (double[] o : offs) {
            Vec3d q = switch (side.getAxis()) {
                case X -> p.add(0, o[0], o[1]);
                case Y -> p.add(o[0], 0, o[1]);
                case Z -> p.add(o[0], o[1], 0);
            };
            BlockHitResult h = ray(world, viewer, eye, q);
            if (h.getType() != HitResult.Type.BLOCK || !h.getBlockPos().equals(hit.getBlockPos()) || h.getSide() != side) {
                return false;
            }
        }
        return true;
    }

    /**
     * Ein sichtbarer Punkt auf dem Block {@code pos} in Reichweite - zum Abbauen oder
     * Oeffnen. Leer, wenn der Block von hier aus ganz verdeckt ist.
     */
    public static Optional<BlockHitResult> visibleHit(World world, Entity viewer, Vec3d eye, BlockPos pos, double reach) {
        return visibleHit(world, viewer, eye, pos, reach, null);
    }

    /**
     * Wie oben, aber nur auf der Flaeche {@code only} (null = jede). Die 3x3-Spitzhacke baut in der
     * Ebene der angeklickten Flaeche ab - von oben angeklickt bleibt der Abbau in einer Schicht.
     */
    public static Optional<BlockHitResult> visibleHit(World world, Entity viewer, Vec3d eye, BlockPos pos, double reach, Direction only) {
        List<Direction> faces = new ArrayList<>(only == null ? List.of(Direction.values()) : List.of(only));
        faces.sort(Comparator.comparingDouble(f -> -eye.subtract(Vec3d.ofCenter(pos)).dotProduct(Vec3d.of(f.getVector()))));
        double r2 = reach * reach;
        for (Direction face : faces) {
            if (!faceVisible(eye, pos, face)) continue;
            for (double[] p : FACE_POINTS) {
                Vec3d point = facePoint(pos, face, p[0], p[1]);
                if (eye.squaredDistanceTo(point) > r2) continue;
                BlockHitResult hit = ray(world, viewer, eye, point);
                // Mit fester Flaeche muss der Strahl auch genau sie treffen (nicht streifend die daneben).
                if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) && (only == null || hit.getSide() == only)
                    && eye.squaredDistanceTo(hit.getPos()) <= r2 && stable(world, viewer, eye, hit)) {
                    return Optional.of(hit);
                }
            }
        }
        return Optional.empty();
    }
}
