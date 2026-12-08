package coconut.builder.schematic;

import net.minecraft.block.BlockState;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Abstrakte Repraesentation des Soll-Bauwerks - der Kern des Systems und
 * bewusst <b>Litematica-unabhaengig</b>: hier gibt es nur Vanilla-Typen.
 *
 * <p>Alle Positionen sind in <i>Schematic-Koordinaten</i> (relativ zum
 * Schematic-Ursprung, inkl. Regionsoffset). Die Weltposition ergibt sich erst
 * beim Bauen aus {@code origin + schematicPos}. Luft ist nicht enthalten.
 */
public final class Schematic {
    private final String name;
    private final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
    private final TreeSet<Integer> layers = new TreeSet<>();
    private final NavigableMap<Integer, List<BlockPos>> byLayer = new TreeMap<>();

    private int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
    private int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

    public Schematic(String name) {
        this.name = name;
    }

    public void put(BlockPos pos, BlockState state) {
        if (blocks.containsKey(pos)) return; // ueberlappende Regionen: erster gewinnt
        blocks.put(pos, state);
        layers.add(pos.getY());
        byLayer.computeIfAbsent(pos.getY(), k -> new ArrayList<>()).add(pos);
        minX = Math.min(minX, pos.getX()); maxX = Math.max(maxX, pos.getX());
        minY = Math.min(minY, pos.getY()); maxY = Math.max(maxY, pos.getY());
        minZ = Math.min(minZ, pos.getZ()); maxZ = Math.max(maxZ, pos.getZ());
    }

    public String name() { return name; }
    public int size() { return blocks.size(); }
    public boolean isEmpty() { return blocks.isEmpty(); }

    /** Alle Soll-Bloecke (Schematic-Koordinaten). */
    public Map<BlockPos, BlockState> blocks() { return Collections.unmodifiableMap(blocks); }

    /** Aufsteigend sortierte Y-Ebenen (Schematic-Koordinaten). */
    public TreeSet<Integer> layers() { return layers; }

    /** Positionen je Ebene (Y aufsteigend) - fuer den Planner, damit er nicht
     *  jedes Mal die ganze Schematic durchsucht. */
    public NavigableMap<Integer, List<BlockPos>> byLayer() { return byLayer; }

    /** Soll-Zustand an einer Schematic-Position (oder null). */
    public BlockState stateAt(BlockPos pos) { return blocks.get(pos); }

    public int minX() { return isEmpty() ? 0 : minX; }
    public int minY() { return isEmpty() ? 0 : minY; }
    public int minZ() { return isEmpty() ? 0 : minZ; }
    public int maxX() { return isEmpty() ? 0 : maxX; }
    public int maxY() { return isEmpty() ? 0 : maxY; }
    public int maxZ() { return isEmpty() ? 0 : maxZ; }

    public int width()  { return isEmpty() ? 0 : maxX - minX + 1; }
    public int height() { return isEmpty() ? 0 : maxY - minY + 1; }
    public int length() { return isEmpty() ? 0 : maxZ - minZ + 1; }

    /**
     * Kopie in Weltkoordinaten: erst spiegeln, dann um den Schematic-Nullpunkt
     * drehen, dann um {@code origin} verschieben - dieselbe Reihenfolge wie
     * Vanilla-Strukturen und Litematica, damit Treppen & Co. mitdrehen.
     */
    public Schematic transformed(BlockPos origin, BlockMirror mirror, BlockRotation rotation) {
        Schematic out = new Schematic(name);
        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            BlockPos p = transform(e.getKey(), mirror, rotation).add(origin);
            out.put(p, e.getValue().mirror(mirror).rotate(rotation));
        }
        return out;
    }

    /** Kopie nur mit den Bloecken, die {@code keep} annimmt. */
    public Schematic filtered(java.util.function.Predicate<BlockState> keep) {
        Schematic out = new Schematic(name);
        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            if (keep.test(e.getValue())) out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    /** Kopie, in der jeder Zustand durch {@code f} ersetzt wird ({@code null} = weglassen). */
    public Schematic mapped(java.util.function.Function<BlockState, BlockState> f) {
        Schematic out = new Schematic(name);
        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            BlockState s = f.apply(e.getValue());
            if (s != null) out.put(e.getKey(), s);
        }
        return out;
    }

    /** Eine Schematic-Position spiegeln und drehen (Drehpunkt 0,0,0). */
    public static BlockPos transform(BlockPos p, BlockMirror mirror, BlockRotation rotation) {
        int x = p.getX(), y = p.getY(), z = p.getZ();
        switch (mirror) {
            case LEFT_RIGHT -> z = -z;
            case FRONT_BACK -> x = -x;
            default -> {}
        }
        return switch (rotation) {
            case CLOCKWISE_90 -> new BlockPos(-z, y, x);
            case CLOCKWISE_180 -> new BlockPos(-x, y, -z);
            case COUNTERCLOCKWISE_90 -> new BlockPos(z, y, -x);
            default -> new BlockPos(x, y, z);
        };
    }
}
