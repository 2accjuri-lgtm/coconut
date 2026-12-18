package coconut.modules.builder;

import coconut.builder.BuilderCore;
import coconut.builder.build.Builder;
import coconut.builder.build.MaterialManager;
import coconut.builder.litematica.LitematicaSource;
import coconut.builder.mine.MineSelection;
import coconut.builder.restock.RestockManager;
import coconut.builder.schematic.CaptureSelection;
import coconut.builder.schematic.Schematic;
import coconut.builder.schematic.SchematicFiles;
import coconut.builder.schematic.SchematicLoader;
import coconut.builder.schematic.SchematicWriter;
import coconut.builder.store.BuilderStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Was frueher die Knoepfe des Builder-Fensters taten - jetzt aufgerufen von den Knopf-Einstellungen
 * der Module {@link AutoBuilder} und {@link AreaMiner} in der Click-GUI. Meldungen gehen ueber
 * {@code say} in den Chat des jeweiligen Moduls.
 */
final class BuilderActions {
    private BuilderActions() {}

    private static final double LOOK_RANGE = 64.0;

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

    // ------------------------------------------------------------------ Schematic-Datei


    static String fileSummary() {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) return SchematicFiles.list().isEmpty() ? "keine Dateien" : "keine gewählt";
        if (b.worldAnchored() && !b.isMining()) return "aus Litematica";
        return b.schematic().name();
    }

    /** Naechste ({@code dir} = 1) bzw. vorige (-1) Datei aus dem Ordner "schematics" laden. */
    static void cycleFile(int dir, Consumer<String> say) {
        if (Builder.INSTANCE.isRunning()) { say.accept("Erst stoppen, dann eine andere Schematic wählen"); return; }
        List<String> files = SchematicFiles.list();
        if (files.isEmpty()) {
            say.accept("Keine .litematic-Dateien im Ordner „schematics“ – mit „Ordner öffnen“ hinlegen");
            return;
        }
        String currentFile = BuilderStore.currentFile();
        int i = currentFile == null ? -1 : files.indexOf(currentFile);
        int next = i < 0 ? (dir > 0 ? 0 : files.size() - 1) : Math.floorMod(i + dir, files.size());
        load(files.get(next), say);
    }

    private static void load(String name, Consumer<String> say) {
        Path file = SchematicFiles.resolve(name);
        if (file == null) { say.accept("Datei nicht gefunden: " + name); return; }
        try {
            Schematic s = SchematicLoader.load(file);
            Builder.INSTANCE.setSchematic(s);
            BuilderStore.noteFile(name, s);
            say.accept(s.name() + " geladen (" + s.size() + " Blöcke) – jetzt platzieren");
        } catch (Exception e) {
            say.accept("Konnte nicht geladen werden: " + e.getMessage());
        }
    }

    static void fromLitematica(Consumer<String> say) {
        if (Builder.INSTANCE.isRunning()) { say.accept("Erst stoppen"); return; }
        if (!LitematicaSource.available()) { say.accept("Litematica ist nicht installiert"); return; }
        Schematic s = LitematicaSource.snapshot();
        if (s == null) { say.accept("In Litematica ist nichts platziert"); return; }
        Builder.INSTANCE.setWorldSchematic(s);
        say.accept("Von Litematica übernommen (" + s.size() + " Blöcke)");
    }

    static void openFolder(Consumer<String> say) {
        try {
            SchematicFiles.openFolder();
        } catch (Exception e) {
            say.accept("Ordner lässt sich nicht öffnen: " + SchematicFiles.dir());
        }
    }

    // ------------------------------------------------------------------ Platzieren

    static String originSummary() {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) return "–";
        if (b.worldAnchored()) return "aus Litematica";
        return b.origin() == null ? "nicht platziert" : b.origin().toShortString();
    }

    /** {@code look}: am angeschauten Block (davor), sonst da, wo du stehst. */
    static void place(boolean look, Consumer<String> say) {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) { say.accept("Erst eine Schematic wählen"); return; }
        if (b.isRunning()) { say.accept("Erst stoppen"); return; }
        if (mc().player == null) return;
        BlockPos pos;
        if (look) {
            BlockHitResult hit = lookedAt();
            if (hit == null) { say.accept("Du schaust auf keinen Block"); return; }
            pos = hit.getBlockPos().relative(hit.getDirection());
        } else {
            pos = mc().player.blockPosition();
        }
        String err = b.setOrigin(pos);
        say.accept(err != null ? err : "Platziert bei " + pos.toShortString());
    }

    static String axisSummary(int axis) {
        BlockPos o = Builder.INSTANCE.origin();
        if (o == null || Builder.INSTANCE.schematic() == null) return "–";
        return String.valueOf(axis == 0 ? o.getX() : axis == 1 ? o.getY() : o.getZ());
    }

    static void nudge(int axis, int amount, Consumer<String> say) {
        Builder b = Builder.INSTANCE;
        if (b.isRunning()) { say.accept("Erst stoppen"); return; }
        String err = b.nudge(axis == 0 ? amount : 0, axis == 1 ? amount : 0, axis == 2 ? amount : 0);
        if (err != null) say.accept(err);
    }

    static String rotationSummary() {
        return Builder.INSTANCE.schematic() == null ? "–" : Builder.rotationName(Builder.INSTANCE.rotation()) + "°";
    }

    static void rotate(boolean clockwise, Consumer<String> say) {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) { say.accept("Erst eine Schematic wählen"); return; }
        if (b.isRunning()) { say.accept("Erst stoppen"); return; }
        String err = b.rotate(clockwise ? Rotation.CLOCKWISE_90 : Rotation.COUNTERCLOCKWISE_90);
        if (err != null) say.accept(err);
    }

    static String mirrorSummary() {
        if (Builder.INSTANCE.schematic() == null) return "–";
        return switch (Builder.INSTANCE.mirror()) {
            case NONE -> "keine";
            case LEFT_RIGHT -> "links/rechts";
            case FRONT_BACK -> "vorne/hinten";
        };
    }

    static void mirror(int dir, Consumer<String> say) {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) { say.accept("Erst eine Schematic wählen"); return; }
        if (b.isRunning()) { say.accept("Erst stoppen"); return; }
        Mirror[] order = {Mirror.NONE, Mirror.LEFT_RIGHT, Mirror.FRONT_BACK};
        int i = 0;
        for (int k = 0; k < order.length; k++) if (order[k] == b.mirror()) i = k;
        String err = b.setMirror(order[Math.floorMod(i + dir, order.length)]);
        if (err != null) say.accept(err);
    }

    // ------------------------------------------------------------------ Material

    private static String materialCache = "–";
    private static long materialAt;

    /** Hoechstens einmal pro Sekunde neu rechnen - bei grossen Schematics teuer, die GUI fragt jeden Frame. */
    static String materialSummary() {
        long now = System.currentTimeMillis();
        if (now - materialAt < 1000) return materialCache;
        materialAt = now;
        materialCache = computeMaterialSummary();
        return materialCache;
    }

    private static String computeMaterialSummary() {
        Builder b = Builder.INSTANCE;
        Schematic target = b.placed() != null ? b.placed() : b.schematic();
        if (target == null || mc().player == null) return "–";
        int missing = 0;
        Map<Item, Integer> have = have();
        for (var e : need(target).entrySet()) missing += Math.max(0, e.getValue() - have.getOrDefault(e.getKey(), 0));
        return missing == 0 ? "alles da" : missing + " fehlen";
    }

    /** Fehlendes Material in den Chat (die 12 groessten Luecken). */
    static void listMaterial(Consumer<String> say) {
        Builder b = Builder.INSTANCE;
        Schematic target = b.placed() != null ? b.placed() : b.schematic();
        if (target == null || mc().player == null) { say.accept("Erst eine Schematic wählen"); return; }
        Map<Item, Integer> have = have();
        List<String> rows = new ArrayList<>();
        List<Map.Entry<Item, Integer>> need = new ArrayList<>(need(target).entrySet());
        need.sort((x, y) -> Integer.compare(y.getValue() - have.getOrDefault(y.getKey(), 0), x.getValue() - have.getOrDefault(x.getKey(), 0)));
        for (var e : need) {
            int miss = e.getValue() - have.getOrDefault(e.getKey(), 0);
            if (miss <= 0) continue;
            if (rows.size() == 12) { rows.add("…"); break; }
            rows.add(miss + "× " + net.minecraft.network.chat.Component.translatable(e.getKey().getDescriptionId()).getString());
        }
        say.accept(rows.isEmpty() ? "Du hast alles, was noch gebraucht wird" : "Es fehlen: " + String.join(", ", rows));
    }

    private static Map<Item, Integer> need(Schematic target) {
        return MaterialManager.remaining(target, Builder.INSTANCE.placed() != null ? mc().level : null);
    }

    private static Map<Item, Integer> have() {
        return MaterialManager.available(mc().player);
    }

    // ------------------------------------------------------------------ Gespeicherte Platzierungen

    static String placementSummary() {
        List<BuilderStore.Placement> list = BuilderStore.placements();
        if (list.isEmpty()) return "keine";
        BuilderStore.Placement cur = currentPlacement(list);
        return cur != null ? cur.name : list.size() + " gespeichert";
    }

    private static BuilderStore.Placement currentPlacement(List<BuilderStore.Placement> list) {
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null || b.worldAnchored() || b.origin() == null) return null;
        for (BuilderStore.Placement p : list) {
            if (b.origin().equals(p.originPos()) && p.file != null && p.file.equals(BuilderStore.currentFile())) return p;
        }
        return null;
    }

    static void cyclePlacement(int dir, Consumer<String> say) {
        if (Builder.INSTANCE.isRunning()) { say.accept("Erst stoppen"); return; }
        List<BuilderStore.Placement> list = BuilderStore.placements();
        if (list.isEmpty()) { say.accept("Noch keine gespeichert – erst platzieren, dann „Platzierung speichern“"); return; }
        int i = list.indexOf(currentPlacement(list));
        BuilderStore.Placement p = list.get(i < 0 ? (dir > 0 ? 0 : list.size() - 1) : Math.floorMod(i + dir, list.size()));
        String err = BuilderStore.apply(p);
        say.accept(err == null ? "Geladen: " + p.name : err);
    }

    static void deletePlacement(Consumer<String> say) {
        BuilderStore.Placement cur = currentPlacement(BuilderStore.placements());
        if (cur == null) { say.accept("Erst eine gespeicherte Platzierung auswählen"); return; }
        BuilderStore.deletePlacement(cur);
        say.accept("Gelöscht: " + cur.name);
    }

    // ------------------------------------------------------------------ Ecken (Abbau und Speichern)

    static String cornerSummary(BlockPos p) {
        return p == null ? "nicht gesetzt" : p.toShortString();
    }

    /** {@code look}: angeschauter Block. Sonst: {@code ground} = Block unter den Fuessen, sonst Fussposition. */
    static void setCorner(Consumer<BlockPos> set, boolean look, boolean ground, Consumer<String> say) {
        if (mc().player == null) return;
        BlockPos p;
        if (look) {
            BlockHitResult hit = lookedAt();
            if (hit == null) { say.accept("Du schaust auf keinen Block"); return; }
            p = hit.getBlockPos();
        } else {
            p = ground ? mc().player.blockPosition().below() : mc().player.blockPosition();
        }
        set.accept(p);
        say.accept("Ecke gesetzt: " + p.toShortString());
    }

    static String sizeSummary(int[] s) {
        return s == null ? "–" : s[0] + "×" + s[1] + "×" + s[2] + " (" + ((long) s[0] * s[1] * s[2]) + ")";
    }

    // ------------------------------------------------------------------ Gespeicherte Bereiche

    static String areaSummary() {
        List<BuilderStore.Area> list = BuilderStore.areas();
        if (list.isEmpty()) return "keine";
        BuilderStore.Area cur = currentArea(list);
        return cur != null ? cur.name : list.size() + " gespeichert";
    }

    private static BuilderStore.Area currentArea(List<BuilderStore.Area> list) {
        for (BuilderStore.Area a : list) {
            if (a.pos1().equals(MineSelection.pos1()) && a.pos2().equals(MineSelection.pos2())) return a;
        }
        return null;
    }

    static void cycleArea(int dir, Consumer<String> say) {
        if (Builder.INSTANCE.isRunning() && Builder.INSTANCE.isMining()) { say.accept("Erst stoppen"); return; }
        List<BuilderStore.Area> list = BuilderStore.areas();
        if (list.isEmpty()) { say.accept("Noch keine gespeichert – Ecken setzen, dann „Bereich speichern“"); return; }
        int i = list.indexOf(currentArea(list));
        say.accept(BuilderStore.loadArea(list.get(i < 0 ? (dir > 0 ? 0 : list.size() - 1) : Math.floorMod(i + dir, list.size()))));
    }

    static void deleteArea(Consumer<String> say) {
        BuilderStore.Area cur = currentArea(BuilderStore.areas());
        if (cur == null) { say.accept("Erst einen gespeicherten Bereich auswählen"); return; }
        BuilderStore.deleteArea(cur);
        say.accept("Gelöscht: " + cur.name);
    }

    // ------------------------------------------------------------------ Kisten

    static String chestSummary() {
        int n = RestockManager.marks().size();
        return n == 0 ? "keine markiert" : n + (n == 1 ? " Kiste" : " Kisten");
    }

    static void listChests(Consumer<String> say) {
        var marks = RestockManager.marks();
        if (marks.isEmpty()) { say.accept("Noch keine Kiste markiert – Kiste anschauen und die Kisten-Taste drücken"); return; }
        List<String> rows = new ArrayList<>();
        for (BlockPos p : marks) rows.add(p.toShortString());
        say.accept("Markierte Kisten: " + String.join("  ·  ", rows));
    }

    static void clearChests(Consumer<String> say) {
        RestockManager.clear();
        say.accept("Alle Kisten-Markierungen entfernt");
    }

    // ------------------------------------------------------------------ Als Schematic speichern

    static void capture(String rawName, Consumer<String> say) {
        Minecraft mc = mc();
        if (mc.level == null) return;
        if (!CaptureSelection.complete()) { say.accept("Erst beide Ecken setzen"); return; }
        String name = SchematicFiles.safeName(rawName);
        if (name.isEmpty()) { say.accept("Erst einen Dateinamen eintragen"); return; }
        BlockPos a = CaptureSelection.pos1(), b = CaptureSelection.pos2();
        if (!mc.level.isLoaded(a) || !mc.level.isLoaded(b)) { say.accept("Eine Ecke ist zu weit weg – geh näher ran"); return; }
        try {
            SchematicWriter.Result r = SchematicWriter.write(SchematicFiles.target(name), name,
                mc.getUser().getName(), mc.level, a, b);
            say.accept(r.blocks() == 0
                ? "Achtung: im Bereich ist nichts – Ecken prüfen (gespeichert als " + name + ")"
                : "Gespeichert: " + name + " – " + r.blocks() + " Blöcke, " + r.kinds() + " Sorten");
            BuilderCore.LOG.info("[Builder] Gespeichert: {} - {}x{}x{}, {} Bloecke, Ecken {} / {}",
                name, r.sizeX(), r.sizeY(), r.sizeZ(), r.blocks(), a.toShortString(), b.toShortString());
        } catch (Exception e) {
            say.accept("Speichern fehlgeschlagen: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ Helfer

    private static BlockHitResult lookedAt() {
        if (mc().player == null) return null;
        HitResult hit = mc().player.pick(LOOK_RANGE, 1f, false);
        return hit instanceof BlockHitResult bhr && hit.getType() == HitResult.Type.BLOCK ? bhr : null;
    }
}
