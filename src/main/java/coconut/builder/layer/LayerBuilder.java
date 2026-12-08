package coconut.builder.layer;

import coconut.builder.BuilderCore;
import coconut.builder.build.Aim;
import coconut.builder.build.BuildStatus;
import coconut.builder.build.Eta;
import coconut.builder.build.MaterialManager;
import coconut.builder.build.PlacePlan;
import coconut.builder.build.PlacementEngine;
import coconut.builder.build.PlacementSolver;
import coconut.builder.build.Sight;
import coconut.builder.build.SpecialBlocks;
import coconut.builder.build.TargetBlock;
import coconut.builder.build.WorldScanner;
import coconut.builder.config.BuilderConfig;
import coconut.builder.path.LocalPather;
import coconut.builder.restock.RestockManager;
import coconut.builder.restock.RestockTrip;
import coconut.builder.schematic.Schematic;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Der Auto Builder: baut Ebene fuer Ebene von unten, in jeder Ebene Flaeche fuer Flaeche (siehe {@link LayerPlan}).
 *
 * <p>Ablauf je Tick: Nachschub-Tour, Hochbauen oder Laufen haben Vorrang. Sonst wird an einem Feld der aktuellen
 * Flaeche gearbeitet (setzen, falschen Block abbauen, nachstellen). Von hier aus nichts machbar: zum naechsten offenen
 * Feld der Flaeche laufen, ist es zu hoch, eine Saeule bauen. Ist die Flaeche fertig, kommt die naechstgelegene der
 * Ebene dran; ist die Ebene fertig, die naechste - oder Schluss, wenn nur eine Ebene gebaut werden soll.
 *
 * <p>Material: fehlt ein Item und es gibt Nachschub (markierte Kisten), holt er es. Sonst verteilt {@link Budget} den
 * Vorrat auf die groessten Flaechen; der Rest wird ausgelassen und am Ende gemeldet.
 */
public final class LayerBuilder {
    enum Job { NONE, PLACE, POST, ADJUST, BREAK, WAIT, ORPHAN }

    private static final int PLACE_INTERVAL = 4;
    private static final int VERIFY_PER_TICK = 400;
    private static final int SOLVE_CHECKS = 24;
    private static final int MAX_FAILS = 3;
    private static final int MAX_CLICKS = 4;
    private static final int TARGET_TIMEOUT = 240;
    private static final int COOLDOWN = 100;
    private static final int BUDGET_EVERY = 40;
    private static final int RESTOCK_DIST = 512;
    private static final int RESTOCK_COOLDOWN = 400;
    private static final int MAX_WALKS = 3;

    private LayerPlan plan;
    private final Budget budget = new Budget();
    private final LocalPather walker = new LocalPather();
    private final RestockTrip restock = new RestockTrip();
    private final Climb climb = new Climb();
    private final Eta eta = new Eta();

    private boolean running;
    private boolean finishing;
    /** Fehlschlaege beim Hinlaufen seit dem letzten gesetzten Block (steckt er oben auf einer Saeule fest?). */
    private int strandFails;
    private String info = "Bereit";
    private long ticks;
    /** Aktuelle Ebene (Y), MIN_VALUE = noch keine. */
    private int layerY = Integer.MIN_VALUE;
    /** Nur diese Ebenen bauen (Y von/bis), null = alle. */
    private Integer onlyY;
    private int toY;
    /** Unterste Ebene der ganzen Schematic (fuer die Ebenen-Nummern). */
    private int baseY;
    private LayerPlan.Region region;

    private BlockPos target;
    private Job job = Job.NONE;
    private PlacePlan placePlan;
    private long targetSince;
    private int clicks, invalid, poseWait;
    private long lastClick = -100;
    private BlockPos walkGoal;

    private final Map<BlockPos, Integer> fails = new HashMap<>();
    private final Map<BlockPos, Long> cooldown = new HashMap<>();
    private final Map<BlockPos, Integer> walks = new HashMap<>();
    /** Saeulen je Feld - nach zweien ohne Erfolg wird das Feld nicht mehr ueber eine Saeule versucht. */
    private final Map<BlockPos, Integer> climbs = new HashMap<>();
    /** Felder, fuer die er schon einmal vom Bau heruntergestiegen ist. */
    private final Set<BlockPos> descents = new HashSet<>();
    private final Set<BlockPos> tidiedFor = new HashSet<>();
    /** Abschluss: 0 = Hilfsbloecke von oben abbauen, 1 = herunter, 2 = Rest abbauen, 3 = fertig. */
    private int finishStage;
    /** Hoechste Ebene, die schon dran war - beim Schritt darueber werden alte Hilfsbloecke abgebaut. */
    private int topLayerY;
    /** Ausgelassene Felder und warum. */
    private final Map<BlockPos, String> skipped = new LinkedHashMap<>();
    /** Items, fuer die es keinen Nachschub gibt (Kisten leer oder keine erreichbar). */
    private final Set<Item> exhausted = new HashSet<>();
    private long restockCooldownUntil;
    private int retryPass;

    private List<BlockPos> verifyList = List.of();
    private int verifyCursor;
    private int total, done;

    // ------------------------------------------------------------------ Steuerung

