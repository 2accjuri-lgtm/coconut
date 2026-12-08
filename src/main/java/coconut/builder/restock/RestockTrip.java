package coconut.builder.restock;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import coconut.builder.build.Aim;
import coconut.builder.build.MaterialManager;
import coconut.builder.build.PlacementSolver;
import coconut.builder.build.Sight;
import coconut.builder.path.LocalPather;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Eine Nachschub-Tour als kleine State-Machine: zur Kiste laufen, hinschauen,
 * oeffnen, Ueberschuss einlagern, Benoetigtes per Shift-Klick holen, schliessen -
 * und weiter zur naechsten Kiste, bis alles da ist oder keine Kiste mehr hilft.
 */
public final class RestockTrip {
    private enum Phase { IDLE, WALK, WALK_SPOT, OPEN, WAIT, TRANSFER }

    private static final int OPEN_TIMEOUT = 40;     // Ticks bis die Kiste als "geht nicht auf" gilt
    private static final int AIM_TIMEOUT = 40;
    private static final int CLICKS_PER_TICK = 2;
    private static final int MAX_CLICKS = 120;       // je Container
    private static final float AIM_TOL = 8f;
    /** So viele Wegstuecke hintereinander ohne echten Fortschritt -> Kiste aufgeben. */
    private static final int MAX_STALLS = 3;
    /** Harte Obergrenze fuer Wegstuecke zu einer Kiste (sehr lange Wege laufen in Etappen). */
    private static final int MAX_LEGS = 80;

    private Phase phase = Phase.IDLE;
    private final LocalPather walker = new LocalPather();
    private final ArrayDeque<BlockPos> queue = new ArrayDeque<>();
    /** Vorrang je Kiste: 0 hat Dringendes, 1 hat Gebrauchtes, 2 unbekannt, 3 nur zum Einlagern. */
    private final Map<BlockPos, Integer> rank = new HashMap<>();
    /** Darauf warten gerade Bloecke: erste Runde nur diese, ohne Stapel-Grenze. */
    private Set<Item> urgent = Set.of();
    private boolean urgentOnly;
    /** Was zurueck in die Kiste darf, um Platz fuer Dringendes zu schaffen. */
    private Predicate<ItemStack> roomFor = s -> false;
    private int urgentSlotsWanted;
    private int roomMade;
    private static final int MAX_URGENT_SLOTS = 9;
    private final Set<Integer> clicked = new HashSet<>();

    private Map<Item, Integer> need = new HashMap<>();
    private Predicate<ItemStack> surplus = s -> false;
    private boolean deposit;
    private boolean depositBlocked;
    private BlockPos target;
    private int wait;
    private int walkAttempts;
    private int stalls;
    private double bestDist;
    private boolean triedViewSpot;
    private int clicks;
    private int fetched;
    private int stored;
    /**
     * Erste Runde: je Sorte hoechstens {@code stackCap} Stapel, damit eine Sorte mit riesigem
     * Bedarf (z.B. 17000 Erde) nicht das ganze Inventar fuellt, bevor die anderen dran waren.
     * Ist danach noch Platz, fuellt eine zweite Runde ohne Grenze auf.
     */
    private boolean capped;
    /** Zweite Runde: so viele Inventar-Slots bleiben frei (fuer Eimer, Werkzeug, spaeteren Nachschub). */
    private boolean refill;
    private static final int KEEP_FREE = 4;
    private int stackCap;
    private boolean hitCap;
    private final Map<Item, Integer> stacksTaken = new HashMap<>();
    /** Kisten, die in dieser Tour schon offen waren (fuer die zweite Runde). */
    private final List<BlockPos> visited = new ArrayList<>();
    private String info = "";
    private final List<String> log = new ArrayList<>();

    public boolean isActive() { return phase != Phase.IDLE; }
    public String info() { return info; }
    /** Protokoll (letzte 40 Eintraege): Tourstarts, uebersprungene Kisten mit Grund, Ergebnis. */
    public List<String> log() { return log; }

    private void note(String msg) {
        coconut.builder.BuilderCore.LOG.info("[Kiste] {}", msg);
        log.add(msg);
        if (log.size() > 40) log.remove(0);
    }
    public int fetched() { return fetched; }
    public int stored() { return stored; }
    /** Was nach der Tour noch fehlt (leer = alles geholt). */
    public Map<Item, Integer> stillMissing() { return need; }

