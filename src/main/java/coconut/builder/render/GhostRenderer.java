package coconut.builder.render;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.DrawStyle;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.debug.gizmo.GizmoDrawing;
import net.minecraft.world.debug.gizmo.TextGizmo;
import net.minecraft.world.debug.gizmo.VisibilityConfigurable;
import coconut.builder.build.Builder;
import coconut.builder.build.ClearIndex;
import coconut.builder.build.WorldScanner;
import coconut.builder.config.BuilderConfig;
import coconut.builder.restock.RestockManager;
import coconut.builder.schematic.CaptureSelection;
import coconut.builder.schematic.Schematic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Zeigt die Schematic in der Welt: fehlende Bloecke (blau), falscher Block (rot),
 * richtiger Block mit falschem Zustand (orange), korrekt (gruen, optional) und
 * Mine-Out-Bloecke (violett). Dazu Build-Box, Ursprung, Capture-Bereich und die
 * markierten Restock-Kisten.
 *
 * <p>Gezeichnet wird ueber die Gizmo-API von 1.21.11 ({@link GizmoDrawing}): Boxen,
 * die waehrend der Extraktion eines Frames gesammelt werden, rendert Minecraft
 * im selben Frame mit. Der teure Teil - welcher Block hat welchen Status - wird
 * nur alle paar Ticks und nur im Umkreis neu berechnet.
 */
public final class GhostRenderer {
    private GhostRenderer() {}

    private enum Kind { MISSING, WRONG_BLOCK, WRONG_STATE, CORRECT, MINE_OUT }
    private record Ghost(BlockPos pos, Kind kind) {}

    private static final int REBUILD_INTERVAL = 5;   // Ticks
    private static final int CHECK_BUDGET = 80_000;   // Blockabfragen je Neuberechnung

    private static final int COLOR_MISSING = 0x3FA9FF;
    private static final int COLOR_WRONG_BLOCK = 0xFF3B3B;
    private static final int COLOR_WRONG_STATE = 0xFFB020;
    private static final int COLOR_MINE_OUT = 0xC060FF;
    private static final int COLOR_BUILD_BOX = 0xFFFFFF;
    private static final int COLOR_ORIGIN = 0xFFE040;
    private static final int COLOR_CAPTURE = 0x40E0FF;
    private static final int COLOR_RESTOCK = 0x55FF55;
    private static final int COLOR_MINE_AREA = 0xFF8C1A;

    // Fest eingestellt (frueher Einstellungen) - bewusst nicht in der GUI.
    private static final double OPACITY_MISSING = 0.14;
    private static final double OPACITY_WRONG_BLOCK = 0.20;
    private static final double OPACITY_WRONG_STATE = 0.18;
    private static final double OPACITY_MINE_OUT = 0.16;
    private static final float OUTLINE_WIDTH = 1.0f;
    private static final int MAX_GHOST_BOXES = 6000;
    private static final int RESTOCK_RENDER_DISTANCE = 64;

    private static List<Ghost> ghosts = List.of();
    private static Map<Long, List<BlockPos>> sections = Map.of();
    private static int sectionsVersion = -1;
    private static int tickCounter;

    // ------------------------------------------------------------------ Tick: Status berechnen

    public static void tick() {
        BuilderConfig cfg = BuilderConfig.get();
        MinecraftClient mc = MinecraftClient.getInstance();
        Builder b = Builder.INSTANCE;
        Schematic placed = b.placed();
        if (!cfg.showPreview || placed == null || mc.player == null || mc.world == null) {
            ghosts = List.of();
            return;
        }
        if (b.placementVersion() != sectionsVersion) {
            sections = buildSections(placed);
            sectionsVersion = b.placementVersion();
            tickCounter = 0; // sofort neu berechnen
        }
        if (tickCounter++ % REBUILD_INTERVAL != 0) return;
        ghosts = compute(cfg, mc.world, mc.player, placed, b.clearIndex());
    }

    private static Map<Long, List<BlockPos>> buildSections(Schematic placed) {
        Map<Long, List<BlockPos>> out = new HashMap<>();
        for (BlockPos p : placed.blocks().keySet()) {
            long key = ChunkSectionPos.asLong(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4);
            out.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
        }
        return out;
    }