    /** Bau starten. {@code placed}: Schematic in Weltkoordinaten (schon auf den eigenen Team-Streifen begrenzt). */
    public String start(Schematic placed, int baseY, ClientWorld world, ClientPlayerEntity player) {
        stop();
        if (placed == null || placed.isEmpty()) return "Nichts zu bauen";
        plan = new LayerPlan(placed);
        this.baseY = baseY;
        BuilderConfig cfg = BuilderConfig.get();
        onlyY = null;
        if (cfg.singleLayer) {
            // Ebene 1 = unterste Ebene der ganzen Schematic (im Team hat jeder nur einen Streifen davon).
            int from = Math.max(1, cfg.layerNumber);
            int to = Math.max(from, cfg.layerTo);
            onlyY = baseY + from - 1;
            toY = baseY + to - 1;
            if (onlyY > plan.maxY()) return "Die Schematic hat nur " + (plan.maxY() - baseY + 1) + " Ebenen";
        }
        fails.clear(); cooldown.clear(); walks.clear(); climbs.clear(); descents.clear(); tidiedFor.clear(); skipped.clear(); exhausted.clear();
        climb.forgetHelpers();
        budget.clear();
        retryPass = 0;
        layerY = Integer.MIN_VALUE;
        topLayerY = Integer.MIN_VALUE;
        region = null;
        restockCooldownUntil = 0;
        eta.reset();
        // Startzustand: was schon richtig steht, ist erledigt.
        List<BlockPos> scope = new ArrayList<>();
        total = 0;
        done = 0;
        for (Map.Entry<Integer, List<LayerPlan.Region>> e : plan.layers().entrySet()) {
            if (!inRange(e.getKey())) continue;
            for (LayerPlan.Region r : e.getValue()) {
                for (BlockPos p : r.cells) {
                    scope.add(p);
                    total++;
                    if (world.isPosLoaded(p) && status(world, p) == BuildStatus.CORRECT) done++;
                    else r.open.add(p);
                }
            }
        }
        verifyList = scope;
        verifyCursor = 0;
        running = true;
        finishing = false;
        info = onlyY == null ? "Baut Ebene für Ebene" : "Baut nur " + rangeText();
        BuilderCore.LOG.info("[LayerBuilder] Start: {} Felder, {} schon fertig, {} Ebenen, nur Ebene: {}",
            total, done, plan.layers().size(), onlyY == null ? "-" : layerNo(onlyY));
        recomputeBudget(player);
        return null;
    }

    public void stop() {
        if (running) BuilderCore.LOG.info("[LayerBuilder] Gestoppt ({} / {})", done, total);
        running = false;
        walker.stop();
        restock.stop();
        climb.stop();
        clearTarget();
        Aim.clear();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
        if (info.isEmpty() || !info.startsWith("Fertig")) info = "Gestoppt";
    }

    public boolean isRunning() { return running; }
    public String info() { return info; }
    public Eta eta() { return eta; }
    public boolean restocking() { return restock.isActive(); }
    public int[] progress() { return new int[] {done, total}; }

    /** Fuer die Anzeige: "Ebene 3 / 12 · Stein". */
    public String describe() {
        if (plan == null || layerY == Integer.MIN_VALUE) return "";
        String s = "Ebene " + layerNo(layerY) + " / " + (plan.maxY() - baseY + 1);
        if (onlyY != null) s = "Ebene " + layerNo(layerY) + " (" + rangeText() + ")";
        if (region != null) s += " · " + region.label() + " (" + region.open.size() + " offen)";
        return s;
    }

    // ------------------------------------------------------------------ Tick

    public void tick() {
        if (!running) { eta.pause(); return; }
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity player = mc.player;
        ClientWorld world = mc.world;
        if (player == null || world == null) { eta.pause(); return; }
        ticks++;
        eta.update(done, total);
        double reach = PlacementSolver.reach(player);

        if (restock.isActive()) {
            restock.tick(world, player, reach);
            info = restock.info();
            if (!restock.isActive()) restockDone(player);
            return;
        }
        verify(world);
        if (climb.active()) {
            boolean more = climb.tick(world, player, walker, reach, ticks);
            info = climb.info();
            if (!more) BuilderCore.LOG.info("[LayerBuilder] Klettern/Abbau beendet: {}", info);
            if (!more && finishing) advanceFinish(world, player);
            return;
        }
        if (finishing) { advanceFinish(world, player); return; }
        if (walker.isActive()) {
            if ((ticks & 1) == 0 && walkGoal != null && player.isOnGround() && doableNow(world, player, walkGoal)) {
                walker.stop();
            } else {
                walker.step(player);
                fallGuard(player);
                return;
            }
        }
        if (ticks % BUDGET_EVERY == 0) recomputeBudget(player);
        if (!chooseLayer()) { startFinish(world); return; }
        if (layerY > topLayerY) {
            boolean first = topLayerY == Integer.MIN_VALUE;
            topLayerY = layerY;
            // Neue, hoehere Ebene: Hilfsbloecke darunter jetzt abbauen, solange sie noch zu erreichen sind.
            if (!first && climb.startTidy(world, player, layerY - 1)) {
                clearTarget();
                BuilderCore.LOG.info("[LayerBuilder] Ebene {}: baut alte Hilfsblöcke ab ({})", layerNo(layerY), climb.info());
                return;
            }
        }
        if (target != null && (!isOpen(target) || ticks - targetSince > TARGET_TIMEOUT)) {
            if (isOpen(target)) fail(target, "kam nicht zustande");
            clearTarget();
        }
        if (target == null && climb.startLeavePillar(world, player)) {
            BuilderCore.LOG.info("[LayerBuilder] Von der Säule herunter – baut sie ab, bevor sie zugebaut wird");
            return;
        }
        if (target == null && !pick(world, player, reach)) { fallGuard(player); return; }
        work(world, player, reach);
    }

