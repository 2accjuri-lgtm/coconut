package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Hilfsbruecke zu schwebenden Teilen: haengt ein Bau frei in der Luft (kein Block hat
 * einen festen Nachbarn), sucht dies den kuerzesten Weg aus Hilfsbloecken von festem
 * Boden beim Spieler bis unter bzw. neben einen offenen Schematic-Block.
 *
 * <p>Breitensuche ueber freie Zellen, ausgehend von Zellen, die schon einen festen Nachbarn
 * haben - waagerecht (Bruecke) und auch aufwaerts (Saeule neben dem Bau, z.B. fuer eine
 * frei haengende Lampenreihe). Nie direkt ueber der Schematic oder dem Gelaende: dort wuerde
 * die Bruecke Wege versperren. Gesetzt wird immer nur die erste Zelle; danach wird neu
 * gesucht, der Weg ist dann um eins kuerzer.
 */
final class Scaffold {
    private Scaffold() {}

    /** Laengste Bruecke (in Bloecken), die gesucht wird. */
    static final int MAX_LENGTH = 10;
    /** Startzellen: so weit um den Spieler herum (waagerecht). */
    private static final int START_RADIUS = 5;
    /** Startzellen: so weit unter bzw. ueber der Fusshoehe. */
    private static final int MAX_DEPTH = 3;
    private static final int MAX_RISE = 2;
    /** Hoechstens so weit ueber die Fuesse hinaus waechst die Bruecke. */
    private static final int MAX_UP = 4;
    private static final int MAX_NODES = 8000;

    /** {@code first}: die als naechstes zu setzende Zelle, {@code target}: der Block, zu dem es geht. */
    record Plan(BlockPos first, BlockPos target, int length) {}

    /**
     * @param isSchematic Positionen, die zur Schematic gehoeren (dort nie ein Hilfsblock)
     * @param wanted      offene Schematic-Bloecke, die er bauen koennte, haette er Auflage
     * @param extraStarts schon gesetzte Brueckenbloecke (die Bruecke waechst von dort weiter)
     * @param bad         Zellen, die sich als nicht setzbar erwiesen haben
     */
    static Plan find(World world, ClientPlayerEntity player, Predicate<BlockPos> isSchematic,
                     Predicate<BlockPos> wanted, Collection<BlockPos> extraStarts, Set<BlockPos> bad) {
        return find(world, player, player.getBlockPos(), isSchematic, wanted, extraStarts, bad);
    }

    /** Wie oben, aber die Startzellen liegen um {@code around} (z.B. ein schwebender Block) statt um den Spieler. */
    static Plan find(World world, ClientPlayerEntity player, BlockPos around, Predicate<BlockPos> isSchematic,
                     Predicate<BlockPos> wanted, Collection<BlockPos> extraStarts, Set<BlockPos> bad) {
        BlockPos feet = around;
        Box body = player.getBoundingBox();
        Set<BlockPos> own = new java.util.HashSet<>(extraStarts);
        Predicate<BlockPos> free = p -> p.getY() <= feet.getY() + MAX_UP && p.getY() >= feet.getY() - MAX_DEPTH - MAX_LENGTH
            && !bad.contains(p) && isFree(world, p) && !isSchematic.test(p) && !body.intersects(new Box(p))
            && !overGround(world, p, isSchematic, own);

        List<BlockPos> starts = new ArrayList<>();
        for (int dy = -MAX_RISE; dy <= MAX_DEPTH; dy++) {
            for (int dx = -START_RADIUS; dx <= START_RADIUS; dx++) {
                for (int dz = -START_RADIUS; dz <= START_RADIUS; dz++) {
                    BlockPos p = feet.add(dx, -dy, dz);
                    if (free.test(p) && hasSolidNeighbor(world, p)) starts.add(p);
                }
            }
        }
        for (BlockPos s : extraStarts) {
            for (Direction d : Direction.values()) {
                BlockPos p = s.offset(d);
                if (free.test(p)) starts.add(p);
            }
        }
        // Naeheres zuerst: bei gleich langen Bruecken gewinnt die, die beim Spieler beginnt.
        starts.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(feet)));

        Map<BlockPos, BlockPos> firstOf = new HashMap<>();
        Map<BlockPos, Integer> length = new HashMap<>();
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        for (BlockPos s : starts) {
            if (firstOf.putIfAbsent(s, s) == null) {
                length.put(s, 1);
                open.add(s);
            }
        }
        int nodes = 0;
        while (!open.isEmpty() && nodes++ < MAX_NODES) {
            BlockPos p = open.poll();
            for (Direction d : Direction.values()) {
                BlockPos n = p.offset(d);
                if (wanted.test(n)) return new Plan(firstOf.get(p), n, length.get(p));
            }
            int len = length.get(p);
            if (len >= MAX_LENGTH) continue;
            for (Direction d : Direction.values()) {
                BlockPos n = p.offset(d);
                if (firstOf.containsKey(n) || !free.test(n)) continue;
                firstOf.put(n, firstOf.get(p));
                length.put(n, len + 1);
                open.add(n);
            }
        }
        return null;
    }

    /**
     * Liegt die Zelle direkt ueber der Schematic oder dem Gelaende (nicht ueber der eigenen
     * Bruecke)? Dann stuende der Hilfsblock im Laufweg bzw. auf dem Bau.
     */
    private static boolean overGround(World world, BlockPos p, Predicate<BlockPos> isSchematic, Set<BlockPos> own) {
        BlockPos b = p.down();
        if (own.contains(b)) return false;
        if (isSchematic.test(b)) return true;
        BlockState s = world.getBlockState(b);
        return !s.isAir() && !s.isReplaceable();
    }

    private static boolean isFree(World world, BlockPos p) {
        if (!world.isPosLoaded(p)) return false;
        BlockState s = world.getBlockState(p);
        return (s.isAir() || s.isReplaceable()) && s.getFluidState().isEmpty();
    }

    private static boolean hasSolidNeighbor(World world, BlockPos p) {
        for (Direction d : Direction.values()) {
            BlockState s = world.getBlockState(p.offset(d));
            if (!s.isAir() && !s.isReplaceable()) return true;
        }
        return false;
    }
}
