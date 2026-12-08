package coconut.builder.store;

import coconut.Coconut;
import coconut.builder.BuilderCore;
import coconut.builder.build.Builder;
import coconut.builder.mine.MineSelection;
import coconut.builder.restock.RestockManager;
import coconut.builder.schematic.CaptureSelection;
import coconut.builder.schematic.Schematic;
import coconut.builder.schematic.SchematicFiles;
import coconut.builder.schematic.SchematicLoader;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;

import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Merkt sich alles, was man im Builder-Fenster markiert, ueber Sitzungen hinweg - pro Server
 * bzw. Einzelspielerwelt und Dimension (derselbe Schluessel wie bei den Nachschub-Kisten):
 * <ul>
 *   <li>die Ecken des Abbaubereichs und der Capture-Auswahl,</li>
 *   <li>die zuletzt platzierte Schematic (Datei, Ursprung, Drehung, Spiegelung),</li>
 *   <li>benannte Listen gespeicherter Abbaubereiche und Platzierungen.</li>
 * </ul>
 * Datei: {@code .minecraft/coconut/builder/orte.json}. Beim Betreten einer Welt (oder beim
 * Dimensionswechsel) wird der passende Stand geladen; Aenderungen werden beim naechsten Tick
 * gespeichert. Platzierungen aus Litematica merkt sich Litematica selbst - die bleiben aussen vor.
 */
public final class BuilderStore {
    private BuilderStore() {}

    /** Eine Ecke als {x, y, z}. */
    public static final class Area {
        public String name;
        public int[] a;
        public int[] b;

        Area() {}

        Area(String name, BlockPos a, BlockPos b) {
            this.name = name;
            this.a = arr(a);
            this.b = arr(b);
        }

        public BlockPos pos1() { return pos(a); }
        public BlockPos pos2() { return pos(b); }
    }

    public static final class Placement {
        public String name;
        public String file;
        public int[] origin;
        public String rotation;
        public String mirror;

        public BlockPos originPos() { return pos(origin); }

        boolean sameAs(Placement o) {
            return o != null && Objects.equals(file, o.file) && java.util.Arrays.equals(origin, o.origin)
                && Objects.equals(rotation, o.rotation) && Objects.equals(mirror, o.mirror);
        }
    }

    private static final class World {
        int[] mine1, mine2, capture1, capture2;
        Placement placement;
        List<Area> areas = new ArrayList<>();
        List<Placement> placements = new ArrayList<>();
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type STORE_TYPE = new TypeToken<Map<String, World>>() {}.getType();

    private static Map<String, World> store;
    private static String currentKey;
    /** Die Schematic, die aus einer Datei geladen wurde, und deren Dateiname. */
    private static Schematic fileSource;
    private static String fileName;
    private static String lastSnapshot = "";
    private static boolean dirty;

    // ------------------------------------------------------------------ Tick

