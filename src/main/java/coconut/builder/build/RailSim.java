package coconut.builder.build;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.enums.RailShape;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.state.property.Property;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Was beim Setzen einer Schiene wirklich herauskommt - nachgerechnet wie Minecrafts
 * {@code RailPlacementHelper} (1.21.11): die neue Schiene verbindet sich mit jeder Nachbarschiene,
 * die noch keine zwei Verbindungen hat (oder schon zu ihr zeigt), und diese biegen sich zu ihr hin.
 * Schienen mit zwei Verbindungen bleiben, wie sie sind; beim Abbauen aendert sich nichts.
 *
 * <p>Gerechnet wird auf einer Kopie (nur die geaenderten Zustaende), die Welt bleibt unberuehrt.
 */
public final class RailSim {
    private final World world;
    private final Map<BlockPos, BlockState> over = new HashMap<>();

    private RailSim(World world) {
        this.world = world;
    }

    /**
     * Ergebnis: alle Zustaende, die sich aendern wuerden (die neue Schiene und umgebogene Nachbarn),
     * wenn {@code placed} (Zustand wie aus {@code getPlacementState}) bei {@code pos} gesetzt wird.
     * {@code extra}: weitere gedachte Schienen (z.B. eine Hilfsschiene), die schon stehen - darf null sein.
     */
    public static Map<BlockPos, BlockState> place(World world, BlockPos pos, BlockState placed, Map<BlockPos, BlockState> extra) {
        RailSim sim = new RailSim(world);
        if (extra != null) sim.over.putAll(extra);
        sim.over.put(pos.toImmutable(), placed);
        Helper h = sim.new Helper(pos.toImmutable(), placed);
        h.updateBlockState(world.isReceivingRedstonePower(pos), true, shape(placed));
        Map<BlockPos, BlockState> out = new HashMap<>(sim.over);
        if (extra != null) extra.forEach((p, s) -> { if (out.get(p) == s) out.remove(p); });
        return out;
    }

    /**
     * Die gegenseitigen Verbindungen der Schiene bei {@code p}: Nachbarn laut ihrer Form, an denen eine Schiene liegt,
     * die selbst zu ihr zeigt (wie {@code RailPlacementHelper.updateNeighborPositions}). {@code over}: gedachte
     * Zustaende, die statt der Welt gelten (darf null sein). Leer, wenn bei {@code p} keine Schiene liegt.
     */
    static List<BlockPos> connections(World world, BlockPos p, Map<BlockPos, BlockState> over) {
        RailSim sim = new RailSim(world);
        if (over != null) sim.over.putAll(over);
        BlockState s = sim.get(p);
        if (!isRail(s)) return List.of();
        Helper h = sim.new Helper(p.toImmutable(), s);
        h.updateNeighborPositions();
        return new ArrayList<>(h.neighbors);
    }

    public static boolean isRail(BlockState s) {
        return s.isIn(BlockTags.RAILS) && s.getBlock() instanceof AbstractRailBlock;
    }