    private static List<Ghost> compute(BuilderConfig cfg, ClientWorld world, ClientPlayerEntity player,
                                       Schematic placed, ClearIndex clear) {
        Vec3d eye = player.getEyePos();
        double range = Math.max(4, cfg.previewRange);
        double r2 = range * range;
        int rs = (int) Math.ceil(range / 16.0) + 1;
        int psx = player.getBlockX() >> 4, psy = player.getBlockY() >> 4, psz = player.getBlockZ() >> 4;

        // Sektionen im Umkreis, naechste zuerst (damit bei Budget-Ende das Nahe fehlt nie)
        List<long[]> near = new ArrayList<>();
        for (int sx = psx - rs; sx <= psx + rs; sx++) {
            for (int sy = psy - rs; sy <= psy + rs; sy++) {
                for (int sz = psz - rs; sz <= psz + rs; sz++) {
                    long key = ChunkSectionPos.asLong(sx, sy, sz);
                    if (!sections.containsKey(key)) continue;
                    long dx = sx - psx, dy = sy - psy, dz = sz - psz;
                    near.add(new long[] {key, dx * dx + dy * dy + dz * dz});
                }
            }
        }
        near.sort((a, c) -> Long.compare(a[1], c[1]));

        List<Ghost> out = new ArrayList<>();
        int checks = 0;
        int lowestOpen = Integer.MAX_VALUE;
        outer:
        for (long[] s : near) {
            for (BlockPos p : sections.get(s[0])) {
                if (eye.squaredDistanceTo(Vec3d.ofCenter(p)) > r2) continue;
                if (++checks > CHECK_BUDGET) break outer;
                Kind kind = status(world.getBlockState(p), placed.stateAt(p));
                if (kind != Kind.CORRECT) lowestOpen = Math.min(lowestOpen, p.getY());
                if (kind != Kind.CORRECT) out.add(new Ghost(p, kind));
            }
        }

        if (cfg.singleLayer && !Builder.INSTANCE.isMining() && placed != null && !placed.isEmpty()) {
            // Nur bestimmte Ebenen bauen: auch nur die zeigen.
            final int lo = placed.minY() + Math.max(1, cfg.layerNumber) - 1;
            final int hi = placed.minY() + Math.max(Math.max(1, cfg.layerNumber), cfg.layerTo) - 1;
            out.removeIf(g -> g.pos().getY() < lo || g.pos().getY() > hi);
        } else if (cfg.onlyCurrentLayer && lowestOpen != Integer.MAX_VALUE) {
            final int layer = lowestOpen;
            out.removeIf(g -> g.pos().getY() != layer);
        }
        // Beim Abbau eines ganzen Bereichs genuegt dessen Rahmen - tausende Kaestchen wuerden nur verdecken.
        if (clear != null && !Builder.INSTANCE.isMining()) {
            clear.forEachNear(eye, range, p -> out.add(new Ghost(p, Kind.MINE_OUT)));
        }
        if (out.size() > MAX_GHOST_BOXES) {
            out.sort((a, c) -> Double.compare(eye.squaredDistanceTo(Vec3d.ofCenter(a.pos())),
                eye.squaredDistanceTo(Vec3d.ofCenter(c.pos()))));
            return new ArrayList<>(out.subList(0, MAX_GHOST_BOXES));
        }
        return out;
    }

    private static Kind status(BlockState current, BlockState want) {
        if (WorldScanner.matchesFully(current, want)) return Kind.CORRECT;
        if (current.isAir() || current.isReplaceable()) return Kind.MISSING;
        if (current.getBlock() == want.getBlock()) return Kind.WRONG_STATE;
        return Kind.WRONG_BLOCK;
    }


    // ------------------------------------------------------------------ Frame: zeichnen

    /** Waehrend der Welt-Extraktion aufrufen (WorldRenderEvents.END_EXTRACTION). */
    public static void render() {
        BuilderConfig cfg = BuilderConfig.get();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;

        if (cfg.showPreview) {
            for (Ghost g : ghosts) drawGhost(cfg, g);
            drawPlacementFrame();
        }
        drawCapture();
        drawMineArea();
        drawRestock(mc.player.getEyePos());
    }

    private static void drawMineArea() {
        BlockPos a = coconut.builder.mine.MineSelection.pos1(), c = coconut.builder.mine.MineSelection.pos2();
        if (a != null) GizmoDrawing.box(new Box(a).expand(0.02), DrawStyle.stroked(argb(0.9, COLOR_MINE_AREA), 2f)).ignoreOcclusion();
        if (c != null) GizmoDrawing.box(new Box(c).expand(0.02), DrawStyle.stroked(argb(0.9, COLOR_MINE_AREA), 2f)).ignoreOcclusion();
        if (a == null || c == null) return;
        Box area = new Box(Math.min(a.getX(), c.getX()), Math.min(a.getY(), c.getY()), Math.min(a.getZ(), c.getZ()),
            Math.max(a.getX(), c.getX()) + 1, Math.max(a.getY(), c.getY()) + 1, Math.max(a.getZ(), c.getZ()) + 1);
        GizmoDrawing.box(area.expand(0.015), DrawStyle.filledAndStroked(argb(0.9, COLOR_MINE_AREA), 1.5f, argb(0.05, COLOR_MINE_AREA)));
    }

