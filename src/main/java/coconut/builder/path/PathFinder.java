package coconut.builder.path;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.BlockView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.Predicate;

/**
 * Eigenstaendige Wegsuche (keine Fremdmod): A* fuer einen Weg zu einem Ziel und Dijkstra
 * ({@link #flood}) fuer "was ist von hier aus wie teuer erreichbar" - daraus waehlt der
 * Builder den guenstigsten Standplatz, statt fuer jeden Kandidaten einzeln zu suchen.
 *
 * <p>Bewegungsmodell: gehen (auch schraeg), bis {@value #STEP} Block steigt Minecraft von
 * selbst, bis {@value #JUMP} wird gesprungen, bis {@value #MAX_FALL} Bloecke fallen; Holztueren
 * und Zauntore in Durchgangsrichtung. Mit echten Standhoehen: auf Stufen, Treppen, Teppichen,
 * Kisten usw. steht man entsprechend hoeher ({@link #feetY}). Die Kosten entsprechen grob der
 * Zeit (1 = ein Block gehen).
 *
 * <p>Jede Suche hat einen eigenen Zellen-Cache ({@link Grid}): jede Zelle wird nur einmal
 * gelesen, auch wenn viele Nachbarn sie abfragen. Fertige Wege werden geglaettet: gerade
 * Strecken ueber ebenen Boden laufen schraeg und ohne Zickzack ({@link #smooth}).
 */
public final class PathFinder {
    private PathFinder() {}

    private static final int MAX_NODES = 12000;
    private static final int ROUTE_NODES = 16000;
    public static final int MAX_FALL = 3;
    /**
     * Notfall (sitzt fest, z.B. oben auf dem Bau ohne Rueckweg): so tief darf ein geplanter Fall dann sein - kostet
     * etwas Leben, ist aber besser als festzusitzen. Nur waehrend der Notausgang-Suche gesetzt.
     */
    public static int escapeFall = 0;
    /** So hoch steigt Minecraft beim Gehen von selbst (Stufe, Treppe). */
    public static final double STEP = 0.6;
    /** So hoch kommt man mit einem Sprung. */
    public static final double JUMP = 1.2;
    /**
     * Die Suche rechnet mit dem Auge ueber der Blockmitte, der Builder mit der
     * echten Augenposition - die weicht horizontal bis ~0,71 ab. Mit diesem
     * Abschlag liegt jedes Ziel sicher in der echten Reichweite.
     */
    private static final double REACH_MARGIN = 0.75;
    /** Ein Teilweg muss mindestens so viel naeher ans Ziel bringen, sonst gilt er als "kein Weg". */
    private static final double MIN_PROGRESS = 2.0;

    // Kosten (1 = ein Block geradeaus gehen)
    private static final double C_WALK = 1.0;
    private static final double C_DIAG = Math.sqrt(2);
    private static final double C_STEP_UP = 1.1;
    private static final double C_JUMP = 1.5;
    private static final double C_JUMP2 = 1.6;
    private static final double C_DOOR = 1.6;
    private static final double C_FALL_PER_BLOCK = 0.5;
    /** Jeder Block Fall ueber eine Stufe hinaus: so teuer wie ein paar Schritte Umweg - von Bau oder Saeule
     *  hinunterspringen sieht aus wie Herunterfallen; nur, wenn es keinen vernuenftigen anderen Weg gibt. */
    private static final double C_DEEP_FALL_PER_BLOCK = 3.0;

    private static double fallCost(double drop) {
        return drop <= 1.05 ? drop * C_FALL_PER_BLOCK : C_FALL_PER_BLOCK + (drop - 1) * C_DEEP_FALL_PER_BLOCK;
    }
    /** Aufschlag fuer einen Schritt durch Wasser (Fuesse nass, Kopf frei). */
    private static final double C_WADE = 1.0;
    /** Untergrenze der Kosten je Block Hoehenunterschied (fuer die Heuristik). */
    private static final double VERTICAL_MIN = 0.8;

    private static final int[][] DIAGONALS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    /**
     * Ergebnis einer Wegsuche. {@code partial}: das Ziel selbst war nicht erreichbar
     * (zu weit, oder dahinter sind die Chunks noch nicht geladen) - der Weg fuehrt so
     * nah wie moeglich heran. Dort angekommen, sucht man einfach weiter.
     */
    public record Path(List<BlockPos> nodes, boolean partial) {}

    // ------------------------------------------------------------------ oeffentliche Suchen

    /** Weg genau auf den Standplatz {@code goal} (Fuesse). Null wenn keiner. Leer = steht schon dort. */
    public static List<BlockPos> findTo(BlockView world, BlockPos start, BlockPos goal) {
        Grid g = new Grid(world);
        int gx = goal.getX(), gy = goal.getY(), gz = goal.getZ();
        Search s = new Search(g, MAX_NODES) {
            @Override boolean goal(Node n) { return n.x == gx && n.y == gy && n.z == gz; }
            @Override double h(int x, int y, int z) { return cellHeuristic(x - gx, y - gy, z - gz); }
        };
        Node end = s.run(start);
        return end == null ? null : smooth(g, start, reconstruct(end));
    }

    /**
     * Weg in Reichweite von {@code target}. Geht das nicht am Stueck (weit weg, oder
     * die Chunks dazwischen sind noch nicht geladen), kommt ein Teilweg so nah wie
     * moeglich heran. Null nur, wenn man dem Ziel gar nicht naeher kommt.
     */
    public static Path findToward(BlockView world, BlockPos start, BlockPos target, double reach) {
        double r = Math.max(1.5, reach - REACH_MARGIN);
        Grid g = new Grid(world);
        Vec3d tc = Vec3d.ofCenter(target);
        Search s = new Search(g, MAX_NODES) {
            @Override boolean goal(Node n) { return inReach(g, n, target, tc, r); }
            @Override double h(int x, int y, int z) { return reachHeuristic(x, y, z, tc, r); }
        };
        Node end = s.run(start);
        if (end != null) return new Path(smooth(g, start, reconstruct(end)), false);
        // Kein ganzer Weg: bis an den Punkt, der dem Ziel am naechsten kommt - aber nur,
        // wenn es dahinter weitergehen kann: das Ziel liegt ausser Sichtweite (Chunks nicht
        // geladen), oder die Suche hat ihre Groessengrenze erreicht (sehr weiter Weg). Ist
        // dagegen alles Erreichbare abgesucht, gibt es wirklich keinen Weg.
        boolean mayContinue = s.hitLimit || (world instanceof net.minecraft.world.World w && !w.isPosLoaded(target));
        Node c = s.closestTo(target);
        if (mayContinue && c != null
            && Math.sqrt(new BlockPos(c.x, c.y, c.z).getSquaredDistance(target)) <= Math.sqrt(start.getSquaredDistance(target)) - MIN_PROGRESS) {
            return new Path(smooth(g, start, reconstruct(c)), true);
        }
        return null;
    }