    /**
     * Tour starten. {@code need} = was geholt werden soll (darf leer sein, dann
     * wird nur eingelagert). Liefert false, wenn keine passende Kiste erreichbar ist.
     */
    public boolean start(ClientWorld world, ClientPlayerEntity player, Map<Item, Integer> need,
                         Predicate<ItemStack> surplus, boolean deposit, double maxDist, double reach) {
        return start(world, player, need, Set.of(), s -> false, surplus, deposit, maxDist, reach);
    }

    /**
     * Wie oben, dazu {@code urgent}: darauf warten gerade Bloecke. Das wird zuerst geholt, ohne
     * Stapel-Grenze; ist dafuer kein Platz, legt er in einer Kiste mit Dringendem erst Items zurueck,
     * die erst spaeter gebraucht werden ({@code roomFor}). Sonst fuellt ein Bau mit vielen Sorten das
     * Inventar mit je einem Stapel von allem - und fuer das, was die unterste Ebene braucht, ist
     * kein Platz mehr.
     */
    public boolean start(ClientWorld world, ClientPlayerEntity player, Map<Item, Integer> need, Set<Item> urgent,
                         Predicate<ItemStack> roomFor, Predicate<ItemStack> surplus, boolean deposit, double maxDist, double reach) {
        List<BlockPos> near = RestockManager.near(player.getEyePos(), maxDist);
        Set<Item> urgentNeeded = new HashSet<>();
        for (Item i : urgent) if (need.containsKey(i)) urgentNeeded.add(i);
        Map<Item, Integer> urgentNeed = new HashMap<>();
        for (Item i : urgentNeeded) urgentNeed.put(i, need.get(i));
        List<BlockPos> hot = new ArrayList<>(), useful = new ArrayList<>(), unknown = new ArrayList<>(), other = new ArrayList<>();
        for (BlockPos p : near) {
            Map<Item, Integer> known = RestockManager.known(p);
            if (known == null) unknown.add(p);
            else if (!urgentNeed.isEmpty() && hasAny(known, urgentNeed)) hot.add(p);
            else if (hasAny(known, need)) useful.add(p);
            else other.add(p);
        }
        queue.clear();
        rank.clear();
        for (BlockPos p : hot) rank.put(p, 0);
        for (BlockPos p : useful) rank.put(p, 1);
        for (BlockPos p : unknown) rank.put(p, 2);
        queue.addAll(hot);
        queue.addAll(useful);
        queue.addAll(unknown);
        if (need.isEmpty()) { // reine Einlager-Tour: jede Kiste taugt
            for (BlockPos p : other) rank.put(p, 3);
            queue.addAll(other);
        }
        if (queue.isEmpty()) return false;

        note("Tour: brauche " + need + (urgentNeeded.isEmpty() ? "" : ", dringend " + urgentNeeded)
            + ", Kisten " + queue.size() + (deposit ? ", lagere ein" : ""));
        this.need = new HashMap<>(need);
        this.surplus = surplus;
        this.deposit = deposit;
        this.urgent = urgentNeeded;
        this.roomFor = roomFor;
        urgentOnly = !urgentNeeded.isEmpty();
        roomMade = 0;
        int slots = 0;
        for (Item i : urgentNeeded) slots += (int) Math.ceil(need.get(i) / (double) Math.max(1, i.getMaxCount()));
        urgentSlotsWanted = Math.min(MAX_URGENT_SLOTS, slots);
        fetched = 0;
        stored = 0;
        int free = player.getInventory().getMainStacks().stream().mapToInt(st -> st.isEmpty() ? 1 : 0).sum();
        capped = need.size() > 1;
        stackCap = Math.max(1, free / Math.max(1, need.size()));
        hitCap = false;
        refill = false;
        stacksTaken.clear();
        visited.clear();
        nextContainer(world, player, reach);
        return isActive();
    }

    public void stop() {
        if (phase == Phase.TRANSFER || phase == Phase.WAIT) closeScreen();
        phase = Phase.IDLE;
        walker.stop();
        Aim.clear();
        queue.clear();
    }

    public void tick(ClientWorld world, ClientPlayerEntity player, double reach) {
        switch (phase) {
            case IDLE -> {}
            case WALK -> walk(world, player, reach);
            case WALK_SPOT -> walkSpot(world, player, reach);
            case OPEN -> open(world, player, reach);
            case WAIT -> waitForScreen(world, player, reach);
            case TRANSFER -> transfer(world, player, reach);
        }
    }

    // ------------------------------------------------------------------ Phasen

