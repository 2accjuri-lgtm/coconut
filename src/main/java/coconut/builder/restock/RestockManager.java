package coconut.builder.restock;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BarrelBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import coconut.builder.BuilderCore;

import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Markierte Nachschub-Container (Kiste, Truhe mit Falle, Fass, Shulker-Kiste).
 *
 * <p>Die Markierungen gelten pro Server bzw. Einzelspielerwelt und Dimension und
 * werden in {@code coconut/builder/kisten.json} gespeichert. Was beim letzten
 * Besuch in einem Container lag, merkt sich die Sitzung - so laeuft der Builder
 * zuerst zu Kisten, die das gesuchte Material wirklich haben.
 */
public final class RestockManager {
    private RestockManager() {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type STORE_TYPE = new TypeToken<Map<String, List<int[]>>>() {}.getType();

    private static Map<String, List<int[]>> store;
    private static final Map<BlockPos, Map<Item, Integer>> contents = new HashMap<>();

    public static boolean isContainer(BlockState state) {
        return state.getBlock() instanceof ChestBlock
            || state.getBlock() instanceof BarrelBlock
            || state.getBlock() instanceof ShulkerBoxBlock;
    }

    // ------------------------------------------------------------------ Markierungen

    /** Markierung umschalten. Liefert true, wenn die Position jetzt markiert ist. */
    public static boolean toggle(BlockPos pos) {
        Set<BlockPos> marks = marks();
        boolean nowMarked;
        if (marks.remove(pos)) {
            contents.remove(pos);
            nowMarked = false;
        } else {
            marks.add(pos.toImmutable());
            nowMarked = true;
        }
        write(marks);
        return nowMarked;
    }

    public static void clear() {
        Set<BlockPos> marks = marks();
        marks.forEach(contents::remove);
        write(Set.of());
    }

    /** Markierte Container der aktuellen Welt. */
    public static Set<BlockPos> marks() {
        List<int[]> raw = store().getOrDefault(worldKey(), List.of());
        Set<BlockPos> out = new LinkedHashSet<>();
        for (int[] p : raw) if (p.length == 3) out.add(new BlockPos(p[0], p[1], p[2]));
        return out;
    }

    /** Markierte Container innerhalb {@code maxDist}, nach Entfernung sortiert. */
    public static List<BlockPos> near(Vec3d from, double maxDist) {
        List<BlockPos> out = new ArrayList<>();
        double d2 = maxDist * maxDist;
        for (BlockPos p : marks()) {
            if (from.squaredDistanceTo(Vec3d.ofCenter(p)) <= d2) out.add(p);
        }
        out.sort(Comparator.comparingDouble(p -> from.squaredDistanceTo(Vec3d.ofCenter(p))));
        return out;
    }

    // ------------------------------------------------------------------ Inhalt (Sitzung)

    public static void remember(BlockPos pos, Map<Item, Integer> items) {
        contents.put(pos.toImmutable(), items);
    }

    /** Zuletzt gesehener Inhalt, oder null wenn der Container noch nie offen war. */
    public static Map<Item, Integer> known(BlockPos pos) {
        return contents.get(pos);
    }

    // ------------------------------------------------------------------ Welt-Schluessel & Speicher

    /** "server:adresse|dimension" bzw. "sp:weltname|dimension". */
    public static String worldKey() {
        MinecraftClient mc = MinecraftClient.getInstance();
        String dim = mc.world == null ? "?" : mc.world.getRegistryKey().getValue().toString();
        if (mc.isInSingleplayer() && mc.getServer() != null) {
            return "sp:" + mc.getServer().getSaveProperties().getLevelName() + "|" + dim;
        }
        ServerInfo info = mc.getCurrentServerEntry();
        return "server:" + (info == null ? "?" : info.address) + "|" + dim;
    }

    private static Path file() {
        return coconut.Coconut.FOLDER.resolve("builder").resolve("kisten.json");
    }

    /** Markierungen der frueheren eigenstaendigen Mod, einmalig uebernommen. */
    private static Path legacyFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("autobuilder-restock.json");
    }

    private static Map<String, List<int[]>> store() {
        if (store != null) return store;
        store = new HashMap<>();
        Path f = file();
        if (!Files.exists(f) && Files.exists(legacyFile())) f = legacyFile();
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f)) {
                Map<String, List<int[]>> loaded = GSON.fromJson(r, STORE_TYPE);
                if (loaded != null) store.putAll(loaded);
            } catch (Exception e) {
                BuilderCore.LOG.warn("[Builder] Restock-Datei unlesbar: {}", e.toString());
            }
        }
        return store;
    }

    private static void write(Set<BlockPos> marks) {
        List<int[]> raw = new ArrayList<>();
        for (BlockPos p : marks) raw.add(new int[] {p.getX(), p.getY(), p.getZ()});
        Map<String, List<int[]>> s = store();
        if (raw.isEmpty()) s.remove(worldKey());
        else s.put(worldKey(), raw);
        try {
            Files.createDirectories(file().getParent());
            try (Writer w = Files.newBufferedWriter(file())) {
                GSON.toJson(s, STORE_TYPE, w);
            }
        } catch (Exception e) {
            BuilderCore.LOG.warn("[Builder] Restock-Datei nicht gespeichert: {}", e.toString());
        }
    }
}