    /** Laeuft er auf eine Kante zu, hinter der es tiefer als eine Stufe geht: ducken (nicht beim gewollten Abstieg). */
    private void fallGuard(ClientPlayerEntity player) {
        if (!walker.isActive() || !player.isOnGround() || player.isTouchingWater()) return;
        BlockPos next = walker.nextNode();
        boolean descending = next != null && next.getY() < player.getBlockPos().getY();
        if (!descending && LocalPather.wouldFall(player, next)) MinecraftClient.getInstance().options.sneakKey.setPressed(true);
    }

    // ------------------------------------------------------------------ Ebene und Flaeche

    /** Aktuelle Ebene bestimmen. false = nichts mehr zu tun. */
    private boolean chooseLayer() {
        Integer lowest = null, ahead = null;
        for (int y : plan.layers().keySet()) {
            if (!inRange(y) || !hasWork(y)) continue;
            if (lowest == null) { lowest = y; if (hasReadyWork(y)) break; continue; }
            // Unterste Ebene hat nur zurueckgestellte Felder: solange die naechste vorziehen (hoechstens eine).
            if (hasReadyWork(y)) ahead = y;
            break;
        }
        if (lowest == null) return false;
        int y = ahead != null ? ahead : lowest;
        if (y != layerY) {
            if (layerY != Integer.MIN_VALUE) BuilderCore.LOG.info("[LayerBuilder] Ebene {} -> {}{}", layerNo(layerY), layerNo(y),
                ahead != null ? " (vorgezogen, Ebene " + layerNo(lowest) + " wartet)" : "");
            layerY = y;
            region = null;
        }
        return true;
    }

    /** Hat die Ebene Felder, die jetzt drankommen koennen (nicht nur zurueckgestellte)? */
    private boolean hasReadyWork(int y) {
        for (LayerPlan.Region r : plan.regions(y)) if (!r.open.isEmpty() && !budget.starved(r) && hasReady(r)) return true;
        return false;
    }

    private boolean hasWork(int y) {
        for (LayerPlan.Region r : plan.regions(y)) if (!r.open.isEmpty() && !budget.starved(r)) return true;
        return false;
    }

    /** Naechstgelegene Flaeche der Ebene mit Arbeit; ohne Auflage nur, wenn es keine andere gibt. */
    private LayerPlan.Region nextRegion(ClientWorld world, ClientPlayerEntity player) {
        LayerPlan.Region best = null;
        double bestD = Double.MAX_VALUE;
        for (LayerPlan.Region r : plan.regions(layerY)) {
            if (r.open.isEmpty() || budget.starved(r) || !hasReady(r)) continue;
            double d = r.distSq(player.getX(), player.getZ());
            if (!supported(world, r)) d += 1e9;
            if (d < bestD) { bestD = d; best = r; }
        }
        return best;
    }

    private boolean hasReady(LayerPlan.Region r) {
        for (BlockPos p : r.open) if (!cooling(p)) return true;
        return false;
    }

    private boolean supported(ClientWorld world, LayerPlan.Region r) {
        int n = 0;
        for (BlockPos p : r.open) {
            if (hasSupport(world, p)) return true;
            if (++n >= 64) break;
        }
        return false;
    }

    // ------------------------------------------------------------------ Auswahl

    /** Naechstes Feld waehlen oder hinlaufen. true = {@link #target} steht. */
    private boolean pick(ClientWorld world, ClientPlayerEntity player, double reach) {
        boolean semi = semi();
        if (region == null || region.y != layerY || region.open.isEmpty() || budget.starved(region) || !hasReady(region)) {
            region = nextRegion(world, player);
            if (region == null) {
                info = "Ebene " + layerNo(layerY) + ": wartet auf Felder, die gerade nicht gehen";
                // Wartet er oben auf einer Saeule, kommt er von dort meist nirgends hin: erst herunter.
                if (climb.onHelper(world, player) && climb.startDescend(world, player)) {
                    BuilderCore.LOG.info("[LayerBuilder] Wartet auf der Säule – steigt herunter");
                }
                return false;
            }
            if (region.order == null) region.orderFrom(player.getX(), player.getZ());
            BuilderCore.LOG.info("[LayerBuilder] Fläche: {} ({} Felder, {} offen) in Ebene {}",
                region.label(), region.size(), region.open.size(), layerNo(layerY));
        }
        // Material: fehlt das Item der Flaeche, Nachschub holen oder die Flaeche als knapp einplanen.
        if (!MaterialManager.has(player, region.item) && region.item != net.minecraft.item.Items.AIR) {
            if (canRefill(player)) { startRestock(world, player, reach); return false; }
            exhausted.add(region.item);
            recomputeBudget(player);
            region = null;
            return false;
        }
        Vec3d eye = player.getEyePos();
        double r2 = (reach - 0.2) * (reach - 0.2);
        int checks = 0;
        BlockPos underMe = null;
        // Erst die eigene Flaeche; geht dort von hier nichts mehr, nebenbei andere Flaechen der Ebene in Reichweite
        // (Fenster in der Wand, Kanten) - statt wegzulaufen und spaeter dafuer zurueckzukommen.
        List<LayerPlan.Region> scan = new ArrayList<>();
        scan.add(region);
        for (LayerPlan.Region r : plan.regions(layerY)) if (r != region && !r.open.isEmpty()) scan.add(r);
        int tried = 0;
        for (LayerPlan.Region rg : scan) {
            if (budget.starved(rg)) continue;
            checks = 0; // jede Flaeche bekommt ihre eigenen Pruefungen, insgesamt hoechstens 3x so viele
            if (tried >= SOLVE_CHECKS * 3) break;
            for (BlockPos p : new ArrayList<>(rg.open)) {
                if (cooling(p) || eye.squaredDistanceTo(Vec3d.ofCenter(p)) > r2) continue;
                if (player.getBoundingBox().intersects(new net.minecraft.util.math.Box(p))) {
                    if (p.equals(player.getBlockPos())) underMe = p;
                    continue;
                }
                Job j = jobFor(world, p);
                if (j == Job.NONE) { markDone(p); continue; }
                if (j == Job.WAIT) continue;
                if (j == Job.ORPHAN) { skip(p, "gehört zu einem Block, der fehlt"); continue; }
                if (j == Job.BREAK && !BuilderConfig.get().replaceWrong) { skip(p, "falscher Block steht dort"); continue; }
                if (j == Job.PLACE && !MaterialManager.has(player, LayerPlan.itemOf(plan.want(p)))) continue;
                if (doable(world, player, p, j, reach)) { setTarget(p, j); return true; }
                tried++;
                if (++checks >= SOLVE_CHECKS) break;
            }
        }
        if (semi) { info = "Nichts in Reichweite – geh näher an Ebene " + layerNo(layerY); return false; }
        // Nur noch das eigene Feld: im Sprung unter sich setzen (einfache volle Bloecke) oder beiseitetreten.
        if (underMe != null && onlyOpenNear(underMe, eye, r2)) {
            BlockState want = plan.want(underMe);
            if (Climb.jumpPlaceable(want) && jobFor(world, underMe) == Job.PLACE) {
                climb.startJumpPlace(underMe, LayerPlan.itemOf(want), ticks);
                return false;
            }
        }
        BlockPos goal = firstReady(region);
        if (goal == null) return false;
        walkTo(world, player, goal, reach);
        return false;
    }