    private void walk(ClientWorld world, ClientPlayerEntity player, double reach) {
        // Ausser Sichtweite ist der Chunk nicht geladen (liest sich als Luft) - dann
        // einfach weiterlaufen; geprueft wird, sobald die Kiste wieder zu sehen ist.
        if (world.isPosLoaded(target) && !RestockManager.isContainer(world.getBlockState(target))) {
            skip(world, player, reach, "keine Kiste mehr");
            return;
        }
        if (inReach(player, target, reach)) {
            walker.stop();
            phase = Phase.OPEN;
            wait = 0;
            return;
        }
        if (walker.isFailed() || !walker.isActive()) {
            // Lange Wege laufen in Etappen: je Etappe so weit, wie die geladenen Chunks
            // reichen (oder das Zeitbudget) - dann vom neuen Standort aus weiter.
            if (!progressed(player)) { skip(world, player, reach, "kein Weg"); return; }
            walker.start(world, player, target, reach);
            if (walker.isFailed()) { skip(world, player, reach, "kein Weg"); return; }
        }
        info = "Läuft zur Kiste bei " + target.toShortString() + " (" + (int) Math.sqrt(distSq(player, target)) + " Blöcke)";
        walker.step(player);
    }

    /** Neue Etappe: kam die letzte wirklich naeher? Zaehlt Stillstand und Etappen. */
    private boolean progressed(ClientPlayerEntity player) {
        double d = Math.sqrt(distSq(player, target));
        if (d < bestDist - 1.0) { bestDist = d; stalls = 0; }
        else stalls++;
        return stalls <= MAX_STALLS && ++walkAttempts <= MAX_LEGS;
    }

