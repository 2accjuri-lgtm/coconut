package coconut.builder.build;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.path.PathFinder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * "Hochbauen" wie ein Spieler: auf einer Stelle nach unten schauen, springen und im
 * Sprung einen Hilfsblock unter sich setzen - so lange, bis er hoch genug steht. Oben
 * baut der Builder alles, was er von dort erreicht; danach baut er die Saeule Block fuer
 * Block unter sich wieder ab (faellt jeweils nur einen Block, kein Fallschaden).
 *
 * <p>Hier liegen der Zustand und die Suche nach einer passenden Saeule; das Klettern und
 * Abbauen selbst steuert der {@link Builder}.
 */
final class Tower {
    /** RETRACT: vom Laufsteg zur Saeule zurueck und dabei den Steg abbauen, danach DESCEND. */
    enum Phase { NONE, WALK, CLIMB, TOP, RETRACT, DESCEND }

    /** Saeule: Fusszelle unten (steht auf festem Boden) und Anzahl Bloecke. */
    record Plan(BlockPos base, int height) {}

    /** Hoechstens so viele Bloecke hoch. */
    static final int MAX_HEIGHT = 12;
    /** So weit (waagerecht) neben dem Zielblock darf die Saeule stehen. */
    private static final int RADIUS = 3;

    Phase phase = Phase.NONE;
    BlockPos base;
    /** Der Block, fuer den die Saeule gebaut wird - oben kommt er zuerst dran. */
    BlockPos target;
    /** Oben schon einmal angegangen? */
    boolean targetTried;
    /** Block-Y der Fuesse, wenn er oben steht. */
    int topY;
    Item item;
    /** Gesetzte Saeulenbloecke, unten zuerst. */
    final List<BlockPos> blocks = new ArrayList<>();
    /**
     * Laufsteg oben: Hilfsbloecke auf Hoehe des obersten Saeulenblocks, der Reihe nach
     * gesetzt. Statt fuer den naechsten Block herunter- und wieder hochzubauen, tritt er
     * darauf und bleibt oben.
     */
    final List<BlockPos> walkway = new ArrayList<>();
    /** Schritte oben (neue Stegbloecke oder Wechsel auf ein vorhandenes Feld) - begrenzt. */
    int moves;
    /** Neue Stegbloecke seit dem letzten gesetzten Schematic-Block - bringt der Steg nichts, nicht weiter verlaengern. */
    int stepsSincePlace;
    /** Auf dieser Hoehe brachte Verlaengern nichts mehr (kein Hin und Her zwischen Steg und Saeule). */
    int noExtendTop = Integer.MIN_VALUE;
    /** Anlaeufe zurueck zur Saeule vor dem Abstieg. */
    int retractTries;
    /** Von dieser Saeule aus gesetzte Schematic-Bloecke (hat sie etwas gebracht?). */
    int placedHere;
    /** Fuehrt vom Fuss der Saeule ein Weg auf echten Boden? (dann ist die Saeule selbst der Abstieg) */
    boolean baseGrounded;

    // Klettern
    boolean airborne;
    boolean placedThisJump;
    int jumpFromY;
    int failedJumps;
    /** Wie lange das Hochbauen schon laeuft (fuer die Zeitgrenze). */
    int climbTicks;
    // Abbauen
    boolean breakStarted;
    int breakTicks;

    boolean active() { return phase != Phase.NONE; }
    boolean onTop() { return phase == Phase.TOP; }

    void start(Plan p, Item item, BlockPos target) {
        phase = Phase.WALK;
        base = p.base();
        this.target = target;
        targetTried = false;
        topY = p.base().getY() + p.height();
        this.item = item;
        blocks.clear();
        noExtendTop = Integer.MIN_VALUE;
        retractTries = 0;
        stepsSincePlace = 0;
        placedHere = 0;
        baseGrounded = false;
        airborne = false;
        placedThisJump = false;
        failedJumps = 0;
        climbTicks = 0;
        breakStarted = false;
        breakTicks = 0;
    }

    void reset() {
        phase = Phase.NONE;
        target = null;
        blocks.clear();
        walkway.clear();
        moves = 0;
        stepsSincePlace = 0;
        noExtendTop = Integer.MIN_VALUE;
        retractTries = 0;
        airborne = false;
        breakStarted = false;
        breakTicks = 0;
    }