    private boolean onlyOpenNear(BlockPos self, Vec3d eye, double r2) {
        for (BlockPos p : region.open) {
            if (!p.equals(self) && !cooling(p) && eye.squaredDistanceTo(Vec3d.ofCenter(p)) <= r2) return false;
        }
        return true;
    }

    private BlockPos firstReady(LayerPlan.Region r) {
        for (BlockPos p : r.open) if (!cooling(p)) return p;
        return null;
    }

    private void walkTo(ClientWorld world, ClientPlayerEntity player, BlockPos goal, double reach) {
        int w = walks.merge(goal, 1, Integer::sum);
        int feetY = LocalPather.startNode(world, player).getY();
        // Ab 2 ueber den Fuessen liegt die Oberseite des Blocks darunter ueber Augenhoehe - von hier nicht anklickbar.
        boolean high = goal.getY() >= feetY + 2;
        if (w > MAX_WALKS) {
            walks.remove(goal);
            if (high && tryClimb(world, player, goal)) return;
            if (tryDescend(world, player, goal, feetY)) return;
            fail(goal, "von keinem Platz aus erreichbar");
            stranded(world, player);
            return;
        }
        // Oben auf einer eigenen Saeule und das Ziel liegt tiefer: die Saeule von oben abbauen und so hinunter, statt
        // zu springen - so bleibt nichts stehen, und er faellt nicht.
        if (goal.getY() < feetY - 1 && climb.onHelper(world, player) && climb.startDescend(world, player)) {
            BuilderCore.LOG.info("[LayerBuilder] Ziel liegt tiefer – baut die Säule unter sich ab");
            walks.merge(goal, -1, Integer::sum);
            return;
        }
        TargetBlock tb = new TargetBlock(goal, plan.want(goal));
        // Mehrere Plaetze probieren, genau auf den ausgerechneten Punkt laufen (an Kanten geduckt hinausschieben),
        // nie dort stehen bleiben, wo der Block hin soll.
        boolean started = false;
        BlockPos here = player.getBlockPos();
        for (PlacementSolver.Stand s : PlacementSolver.findPlaceSpots(world, player, tb, reach, 6)) {
            boolean atSpot = s.feet().equals(here);
            boolean centered = player.getEntityPos().squaredDistanceTo(s.pos().x, player.getY(), s.pos().z) < 0.04;
            if (atSpot && centered && !s.edge()) continue; // genau hier ging es ja nicht
            walker.setAvoid(goal);
            walker.setPrecise(true);
            if (s.edge() || atSpot) walker.startTo(world, player, s.feet(), s.pos());
            else walker.startTo(world, player, s.feet());
            if (!walker.isFailed() && walker.isActive()) { started = true; break; }
            walker.stop();
        }
        if (!started) {
            // Kein genauer Platz erreichbar: wenigstens bis in Reichweite (oder ein Stueck in die Richtung) laufen.
            walker.stop();
            walker.setPrecise(false);
            walker.start(world, player, goal, reach - 0.5);
        }
        if (walker.isFailed()) {
            walker.stop();
            if (high && tryClimb(world, player, goal)) return;
            if (tryDescend(world, player, goal, feetY)) return;
            fail(goal, "kein Weg dorthin");
            stranded(world, player);
            return;
        }
        if (!walker.isActive()) {
            // Steht schon da, aber von hier geht der Block nicht (keine Auflage, Sicht verdeckt).
            if (high && tryClimb(world, player, goal)) return;
            fail(goal, "von hier aus nicht setzbar");
            return;
        }
        if (walker.isPartial()) walks.merge(goal, -1, Integer::sum); // nur ein Stueck in die Richtung - zaehlt nicht
        walkGoal = goal;
        info = "Läuft zur Fläche " + region.label();
    }