    private static double distSq(ClientPlayerEntity player, BlockPos pos) {
        return player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos));
    }

    private void open(ClientWorld world, ClientPlayerEntity player, double reach) {
        // Nur ueber eine Flaeche oeffnen, die man wirklich sieht - nicht durch andere Bloecke.
        java.util.Optional<BlockHitResult> vis = Sight.visibleHit(world, player, player.getEyePos(), target, reach);
        if (vis.isEmpty()) {
            if (!triedViewSpot) {
                triedViewSpot = true;
                PlacementSolver.Stand spot = PlacementSolver.findViewSpot(world, player, target, reach);
                if (spot != null) {
                    walker.startTo(world, player, spot.feet());
                    if (!walker.isFailed()) { phase = Phase.WALK_SPOT; info = "Geht um die Kiste herum"; return; }
                }
            }
            skip(world, player, reach, "Kiste ist verdeckt");
            return;
        }
        float[] look = PlacementSolver.lookAt(player.getEyePos(), vis.get().getPos());
        Aim.set(look[0], look[1]);
        if (!Aim.settled()) {
            if (++wait > AIM_TIMEOUT) skip(world, player, reach, "Blick blockiert");
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.interactionManager == null) return;
        mc.options.sneakKey.setPressed(false); // geschlichen wuerde statt Oeffnen gesetzt
        mc.interactionManager.interactBlock(player, Hand.MAIN_HAND, vis.get());
        player.swingHand(Hand.MAIN_HAND);
        phase = Phase.WAIT;
        wait = 0;
        info = "Öffnet Kiste bei " + target.toShortString();
    }

    /** Genau auf einen Platz laufen, von dem aus die Kiste sichtbar ist. */
    private void walkSpot(ClientWorld world, ClientPlayerEntity player, double reach) {
        if (walker.isFailed()) { skip(world, player, reach, "kein Weg um die Kiste herum"); return; }
        if (walker.isActive()) { walker.step(player); return; }
        phase = Phase.OPEN;
        wait = 0;
    }

    private void waitForScreen(ClientWorld world, ClientPlayerEntity player, double reach) {
        if (isContainerHandler(player.currentScreenHandler)) {
            phase = Phase.TRANSFER;
            clicks = 0;
            clicked.clear();
            depositBlocked = false;
            return;
        }
        if (++wait > OPEN_TIMEOUT) skip(world, player, reach, "Kiste geht nicht auf");
    }

    private void transfer(ClientWorld world, ClientPlayerEntity player, double reach) {
        ScreenHandler h = player.currentScreenHandler;
        if (!isContainerHandler(h)) { skip(world, player, reach, "Kiste geschlossen"); return; }
        MinecraftClient mc = MinecraftClient.getInstance();
        int size = h.slots.size() - 36; // Rest sind die 36 Spieler-Slots
        for (int n = 0; n < CLICKS_PER_TICK; n++) {
            int slot = clicks >= MAX_CLICKS ? -1 : nextClick(h, size);
            if (slot < 0) { finishContainer(world, player, reach, h, size); return; }
            clicks++;
            clicked.add(slot);
            mc.interactionManager.clickSlot(h.syncId, slot, 0, SlotActionType.QUICK_MOVE, player);
        }
        info = "An der Kiste: " + fetched + " geholt, " + stored + " eingelagert";
    }

    /** Naechster Shift-Klick: erst einlagern, dann holen. -1 = nichts mehr zu tun. */
    private int nextClick(ScreenHandler h, int size) {
        if (deposit && !depositBlocked) {
            if (!hasEmpty(h, 0, size)) {
                depositBlocked = true;
            } else {
                for (int i = size; i < h.slots.size(); i++) {
                    ItemStack s = h.slots.get(i).getStack();
                    if (s.isEmpty() || clicked.contains(i) || !surplus.test(s)) continue;
                    stored += s.getCount();
                    return i;
                }
            }
        }
        // Platz schaffen fuer Dringendes: hat diese Kiste etwas, worauf Bloecke warten, das Inventar
        // aber zu wenig freie Plaetze, erst spaeter Gebrauchtes hier ablegen.
        if (urgentOnly && hasEmpty(h, 0, size) && countEmpty(h, size, h.slots.size()) < urgentSlotsWanted
            && holdsUrgent(h, size)) {
            for (int i = size; i < h.slots.size(); i++) {
                ItemStack s = h.slots.get(i).getStack();
                if (s.isEmpty() || clicked.contains(i) || !roomFor.test(s) || urgent.contains(MaterialManager.key(s))) continue;
                stored += s.getCount();
                roomMade++;
                return i;
            }
        }
        if (need.isEmpty() || !hasEmpty(h, size, h.slots.size())) return -1;
        if (refill && countEmpty(h, size, h.slots.size()) <= KEEP_FREE) return -1;
        for (int i = 0; i < size; i++) {
            ItemStack s = h.slots.get(i).getStack();
            if (s.isEmpty() || clicked.contains(i)) continue;
            Item key = MaterialManager.key(s); // jede Hacke/Schaufel zaehlt
            Integer want = need.get(key);
            if (want == null || want <= 0) continue;
            if (urgentOnly && !urgent.contains(key)) continue; // erste Runde: nur Dringendes
            if (capped && !urgentOnly && stacksTaken.getOrDefault(key, 0) >= stackCap) { hitCap = true; continue; }
            stacksTaken.merge(key, 1, Integer::sum);
            int count = s.getCount();
            fetched += count;
            if (want - count > 0) need.put(key, want - count);
            else need.remove(key);
            return i;
        }
        return -1;
    }

    private void finishContainer(ClientWorld world, ClientPlayerEntity player, double reach, ScreenHandler h, int size) {
        Map<Item, Integer> seen = new HashMap<>();
        for (int i = 0; i < size; i++) {
            ItemStack s = h.slots.get(i).getStack();
            if (!s.isEmpty()) seen.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        RestockManager.remember(target, seen);
        visited.add(target);
        closeScreen();
        boolean depositDone = !deposit || !depositBlocked;
        if (need.isEmpty() && depositDone) { finish("Material geholt"); return; }
        nextContainer(world, player, reach);
    }

    // ------------------------------------------------------------------ Ablauf

    private void nextContainer(ClientWorld world, ClientPlayerEntity player, double reach) {
        while (!queue.isEmpty()) {
            target = pollNearest(player);
            // Nur pruefen, wenn der Chunk geladen ist - ausser Sichtweite liest sich alles als Luft.
            if (world.isPosLoaded(target) && !RestockManager.isContainer(world.getBlockState(target))) {
                note("  " + target.toShortString() + ": kein Container (" + world.getBlockState(target) + ")");
                continue;
            }
            wait = 0;
            walkAttempts = 0;
            stalls = 0;
            bestDist = Math.sqrt(distSq(player, target));
            triedViewSpot = false;
            if (inReach(player, target, reach)) {
                phase = Phase.OPEN;
                info = "Holt Material aus der Kiste bei " + target.toShortString();
                return;
            }
            walker.start(world, player, target, reach);
            if (walker.isFailed()) {
                note("  " + target.toShortString() + ": " + walker.failReason() + " (von " + player.getBlockPos().toShortString() + ")");
                continue;
            }
            phase = Phase.WALK;
            info = "Läuft zur Kiste bei " + target.toShortString() + " (" + (int) bestDist + " Blöcke)";
            return;
        }
        // Runde fuer das Dringende vorbei: Musste dafuer Platz geschaffen werden, reicht das fuer
        // diese Tour (sonst holte er das Zurueckgelegte gleich wieder). Sonst jetzt der Rest.
        if (urgentOnly) {
            urgentOnly = false;
            if (roomMade > 0 || need.isEmpty() || player.getInventory().getEmptySlot() < 0) {
                finish(need.isEmpty() ? "Material geholt" : "Dringendes geholt");
                return;
            }
            queue.addAll(visited);
            visited.clear();
            nextContainer(world, player, reach);
            return;
        }
        // Erste Runde vorbei, aber wegen der Stapel-Grenze liegt noch Brauchbares in den
        // Kisten und im Inventar ist Platz: dieselben Kisten nochmal, jetzt ohne Grenze.
        if (capped && hitCap && !need.isEmpty() && !visited.isEmpty() && player.getInventory().getEmptySlot() >= 0) {
            capped = false;
            refill = true;
            queue.addAll(visited);
            visited.clear();
            note("  zweite Runde: füllt auf");
            nextContainer(world, player, reach);
            return;
        }
        finish(need.isEmpty() ? "Material geholt" : "Keine Kiste hat den Rest");
    }

    /**
     * Naechste Kiste: erst die, von denen man weiss, dass sie Gebrauchtes haben, dann unbekannte -
     * innerhalb davon immer die naechste vom jetzigen Standort aus (kein Zickzack zwischen Kisten).
     */
    private BlockPos pollNearest(ClientPlayerEntity player) {
        BlockPos best = null;
        int bestRank = Integer.MAX_VALUE;
        double bestD = Double.MAX_VALUE;
        for (BlockPos p : queue) {
            int r = rank.getOrDefault(p, 3);
            double d = distSq(player, p);
            if (r < bestRank || (r == bestRank && d < bestD)) {
                best = p;
                bestRank = r;
                bestD = d;
            }
        }
        queue.remove(best);
        return best;
    }

    private void skip(ClientWorld world, ClientPlayerEntity player, double reach, String why) {
        note("  " + (target == null ? "?" : target.toShortString()) + ": " + why
            + (walker.failReason().isEmpty() ? "" : " / Walker: " + walker.failReason()));
        walker.stop();
        if (phase == Phase.TRANSFER || phase == Phase.WAIT) closeScreen();
        info = "Kiste " + (target == null ? "?" : target.toShortString()) + " übersprungen: " + why;
        nextContainer(world, player, reach);
    }

    private void finish(String msg) {
        note("  -> " + msg + " (+" + fetched + " geholt, " + stored + " eingelagert)");
        phase = Phase.IDLE;
        walker.stop();
        Aim.clear();
        info = msg + " (" + fetched + " geholt, " + stored + " eingelagert)";
    }

    // ------------------------------------------------------------------ Helfer

    private static void closeScreen() {
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        if (player != null && isContainerHandler(player.currentScreenHandler)) player.closeHandledScreen();
    }

    private static boolean isContainerHandler(ScreenHandler h) {
        return h instanceof GenericContainerScreenHandler || h instanceof ShulkerBoxScreenHandler;
    }

    private static int countEmpty(ScreenHandler h, int from, int to) {
        int n = 0;
        for (int i = from; i < to; i++) if (h.slots.get(i).getStack().isEmpty()) n++;
        return n;
    }

    private static boolean hasEmpty(ScreenHandler h, int from, int to) {
        for (int i = from; i < to; i++) if (h.slots.get(i).getStack().isEmpty()) return true;
        return false;
    }

    /** Liegt in der Kiste (Slots 0 bis size) etwas Dringendes, das noch gebraucht wird? */
    private boolean holdsUrgent(ScreenHandler h, int size) {
        for (int i = 0; i < size; i++) {
            ItemStack s = h.slots.get(i).getStack();
            if (s.isEmpty()) continue;
            Item key = MaterialManager.key(s);
            if (urgent.contains(key) && need.getOrDefault(key, 0) > 0) return true;
        }
        return false;
    }

    private static boolean hasAny(Map<Item, Integer> contents, Map<Item, Integer> need) {
        for (Map.Entry<Item, Integer> e : contents.entrySet()) {
            if (e.getValue() > 0 && need.containsKey(MaterialManager.key(e.getKey()))) return true;
        }
        return false;
    }

    private static boolean inReach(ClientPlayerEntity player, BlockPos pos, double reach) {
        return player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= reach * reach;
    }

}