    /** Jeden Client-Tick: Weltwechsel erkennen (laden) und Aenderungen festhalten (speichern). */
    public static void tick() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            if (currentKey != null) flush();
            currentKey = null;
            return;
        }
        String key = RestockManager.worldKey();
        if (!key.equals(currentKey)) {
            if (currentKey != null) flush();
            currentKey = key;
            restore();
            lastSnapshot = snapshot();
            return;
        }
        String snap = snapshot();
        if (!snap.equals(lastSnapshot)) {
            lastSnapshot = snap;
            capture();
            dirty = true;
        }
        if (dirty && mc.world.getTime() % 20 == 0) flush();
    }

    /** Dateiname der geladenen Schematic, solange sie im Builder steckt - sonst null. */
    public static String currentFile() {
        return fileSource != null && Builder.INSTANCE.schematic() == fileSource ? fileName : null;
    }

    /** Nach dem Laden einer Datei: diese Schematic ist speicherbar. */
    public static void noteFile(String name, Schematic s) {
        fileName = name;
        fileSource = s;
    }

    // ------------------------------------------------------------------ Laden in den Builder

    private static void restore() {
        World w = world();
        setOrClear(w.mine1, w.mine2, true);
        setOrClear(w.capture1, w.capture2, false);
        Builder b = Builder.INSTANCE;
        if (b.isRunning()) return; // laufender Bau/Abbau bleibt, wie er ist
        if (w.placement != null) {
            String err = apply(w.placement);
            if (err != null) BuilderCore.LOG.info("[Builder] Gespeicherte Platzierung nicht geladen: {}", err);
        } else if (b.schematic() != null) {
            // Platzierung aus einer anderen Welt/Dimension nicht mitnehmen
            b.setSchematic(null);
            fileSource = null;
            fileName = null;
        }
    }

    private static void setOrClear(int[] a, int[] c, boolean mine) {
        if (mine) {
            MineSelection.clear();
            if (a != null) MineSelection.setPos1(pos(a));
            if (c != null) MineSelection.setPos2(pos(c));
        } else {
            CaptureSelection.clear();
            if (a != null) CaptureSelection.setPos1(pos(a));
            if (c != null) CaptureSelection.setPos2(pos(c));
        }
    }

    /** Platzierung in den Builder laden. Liefert eine Fehlermeldung oder null. */
    public static String apply(Placement p) {
        Path file = SchematicFiles.resolve(p.file);
        if (file == null) return "Datei fehlt: " + p.file;
        try {
            Schematic s = SchematicLoader.load(file);
            Builder b = Builder.INSTANCE;
            if (b.isRunning()) b.stop();
            b.setSchematic(s);
            noteFile(p.file, s);
            if (p.origin != null) b.setOrigin(pos(p.origin));
            BlockRotation rot = enumOr(BlockRotation.class, p.rotation, BlockRotation.NONE);
            if (rot != BlockRotation.NONE) b.rotate(rot);
            BlockMirror mir = enumOr(BlockMirror.class, p.mirror, BlockMirror.NONE);
            if (mir != BlockMirror.NONE) b.setMirror(mir);
            lastSnapshot = snapshot();
            capture();
            dirty = true;
            return null;
        } catch (Exception e) {
            return "Konnte nicht geladen werden: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ Festhalten

    private static String snapshot() {
        Placement p = currentPlacement();
        Builder b = Builder.INSTANCE;
        String pl = b.isMining() ? "mining" : p == null ? "-" : p.file + "|" + java.util.Arrays.toString(p.origin) + "|" + p.rotation + "|" + p.mirror;
        return str(MineSelection.pos1()) + str(MineSelection.pos2()) + str(CaptureSelection.pos1())
            + str(CaptureSelection.pos2()) + pl;
    }

    private static void capture() {
        World w = world();
        w.mine1 = arr(MineSelection.pos1());
        w.mine2 = arr(MineSelection.pos2());
        w.capture1 = arr(CaptureSelection.pos1());
        w.capture2 = arr(CaptureSelection.pos2());
        // Waehrend des Abbaus steht im Builder die Abbau-"Schematic" - die Platzierung bleibt, wie sie war
        if (!Builder.INSTANCE.isMining()) w.placement = currentPlacement();
    }

    /** Die aktuelle Platzierung, wenn sie aus einer Datei kommt und platziert ist - sonst null. */
    private static Placement currentPlacement() {
        Builder b = Builder.INSTANCE;
        if (fileSource == null || b.schematic() != fileSource || b.origin() == null || b.worldAnchored()) return null;
        Placement p = new Placement();
        p.file = fileName;
        p.origin = arr(b.origin());
        p.rotation = b.rotation().name();
        p.mirror = b.mirror().name();
        p.name = fileName + " bei " + b.origin().toShortString();
        return p;
    }

    // ------------------------------------------------------------------ Benannte Listen

    public static List<Area> areas() {
        return currentKey == null ? List.of() : world().areas;
    }

    public static List<Placement> placements() {
        return currentKey == null ? List.of() : world().placements;
    }

    /** Aktuellen Abbaubereich in die Liste. Liefert eine Meldung. */
    public static String saveArea() {
        if (currentKey == null) return "Nicht in einer Welt";
        int[] s = MineSelection.size();
        if (s == null) return "Erst beide Ecken setzen";
        BlockPos a = MineSelection.pos1(), c = MineSelection.pos2();
        List<Area> list = world().areas;
        for (Area x : list) {
            if (a.equals(x.pos1()) && c.equals(x.pos2())) return "Diesen Bereich gibt es schon: " + x.name;
        }
        BlockPos min = new BlockPos(Math.min(a.getX(), c.getX()), Math.min(a.getY(), c.getY()), Math.min(a.getZ(), c.getZ()));
        String name = s[0] + "×" + s[1] + "×" + s[2] + " bei " + min.toShortString();
        list.add(new Area(name, a, c));
        dirty = true;
        flush();
        return "Bereich gespeichert: " + name;
    }

    public static String loadArea(Area x) {
        MineSelection.clear();
        MineSelection.setPos1(x.pos1());
        MineSelection.setPos2(x.pos2());
        return "Bereich geladen: " + x.name;
    }

    public static void deleteArea(Area x) {
        world().areas.remove(x);
        dirty = true;
        flush();
    }

    /** Aktuelle Platzierung in die Liste. Liefert eine Meldung. */
    public static String savePlacement() {
        if (currentKey == null) return "Nicht in einer Welt";
        Placement p = currentPlacement();
        if (p == null) return Builder.INSTANCE.worldAnchored() ? "Litematica-Platzierungen merkt sich Litematica selbst"
            : "Erst eine Schematic-Datei laden und platzieren";
        List<Placement> list = world().placements;
        for (Placement x : list) if (x.sameAs(p)) return "Diese Platzierung gibt es schon";
        list.add(p);
        dirty = true;
        flush();
        return "Platzierung gespeichert: " + p.name;
    }

    public static void deletePlacement(Placement p) {
        world().placements.remove(p);
        dirty = true;
        flush();
    }

    // ------------------------------------------------------------------ Datei

    private static World world() {
        return store().computeIfAbsent(currentKey == null ? "?" : currentKey, k -> new World());
    }

    private static Path file() {
        return Coconut.FOLDER.resolve("builder").resolve("orte.json");
    }

    private static Map<String, World> store() {
        if (store != null) return store;
        store = new LinkedHashMap<>();
        Path f = file();
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f)) {
                Map<String, World> loaded = GSON.fromJson(r, STORE_TYPE);
                if (loaded != null) store.putAll(loaded);
            } catch (Exception e) {
                BuilderCore.LOG.warn("[Builder] orte.json unlesbar: {}", e.toString());
            }
        }
        for (World w : store.values()) {
            if (w.areas == null) w.areas = new ArrayList<>();
            if (w.placements == null) w.placements = new ArrayList<>();
        }
        return store;
    }

    /** Sofort schreiben, wenn sich etwas geaendert hat (auch beim Verlassen der Welt). */
    public static void flush() {
        if (!dirty || store == null) return;
        dirty = false;
        try {
            Files.createDirectories(file().getParent());
            Path tmp = file().resolveSibling("orte.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp)) {
                GSON.toJson(store, STORE_TYPE, w);
            }
            Files.move(tmp, file(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            BuilderCore.LOG.warn("[Builder] orte.json nicht gespeichert: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ Helfer

    private static int[] arr(BlockPos p) {
        return p == null ? null : new int[] {p.getX(), p.getY(), p.getZ()};
    }

    private static BlockPos pos(int[] a) {
        return a == null || a.length != 3 ? null : new BlockPos(a[0], a[1], a[2]);
    }

    private static String str(BlockPos p) {
        return p == null ? "-;" : p.getX() + "," + p.getY() + "," + p.getZ() + ";";
    }

    private static <E extends Enum<E>> E enumOr(Class<E> type, String name, E fallback) {
        if (name == null) return fallback;
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