    private static void drawGhost(BuilderConfig cfg, Ghost g) {
        int rgb;
        double opacity;
        Box box;
        switch (g.kind()) {
            case MISSING -> { rgb = COLOR_MISSING; opacity = OPACITY_MISSING; box = new Box(g.pos()).contract(0.06); }
            case WRONG_BLOCK -> { rgb = COLOR_WRONG_BLOCK; opacity = OPACITY_WRONG_BLOCK; box = new Box(g.pos()).expand(0.004); }
            case WRONG_STATE -> { rgb = COLOR_WRONG_STATE; opacity = OPACITY_WRONG_STATE; box = new Box(g.pos()).expand(0.004); }
            default -> { rgb = COLOR_MINE_OUT; opacity = OPACITY_MINE_OUT; box = new Box(g.pos()).expand(0.004); }
        }
        int fill = argb(opacity, rgb);
        DrawStyle style = DrawStyle.filledAndStroked(argb(0.85, rgb), OUTLINE_WIDTH, fill);
        VisibilityConfigurable v = GizmoDrawing.box(box, style);
        if (g.kind() == Kind.MISSING && cfg.seeThroughWalls) v.ignoreOcclusion();
    }

    private static void drawPlacementFrame() {
        Builder b = Builder.INSTANCE;
        Schematic placed = b.placed();
        if (placed == null || placed.isEmpty()) return;
        {
            Box box = new Box(placed.minX(), placed.minY(), placed.minZ(),
                placed.maxX() + 1, placed.maxY() + 1, placed.maxZ() + 1).expand(0.01);
            GizmoDrawing.box(box, DrawStyle.stroked(argb(0.55, COLOR_BUILD_BOX), 1.5f));
        }
        if (b.origin() != null && !b.worldAnchored()) {
            Box marker = new Box(b.origin()).contract(0.3);
            GizmoDrawing.box(marker, DrawStyle.filledAndStroked(argb(0.95, COLOR_ORIGIN), 2f, argb(0.5, COLOR_ORIGIN)))
                .ignoreOcclusion();
        }
    }

    private static void drawCapture() {
        BlockPos a = CaptureSelection.pos1(), c = CaptureSelection.pos2();
        if (a != null) GizmoDrawing.box(new Box(a).expand(0.02), DrawStyle.stroked(argb(0.9, COLOR_CAPTURE), 2f)).ignoreOcclusion();
        if (c != null) GizmoDrawing.box(new Box(c).expand(0.02), DrawStyle.stroked(argb(0.9, COLOR_CAPTURE), 2f)).ignoreOcclusion();
        if (a == null || c == null) return;
        Box area = new Box(Math.min(a.getX(), c.getX()), Math.min(a.getY(), c.getY()), Math.min(a.getZ(), c.getZ()),
            Math.max(a.getX(), c.getX()) + 1, Math.max(a.getY(), c.getY()) + 1, Math.max(a.getZ(), c.getZ()) + 1);
        GizmoDrawing.box(area.expand(0.015), DrawStyle.filledAndStroked(argb(0.9, COLOR_CAPTURE), 1.5f, argb(0.06, COLOR_CAPTURE)));
    }

    private static void drawRestock(Vec3d eye) {
        double r2 = (double) RESTOCK_RENDER_DISTANCE * RESTOCK_RENDER_DISTANCE;
        for (BlockPos p : RestockManager.marks()) {
            if (eye.squaredDistanceTo(Vec3d.ofCenter(p)) > r2) continue;
            GizmoDrawing.box(new Box(p).expand(0.03), DrawStyle.stroked(argb(0.85, COLOR_RESTOCK), 2f)).ignoreOcclusion();
            GizmoDrawing.blockLabel("Restock", p, 0, argb(1.0, COLOR_RESTOCK), TextGizmo.Style.DEFAULT_SCALE);
            GizmoDrawing.blockLabel(summary(RestockManager.known(p)), p, -1, argb(1.0, 0xDDDDDD), TextGizmo.Style.DEFAULT_SCALE);
        }
    }

    private static String summary(Map<Item, Integer> known) {
        if (known == null) return "noch nicht geoeffnet";
        if (known.isEmpty()) return "leer";
        int total = 0;
        for (int n : known.values()) total += n;
        return known.size() + " Sorten, " + total + " Items";
    }

    private static int argb(double alpha, int rgb) {
        int a = (int) Math.round(Math.max(0, Math.min(1, alpha)) * 255);
        return (a << 24) | (rgb & 0xFFFFFF);
    }
}