    /** Liegt das Auge eines Spielers in Zelle {@code n} nah genug am Ziel (und steht er nicht darin)? */
    private static boolean inReach(Grid g, Node n, BlockPos target, Vec3d tc, double r) {
        if (n.x == target.getX() && n.z == target.getZ() && (n.y == target.getY() || n.y + 1 == target.getY())) return false;
        double f = g.feet(n.x, n.y, n.z);
        if (Double.isNaN(f)) f = n.y;
        // Steht er tief in der Zelle (Mulde), ragt der Kopf in die uebernaechste Zelle - dort darf das Ziel nicht sein
        if (n.x == target.getX() && n.z == target.getZ() && n.y + 2 == target.getY() && f + 1.8 > n.y + 2 + 1e-6) return false;
        double ex = n.x + 0.5 - tc.x, ey = f + 1.62 - tc.y, ez = n.z + 0.5 - tc.z;
        return ex * ex + ey * ey + ez * ez <= r * r;
    }

    // ------------------------------------------------------------------ Flutung (Dijkstra)

    /**
     * Alle von {@code start} aus erreichbaren Standzellen mit ihren Laufkosten (bis
     * {@code maxCost} bzw. {@code maxNodes} Zellen). Daraus lassen sich beliebig viele
     * Standplaetze vergleichen und Wege ablesen, ohne jedes Mal neu zu suchen.
     */
    public static Flood flood(BlockView world, BlockPos start, double maxCost, int maxNodes) {
        Grid g = new Grid(world);
        Search s = new Search(g, maxNodes) {
            @Override boolean goal(Node n) { return false; }
            @Override double h(int x, int y, int z) { return 0; }
            @Override boolean prune(double gCost) { return gCost > maxCost; }
        };
        s.run(start);
        return new Flood(g, start, s.nodes, !s.hitLimit && !s.pruned);
    }

    /**
     * Wie viele Standzellen erreicht man von {@code start} aus (hoechstens {@code cap})?
     * Fuer die Einmauer-Pruefung: faellt die Zahl durch einen Block deutlich, schneidet er
     * den Spieler vom Rest ab.
     */
    public static int regionSize(BlockView world, BlockPos start, int cap) {
        Grid g = new Grid(world);
        Search s = new Search(g, cap) {
            @Override boolean goal(Node n) { return false; }
            @Override double h(int x, int y, int z) { return 0; }
        };
        s.run(start);
        return s.expanded;
    }

    /**
     * Kommt man von {@code start} aus zu Fuss aus dem Rechteck (x0..x1, z0..z1) heraus (eine Standzelle ausserhalb)?
     * Fuer die Einmauer-Pruefung im Bau: wer drinnen steht, muss wieder hinaus koennen (Kisten, Rest des Baus).
     * Bei erreichter Knotengrenze: ja (lieber nicht faelschlich blockieren).
     */
    public static boolean reachesOutside(BlockView world, BlockPos start, int x0, int z0, int x1, int z1, int maxNodes) {
        if (start.getX() < x0 || start.getX() > x1 || start.getZ() < z0 || start.getZ() > z1) return true;
        Grid g = new Grid(world);
        Search s = new Search(g, maxNodes) {
            @Override boolean goal(Node n) { return n.x < x0 || n.x > x1 || n.z < z0 || n.z > z1; }
            @Override double h(int x, int y, int z) {
                return Math.min(Math.min(x - x0 + 1, x1 - x + 1), Math.min(z - z0 + 1, z1 - z + 1));
            }
        };
        Node end = s.run(start);
        return end != null || s.hitLimit;
    }

    /**
     * Kommt man von {@code start} aus zu Fuss (Faelle bis 3, kein Fallschaden) auf echten Boden ausserhalb des
     * Rechtecks - eine Standzelle draussen, deren Boden {@code natural} ist (kein Bau-, Hilfs- oder Saeulenblock)?
     * Anders als {@link #reachesOutside} zaehlt ein Treppenrest oder Saeulenkopf draussen in der Hoehe nicht.
     * 1 = ja, 0 = nein, -1 = unklar (Knotengrenze erreicht).
     */
    public static int reachesGround(BlockView world, BlockPos start, int x0, int z0, int x1, int z1,
                                    java.util.function.Predicate<BlockPos> natural, int maxNodes) {
        Grid g = new Grid(world);
        Search s = new Search(g, maxNodes) {
            @Override boolean goal(Node n) {
                return (n.x < x0 || n.x > x1 || n.z < z0 || n.z > z1) && natural.test(new BlockPos(n.x, n.y - 1, n.z));
            }
            @Override double h(int x, int y, int z) {
                return Math.max(0, Math.min(Math.min(x - x0 + 1, x1 - x + 1), Math.min(z - z0 + 1, z1 - z + 1)));
            }
        };
        Node end = s.run(start);
        return end != null ? 1 : s.hitLimit ? -1 : 0;
    }

    /** Ergebnis einer Flutung: Kosten und Wege zu allen erreichten Zellen. */
    public static final class Flood {
        private final Grid grid;
        private final BlockPos start;
        private final Long2ObjectOpenHashMap<Node> nodes;
        private final boolean complete;

        private Flood(Grid grid, BlockPos start, Long2ObjectOpenHashMap<Node> nodes, boolean complete) {
            this.grid = grid;
            this.start = start;
            this.nodes = nodes;
            this.complete = complete;
        }

        public BlockPos start() { return start; }
        /** Wurde alles Erreichbare erfasst (keine Kosten- oder Groessengrenze erreicht)? */
        public boolean complete() { return complete; }
        public int size() { return nodes.size(); }

        /** Erreicht (mit fertig berechneten Kosten)? */
        public boolean reached(BlockPos p) {
            Node n = nodes.get(p.asLong());
            return n != null && n.closed;
        }