    int height() { return base == null ? 0 : topY - base.getY(); }

    /** Oberster Saeulenblock (auf ihm steht er oben). */
    BlockPos columnTop() { return new BlockPos(base.getX(), topY - 1, base.getZ()); }

    /** Steht er gerade oben auf der Saeule selbst (nicht auf dem Steg)? */
    boolean onColumn(BlockPos feet) { return feet.getX() == base.getX() && feet.getZ() == base.getZ(); }

    /**
     * Saeulen in der Naehe von {@code t}, von deren Spitze aus der Block legal gesetzt
     * werden kann - niedrigste zuerst, bei gleicher Hoehe die naechste. Die Saeule steht
     * auf festem Boden, ihre Zellen und der Kopfraum darueber sind frei und gehoeren nicht
     * zur Schematic.
     */
    /**
     * Warum die letzte Suche ({@link #find}) an den einzelnen Stellen scheiterte - je Stelle der am weitesten
     * gekommene Grund: kein Boden, zu hoch/niedrig, Saeulenzelle belegt, Saeulenzelle gehoert zum Bauplan,
     * kein Klick von oben (auch nicht mit Hilfsblock/seitlich). Nur fuer die Meldung "kein Platz".
     */
    static final int[] lastReject = new int[5];
    static final String[] REJECT_NAMES = {"kein Boden", "Hoehe", "belegt", "Bauplanzelle", "kein Klick"};