    /** Hat er von {@code item} mehr, als die offenen Felder noch brauchen? (Nur Ueberschuss taugt fuer Saeulen.) */
    private boolean spare(Item item) {
        Map<Item, Integer> need = new HashMap<>();
        for (LayerPlan.Region r : scopeRegions()) {
            if (r.item != item) continue;
            for (BlockPos p : r.open) MaterialManager.countNeed(plan.want(p), need);
        }
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        return player != null && MaterialManager.available(player).getOrDefault(item, 0) > need.getOrDefault(item, 0) + 2;
    }

    /** Mehrere Wege hintereinander gescheitert und er steht auf einer Saeule: herunter, statt alles auszulassen. */
    private void stranded(ClientWorld world, ClientPlayerEntity player) {
        if (++strandFails < 4 || !climb.onHelper(world, player)) return;
        strandFails = 0;
        if (climb.startDescend(world, player)) BuilderCore.LOG.info("[LayerBuilder] Kommt von der Säule nicht weg – steigt herunter");
    }

    private boolean tryClimb(ClientWorld world, ClientPlayerEntity player, BlockPos goal) {
        if (climbs.getOrDefault(goal, 0) >= 2) return false;
        if (!climb.startPillar(world, player, walker, goal.getY(), goal, p -> plan.want(p) != null, this::spare, ticks)) return false;
        climbs.merge(goal, 1, Integer::sum);
        info = climb.info().isEmpty() ? "Baut sich hoch" : climb.info();
        BuilderCore.LOG.info("[LayerBuilder] Zu hoch für Ebene {} – Säule für {}", layerNo(goal.getY()), goal.toShortString());
        return true;
    }

    /**
     * Liegt das Feld tiefer und kommt er von hier oben nicht mehr hinunter (Schornstein, Dach, Wandkrone): Stufen
     * hinunter bauen - je Feld einmal.
     */
    private boolean tryDescend(ClientWorld world, ClientPlayerEntity player, BlockPos goal, int feetY) {
        if (goal.getY() + 1 >= feetY || climb.onHelper(world, player) || descents.contains(goal)) return false;
        if (!StepDown.stuckAbove(world, player, goal.getY() + 1)) return false;
        // Erst die Hilfsbloecke hier oben abbauen (Saeulen auf dem Dach) - von unten kommt er nicht mehr an sie heran.
        if (tidiedFor.add(goal) && climb.startTidy(world, player, goal.getY() + 1, Integer.MAX_VALUE)) {
            BuilderCore.LOG.info("[LayerBuilder] Vor dem Abstieg: baut die Hilfsblöcke hier oben ab");
            walks.remove(goal);
            return true;
        }
        descents.add(goal);
        if (!climb.startStepDown(world, player, goal.getY() + 1, p -> plan.want(p) != null, this::spare, ticks)) return false;
        walks.remove(goal);
        info = climb.info();
        BuilderCore.LOG.info("[LayerBuilder] Kommt von oben nicht zu {} – steigt über Stufen hinunter", goal.toShortString());
        return true;
    }

    // ------------------------------------------------------------------ Arbeit am Feld