        /** Laufkosten bis {@code p} oder unendlich. */
        public double cost(BlockPos p) {
            Node n = nodes.get(p.asLong());
            return n != null && n.closed ? n.g : Double.POSITIVE_INFINITY;
        }

        /** Geglaetteter Weg nach {@code p} (leer = steht schon dort), oder null wenn nicht erreicht. */
        public List<BlockPos> path(BlockPos p) {
            Node n = nodes.get(p.asLong());
            if (n == null || !n.closed) return null;
            return smooth(grid, start, reconstruct(n));
        }

        /** Alle erreichten Zellen im Quader (Weltkoordinaten, inklusive). */
        public List<BlockPos> reachedIn(int x0, int y0, int z0, int x1, int y1, int z1) {
            List<BlockPos> out = new ArrayList<>();
            long span = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
            if (span <= nodes.size()) {
                for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
                    Node n = nodes.get(BlockPos.asLong(x, y, z));
                    if (n != null && n.closed) out.add(new BlockPos(x, y, z));
                }
            } else {
                for (Node n : nodes.values()) {
                    if (n.closed && n.x >= x0 && n.x <= x1 && n.y >= y0 && n.y <= y1 && n.z >= z0 && n.z <= z1) {
                        out.add(new BlockPos(n.x, n.y, n.z));
                    }
                }
            }
            return out;
        }

