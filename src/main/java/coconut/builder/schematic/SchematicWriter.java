package coconut.builder.schematic;

import net.minecraft.SharedConstants;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Schreibt einen Weltbereich als {@code .litematic} (Gegenstueck zu
 * {@link SchematicLoader}): eine Region, Palette mit Luft an Index 0, Bloecke
 * zusammenhaengend ueber Long-Grenzen gepackt.
 *
 * <p>Block-Entity-Daten (Kisteninhalt, Schildtext) werden nicht mitgeschrieben -
 * der Client kennt sie nicht zuverlaessig.
 */
public final class SchematicWriter {
    private SchematicWriter() {}

    /** Litematica-Formatversion, die auch aktuelle Litematica-Builds schreiben. */
    private static final int FORMAT_VERSION = 7;
    private static final int FORMAT_SUB_VERSION = 1;
    public static final long MAX_VOLUME = 4_000_000L;

    /** Ergebnis fuer die Rueckmeldung im Chat. */
    /** {@code kinds}: verschiedene Bloecke/Zustaende, {@code withStates}: davon mit Eigenschaften (Richtung, Verzoegerung ...). */
    public record Result(Path file, int sizeX, int sizeY, int sizeZ, int blocks, int kinds, int withStates) {}

    public static Result write(Path file, String name, String author, BlockView world, BlockPos a, BlockPos b)
            throws IOException {
        int minX = Math.min(a.getX(), b.getX()), maxX = Math.max(a.getX(), b.getX());
        int minY = Math.min(a.getY(), b.getY()), maxY = Math.max(a.getY(), b.getY());
        int minZ = Math.min(a.getZ(), b.getZ()), maxZ = Math.max(a.getZ(), b.getZ());
        int sx = maxX - minX + 1, sy = maxY - minY + 1, sz = maxZ - minZ + 1;
        long volume = (long) sx * sy * sz;
        if (volume > MAX_VOLUME) {
            throw new IOException("Bereich zu gross (" + volume + " Bloecke, max " + MAX_VOLUME + ")");
        }

        List<BlockState> palette = new ArrayList<>();
        Map<BlockState, Integer> paletteIndex = new HashMap<>();
        palette.add(Blocks.AIR.getDefaultState());
        paletteIndex.put(Blocks.AIR.getDefaultState(), 0);

        int[] indices = new int[(int) volume];
        int nonAir = 0;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        int i = 0;
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    BlockState state = world.getBlockState(pos.set(minX + x, minY + y, minZ + z));
                    if (state.isAir()) state = Blocks.AIR.getDefaultState(); // Hoehlen-/Void-Luft vereinheitlichen
                    else nonAir++;
                    Integer idx = paletteIndex.get(state);
                    if (idx == null) {
                        idx = palette.size();
                        palette.add(state);
                        paletteIndex.put(state, idx);
                    }
                    indices[i++] = idx;
                }
            }
        }

        int bits = LitematicaBitArray.bitsFor(palette.size());
        long[] packed = pack(indices, bits);

        NbtCompound region = new NbtCompound();
        region.put("Position", xyz(0, 0, 0));
        region.put("Size", xyz(sx, sy, sz));
        NbtList paletteTag = new NbtList();
        for (BlockState s : palette) paletteTag.add(stateTag(s));
        region.put("BlockStatePalette", paletteTag);
        region.putLongArray("BlockStates", packed);
        region.put("TileEntities", new NbtList());
        region.put("Entities", new NbtList());
        region.put("PendingBlockTicks", new NbtList());
        region.put("PendingFluidTicks", new NbtList());

        NbtCompound regions = new NbtCompound();
        regions.put(name, region);

        long now = System.currentTimeMillis();
        NbtCompound meta = new NbtCompound();
        meta.putString("Name", name);
        meta.putString("Author", author);
        meta.putString("Description", "");
        meta.putInt("RegionCount", 1);
        meta.putInt("TotalVolume", (int) volume);
        meta.putInt("TotalBlocks", nonAir);
        meta.putLong("TimeCreated", now);
        meta.putLong("TimeModified", now);
        meta.put("EnclosingSize", xyz(sx, sy, sz));

        NbtCompound root = new NbtCompound();
        root.putInt("MinecraftDataVersion", SharedConstants.getGameVersion().dataVersion().id());
        root.putInt("Version", FORMAT_VERSION);
        root.putInt("SubVersion", FORMAT_SUB_VERSION);
        root.put("Metadata", meta);
        root.put("Regions", regions);

        Files.createDirectories(file.getParent());
        NbtIo.writeCompressed(root, file);
        int withStates = 0;
        for (BlockState s : palette) if (!s.isAir() && !s.getProperties().isEmpty()) withStates++;
        return new Result(file, sx, sy, sz, nonAir, palette.size() - 1, withStates);
    }

    /** Umkehrung von {@link LitematicaBitArray#get}: LSB-first, ueber Long-Grenzen hinweg. */
    static long[] pack(int[] values, int bits) {
        long totalBits = (long) values.length * bits;
        long[] out = new long[(int) ((totalBits + 63) / 64)];
        long mask = (1L << bits) - 1L;
        for (int i = 0; i < values.length; i++) {
            long v = values[i] & mask;
            long bitPos = (long) i * bits;
            int word = (int) (bitPos >> 6);
            int offset = (int) (bitPos & 63);
            out[word] |= v << offset;
            int spill = offset + bits - 64;
            if (spill > 0) out[word + 1] |= v >>> (bits - spill);
        }
        return out;
    }

    private static NbtCompound xyz(int x, int y, int z) {
        NbtCompound t = new NbtCompound();
        t.putInt("x", x);
        t.putInt("y", y);
        t.putInt("z", z);
        return t;
    }

    private static NbtCompound stateTag(BlockState state) {
        NbtCompound t = new NbtCompound();
        t.putString("Name", Registries.BLOCK.getId(state.getBlock()).toString());
        if (!state.getProperties().isEmpty()) {
            NbtCompound props = new NbtCompound();
            for (Property<?> p : state.getProperties()) props.putString(p.getName(), valueName(state, p));
            t.put("Properties", props);
        }
        return t;
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
        return property.name(state.get(property));
    }
}