    static String rejectSummary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lastReject.length; i++) {
            if (lastReject[i] == 0) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(REJECT_NAMES[i]).append(' ').append(lastReject[i]);
        }
        return sb.toString();
    }

    static List<Plan> find(World world, ClientPlayerEntity player, TargetBlock t, Predicate<BlockPos> schematicWants,
                           Predicate<BlockPos> helperBlocked, int maxBlocks, double reach, Item helperItem) {
        BlockPos tp = t.pos();
        List<Plan> found = new ArrayList<>();
        java.util.Arrays.fill(lastReject, 0);
        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                int stage = 0;
                boolean any = false;
                // Fuesse oben: 1 unter dem Ziel (Auge knapp darueber), auf Zielhoehe, 2 darunter - und fuer
                // Bloecke ohne jede Auflage (schwebende Plattform) 1 darueber direkt daneben (siehe unten).
                for (int dh : new int[] {-1, 0, -2, 1}) {
                    int top = tp.getY() + dh;
                    // Fuss je Hoehe suchen: steht direkt unter der Zielhoehe schon Gebautes, geht ein kurzer Aufsatz
                    // darauf (1 Block) - frueher fiel die ganze Spalte weg, und er lief hinunter, um von ganz unten
                    // hochzubauen (lauf15/16: 38 von 90 Saeulen starteten 2+ Bloecke ueber ihrem Fuss).
                    BlockPos base = groundBelow(world, tp.getX() + dx, top - 1, tp.getZ() + dz);
                    if (base == null) continue;
                    stage = Math.max(stage, 1);
                    int h = top - base.getY();
                    if (h < 1 || h > Math.min(MAX_HEIGHT, maxBlocks)) continue;
                    int blocked = columnBlocked(world, base, top, tp, schematicWants);
                    if (blocked != 0) { stage = Math.max(stage, blocked == 1 ? 2 : 3); continue; }
                    stage = 4;
                    Vec3d feet = new Vec3d(base.getX() + 0.5, top, base.getZ() + 0.5);
                    // Direkt setzbar - oder erst ein Hilfsblock daneben (z.B. Block ohne jeden festen Nachbarn).
                    // Der Klick darf nicht durch die eigene (jetzt noch nicht gebaute) Saeule gehen.
                    boolean ok = PlacementSolver.solveAt(world, player, t, null, feet, true, reach)
                        .map(p -> clearOfColumn(p, feet, base, top)).orElse(false);
                    if (!ok && helperItem != null) {
                        var hp = PlacementSolver.findHelperAt(world, player, t, helperBlocked, helperItem, reach, feet, true);
                        ok = hp.isPresent() && clearOfColumn(hp.get().place(), feet, base, top)
                            && PlacementSolver.solveAt(world, player, t, hp.get().pos(), feet, true, reach)
                                .map(p -> clearOfColumn(p, feet, base, top)).orElse(false);
                    }
                    if (!ok && dh == 1 && Math.abs(dx) + Math.abs(dz) == 1) {
                        // Seitlich an die Saeule setzen: ihr oberster Block liegt direkt neben dem Ziel auf gleicher
                        // Hoehe - oben geduckt an die Kante Richtung Ziel, Klick auf die Seite des Saeulenblocks.
                        BlockPos colTop = new BlockPos(base.getX(), tp.getY(), base.getZ());
                        Vec3d edge = feet.add(-dx * PlacementSolver.EDGE_OFFSET, 0, -dz * PlacementSolver.EDGE_OFFSET);
                        ok = PlacementSolver.solveAt(world, player, t, colTop, edge, false, reach).isPresent();
                    }
                    if (!ok) continue;
                    found.add(new Plan(base, h));
                    any = true;
                    break;
                }
                if (!any) lastReject[stage]++;
            }
        }
        BlockPos feet = player.getBlockPos();
        found.sort(Comparator.comparingInt(Plan::height).thenComparingDouble(p -> p.base().getSquaredDistance(feet)));
        return found;
    }

    /**
     * Geht der Klick dieses Plans (vom Auge oben auf der Saeule bis zum Trefferpunkt) an der
     * Saeule selbst vorbei? Von oben schraeg nach unten verdeckt sonst der eigene Saeulenblock
     * den Blick - das faellt erst auf, wenn er oben steht.
     */
    static boolean clearOfColumn(PlacePlan p, Vec3d feet, BlockPos base, int top) {
        Vec3d eye = feet.add(0, p.sneak() ? PlacementSolver.CROUCH_EYE : PlacementSolver.STAND_EYE, 0);
        net.minecraft.util.math.Box col = new net.minecraft.util.math.Box(base.getX(), base.getY(), base.getZ(),
            base.getX() + 1, top, base.getZ() + 1);
        var hit = col.raycast(eye, p.hit());
        return hit.isEmpty() || hit.get().squaredDistanceTo(p.hit()) < 1e-4; // Klick auf die Saeule selbst ist ok
    }

    /** Erste Zelle von {@code y} abwaerts, in der man auf einem vollen Block steht - oder null. */
    static BlockPos groundBelow(World world, int x, int y, int z) {
        for (int yy = y; yy >= y - MAX_HEIGHT - 2; yy--) {
            BlockPos c = new BlockPos(x, yy, z);
            double f = PathFinder.feetY(world, c);
            if (!Double.isNaN(f)) return f == c.getY() ? c : null; // auf Stufe o.ae.: keine Saeule
            if (!world.getBlockState(c).getCollisionShape(world, c).isEmpty()) return null; // Hindernis
        }
        return null;
    }

    /**
     * Saeulenzellen (base .. top-1) und Kopfraum (top, top+1) frei? Die Saeule darf keine gesperrte
     * Schematic-Position belegen ({@code schematicWants}; leere Bauplan-Zellen, die sie kurz belegen darf, sind
     * dort ausgenommen), und der Zielblock darf nicht in ihr oder im Kopf liegen.
     */
    static boolean columnFree(World world, BlockPos base, int top, BlockPos target, Predicate<BlockPos> schematicWants) {
        return columnBlocked(world, base, top, target, schematicWants) == 0;
    }

    /** 0 = frei, 1 = belegt (Kollision oder Zielblock), 2 = eine Saeulenzelle gehoert zum Bauplan. */
    static int columnBlocked(World world, BlockPos base, int top, BlockPos target, Predicate<BlockPos> schematicWants) {
        int r = 0;
        for (int y = base.getY(); y <= top + 1; y++) {
            BlockPos c = new BlockPos(base.getX(), y, base.getZ());
            if (c.equals(target)) return 1;
            if (!world.getBlockState(c).getCollisionShape(world, c).isEmpty()) return 1;
            if (y < top && schematicWants.test(c)) r = 2;
        }
        return r;
    }
}