        /** Fusshoehe (absolut) in einer Zelle - aus dem Cache der Flutung. */
        public double feet(BlockPos p) { return grid.feet(p.getX(), p.getY(), p.getZ()); }
    }

    // ------------------------------------------------------------------ Weg bauen

    /** Ein Schritt, den ein gebauter Weg braucht: Boden setzen ({@code place}) oder Block wegraeumen. */
    /**
     * Ein Bau-Schritt eines Weges: Block setzen oder wegraeumen. {@code from} = die Wegstelle, von der aus
     * er geplant ist (dort muss er stehen) - null, wenn es egal ist.
     */
    public record RouteAction(BlockPos pos, boolean place, BlockPos from) {
        public RouteAction(BlockPos pos, boolean place) { this(pos, place, null); }
    }

    /** Weg mit Bau-Schritten (in Reihenfolge des Weges). */
    public record Route(List<BlockPos> nodes, List<RouteAction> actions) {}

    private static final double PLACE_COST = 3.0;
    private static final double DIG_COST = 4.0;

    /**
     * Wie {@link #findToward}, aber wo kein Fussweg geht, darf der Weg auch Boden bekommen
     * (Hilfsblock in eine Luecke, {@code mayPlace}) oder durch Hindernisse fuehren, die man
     * wegraeumen darf ({@code mayBreak}). Beides kostet mehr als Gehen, wird also nur genommen,
     * wenn es sonst nicht geht. Null, wenn auch so kein Weg existiert.
     */
    public static Route findRoute(BlockView world, BlockPos start, BlockPos target, double reach,
                                  Predicate<BlockPos> mayPlace, Predicate<BlockPos> mayBreak) {
        double r = Math.max(1.5, reach - REACH_MARGIN);
        Grid g = new Grid(world);
        Vec3d tc = Vec3d.ofCenter(target);
        Search s = new Search(g, ROUTE_NODES) {
            @Override boolean goal(Node n) { return inReach(g, n, target, tc, r); }
            @Override double h(int x, int y, int z) { return reachHeuristic(x, y, z, tc, r); }
            @Override void extraMoves(Node from, MoveSink out) { buildMoves(g, from, mayPlace, mayBreak, out); }
        };
        Node end = s.run(start);
        if (end == null) return null;
        List<BlockPos> nodes = new ArrayList<>();
        List<RouteAction> actions = new ArrayList<>();
        for (Node n : chain(end)) {
            nodes.add(new BlockPos(n.x, n.y, n.z));
            if (n.via == null) continue;
            // Jeder Schritt gehoert zum Zug von der vorigen Wegstelle aus - von dort ist er geplant.
            BlockPos from = new BlockPos(n.parent.x, n.parent.y, n.parent.z);
            for (RouteAction a : n.via) actions.add(new RouteAction(a.pos(), a.place(), from));
        }
        return new Route(nodes, actions);
    }

    /** Was der Weg bis {@code n} schon setzt (die Welt kennt diese Bloecke noch nicht). */
    private static java.util.Set<Long> placedOnChain(Node n) {
        java.util.Set<Long> out = new java.util.HashSet<>();
        for (Node c = n; c != null; c = c.parent) {
            if (c.via == null) continue;
            for (RouteAction a : c.via) if (a.place()) out.add(a.pos().asLong());
        }
        return out;
    }

    /** Zusaetzliche Zuege mit Bau-Schritten: Luecke ueberbruecken, Stufe setzen, Hindernis wegraeumen. */
    private static void buildMoves(Grid g, Node from, Predicate<BlockPos> mayPlace, Predicate<BlockPos> mayBreak, MoveSink out) {
        int x = from.x, y = from.y, z = from.z;
        java.util.Set<Long> own = placedOnChain(from);
        for (Direction d : HORIZONTAL) {
            int lx = x + d.getOffsetX(), lz = z + d.getOffsetZ();
            if (own.contains(BlockPos.asLong(lx, y, lz)) || own.contains(BlockPos.asLong(lx, y + 1, lz))) continue;
            boolean freeLow = g.free(lx, y, lz), freeHigh = g.free(lx, y + 1, lz);
            // Luecke: dort ist kein Boden - einen Block als Boden setzen
            if (freeLow && freeHigh && Double.isNaN(g.feet(lx, y, lz))) {
                BlockPos floor = new BlockPos(lx, y - 1, lz);
                BlockState fs = g.state(lx, y - 1, lz);
                if ((fs.isAir() || fs.isReplaceable()) && fs.getFluidState().isEmpty() && !hazard(fs) && mayPlace.test(floor)) {
                    out.accept(lx, y, lz, 1.0 + PLACE_COST, List.of(new RouteAction(floor, true)));
                }
            }
            // Stufe hoch: Block in die Nachbarzelle setzen (falls dort keiner ist), Platz fuer
            // Sprung und Kopf freiraeumen, hinaufspringen - so kommt er aus jedem Loch heraus.
            if (Double.isNaN(g.feet(lx, y + 1, lz)) && !own.contains(BlockPos.asLong(lx, y + 2, lz)) && !own.contains(BlockPos.asLong(x, y + 2, z))) {
                List<RouteAction> a = new ArrayList<>();
                double cost = 1.5;
                boolean ok = true;
                int[][] cells = {{x, y + 2, z}, {lx, y + 2, lz}, {lx, y + 1, lz}};
                for (int[] c : cells) {
                    if (g.free(c[0], c[1], c[2])) continue;
                    BlockPos cp = new BlockPos(c[0], c[1], c[2]);
                    if (!mayBreak.test(cp)) { ok = false; break; }
                    a.add(new RouteAction(cp, false));
                    cost += DIG_COST;
                }
                if (ok && !g.fullTop(lx, y, lz)) {
                    BlockState ls = g.state(lx, y, lz);
                    BlockPos lp = new BlockPos(lx, y, lz);
                    // Die Stufe braucht etwas zum Anklicken (darunter oder seitlich) - frei in der Luft geht sie nicht.
                    if ((ls.isAir() || ls.isReplaceable()) && ls.getFluidState().isEmpty() && !hazard(ls) && mayPlace.test(lp)
                        && clickable(g, lx, y, lz, x, z)) {
                        a.add(new RouteAction(lp, true));
                        cost += PLACE_COST;
                    } else ok = false;
                }
                if (ok && !a.isEmpty() && !hazard(g.state(x, y + 2, z))) out.accept(lx, y + 1, lz, cost, a);
            }
            // Stufe hinunter: neben ihm eine Ebene tiefer ist kein Boden - einen Block als Boden dorthin setzen
            // (angeklickt an einem festen Nachbarn, z.B. der Aussenwand unter seinem Standblock) und hinuntersteigen.
            // So baut er sich eine Treppe an der Wand hinunter, statt zu springen.
            if (freeLow && freeHigh && g.free(lx, y - 1, lz) && Double.isNaN(g.feet(lx, y - 1, lz))
                && !own.contains(BlockPos.asLong(lx, y - 1, lz)) && !own.contains(BlockPos.asLong(lx, y - 2, lz))) {
                BlockState fs = g.state(lx, y - 2, lz);
                BlockPos floor = new BlockPos(lx, y - 2, lz);
                if ((fs.isAir() || fs.isReplaceable()) && fs.getFluidState().isEmpty() && !hazard(fs) && mayPlace.test(floor)
                    && clickableBelow(g, lx, y - 2, lz)) {
                    out.accept(lx, y - 1, lz, 2.0 + PLACE_COST, List.of(new RouteAction(floor, true)));
                }
            }
            // Hindernis auf Fuss- oder Kopfhoehe: wegraeumen, wenn darunter Boden ist
            if ((!freeLow || !freeHigh) && g.floorUnder(lx, y, lz)) {
                BlockPos low = new BlockPos(lx, y, lz), high = low.up();
                boolean okLow = freeLow || mayBreak.test(low);
                boolean okHigh = freeHigh || mayBreak.test(high);
                if (okLow && okHigh) {
                    List<RouteAction> a = new ArrayList<>();
                    if (!freeHigh) a.add(new RouteAction(high, false));
                    if (!freeLow) a.add(new RouteAction(low, false));
                    out.accept(lx, y, lz, 1.0 + DIG_COST * a.size(), a);
                }
            }
            // Hindernis wegraeumen und dahinter hinunter (kein Boden direkt darunter, aber hoechstens
            // MAX_FALL tiefer): z.B. raus aus einem Kanal, dessen Ende ein eigener Wegblock zumacht.
            if ((!freeLow || !freeHigh) && !g.floorUnder(lx, y, lz)) {
                BlockPos low = new BlockPos(lx, y, lz), high = low.up();
                boolean okLow = freeLow || mayBreak.test(low);
                boolean okHigh = freeHigh || mayBreak.test(high);
                if (okLow && okHigh) {
                    for (int dy = 1; dy <= MAX_FALL; dy++) {
                        int ly = y - dy;
                        if (!g.free(lx, ly, lz)) break;               // dazwischen etwas im Weg
                        if (Double.isNaN(g.feet(lx, ly, lz))) continue; // hier noch kein Stand - tiefer
                        List<RouteAction> a = new ArrayList<>();
                        if (!freeHigh) a.add(new RouteAction(high, false));
                        if (!freeLow) a.add(new RouteAction(low, false));
                        out.accept(lx, ly, lz, 1.0 + dy + DIG_COST * a.size(), a);
                        break;
                    }
                }
            }
        }
    }

    /**
     * Hat die Zelle (x, y, z) einen festen Nachbarn, an den man einen Block klicken kann? Die Spalte
     * {@code (fromX, fromZ)} zaehlt nicht - dort steht der Spieler (Fuss- und Kopfhoehe sind frei).
     */
    private static boolean clickable(Grid g, int x, int y, int z, int fromX, int fromZ) {
        for (Direction d : Direction.values()) {
            int nx = x + d.getOffsetX(), ny = y + d.getOffsetY(), nz = z + d.getOffsetZ();
            if (nx == fromX && nz == fromZ && ny >= y) continue;
            if (d == Direction.UP) continue; // darueber soll er ja stehen
            BlockState n = g.state(nx, ny, nz);
            if (!n.isAir() && !n.isReplaceable() && n.getFluidState().isEmpty()) return true;
        }
        return false;
    }

    /** Hat die Zelle einen festen Nachbarn (nicht darueber - dort soll er stehen), an den man einen Block klicken kann? */
    private static boolean clickableBelow(Grid g, int x, int y, int z) {
        for (Direction d : Direction.values()) {
            if (d == Direction.UP) continue;
            BlockState n = g.state(x + d.getOffsetX(), y + d.getOffsetY(), z + d.getOffsetZ());
            if (!n.isAir() && !n.isReplaceable() && n.getFluidState().isEmpty()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Suchkern

    private interface MoveSink {
        void accept(int x, int y, int z, double cost, List<RouteAction> via);
    }

    private static final class Node {
        final int x, y, z;
        double g = Double.POSITIVE_INFINITY;
        Node parent;
        boolean closed;
        List<RouteAction> via;

        Node(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
    }

    /** Eintrag in der Warteschlange (veraltete Eintraege werden beim Herausnehmen uebersprungen). */
    private record Entry(Node node, double f, double g) implements Comparable<Entry> {
        @Override public int compareTo(Entry o) {
            int c = Double.compare(f, o.f);
            return c != 0 ? c : Double.compare(o.g, g); // bei Gleichstand der tiefere zuerst
        }
    }

    /** A* bzw. Dijkstra (h = 0) ueber das Bewegungsmodell, mit geschlossener Menge. */
    private abstract static class Search {
        final Grid grid;
        final Long2ObjectOpenHashMap<Node> nodes = new Long2ObjectOpenHashMap<>();
        final PriorityQueue<Entry> open = new PriorityQueue<>();
        final int maxNodes;
        int expanded;
        boolean hitLimit;
        boolean pruned;
        private Node current;

        Search(Grid grid, int maxNodes) {
            this.grid = grid;
            this.maxNodes = maxNodes;
        }

        abstract boolean goal(Node n);
        abstract double h(int x, int y, int z);
        boolean prune(double g) { return false; }
        void extraMoves(Node from, MoveSink out) {}

        Node node(int x, int y, int z) {
            long k = BlockPos.asLong(x, y, z);
            Node n = nodes.get(k);
            if (n == null) { n = new Node(x, y, z); nodes.put(k, n); }
            return n;
        }

        Node run(BlockPos start) {
            Node s = node(start.getX(), start.getY(), start.getZ());
            s.g = 0;
            open.add(new Entry(s, h(s.x, s.y, s.z), 0));
            MoveSink sink = this::relax;
            while (!open.isEmpty()) {
                Entry e = open.poll();
                Node cur = e.node();
                if (cur.closed || e.g() > cur.g + 1e-9) continue; // veraltet
                if (prune(cur.g)) { pruned = true; break; }
                cur.closed = true;
                if (goal(cur)) return cur;
                if (++expanded >= maxNodes) { hitLimit = true; break; }
                current = cur;
                expand(grid, cur.x, cur.y, cur.z, sink);
                extraMoves(cur, sink);
            }
            return null;
        }

        private void relax(int x, int y, int z, double cost, List<RouteAction> via) {
            Node n = node(x, y, z);
            if (n.closed) return;
            if (grid.wet(x, y, z)) cost += C_WADE; // im Wasser geht es langsamer
            double ng = current.g + cost;
            if (ng >= n.g - 1e-9) return;
            n.g = ng;
            n.parent = current;
            n.via = via;
            open.add(new Entry(n, ng + h(x, y, z), ng));
        }

        /** Unter den abgesuchten Zellen die dem Ziel naechste (bei Gleichstand die billigere). */
        Node closestTo(BlockPos target) {
            Node best = null;
            double bestD = Double.MAX_VALUE;
            for (Node n : nodes.values()) {
                if (!n.closed) continue;
                double dx = n.x - target.getX(), dy = n.y - target.getY(), dz = n.z - target.getZ();
                double d = dx * dx + dy * dy + dz * dz;
                if (d < bestD - 1e-9 || (Math.abs(d - bestD) <= 1e-9 && best != null && n.g < best.g)) {
                    bestD = d;
                    best = n;
                }
            }
            return best;
        }
    }

    /** Zulaessige Schaetzung zu einer Zielzelle: schraeg gehen + Mindestkosten fuer die Hoehe. */
    private static double cellHeuristic(int dx, int dy, int dz) {
        int ax = Math.abs(dx), az = Math.abs(dz);
        double flat = Math.max(ax, az) + (C_DIAG - 1) * Math.min(ax, az);
        return Math.max(flat, VERTICAL_MIN * Math.abs(dy));
    }

    /** Schaetzung bis "in Reichweite": Abstand des Auges zum Ziel minus Reichweite. */
    private static double reachHeuristic(int x, int y, int z, Vec3d tc, double r) {
        double dx = x + 0.5 - tc.x, dy = y + 1.62 - tc.y, dz = z + 0.5 - tc.z;
        return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - r);
    }

    private static List<Node> chain(Node end) {
        List<Node> out = new ArrayList<>();
        for (Node n = end; n != null && n.parent != null; n = n.parent) out.add(n);
        Collections.reverse(out);
        return out;
    }

    private static List<BlockPos> reconstruct(Node end) {
        List<BlockPos> path = new ArrayList<>();
        for (Node n : chain(end)) path.add(new BlockPos(n.x, n.y, n.z));
        return path;
    }

    // ------------------------------------------------------------------ Bewegungsmodell

    private static void expand(Grid g, int x, int y, int z, MoveSink out) {
        double fromFeet = g.feet(x, y, z);
        if (Double.isNaN(fromFeet)) fromFeet = y;
        Direction.Axis doorAxis = g.doorAxis(x, y, z); // steht in einer Tuer: nur hindurch, nicht seitlich
        for (Direction d : HORIZONTAL) {
            if (doorAxis != null && d.getAxis() != doorAxis) continue;
            int lx = x + d.getOffsetX(), lz = z + d.getOffsetZ();

            // Tuer oder Zauntor (Holz): hindurch, wenn man in Durchgangsrichtung kommt - notfalls
            // oeffnet der Laeufer sie vorher.
            Direction.Axis ax = g.doorAxis(lx, y, lz);
            if (ax != null) {
                if (ax == d.getAxis() && g.floorUnder(lx, y, lz) && Math.abs(y - fromFeet) <= STEP) out.accept(lx, y, lz, C_DOOR, null);
                continue;
            }

            // gleiche Zellenhoehe: gehen (auch kleine Stufe hoch/runter), hoehere Stufe springen
            double f = g.feet(lx, y, lz);
            if (!Double.isNaN(f)) {
                // In eine Mulde hinein oder aus ihr heraus geht es ueber den Rand (Huerde, Kopfraum in beiden Spalten)
                double rH = g.rim(x, y, z), rT = g.rim(lx, y, lz);
                boolean overRim = !Double.isNaN(rH) || !Double.isNaN(rT);
                double hurdle = f;
                if (!Double.isNaN(rH)) hurdle = Math.max(hurdle, rH);
                if (!Double.isNaN(rT)) hurdle = Math.max(hurdle, rT);
                if (!overRim || (g.free(x, y + 2, z) && g.free(lx, y + 2, lz))) {
                    double rise = hurdle - fromFeet;
                    if (rise <= STEP) { out.accept(lx, y, lz, overRim ? C_STEP_UP : C_WALK, null); continue; }
                    if (rise <= JUMP && g.jumpRoom(x, y, z, fromFeet)) { out.accept(lx, y, lz, C_JUMP, null); continue; }
                }
            }
            // eine Zelle hoeher (Treppe, Block, Stufe -> Block)
            double fu = g.feet(lx, y + 1, lz);
            if (!Double.isNaN(fu)) {
                double rise = fu - fromFeet;
                if (rise <= STEP) { out.accept(lx, y + 1, lz, C_STEP_UP, null); continue; }
                if (rise <= JUMP && g.jumpRoom(x, y, z, fromFeet)) { out.accept(lx, y + 1, lz, C_JUMP, null); continue; }
            }
            // zwei Zellen hoeher - nur erreichbar, wenn er selbst schon hoeher in seiner Zelle
            // steht (Seelensand, Kiste, Stufe): z.B. von Seelensand (0,875) auf einen 2 hohen Rand
            if (fromFeet - y > 0.2 && Double.isNaN(fu)) {
                double f2 = g.feet(lx, y + 2, lz);
                if (!Double.isNaN(f2) && f2 - fromFeet <= JUMP && g.jumpRoom(x, y, z, fromFeet)) {
                    out.accept(lx, y + 2, lz, C_JUMP2, null);
                    continue;
                }
            }
            // fallen (bis MAX_FALL): Koerper muss erst in die Nachbarspalte passen
            if (!g.free(lx, y, lz) || !g.free(lx, y + 1, lz)) continue;
            double rimHere = g.rim(x, y, z);
            if (!Double.isNaN(rimHere)) {
                // aus einer Mulde heraus: ueber den Rand, mit Kopfraum
                if (!g.free(x, y + 2, z) || !g.free(lx, y + 2, lz)) continue;
                if (rimHere - fromFeet > STEP && !g.jumpRoom(x, y, z, fromFeet)) continue;
            } else if (fromFeet + 1.8 > y + 2 + 1e-6 && !g.free(lx, y + 2, lz)) continue;
            for (int drop = 1; drop <= Math.max(MAX_FALL, escapeFall); drop++) {
                double fd = g.feet(lx, y - drop, lz);
                if (!Double.isNaN(fd)) {
                    // Ackerboden zertritt man, wenn man mehr als einen halben Block darauf faellt.
                    if (fromFeet - fd <= 0.5 || !g.onFarmland(lx, y - drop, lz)) {
                        out.accept(lx, y - drop, lz, C_WALK + fallCost(fromFeet - fd), null);
                    }
                    break;
                }
                if (!g.free(lx, y - drop, lz)) break; // Fallweg blockiert
            }
        }
        // schraeg gehen: nur auf ebenem Grund, und beide Ecken muessen ebenfalls begehbar sein
        // (sonst schrammt er an einer Kante entlang oder rutscht in ein Loch)
        if (doorAxis == null) {
            for (int[] dd : DIAGONALS) {
                if (!Double.isNaN(g.rim(x, y, z)) || !Double.isNaN(g.rim(x + dd[0], y, z + dd[1]))) continue; // Mulde: nur gerade
                if (!g.sameLevel(x + dd[0], y, z + dd[1], fromFeet)) continue;
                if (!g.sameLevel(x + dd[0], y, z, fromFeet) || !g.sameLevel(x, y, z + dd[1], fromFeet)) continue;
                out.accept(x + dd[0], y, z + dd[1], C_DIAG, null);
            }
        }
    }

    // ------------------------------------------------------------------ Glaetten

    /** So weit (Wegpunkte) wird hoechstens in einem Stueck abgekuerzt. */
    private static final int MAX_SHORTCUT = 24;
    private static final double SAMPLE = 0.25;
    /** Halbe Breite der Spieler-Hitbox. */
    private static final double HALF_WIDTH = 0.3;

    /**
     * Wege abkuerzen: wo man auf ebenem Boden geradeaus von einem Wegpunkt zu einem spaeteren
     * kommt (die ganze Hitbox immer ueber begehbarem Boden gleicher Hoehe, nirgends Hindernis
     * oder Kante), faellt alles dazwischen weg - so laeuft er schraeg statt im Zickzack.
     * Spruenge, Stufen und Tueren bleiben Wegpunkte.
     */
    static List<BlockPos> smooth(Grid g, BlockPos start, List<BlockPos> path) {
        if (path.size() <= 1) return path;
        List<BlockPos> pts = new ArrayList<>(path.size() + 1);
        pts.add(start);
        pts.addAll(path);
        List<BlockPos> out = new ArrayList<>();
        int i = 0;
        while (i < pts.size() - 1) {
            BlockPos a = pts.get(i);
            int best = i + 1;
            double fa = g.feet(a.getX(), a.getY(), a.getZ());
            if (!Double.isNaN(fa)) {
                for (int k = i + 2; k < pts.size() && k - i <= MAX_SHORTCUT; k++) {
                    BlockPos b = pts.get(k);
                    BlockPos prev = pts.get(k - 1);
                    if (b.getY() != a.getY() || prev.getY() != a.getY()) break;
                    if (!g.sameLevel(b.getX(), b.getY(), b.getZ(), fa)) break;
                    if (!lineClear(g, a, b, fa)) continue; // weiter hinten kann es wieder frei sein
                    best = k;
                }
            }
            out.add(pts.get(best));
            i = best;
        }
        return out;
    }

    /** Laesst sich von der Mitte von {@code a} zur Mitte von {@code b} geradeaus gehen? */
    private static boolean lineClear(Grid g, BlockPos a, BlockPos b, double feet) {
        double ax = a.getX() + 0.5, az = a.getZ() + 0.5, bx = b.getX() + 0.5, bz = b.getZ() + 0.5;
        double len = Math.hypot(bx - ax, bz - az);
        int steps = Math.max(1, (int) Math.ceil(len / SAMPLE));
        int y = a.getY();
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            double px = ax + (bx - ax) * t, pz = az + (bz - az) * t;
            for (int cx = -1; cx <= 1; cx += 2) {
                for (int cz = -1; cz <= 1; cz += 2) {
                    int x = (int) Math.floor(px + cx * HALF_WIDTH), z = (int) Math.floor(pz + cz * HALF_WIDTH);
                    if (!g.sameLevel(x, y, z, feet) || g.doorAxis(x, y, z) != null) return false;
                }
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ Zellen-Cache

    /** Zellen-Cache fuer eine Suche: jede Zelle wird nur einmal gelesen. */
    static final class Grid {
        private static final double UNKNOWN = Double.NEGATIVE_INFINITY;
        final BlockView world;
        private final Long2DoubleOpenHashMap feet = new Long2DoubleOpenHashMap();
        private final Long2ByteOpenHashMap free = new Long2ByteOpenHashMap();
        private final BlockPos.Mutable m = new BlockPos.Mutable();

        Grid(BlockView world) {
            this.world = world;
            feet.defaultReturnValue(UNKNOWN);
        }

        BlockState state(int x, int y, int z) {
            return world.getBlockState(m.set(x, y, z));
        }

        /** Leer (kein Hindernis zum Durchgehen) und ungefaehrlich. */
        boolean free(int x, int y, int z) {
            long k = BlockPos.asLong(x, y, z);
            byte b = free.get(k);
            if (b != 0) return b == 1;
            m.set(x, y, z);
            BlockState s = world.getBlockState(m);
            boolean f = !hazard(s) && s.getCollisionShape(world, m).isEmpty();
            free.put(k, f ? (byte) 1 : (byte) 2);
            return f;
        }

        /** Siehe {@link PathFinder#feetY} - hier mit Cache. */
        double feet(int x, int y, int z) {
            long k = BlockPos.asLong(x, y, z);
            double v = feet.get(k);
            if (v != UNKNOWN) return v;
            v = computeFeet(x, y, z);
            feet.put(k, v);
            return v;
        }

        private double computeFeet(int x, int y, int z) {
            m.set(x, y, z);
            BlockState here = world.getBlockState(m);
            if (hazard(here)) return Double.NaN;
            VoxelShape hs = here.getCollisionShape(world, m);
            double f;
            if (hs.isEmpty()) {
                m.set(x, y - 1, z);
                BlockState below = world.getBlockState(m);
                if (hazard(below)) return Double.NaN;
                VoxelShape bs = below.getCollisionShape(world, m);
                if (bs.isEmpty()) return Double.NaN;
                double top = bs.getMax(Direction.Axis.Y);
                // Zaun/Mauer (1,5 hoch) oder zu niedrig (dann steht man in der Zelle darunter)
                if (top < 0.99 || top > 1.01 || !carries(bs, top)) return Double.NaN;
                f = y;
            } else {
                // Massgeblich ist die hoechste Flaeche unter der Spielermitte - bei Trichter, Kessel oder Komposter liegt
                // sie in der Mulde (der Rand ist hoeher, aber nur aussen). Nichts unter der Mitte (Tuer, Leiter): kein Stand.
                double top = centerTop(hs);
                if (Double.isNaN(top) || top >= 0.99) return Double.NaN; // voller Block: darin steht man nicht
                f = y + top;
                // In die Mulde kommt man nur ueber den Rand (Kopf bis y+2,8): darueber muss frei sein
                if (hs.getMax(Direction.Axis.Y) > top + 1e-3 && !free(x, y + 2, z)) return Double.NaN;
            }
            if (!free(x, y + 1, z)) return Double.NaN;
            if (f + 1.8 > y + 2 + 1e-6 && !free(x, y + 2, z)) return Double.NaN;
            // Kopf unter Wasser: dort geht die Luft aus - kein Stand- und kein Wegfeld.
            int eyeY = (int) Math.floor(f + 1.62);
            if (!state(x, eyeY, z).getFluidState().isEmpty()) return Double.NaN;
            return f;
        }

        /** Mulde (Trichter, Kessel, Komposter): absolute Oberkante des Rands, sonst NaN. */
        double rim(int x, int y, int z) {
            m.set(x, y, z);
            VoxelShape hs = world.getBlockState(m).getCollisionShape(world, m);
            if (hs.isEmpty()) return Double.NaN;
            double top = centerTop(hs), max = hs.getMax(Direction.Axis.Y);
            return !Double.isNaN(top) && max > top + 1e-3 ? y + max : Double.NaN;
        }

        /** Steht man hier im Wasser (Fuesse)? Dort geht es langsamer voran. */
        boolean wet(int x, int y, int z) {
            return !state(x, y, z).getFluidState().isEmpty();
        }

        boolean sameLevel(int x, int y, int z, double f) {
            double v = feet(x, y, z);
            return !Double.isNaN(v) && Math.abs(v - f) < 0.01;
        }

        /** Platz fuer einen Sprung: ueber dem Kopf bis zur Sprunghoehe frei. */
        boolean jumpRoom(int x, int y, int z, double fromFeet) {
            // Kopf steigt bis ~Fuesse + 3 (1,8 Koerper + gut 1 Block Hub)
            int top = (int) Math.floor(fromFeet + 3.0 - 1e-6);
            for (int yy = y + 2; yy <= top; yy++) if (!free(x, yy, z)) return false;
            return true;
        }

        /** Fester Boden (Oberkante ganz oben) unter der Zelle? */
        boolean floorUnder(int x, int y, int z) {
            m.set(x, y - 1, z);
            VoxelShape bs = world.getBlockState(m).getCollisionShape(world, m);
            if (bs.isEmpty()) return false;
            double top = bs.getMax(Direction.Axis.Y);
            return top > 0.99 && top < 1.01;
        }

        /** Ist der Block oben voll abgeschlossen (taugt als Stufe)? */
        boolean fullTop(int x, int y, int z) {
            m.set(x, y, z);
            VoxelShape bs = world.getBlockState(m).getCollisionShape(world, m);
            if (bs.isEmpty()) return false;
            double top = bs.getMax(Direction.Axis.Y);
            return top > 0.99 && top < 1.01 && carries(bs, top);
        }

        Direction.Axis doorAxis(int x, int y, int z) {
            if (doorStuck(x, y, z)) return null; // ging eben nicht auf: wie eine Wand
            return PathFinder.doorAxis(state(x, y, z));
        }

        boolean onFarmland(int x, int y, int z) {
            return state(x, y, z).isOf(Blocks.FARMLAND) || state(x, y - 1, z).isOf(Blocks.FARMLAND);
        }
    }

    // ------------------------------------------------------------------ oeffentliche Einzelabfragen

    /** Wo der Spieler steht, wenn er mittig in Zelle {@code feet} steht (mit echter Fusshoehe). */
    public static Vec3d standPos(BlockView world, BlockPos feet) {
        double y = feetY(world, feet);
        return new Vec3d(feet.getX() + 0.5, Double.isNaN(y) ? feet.getY() : y, feet.getZ() + 0.5);
    }

    /** Steht man in dieser Zelle auf Ackerboden (den man durch Springen/Fallen zertreten wuerde)? */
    public static boolean onFarmland(BlockView world, BlockPos feet) {
        return world.getBlockState(feet).isOf(Blocks.FARMLAND) || world.getBlockState(feet.down()).isOf(Blocks.FARMLAND);
    }

    /** Kommt man aus dieser Zelle irgendwohin (gehen, springen, fallen)? */
    public static boolean hasExit(BlockView world, BlockPos cell) {
        Grid g = new Grid(world);
        boolean[] any = {false};
        expand(g, cell.getX(), cell.getY(), cell.getZ(), (x, y, z, c, v) -> any[0] = true);
        return any[0];
    }

    /**
     * Achse, in der man durch eine Holztuer (untere Haelfte) oder ein Zauntor in dieser Zelle
     * hindurchgeht - oder null. Eisentueren gehen nicht per Hand auf.
     */
    public static Direction.Axis doorAxis(BlockView world, BlockPos cell) {
        return doorAxis(world.getBlockState(cell));
    }

    private static Direction.Axis doorAxis(BlockState s) {
        if (s.getBlock() instanceof DoorBlock) {
            if (!DoorBlock.canOpenByHand(s) || s.get(DoorBlock.HALF) != DoubleBlockHalf.LOWER) return null;
            return s.get(DoorBlock.FACING).getAxis();
        }
        if (s.getBlock() instanceof FenceGateBlock) return s.get(FenceGateBlock.FACING).getAxis();
        return null;
    }

    /**
     * Tueren, die der Laeufer eben nicht aufbekam (Zeitpunkt in ms) - gelten so lange fuer die Wegsuche als zu. Sonst plant
     * jeder Weg wieder hindurch, und "kommt nicht hinaus" (Notausgang) greift nie (holdout2 shuttle lauf18: 7000 Ticks).
     */
    private static final java.util.Map<Long, Long> stuckDoors = new java.util.HashMap<>();
    private static final long DOOR_STUCK_MS = 60_000;

    public static void markDoorStuck(BlockPos door) {
        stuckDoors.put(door.asLong(), System.currentTimeMillis());
    }

    static boolean doorStuck(int x, int y, int z) {
        if (stuckDoors.isEmpty()) return false;
        Long at = stuckDoors.get(BlockPos.asLong(x, y, z));
        if (at == null) return false;
        if (System.currentTimeMillis() - at > DOOR_STUCK_MS) { stuckDoors.remove(BlockPos.asLong(x, y, z)); return false; }
        return true;
    }

    /**
     * Steht der Spieler auf oder in einem Geruest (Scaffolding)? Dort heisst Ducken hinuntersinken - holdout2 shuttle lauf18:
     * zum Setzen geduckt, durch das eigene Geruest in den Rumpf gefallen.
     */
    public static boolean onScaffolding(net.minecraft.entity.player.PlayerEntity player) {
        BlockView w = player.getEntityWorld();
        BlockPos in = BlockPos.ofFloored(player.getX(), player.getY() + 0.01, player.getZ());
        BlockPos under = BlockPos.ofFloored(player.getX(), player.getY() - 0.2, player.getZ());
        return w.getBlockState(in).isOf(Blocks.SCAFFOLDING) || w.getBlockState(under).isOf(Blocks.SCAFFOLDING);
    }

    /** Geschlossene Holztuer (untere Haelfte) oder geschlossenes Zauntor? */
    public static boolean closedDoor(BlockState s) {
        if (s.getBlock() instanceof DoorBlock) {
            return DoorBlock.canOpenByHand(s) && s.get(DoorBlock.HALF) == DoubleBlockHalf.LOWER && !s.get(DoorBlock.OPEN);
        }
        return s.getBlock() instanceof FenceGateBlock && !s.get(FenceGateBlock.OPEN);
    }

    /** Kann der Spieler mit den Fuessen in Zelle {@code pos} stehen? */
    public static boolean standable(BlockView world, BlockPos pos) {
        return !Double.isNaN(feetY(world, pos));
    }

    /**
     * Fusshoehe (absolut), wenn der Spieler mittig in Zelle {@code pos} steht - oder NaN,
     * wenn er dort nicht stehen kann. Zwei Faelle: die Zelle ist leer und darunter ist ein
     * Block, der oben genau abschliesst (voller Block, Treppe, Trichter ...); oder in der
     * Zelle selbst liegt etwas Niedriges, auf dem er steht (Stufe, Teppich, Kiste, Beet ...).
     * Darueber muessen 1,8 Block frei sein.
     */
    public static double feetY(BlockView world, BlockPos pos) {
        return new Grid(world).feet(pos.getX(), pos.getY(), pos.getZ());
    }

    /** Hoechste Oberkante der Form unter der Spielermitte (0,2..0,8), NaN wenn dort nichts ist. */
    private static double centerTop(VoxelShape shape) {
        double top = Double.NaN;
        for (Box b : shape.getBoundingBoxes()) {
            if (b.maxX > 0.2 && b.minX < 0.8 && b.maxZ > 0.2 && b.minZ < 0.8 && (Double.isNaN(top) || b.maxY > top)) top = b.maxY;
        }
        return top;
    }

    /** Traegt die Form einen Spieler, der mittig darauf steht (oberste Flaeche unter seinen Fuessen)? */
    private static boolean carries(VoxelShape shape, double top) {
        for (Box b : shape.getBoundingBoxes()) {
            if (b.maxY >= top - 0.01 && b.maxX > 0.2 && b.minX < 0.8 && b.maxZ > 0.2 && b.minZ < 0.8) return true;
        }
        return false;
    }

    private static boolean hazard(BlockState s) {
        return s.isOf(Blocks.LAVA) || s.isOf(Blocks.FIRE) || s.isOf(Blocks.SOUL_FIRE)
            || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.CACTUS) || s.isOf(Blocks.CAMPFIRE)
            || s.isOf(Blocks.SOUL_CAMPFIRE) || s.isOf(Blocks.POWDER_SNOW)
            || s.isOf(Blocks.SWEET_BERRY_BUSH) || s.isOf(Blocks.WITHER_ROSE) || s.isOf(Blocks.COBWEB)
            || s.isOf(Blocks.LAVA_CAULDRON) || s.isOf(Blocks.POWDER_SNOW_CAULDRON);
    }
}