    @SuppressWarnings("unchecked")
    static RailShape shape(BlockState s) {
        return s.get(((AbstractRailBlock) s.getBlock()).getShapeProperty());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static BlockState withShape(BlockState s, RailShape shape) {
        Property p = ((AbstractRailBlock) s.getBlock()).getShapeProperty();
        if (!p.getValues().contains(shape)) return s; // gerade Schienen kennen keine Kurven
        return (BlockState) s.with(p, shape);
    }

    /** Die beiden Richtungen (waagerecht), in die eine Schiene dieser Form zeigt. */
    static Direction[] ends(RailShape shape) {
        return switch (shape) {
            case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> new Direction[] {Direction.NORTH, Direction.SOUTH};
            case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> new Direction[] {Direction.WEST, Direction.EAST};
            case SOUTH_EAST -> new Direction[] {Direction.EAST, Direction.SOUTH};
            case SOUTH_WEST -> new Direction[] {Direction.WEST, Direction.SOUTH};
            case NORTH_WEST -> new Direction[] {Direction.WEST, Direction.NORTH};
            case NORTH_EAST -> new Direction[] {Direction.EAST, Direction.NORTH};
        };
    }

    private BlockState get(BlockPos p) {
        BlockState s = over.get(p);
        return s != null ? s : world.getBlockState(p);
    }

    private boolean railAt(BlockPos p) {
        return isRail(get(p));
    }

    /** Nachbau von {@code RailPlacementHelper} auf der Kopie. */
    private final class Helper {
        final BlockPos pos;
        BlockState state;
        final boolean forbidCurves;
        final List<BlockPos> neighbors = new ArrayList<>();

        Helper(BlockPos pos, BlockState state) {
            this.pos = pos;
            this.state = state;
            this.forbidCurves = ((AbstractRailBlock) state.getBlock()).cannotMakeCurves();
            computeNeighbors(shape(state));
        }

        void computeNeighbors(RailShape shape) {
            neighbors.clear();
            switch (shape) {
                case NORTH_SOUTH -> { neighbors.add(pos.north()); neighbors.add(pos.south()); }
                case EAST_WEST -> { neighbors.add(pos.west()); neighbors.add(pos.east()); }
                case ASCENDING_EAST -> { neighbors.add(pos.west()); neighbors.add(pos.east().up()); }
                case ASCENDING_WEST -> { neighbors.add(pos.west().up()); neighbors.add(pos.east()); }
                case ASCENDING_NORTH -> { neighbors.add(pos.north().up()); neighbors.add(pos.south()); }
                case ASCENDING_SOUTH -> { neighbors.add(pos.north()); neighbors.add(pos.south().up()); }
                case SOUTH_EAST -> { neighbors.add(pos.east()); neighbors.add(pos.south()); }
                case SOUTH_WEST -> { neighbors.add(pos.west()); neighbors.add(pos.south()); }
                case NORTH_WEST -> { neighbors.add(pos.west()); neighbors.add(pos.north()); }
                case NORTH_EAST -> { neighbors.add(pos.east()); neighbors.add(pos.north()); }
            }
        }

        void updateNeighborPositions() {
            for (int i = 0; i < neighbors.size(); ++i) {
                Helper h = neighboringRail(neighbors.get(i));
                if (h == null || !h.isNeighbor(this)) { neighbors.remove(i--); continue; }
                neighbors.set(i, h.pos);
            }
        }

        Helper neighboringRail(BlockPos p) {
            if (railAt(p)) return new Helper(p, get(p));
            if (railAt(p.up())) return new Helper(p.up(), get(p.up()));
            if (railAt(p.down())) return new Helper(p.down(), get(p.down()));
            return null;
        }

        boolean isNeighbor(Helper other) { return isNeighbor(other.pos); }

        boolean isNeighbor(BlockPos p) {
            for (BlockPos n : neighbors) if (n.getX() == p.getX() && n.getZ() == p.getZ()) return true;
            return false;
        }

        boolean canConnect(Helper other) {
            return isNeighbor(other) || neighbors.size() != 2;
        }

        boolean canConnect(BlockPos p) {
            Helper h = neighboringRail(p);
            if (h == null) return false;
            h.updateNeighborPositions();
            return h.canConnect(this);
        }

        void computeRailShape(Helper other) {
            neighbors.add(other.pos);
            boolean n = isNeighbor(pos.north()), s = isNeighbor(pos.south()), w = isNeighbor(pos.west()), e = isNeighbor(pos.east());
            RailShape r = null;
            if (n || s) r = RailShape.NORTH_SOUTH;
            if (w || e) r = RailShape.EAST_WEST;
            if (!forbidCurves) {
                if (s && e && !n && !w) r = RailShape.SOUTH_EAST;
                if (s && w && !n && !e) r = RailShape.SOUTH_WEST;
                if (n && w && !s && !e) r = RailShape.NORTH_WEST;
                if (n && e && !s && !w) r = RailShape.NORTH_EAST;
            }
            if (r == RailShape.NORTH_SOUTH) {
                if (railAt(pos.north().up())) r = RailShape.ASCENDING_NORTH;
                if (railAt(pos.south().up())) r = RailShape.ASCENDING_SOUTH;
            }
            if (r == RailShape.EAST_WEST) {
                if (railAt(pos.east().up())) r = RailShape.ASCENDING_EAST;
                if (railAt(pos.west().up())) r = RailShape.ASCENDING_WEST;
            }
            if (r == null) r = RailShape.NORTH_SOUTH;
            state = withShape(state, r);
            over.put(pos, state);
        }

        void updateBlockState(boolean powered, boolean forceUpdate, RailShape cur) {
            boolean n = canConnect(pos.north()), s = canConnect(pos.south()), w = canConnect(pos.west()), e = canConnect(pos.east());
            RailShape r = null;
            boolean ns = n || s, ew = w || e;
            if (ns && !ew) r = RailShape.NORTH_SOUTH;
            if (ew && !ns) r = RailShape.EAST_WEST;
            boolean se = s && e, sw = s && w, ne = n && e, nw = n && w;
            if (!forbidCurves) {
                if (se && !n && !w) r = RailShape.SOUTH_EAST;
                if (sw && !n && !e) r = RailShape.SOUTH_WEST;
                if (nw && !s && !e) r = RailShape.NORTH_WEST;
                if (ne && !s && !w) r = RailShape.NORTH_EAST;
            }
            if (r == null) {
                if (ns && ew) r = cur;
                else if (ns) r = RailShape.NORTH_SOUTH;
                else if (ew) r = RailShape.EAST_WEST;
                if (!forbidCurves) {
                    if (powered) {
                        if (se) r = RailShape.SOUTH_EAST;
                        if (sw) r = RailShape.SOUTH_WEST;
                        if (ne) r = RailShape.NORTH_EAST;
                        if (nw) r = RailShape.NORTH_WEST;
                    } else {
                        if (nw) r = RailShape.NORTH_WEST;
                        if (ne) r = RailShape.NORTH_EAST;
                        if (sw) r = RailShape.SOUTH_WEST;
                        if (se) r = RailShape.SOUTH_EAST;
                    }
                }
            }
            if (r == RailShape.NORTH_SOUTH) {
                if (railAt(pos.north().up())) r = RailShape.ASCENDING_NORTH;
                if (railAt(pos.south().up())) r = RailShape.ASCENDING_SOUTH;
            }
            if (r == RailShape.EAST_WEST) {
                if (railAt(pos.east().up())) r = RailShape.ASCENDING_EAST;
                if (railAt(pos.west().up())) r = RailShape.ASCENDING_WEST;
            }
            if (r == null) r = cur;
            computeNeighbors(r);
            state = withShape(state, r);
            if (forceUpdate || get(pos) != state) {
                over.put(pos, state);
                for (BlockPos np : new ArrayList<>(neighbors)) {
                    Helper h = neighboringRail(np);
                    if (h == null) continue;
                    h.updateNeighborPositions();
                    if (!h.canConnect(this)) continue;
                    h.computeRailShape(this);
                }
            }
        }
    }
}