    private void work(ClientWorld world, ClientPlayerEntity player, double reach) {
        BlockPos p = target;
        Job now = jobFor(world, p);
        if (now == Job.NONE) { markDone(p); clearTarget(); return; }
        if (now != job) { job = now; placePlan = null; clicks = 0; }
        if (job == Job.WAIT || job == Job.ORPHAN) { clearTarget(); return; }
        if (player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(p)) > (reach + 0.5) * (reach + 0.5)) { clearTarget(); return; }
        BlockState want = plan.want(p);
        switch (job) {
            case PLACE -> place(world, player, p, want);
            case BREAK -> breakWrong(world, player, p, reach);
            case POST -> post(world, player, p, want, reach);
            case ADJUST -> adjust(world, player, p, reach);
            default -> clearTarget();
        }
    }

    private void place(ClientWorld world, ClientPlayerEntity player, BlockPos p, BlockState want) {
        if (placePlan == null) {
            placePlan = PlacementSolver.solve(world, player, new TargetBlock(p, want)).orElse(null);
            if (placePlan == null) {
                fail(p, "kein Klick möglich");
                clearTarget();
                return;
            }
            poseWait = 0;
        }
        Aim.set(placePlan.yaw(), placePlan.pitch());
        if (!PlacementEngine.prepareHeld(placePlan.placeItem())) {
            if (!MaterialManager.has(player, placePlan.placeItem())) clearTarget();
            else info = "Nimmt " + MaterialManager.displayName(placePlan.placeItem()) + " in die Hand";
            return;
        }
        if (!pose(player, placePlan.sneak())) {
            if (++poseWait > 20) { fail(p, "Haltung klappt nicht"); clearTarget(); }
            return;
        }
        if (!Aim.settled() || ticks - lastClick < PLACE_INTERVAL || moving(player)) {
            info = "Setzt " + label(p);
            return;
        }
        if (!PlacementSolver.stillValid(world, player, placePlan)) {
            placePlan = null;
            if (++invalid >= MAX_CLICKS) { fail(p, "Klick passt nicht"); clearTarget(); }
            return;
        }
        PlacementEngine.interactBase(placePlan);
        lastClick = ticks;
        placePlan = null;
        if (++clicks > MAX_CLICKS) { fail(p, "Server nimmt den Block nicht"); clearTarget(); }
        info = "Setzt " + label(p) + " (" + openIn(p) + " offen)";
    }

    private void breakWrong(ClientWorld world, ClientPlayerEntity player, BlockPos p, double reach) {
        Optional<BlockHitResult> hit = Sight.visibleHit(world, player, player.getEyePos(), p, reach);
        if (hit.isEmpty()) { PlacementEngine.releaseAttack(); clearTarget(); return; }
        aimAt(player, hit.get().getPos());
        PlacementEngine.prepareBestTool(world.getBlockState(p));
        PlacementEngine.breakTick(p, hit.get().getSide(), Aim.settled());
        info = "Baut falschen Block ab";
    }

    private void post(ClientWorld world, ClientPlayerEntity player, BlockPos p, BlockState want, double reach) {
        SpecialBlocks.Recipe r = SpecialBlocks.recipeFor(want);
        Optional<BlockHitResult> hit = Sight.visibleHit(world, player, player.getEyePos(), p, reach);
        if (hit.isEmpty()) { clearTarget(); return; }
        aimAt(player, hit.get().getPos());
        if (!PlacementEngine.preparePost(r)) { skip(p, "Werkzeug oder Eimer fehlt"); clearTarget(); return; }
        if (!Aim.settled() || ticks - lastClick < PLACE_INTERVAL || moving(player)) return;
        PlacementEngine.doPost(r.post(), hit.get());
        lastClick = ticks;
        if (++clicks > MAX_CLICKS) { fail(p, "Nachbearbeiten klappt nicht"); clearTarget(); }
        info = "Bearbeitet " + label(p);
    }

    private void adjust(ClientWorld world, ClientPlayerEntity player, BlockPos p, double reach) {
        Optional<BlockHitResult> hit = Sight.visibleHit(world, player, player.getEyePos(), p, reach);
        if (hit.isEmpty() || !PlacementEngine.selectNonBlockHand()) { skip(p, "lässt sich nicht einstellen"); clearTarget(); return; }
        aimAt(player, hit.get().getPos());
        if (!pose(player, false) || !Aim.settled() || ticks - lastClick < PLACE_INTERVAL || moving(player)) return;
        PlacementEngine.useBlock(hit.get());
        lastClick = ticks;
        if (++clicks > 20) { skip(p, "lässt sich nicht einstellen"); clearTarget(); }
        info = "Stellt " + label(p) + " ein";
    }

    /** Name der Flaeche, zu der {@code p} gehoert (fuer die Anzeige). */
    private String label(BlockPos p) {
        LayerPlan.Region r = plan.regionOf(p);
        return r == null ? "" : r.label();
    }

    private int openIn(BlockPos p) {
        LayerPlan.Region r = plan.regionOf(p);
        return r == null ? 0 : r.open.size();
    }

    // ------------------------------------------------------------------ Zustand der Felder

    private Job jobFor(ClientWorld world, BlockPos p) {
        BlockState want = plan.want(p);
        BlockPos primary = SpecialBlocks.primaryPart(want, p);
        if (primary == null) primary = p; // normaler Block: wird selbst gesetzt
        if (!primary.equals(p) && plan.want(primary) != null && isOpen(primary)) return Job.WAIT; // entsteht mit dem ersten Teil
        BuildStatus st = status(world, p);
        return switch (st) {
            case CORRECT -> Job.NONE;
            // Zweiter Teil (Bettkopf, obere Tuerhaelfte) ohne offenen ersten Teil: entsteht nicht mehr von selbst.
            case MISSING -> !primary.equals(p) ? Job.ORPHAN : Job.PLACE;
            case ADJUST -> Job.ADJUST;
            case WRONG_BLOCK -> baseIsExpected(world.getBlockState(p), want) ? Job.POST : Job.BREAK;
        };
    }

    private BuildStatus status(ClientWorld world, BlockPos p) {
        return WorldScanner.status(world, new TargetBlock(p, plan.want(p)));
    }

    private static boolean baseIsExpected(BlockState cur, BlockState want) {
        SpecialBlocks.Recipe r = SpecialBlocks.recipeFor(want);
        return switch (r.post()) {
            case HOE, SHOVEL -> cur.isOf(net.minecraft.block.Blocks.DIRT);
            case WATERLOG -> WorldScanner.matches(cur, want, true);
            case FILL -> cur.isOf(net.minecraft.block.Blocks.CAULDRON);
            case POT -> cur.isOf(net.minecraft.block.Blocks.FLOWER_POT);
            case NONE -> false;
        };
    }

    private boolean doable(ClientWorld world, ClientPlayerEntity player, BlockPos p, Job j, double reach) {
        if (j == Job.PLACE) {
            placePlan = PlacementSolver.solve(world, player, new TargetBlock(p, plan.want(p))).orElse(null);
            return placePlan != null;
        }
        return Sight.visibleHit(world, player, player.getEyePos(), p, reach).isPresent();
    }

    private boolean doableNow(ClientWorld world, ClientPlayerEntity player, BlockPos p) {
        Job j = jobFor(world, p);
        return j == Job.PLACE && PlacementSolver.solve(world, player, new TargetBlock(p, plan.want(p))).isPresent();
    }

    private boolean isOpen(BlockPos p) {
        LayerPlan.Region r = plan.regionOf(p);
        return r != null && r.open.contains(p);
    }

    /**
     * Kommt das Feld gerade nicht dran? Zurueckgestellt - oder darunter ist ein Feld noch offen: dann wuerde es den Weg
     * dorthin von oben verdecken (Dach ueber einer Luecke in der Wand), also erst das untere.
     */
    private boolean cooling(BlockPos p) {
        Long until = cooldown.get(p);
        if (until != null && until > ticks) return true;
        return isOpen(p.down());
    }

    private void markDone(BlockPos p) {
        LayerPlan.Region r = plan.regionOf(p);
        if (r != null && r.open.remove(p)) { done++; strandFails = 0; }
        else if (skipped.remove(p) != null) done++;
        fails.remove(p);
        walks.remove(p);
    }

    /** Fehlversuch: kurz zurueckstellen, nach {@link #MAX_FAILS} auslassen. */
    private void fail(BlockPos p, String why) {
        int n = fails.merge(p, 1, Integer::sum);
        ClientPlayerEntity pl = MinecraftClient.getInstance().player;
        BuilderCore.LOG.info("[LayerBuilder] Geht nicht ({}.): {} {} – {} (steht bei {})", n, plan.want(p).getBlock().getName().getString(),
            p.toShortString(), why, pl == null ? "?" : String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f", pl.getX(), pl.getY(), pl.getZ()));
        if (n >= MAX_FAILS) { skip(p, why); return; }
        cooldown.put(p, ticks + COOLDOWN * n);
    }

    private void skip(BlockPos p, String why) {
        LayerPlan.Region r = plan.regionOf(p);
        if (r != null) r.open.remove(p);
        skipped.put(p, why);
        cooldown.remove(p);
        BuilderCore.LOG.info("[LayerBuilder] Ausgelassen: {} {} – {}", plan.want(p).getBlock().getName().getString(), p.toShortString(), why);
    }

    /** Ein Stueck der Felder nachpruefen: fertig gewordene raus, kaputt gegangene wieder rein. */
    private void verify(ClientWorld world) {
        int n = Math.min(VERIFY_PER_TICK, verifyList.size());
        for (int i = 0; i < n; i++) {
            if (verifyCursor >= verifyList.size()) verifyCursor = 0;
            BlockPos p = verifyList.get(verifyCursor++);
            if (!world.isPosLoaded(p)) continue;
            boolean correct = status(world, p) == BuildStatus.CORRECT;
            LayerPlan.Region r = plan.regionOf(p);
            if (correct) { if (r.open.contains(p) || skipped.containsKey(p)) markDone(p); }
            else if (!r.open.contains(p) && !skipped.containsKey(p)) { r.open.add(p); done--; }
        }
    }

    private void setTarget(BlockPos p, Job j) {
        target = p;
        job = j;
        targetSince = ticks;
        clicks = 0;
        invalid = 0;
        poseWait = 0; // der Plan kommt oft schon aus der Auswahl - der Zaehler muss trotzdem je Feld neu beginnen
        walkGoal = null;
        if (j != Job.PLACE) placePlan = null;
    }

    private void clearTarget() {
        if (job == Job.BREAK) PlacementEngine.releaseAttack();
        target = null;
        job = Job.NONE;
        placePlan = null;
        clicks = 0;
        invalid = 0;
    }

    // ------------------------------------------------------------------ Material

    private boolean canRefill(ClientPlayerEntity player) {
        BuilderConfig cfg = BuilderConfig.get();
        return !semi() && cfg.restockWhenEmpty && !exhausted.contains(region.item) && ticks >= restockCooldownUntil
            && !RestockManager.near(player.getEyePos(), RESTOCK_DIST).isEmpty();
    }

    /** Items, die nicht nachgeholt werden koennen - fuer diese verteilt {@link Budget} den Vorrat. */
    private Set<Item> limitedItems(ClientPlayerEntity player) {
        BuilderConfig cfg = BuilderConfig.get();
        boolean noRefill = semi() || !cfg.restockWhenEmpty || RestockManager.near(player.getEyePos(), RESTOCK_DIST).isEmpty();
        Set<Item> out = new HashSet<>();
        for (LayerPlan.Region r : scopeRegions()) {
            if (noRefill || exhausted.contains(r.item)) out.add(r.item);
        }
        return out;
    }

    private List<LayerPlan.Region> scopeRegions() {
        List<LayerPlan.Region> out = new ArrayList<>();
        for (Map.Entry<Integer, List<LayerPlan.Region>> e : plan.layers().entrySet()) {
            // Immer alle Ebenen des Bereichs - sonst kippt die Verteilung, je nachdem, welche Ebene gerade dran ist.
            if (!inRange(e.getKey())) continue;
            out.addAll(e.getValue());
        }
        return out;
    }

    private void recomputeBudget(ClientPlayerEntity player) {
        if (plan == null) return;
        ClientWorld world = MinecraftClient.getInstance().world;
        if (world == null) return;
        budget.recompute(scopeRegions(), limitedItems(player), MaterialManager.available(player), plan,
            p -> !Climb.isClear(world.getBlockState(p)));
    }

    private void startRestock(ClientWorld world, ClientPlayerEntity player, double reach) {
        Map<Item, Integer> need = new HashMap<>();
        for (LayerPlan.Region r : scopeRegions()) {
            for (BlockPos p : r.open) MaterialManager.countNeed(plan.want(p), need);
        }
        Map<Item, Integer> inv = MaterialManager.available(player);
        need.replaceAll((item, n) -> n - inv.getOrDefault(item, 0));
        need.values().removeIf(n -> n <= 0);
        Set<Item> urgent = Set.of(region.item);
        BuilderConfig cfg = BuilderConfig.get();
        boolean started = !need.isEmpty() && restock.start(world, player, need, urgent,
            st -> st.getItem() instanceof net.minecraft.item.BlockItem && !need.containsKey(st.getItem()),
            st -> false, cfg.stockpileInChests, RESTOCK_DIST, reach);
        if (!started) {
            restockCooldownUntil = ticks + RESTOCK_COOLDOWN;
            exhausted.add(region.item);
            recomputeBudget(player);
            info = "Keine Kiste mit " + region.label() + " erreichbar";
            region = null;
            return;
        }
        walker.stop();
        clearTarget();
        info = restock.info();
    }

    private void restockDone(ClientPlayerEntity player) {
        Map<Item, Integer> inv = MaterialManager.available(player);
        for (Item item : restock.stillMissing().keySet()) {
            if (inv.getOrDefault(item, 0) <= 0) exhausted.add(item);
        }
        restockCooldownUntil = ticks + 40;
        recomputeBudget(player);
        region = null;
    }

    // ------------------------------------------------------------------ Ende

    private void startFinish(ClientWorld world) {
        // Einmal alles Ausgelassene (ausser Material) nochmal versuchen - oft geht es jetzt, wo mehr steht.
        if (retryPass == 0 && !skipped.isEmpty()) {
            retryPass++;
            int n = 0;
            for (BlockPos p : new ArrayList<>(skipped.keySet())) {
                LayerPlan.Region r = plan.regionOf(p);
                if (r == null) continue;
                skipped.remove(p);
                r.open.add(p);
                n++;
            }
            fails.clear();
            cooldown.clear();
            walks.clear();
            climbs.clear();
            descents.clear();
            tidiedFor.clear();
            BuilderCore.LOG.info("[LayerBuilder] Zweiter Durchgang für {} ausgelassene Felder", n);
            return;
        }
        finishing = true;
        finishStage = 0;
        clearTarget();
        advanceFinish(world, MinecraftClient.getInstance().player);
    }

    /** Abschluss Schritt fuer Schritt: erst vom Bau herunter (steht er oben fest), dann Hilfsbloecke abbauen. */
    private void advanceFinish(ClientWorld world, ClientPlayerEntity player) {
        if (finishStage == 0) {
            finishStage = 1;
            // Erst abbauen, was von oben zu erreichen ist (Saeulen auf dem Dach), dann hinunter, dann den Rest.
            if (climb.startCleanup(world)) return;
        }
        if (finishStage == 1) {
            finishStage = 2;
            if (player != null && climb.startStepDown(world, player, plan.minY() + 1, p -> plan.want(p) != null,
                    item -> true, ticks)) {
                BuilderCore.LOG.info("[LayerBuilder] Fertig gebaut, steht oben auf dem Bau – steigt hinunter");
                return;
            }
        }
        if (finishStage == 2) {
            finishStage = 3;
            if (climb.startCleanup(world)) return;
        }
        finish(world);
    }

    private void finish(ClientWorld world) {
        running = false;
        finishing = false;
        walker.stop();
        Aim.clear();
        MinecraftClient.getInstance().options.sneakKey.setPressed(false);
        StringBuilder sb = new StringBuilder("Fertig");
        if (onlyY != null) sb.append(" mit ").append(rangeText());
        Map<Item, Integer> missing = new HashMap<>(budget.missing());
        int other = skipped.size();
        if (!missing.isEmpty()) sb.append(" – fehlt: ").append(MaterialManager.describe(missing, 3));
        if (other > 0) sb.append(" – ").append(other).append(" Blöcke ausgelassen");
        if (!climb.helpers().isEmpty()) sb.append(" – ").append(climb.helpers().size()).append(" Hilfsblöcke stehen noch");
        info = sb.toString();
        BuilderCore.LOG.info("[LayerBuilder] {} ({} / {})", info, done, total);
    }

    // ------------------------------------------------------------------ Hilfen

    private boolean inRange(int y) { return onlyY == null || (y >= onlyY && y <= toY); }

    private String rangeText() {
        return onlyY == toY ? "Ebene " + layerNo(onlyY) : "Ebene " + layerNo(onlyY) + " bis " + layerNo(toY);
    }

    /** Nummer der Ebene {@code y} (1 = unterste der ganzen Schematic). */
    private int layerNo(int y) { return y - baseY + 1; }

    private static boolean semi() {
        return BuilderConfig.get().buildMode == BuilderConfig.BuildMode.SEMI_AUTO;
    }

    private static boolean hasSupport(ClientWorld world, BlockPos p) {
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
            BlockState s = world.getBlockState(p.offset(d));
            if (!s.isAir() && !s.isReplaceable()) return true;
        }
        return false;
    }

    private static boolean pose(ClientPlayerEntity player, boolean sneak) {
        MinecraftClient.getInstance().options.sneakKey.setPressed(sneak);
        return player.isInSneakingPose() == sneak;
    }

    private static boolean moving(ClientPlayerEntity player) {
        if (player.isTouchingWater()) return player.getVelocity().horizontalLengthSquared() > 0.04;
        return player.getVelocity().horizontalLengthSquared() > 0.0004 || !player.isOnGround() && !player.getAbilities().flying;
    }

    private static void aimAt(ClientPlayerEntity player, Vec3d point) {
        float[] look = PlacementSolver.lookAt(player.getEyePos(), point);
        Aim.set(look[0], look[1]);
    }
}
