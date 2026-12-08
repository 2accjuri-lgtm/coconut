package coconut.builder.schematic;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Liest eine {@code .litematic}-Datei (GZIP-komprimiertes NBT) und baut daraus
 * ein {@link Schematic}. Einzige Stelle, die das Litematica-Dateiformat kennt -
 * alles dahinter arbeitet nur noch mit Vanilla-{@link BlockState}s.
 */
public final class SchematicLoader {
    private SchematicLoader() {}

    public static Schematic load(Path file) throws IOException {
        NbtCompound root = NbtIo.readCompressed(file, NbtSizeTracker.ofUnlimitedBytes());
        String fileName = file.getFileName().toString().replaceFirst("\\.litematic$", "");
        Schematic schematic = new Schematic(fileName);

        NbtCompound regions = root.getCompoundOrEmpty("Regions");
        for (String regionName : regions.getKeys()) {
            parseRegion(regions.getCompoundOrEmpty(regionName), schematic);
        }
        return schematic;
    }

    private static void parseRegion(NbtCompound region, Schematic out) {
        NbtCompound posTag = region.getCompoundOrEmpty("Position");
        NbtCompound sizeTag = region.getCompoundOrEmpty("Size");
        int px = posTag.getInt("x", 0), py = posTag.getInt("y", 0), pz = posTag.getInt("z", 0);
        int sx = sizeTag.getInt("x", 0), sy = sizeTag.getInt("y", 0), sz = sizeTag.getInt("z", 0);

        int dimX = Math.abs(sx), dimY = Math.abs(sy), dimZ = Math.abs(sz);
        if (dimX == 0 || dimY == 0 || dimZ == 0) return;

        // Minimale Ecke der Region in Schematic-Koordinaten (negatives Size = Achse rueckwaerts).
        int minX = px + (sx < 0 ? sx + 1 : 0);
        int minY = py + (sy < 0 ? sy + 1 : 0);
        int minZ = pz + (sz < 0 ? sz + 1 : 0);

        BlockState[] palette = parsePalette(region.getListOrEmpty("BlockStatePalette"));
        if (palette.length == 0) return;

        long[] longs = region.getLongArray("BlockStates").orElse(new long[0]);
        if (longs.length == 0) return;

        int bits = LitematicaBitArray.bitsFor(palette.length);
        LitematicaBitArray bitArray = new LitematicaBitArray(bits, longs);

        long areaXZ = (long) dimX * dimZ;
        for (int y = 0; y < dimY; y++) {
            for (int z = 0; z < dimZ; z++) {
                for (int x = 0; x < dimX; x++) {
                    long index = (long) y * areaXZ + (long) z * dimX + x;
                    int paletteIndex = bitArray.get(index);
                    if (paletteIndex < 0 || paletteIndex >= palette.length) continue;
                    BlockState state = palette[paletteIndex];
                    if (state == null || state.isAir()) continue;
                    out.put(new BlockPos(minX + x, minY + y, minZ + z), state);
                }
            }
        }
    }

    private static BlockState[] parsePalette(NbtList list) {
        List<BlockState> states = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            states.add(parseState(list.getCompoundOrEmpty(i)));
        }
        return states.toArray(new BlockState[0]);
    }

    private static BlockState parseState(NbtCompound entry) {
        Identifier id = Identifier.of(entry.getString("Name", "minecraft:air"));
        Block block = Registries.BLOCK.get(id);
        BlockState state = block.getDefaultState();

        NbtCompound props = entry.getCompoundOrEmpty("Properties");
        for (String key : props.getKeys()) {
            Property<?> property = block.getStateManager().getProperty(key);
            if (property != null) {
                state = withProperty(state, property, props.getString(key, ""));
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState withProperty(BlockState state, Property<T> property, String value) {
        return property.parse(value).map(v -> state.with(property, v)).orElse(state);
    }
}
