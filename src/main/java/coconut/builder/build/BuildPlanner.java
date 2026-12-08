package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.config.BuilderConfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Waehlt den naechsten Baublock - so, dass er moeglichst wenig laeuft und nie fuer etwas
 * zurueckkommen muss, das er schon von hier aus haette setzen koennen.
 *
 * <p><b>In Reichweite</b> zaehlen alle Ebenen, nicht nur die unterste: was von hier aus geht,
 * wird jetzt gesetzt - von unten nach oben (Spaltenregel: ein Block kommt erst dran, wenn der
 * Block direkt darunter nicht mehr aktiv offen ist). So entsteht eine Wand an der Stelle, an
 * der er gerade steht, gleich so hoch, wie er reicht, statt Ebene fuer Ebene ueber die ganze
 * Baustelle zu laufen. Unter den Bloecken in Reichweite wird der erste genommen, der sich von
 * genau hier aus legal setzen laesst.
 *
 * <p><b>Weiterlaufen</b> nur, wenn hier nichts mehr geht: zum naechsten offenen Block der
 * untersten Ebenen, bevorzugt Randbloecke (die sonst als Nachzuegler uebrig bleiben). Wo er
 * sich dafuer hinstellt, entscheidet der Builder (Laufkosten gegen Abdeckung).
 *
 * <p><b>Abhaengigkeiten</b>: Bloecke, die einen Nachbarn als Halt brauchen (Fackel an der Wand,
 * Tuer/Pflanze auf dem Boden, Sand auf etwas), warten auf ihn und kommen sofort dran, wenn er
 * steht. Der zweite Teil von Doppelbloecken (obere Tuerhaelfte, Bettkopf) entsteht mit dem ersten.
 */
public final class BuildPlanner {
    private BuildPlanner() {}

    /**
     * {@code reachable}: von hier aus in Reichweite. Sonst zum Hinlaufen: {@code stand} = die Standzelle (zu Fuss
     * erreichbar, der Block von dort in Reichweite) - oder null; {@code noFootPath}: es fuehrt sicher kein Fussweg
     * zu einem Platz, von dem aus er reicht (dann gleich Saeule/Weg statt vergeblich loszulaufen).
     */
    public record Candidate(TargetBlock target, boolean reachable, BlockPos stand, boolean noFootPath) {
        public Candidate(TargetBlock target, boolean reachable) { this(target, reachable, null, false); }
    }

    /**
     * Flutung der begehbaren Zellen ab dem Spieler (mit Laufkosten) - fuer die Wahl des naechsten Laufziels nach
     * echtem Weg statt Luftlinie. Wird nur geholt, wenn er wirklich weiterlaufen muss. Setzt der Builder.
     */
    public static java.util.function.Supplier<coconut.builder.path.PathFinder.Flood> floodSource = () -> null;
    /**
     * Ebenenweise bauen: nur Bloecke, die diese Pruefung besteht (= nicht aus einer hoeheren Ebene als die des aktuellen
     * Abschnitts, ausser vorgezogen), sind ueberhaupt baubar - fuer jeden Weg der Zielwahl (Planer, Saeule, Laufsteg ...).
     */
    public static java.util.function.Predicate<BlockPos> layerGate = p -> true;
    /** Steht hier ein Hilfsblock, dessen Ziel noch offen ist? Setzt der Builder. */
    public static java.util.function.Predicate<BlockPos> helperHeld = p -> false;
    /**
     * Ging an dieser Stelle schon ein Hilfs-/Brueckenblock nicht (kein Weg, kein Klick)? Dann bietet der Planer ihn nicht
     * wieder als Abhilfe an - sonst wartete eine Schiene ewig auf eine Stuetze, die nie kommt (Bambus-Modul oben, Lauf 9d:
     * 44 Schienen gesperrt). Setzt der Builder.
     */
    public static java.util.function.Predicate<BlockPos> helperFailed = p -> false;
    /** Steht hier ein eigener Hilfsblock (wird noch abgebaut)? Setzt der Builder. */
    public static java.util.function.Predicate<BlockPos> ownHelper = p -> false;
    /** Reihenfolge der Gleise (siehe {@link RailPlan}); null = keine Schienen. */
    static RailPlan railPlan;
    /**
     * Die nahen Kandidaten der letzten Wahl (beste zuerst), wenn von hier keiner klickbar war - sonst leer. Der Builder waehlt
     * dann den Platz, von dem aus die meisten davon gehen (statt eines Platzes fuer genau den ersten).
     */
    static List<TargetBlock> lastUnclickable = List.of();
    /** So viele der nahen Kandidaten werden dafuer gemerkt. */
    static final int UNCLICKABLE_KEEP = 10;
    /** Reichweite fuer "von dort erreichbar" (wie beim Bauen, etwas vorsichtig). */
    public static double walkReach = 4.0;
    /**
     * Kommt er von dieser Standzelle auch wieder heraus (aus dem Bau, zu den Kisten)? Sonst ist sie eine Falle -
     * z.B. ein Kanal, in den man nur hinunterspringen kann. Setzt der Builder.
     */
    public static java.util.function.Predicate<BlockPos> canLeave = p -> true;

    /** Wie ein Block von hier aus geklickt wuerde: Trefferpunkt und ob dafuer geduckt. */
    public record Click(Vec3d hit, boolean sneak) {}

    /** Liefert den Klick fuer einen Block von der jetzigen Stelle aus - oder null, wenn er von hier nicht geht. */
    public interface Clicker {
        Click click(TargetBlock t);
    }

    private record Scored(double score, TargetBlock target) {}

    private static final int MAX_RADIUS = 8;      // max Zell-Radius fuer die Nahsuche beim Weiterlaufen
    private static final int FALLBACK_CELLS = 16; // Zellen fuer die Fernsuche

    /** So oft wartet ein Block ohne Auflage, bevor er einen Hilfsblock bekommt. */
    private static final int SUPPORT_WAITS = 2;
    /** Wartet auf einen Nachbarn: so lange hoechstens, dann nochmal pruefen (sonst sofort, wenn der Nachbar steht). */
    private static final int DEPEND_WAIT = 400;

    /** Wie viele Kandidaten in Reichweite hoechstens auf "geht von hier aus" geprueft werden. */
    private static final int DOABLE_CHECKS = 32;

    /** In Reichweite: Aufschlag je Ebene ueber der untersten (von unten nach oben bauen). */
    private static final double LAYER_WEIGHT = 6.0;
    /** Weiterlaufen: so viele Ebenen ueber der untersten kommen immer als Ziel in Frage ... */
    private static final int WALK_LAYERS = 2;
    /** ... und alles bis so hoch ueber den Fuessen (reicht er vom Boden aus) - erst die Stelle fertig. */
    private static final int WALK_REACH_UP = 3;
    /** Aufschlag (in Bloecken Weg) je Ebene ueber der untersten - klein: der Abstand entscheidet, die
     *  Ebene nur, welcher von zwei gleich nahen zuerst (unten beginnen). */
    private static final double WALK_LAYER_PENALTY = 1.0;
    /** Weiterlaufen: Aufschlag je offenem Nachbarn - Randbloecke zuerst, keine Nachzuegler. */
    private static final double INNER_PENALTY = 0.7;

    /**
     * Naechster Kandidat. {@code reach} ist die echte Klick-Reichweite. {@code doable} (darf null
     * sein) prueft, ob ein Kandidat in Reichweite von der jetzigen Stelle aus legal machbar ist -
     * dann wird unter den besten der erste machbare genommen, statt fuer den allerbesten zu laufen.
     */
    public static Optional<Candidate> next(World world, ClientPlayerEntity player, TargetIndex index,
                                           MaterialManager.InvSnapshot inv, long now, double reach,
                                           Clicker clicker) {
        return next(world, player, index, inv, now, reach, clicker, null);
    }

    /**
     * Wie oben, systematisch nach Abschnitten ({@link SectionPlan}): in Reichweite zaehlt nur, was zum aktuellen
     * Abschnitt gehoert (dazu Nachzuegler frueherer und Vorgezogenes spaeterer Abschnitte); hingelaufen wird zum
     * naechsten offenen Block des aktuellen Abschnitts. Erst wenn dort nichts mehr geht, zum naechsten.
     */
    public static Optional<Candidate> next(World world, ClientPlayerEntity player, TargetIndex index,
                                           MaterialManager.InvSnapshot inv, long now, double reach,
                                           Clicker clicker, SectionPlan plan) {
        Integer low = index.lowestLayer();
        if (low == null) return Optional.empty();
        if (plan != null && plan.stale(now)) plan.refresh(index, world, now);

        Vec3d eye = player.getEyePos();
        Vec3d look = player.getRotationVec(1f);
        lastUnclickable = List.of();

        // 1) Alles in Reichweite (alle Ebenen, von unten nach oben) - nur, was jetzt dran ist
        List<Scored> near = inReach(world, player, index, inv, now, reach, low, eye, look, plan);
        if (!near.isEmpty()) {
            near.sort(Comparator.comparingDouble(Scored::score));
            if (clicker != null) {
                TargetBlock pick = pickClickable(near, clicker, eye, player.isInSneakingPose());
                if (pick != null) return Optional.of(new Candidate(pick, true));
            }
            // Von hier aus geht keiner: den besten nehmen - der Bauschritt sucht sich dafuer
            // einen Standplatz (oder einen Hilfsblock). Die naechsten merken: der Builder waehlt lieber den Platz, von dem
            // aus viele davon gehen.
            List<TargetBlock> keep = new ArrayList<>();
            for (int i = 0; i < Math.min(UNCLICKABLE_KEEP, near.size()); i++) keep.add(near.get(i).target());
            lastUnclickable = keep;
            return Optional.of(new Candidate(near.get(0).target(), true));
        }

        // 2) Hier ist nichts mehr zu tun: zum naechsten offenen Block des aktuellen Abschnitts; geht dort
        // nichts mehr (alles wartet oder ist fertig), den Abschnitt neu bestimmen - der naechste ist dran.
        if (plan != null) {
            for (int attempt = 0; attempt < 2; attempt++) {
                Candidate s = sectionTarget(world, index, inv, now, eye, plan, player.getMainHandStack().getItem());
                if (s != null) return Optional.of(s);
                plan.refresh(index, world, now);
            }
        }
        Candidate walk = walkTarget(world, player, index, inv, now, low, eye, plan);
        if (walk != null) return Optional.of(walk);
        return fallback(world, index, inv, now, eye, low, player.getBlockX() >> TargetIndex.CELL_SHIFT,
            player.getBlockZ() >> TargetIndex.CELL_SHIFT);
    }

    /**
     * Unter den besten Kandidaten die, die von hier aus gehen - und davon den mit der besten
     * Bewertung (kurzer Drehweg, gleiche Haltung), der keinen Klickstrahl eines anderen machbaren
     * Blocks verdecken wuerde: der muss warten, bis der andere steht (sonst ginge der von hier
     * aus nicht mehr, z.B. die ferne Reihe hinter der nahen).
     */
    private static TargetBlock pickClickable(List<Scored> near, Clicker clicker, Vec3d eye, boolean sneaking) {
        List<Scored> ok = new ArrayList<>();
        List<Click> clicks = new ArrayList<>();
        for (int i = 0; i < Math.min(DOABLE_CHECKS, near.size()); i++) {
            Click c = clicker.click(near.get(i).target());
            if (c == null) continue;
            ok.add(near.get(i));
            clicks.add(c);
        }
        if (ok.isEmpty()) return null;
        TargetBlock best = null;
        double bestScore = Double.MAX_VALUE;
        for (int a = 0; a < ok.size(); a++) {
            net.minecraft.util.math.Box cell = new net.minecraft.util.math.Box(ok.get(a).target().pos());
            boolean occludes = false;
            for (int b = 0; b < ok.size() && !occludes; b++) {
                if (b != a && cell.raycast(eye, clicks.get(b).hit()).isPresent()) occludes = true;
            }
            if (occludes) continue;
            double s = ok.get(a).score() + (clicks.get(a).sneak() != sneaking ? POSE_SWITCH_COST : 0);
            if (s < bestScore) { bestScore = s; best = ok.get(a).target(); }
        }
        if (SpotPlanner.DEBUG) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(8, near.size()); i++) {
                TargetBlock t = near.get(i).target();
                int k = -1;
                for (int j = 0; j < ok.size(); j++) if (ok.get(j).target() == t) k = j;
                sb.append(t.pos().toShortString()).append(k < 0 ? "-" : "+").append(String.format("%.1f", near.get(i).score())).append(' ');
            }
            coconut.builder.BuilderCore.LOG.info("[Builder] DIAG Wahl {} aus {}", best == null ? "-" : best.pos().toShortString(), sb);
        }
        // Alle verdecken sich gegenseitig (kommt praktisch nicht vor): dann einfach der beste.
        return best != null ? best : ok.get(0).target();
    }

    /** Aufschlag, wenn fuer den Klick zwischen geduckt und aufrecht gewechselt werden muesste. */
    private static final double POSE_SWITCH_COST = 1.5;

    /** Alle baubaren Bloecke in Reichweite des Auges, bewertet (kleiner = zuerst). */
    private static List<Scored> inReach(World world, ClientPlayerEntity player, TargetIndex index,
                                        MaterialManager.InvSnapshot inv, long now, double reach, int low,
                                        Vec3d eye, Vec3d look, SectionPlan plan) {
        // Die anzuklickende Flaeche liegt bis ~0,87 naeher als die Blockmitte - vorfiltern mit Rand,
        // entscheiden tut der Loeser (doable).
        double pre = reach + 0.8, preSq = pre * pre;
        int x0 = (int) Math.floor(eye.x - pre), x1 = (int) Math.floor(eye.x + pre);
        int z0 = (int) Math.floor(eye.z - pre), z1 = (int) Math.floor(eye.z + pre);
        int y0 = Math.max(low, (int) Math.floor(eye.y - pre)), y1 = (int) Math.floor(eye.y + pre);
        List<Scored> out = new ArrayList<>();
        if (y1 < y0) return out;
        List<BlockPos> box = index.activeIn(x0, y0, z0, x1, y1, z1);
        box.sort(Comparator.comparingInt(BlockPos::getY)); // unten zuerst: dort entstehen die Auflagen
        net.minecraft.item.Item held = player.getMainHandStack().getItem();
        for (BlockPos pos : box) {
            double d2 = eye.squaredDistanceTo(Vec3d.ofCenter(pos));
            if (d2 > preSq) continue;
            if (!index.contains(pos) || !columnReady(index, pos)) continue;
            if (plan != null && !plan.layerOk(pos)) continue;
            Candidate cand = evaluate(world, index, inv, now, pos);
            if (cand == null) continue;
            // Drehweg vom jetzigen Blick zaehlt stark (kein Hin-und-her-Drehen); leicht bevorzugt die
            // ferneren. Dass ein naher Block den Klick auf einen ferneren verdeckt, verhindert
            // pickClickable genau (am echten Klickstrahl) - dafuer braucht es kein "ferne zuerst" mehr.
            double score = LAYER_WEIGHT * (pos.getY() - low) - FAR_WEIGHT * Math.sqrt(d2)
                - 2.0 * correctNeighbors(world, index, pos) - builtNeighbors(world, pos) + TURN_WEIGHT * turnCost(eye, look, pos);
            // Dasselbe Item wie in der Hand: kein Wechsel noetig.
            if (SpecialBlocks.recipeFor(cand.target().state()).placeItem() == held) score -= HELD_BONUS;
            score -= SERIES_BONUS * sameKindNeighbors(world, index, pos, cand.target().state());
            // Systematisch: was zum aktuellen Abschnitt gehoert (oder dafuer noetig ist), zuerst. Anderes in
            // Reichweite darf mit - das kostet keinen Weg -, hingelaufen wird aber nur zum aktuellen Abschnitt.
            if (plan != null && plan.allowed(pos)) score -= SECTION_BONUS;
            // Schienen im Verlauf des Gleises: was ein begonnenes Gleis fortsetzt zuerst, neue Gleise am Ende anfangen -
            // so verbindet sich jede neue Schiene gleich mit der vorigen (Nutzerwunsch).
            if (RailSim.isRail(cand.target().state())) score += trackOrder(world, index, pos, cand.target().state());
            out.add(new Scored(score, cand.target()));
        }
        return out;
    }

    /** Vorrang fuer eine Schiene, die ein begonnenes Gleis fortsetzt. */
    private static final double TRACK_CONTINUE = 8.0;
    /** Leichter Vorrang fuer ein Gleisende als Anfang, Aufschlag fuer den Anfang mitten im Gleis. */
    private static final double TRACK_START = 2.0, TRACK_MIDDLE = 4.0;

    /** Bewertung einer Schiene nach dem Gleisverlauf (kleiner = zuerst), siehe {@link #inReach}. */
    static double trackOrder(World world, TargetIndex index, BlockPos pos, BlockState want) {
        int railEnds = 0;
        for (BlockPos q : trackNeighbors(index, pos, want)) {
            railEnds++;
            BlockState qw = index.stateAt(q);
            if (!index.isOpen(q) && (WorldScanner.matches(world.getBlockState(q), qw) || index.isRailPartial(q))) return -TRACK_CONTINUE;
        }
        return railEnds <= 1 ? -TRACK_START : TRACK_MIDDLE;
    }

    /** Die Gleisnachbarn laut Plan: Schienen-Ziele an den beiden Enden dieser Schiene (auch eine Stufe hoeher/tiefer). */
    static List<BlockPos> trackNeighbors(TargetIndex index, BlockPos pos, BlockState want) {
        List<BlockPos> out = new ArrayList<>();
        for (Direction e : RailSim.ends(RailSim.shape(want))) {
            BlockPos m = pos.offset(e);
            for (BlockPos q : new BlockPos[] {m, m.up(), m.down()}) {
                BlockState qw = index.stateAt(q);
                if (qw != null && RailSim.isRail(qw)) { out.add(q); break; }
            }
        }
        return out;
    }

    /** Bonus fuer Bloecke aus dem Item, das er gerade haelt (spart den Wechsel). */
    private static final double HELD_BONUS = 9.0;
    /** In Reichweite: Vorrang je Nachbar gleicher Blockart (Wand/Reihe/Flaeche in einem Zug fertig machen). */
    private static final double SERIES_BONUS = 2.5;
    /** Weiterlaufen: so viele Bloecke Weg ist ein Block aus dem Item in der Hand wert (Serie weiterfuehren). */
    private static final double SERIES_WALK_BONUS = 6.0;
    /** In Reichweite: leichter Vorrang je Block Entfernung (siehe {@link #inReach}). */
    private static final double FAR_WEIGHT = 0.3;
    /** In Reichweite: Aufschlag je 45 Grad Drehung vom jetzigen Blick. */
    private static final double TURN_WEIGHT = 2.0;

    /**
     * Spaltenregel: erst der Block darunter (wenn er zur Schematic gehoert und gerade dran ist),
     * dann dieser. Wartet der darunter selbst (z.B. auf Material), haelt das die Spalte nicht auf.
     */
    private static boolean columnReady(TargetIndex index, BlockPos pos) {
        return !index.contains(pos.down());
    }

    /**
     * Naechstes Ziel zum Hinlaufen: offene, baubare Bloecke der untersten Ebenen um den Spieler,
     * bewertet nach Entfernung, Hoehe und "Randlage" (Bloecke mit wenigen offenen Nachbarn zuerst -
     * sie blieben sonst als einzelne Reste zurueck, fuer die er spaeter extra laufen muesste).
     */
    private static Candidate walkTarget(World world, ClientPlayerEntity player, TargetIndex index,
                                        MaterialManager.InvSnapshot inv, long now, int low, Vec3d eye, SectionPlan plan) {
        int pcx = player.getBlockX() >> TargetIndex.CELL_SHIFT;
        int pcz = player.getBlockZ() >> TargetIndex.CELL_SHIFT;
        // Nicht nur die untersten Ebenen: was hier in der Naehe noch offen ist (auch hoeher, soweit er vom
        // Boden aus hinkommt), kommt vor dem naechsten Fleck der untersten Ebene - sonst faengt er ueberall an
        // und muss fuer die oberen Teile spaeter zurueck.
        Set<Integer> ys = index.layersBetween(low, Math.max(low + WALK_LAYERS, player.getBlockY() + WALK_REACH_UP));
        TargetBlock best = null;
        double bestScore = Double.MAX_VALUE;
        Access bestAccess = null;
        Walk walk = new Walk(eye);
        int foundRing = -1;
        for (int r = 0; r <= MAX_RADIUS; r++) {
            if (foundRing >= 0 && r > foundRing + 1) break; // eine Runde weiter vergleichen, dann reicht es
            for (int[] c : ring(pcx, pcz, r)) {
                for (int y : new ArrayList<>(ys)) {
                    Set<BlockPos> cell = index.cell(y, c[0], c[1]);
                    if (cell == null || cell.isEmpty()) continue;
                    for (BlockPos pos : new ArrayList<>(cell)) {
                        if (!index.contains(pos) || !columnReady(index, pos)) continue;
                        if (plan != null && !plan.layerOk(pos)) continue;
                        Candidate cand = evaluate(world, index, inv, now, pos);
                        if (cand == null) continue;
                        Access a = walk.access(pos);
                        double score = a.cost + WALK_LAYER_PENALTY * (pos.getY() - low)
                            + INNER_PENALTY * openSides(index, pos);
                        if (score < bestScore) { bestScore = score; best = cand.target(); bestAccess = a; }
                        if (foundRing < 0) foundRing = r;
                    }
                }
            }
        }
        return best == null ? null : new Candidate(best, false, bestAccess.stand, bestAccess.noFoot);
    }

    /** Wie teuer es ist, an einen Block heranzukommen, und von welcher Zelle aus. */
    private record Access(double cost, BlockPos stand, boolean noFoot) {}

    /** So viele Standzellen (billigste zuerst) prueft er hoechstens auf "kommt wieder heraus". */
    private static final int LEAVE_CHECKS = 4;

    /** Ohne Fussweg: Grundaufschlag (Saeule/Weg bauen dauert) ... */
    private static final double NO_FOOT_BASE = 12.0;
    /** ... plus je Block, den er dafuer hoch muss. */
    private static final double NO_FOOT_PER_BLOCK = 3.0;

    /**
     * Laufkosten zu Bloecken nach echtem Weg (Flutung ab dem Spieler): die billigste begehbare Zelle, von der
     * aus der Block in Reichweite ist. Ohne Flutung (oder ausserhalb ihres Bereichs) wie frueher Luftlinie.
     */
    private static final class Walk {
        final Vec3d eye;
        final coconut.builder.path.PathFinder.Flood flood;
        Walk(Vec3d eye) {
            this.eye = eye;
            this.flood = floodSource.get();
        }

        Access access(BlockPos t) {
            double straight = Math.hypot(t.getX() + 0.5 - eye.x, t.getZ() + 0.5 - eye.z);
            if (flood == null) return new Access(straight, null, false);
            Vec3d tc = Vec3d.ofCenter(t);
            double r2 = walkReach * walkReach;
            int r = (int) Math.ceil(walkReach);
            List<BlockPos> cells = new ArrayList<>();
            for (int dy = -r - 2; dy <= r; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        BlockPos c = t.add(dx, dy, dz);
                        if (c.equals(t) || c.up().equals(t) || !flood.reached(c)) continue;
                        Vec3d e = new Vec3d(c.getX() + 0.5, c.getY() + 1.62, c.getZ() + 0.5);
                        if (e.squaredDistanceTo(tc) > r2) continue;
                        cells.add(c.toImmutable());
                    }
                }
            }
            cells.sort(Comparator.comparingDouble(flood::cost));
            // Die billigste Zelle, von der er auch wieder wegkommt (nur die ersten paar pruefen - die Suche kostet).
            int checks = 0;
            for (BlockPos c : cells) {
                if (++checks > LEAVE_CHECKS) break;
                if (canLeave.test(c)) return new Access(flood.cost(c), c, false);
            }
            if (!cells.isEmpty()) {
                // Nur Fallen in Reichweite: wie "kein Fussweg" behandeln (von aussen mit Saeule/Weg).
                double up = Math.max(0, t.getY() - (eye.y - 1.62) - 2);
                return new Access(straight + NO_FOOT_BASE + NO_FOOT_PER_BLOCK * up, null, true);
            }
            // Kein Platz in Reichweite, den er zu Fuss erreicht. Sicher nur, wenn die Flutung alles Erreichbare
            // erfasst hat (oder der Block nah ist) - dann gleich Saeule/Weg; weit weg: wie frueher hinlaufen.
            boolean sure = flood.complete() || straight <= 12;
            double up = Math.max(0, t.getY() - (eye.y - 1.62) - 2);
            return new Access(straight + NO_FOOT_BASE + NO_FOOT_PER_BLOCK * up, null, sure);
        }
    }

    /**
     * Naechster offener, baubarer Block des aktuellen Abschnitts (und Vorgezogenes): unten zuerst, dann der
     * naechste - Randbloecke bevorzugt (sie blieben sonst als Nachzuegler). Null = dort geht gerade nichts.
     */
    private static Candidate sectionTarget(World world, TargetIndex index, MaterialManager.InvSnapshot inv,
                                           long now, Vec3d eye, SectionPlan plan, net.minecraft.item.Item held) {
        int[] b = plan.currentBox();
        if (b == null) return null;
        List<BlockPos> cands = new ArrayList<>(index.activeIn(b[0], b[1], b[2], b[3], b[4], b[5]));
        for (BlockPos p : plan.pulled()) if (index.contains(p)) cands.add(p);
        TargetBlock best = null;
        double bestScore = Double.MAX_VALUE;
        Access bestAccess = null;
        Walk walk = new Walk(eye);
        for (BlockPos pos : cands) {
            if (!index.contains(pos) || !columnReady(index, pos)) continue;
            Candidate cand = evaluate(world, index, inv, now, pos);
            if (cand == null) continue;
            Access a = walk.access(pos);
            double score = a.cost + SECTION_LAYER_PENALTY * (pos.getY() - b[1]) + INNER_PENALTY * openSides(index, pos);
            if (SpecialBlocks.recipeFor(cand.target().state()).placeItem() == held) score -= SERIES_WALK_BONUS;
            score -= SERIES_BONUS * sameKindNeighbors(world, index, pos, cand.target().state());
            if (score < bestScore) { bestScore = score; best = cand.target(); bestAccess = a; }
        }
        return best == null ? null : new Candidate(best, false, bestAccess.stand, bestAccess.noFoot);
    }

    /** So oft wartet eine Schiene, bevor eine Nachbarschiene auch dann kurz weg darf, wenn Warten helfen koennte. */
    private static final int RAIL_WAITS_BEFORE_REMOVAL = 3;

    /**
     * So oft wartet eine Schiene ohne jede Abhilfe (und ohne dass ringsum noch etwas kommt), bevor er sie trotzdem legt
     * (Form so nicht moeglich) - je {@link #RAIL_RETRY} Ticks.
     */
    private static final int RAIL_WAITS_LOOSE = 3;
    /** Kurze Wartezeit einer Schiene, bei der Warten nichts mehr bringt (gleich nochmal pruefen, dann lose). */
    private static final int RAIL_RETRY = 60;

    /** So oft legt er eine falsch verbundene Schiene hoechstens neu. */
    private static final int MAX_RAIL_REBUILDS = 2;

    /** In Reichweite: Vorrang fuer Bloecke des aktuellen Abschnitts (etwa zwei Ebenen Unterschied). */
    private static final double SECTION_BONUS = 12.0;

    /** Im Abschnitt: Aufschlag je Ebene ueber der untersten des Bandes - erst unten, dann hoeher. */
    private static final double SECTION_LAYER_PENALTY = 2.0;

    /** Wie viele der vier waagerechten Nachbarn sind noch offen (auf derselben Ebene)? */
    private static int openSides(TargetIndex index, BlockPos pos) {
        int n = 0;
        for (Direction d : Direction.Type.HORIZONTAL) if (index.isOpen(pos.offset(d))) n++;
        return n;
    }

    /**
     * Prueft eine Position und pflegt den Index (korrekt raus, falsch raus, nicht
     * baubar zurueckstellen). Liefert einen Kandidaten (immer als "nicht erreichbar"
     * markiert - Reichweite entscheidet der Aufrufer), sonst null.
     */
    /**
     * Geht dieser eine Block jetzt (alle Planer-Regeln: Material, Auflage, Reihenfolge ...)? Fuer das Ziel,
     * zu dem er eben gelaufen ist - das soll dann auch drankommen, statt neu zu waehlen.
     */
    static boolean stillWanted(World world, TargetIndex index, MaterialManager.InvSnapshot inv, long now, BlockPos pos) {
        return index.contains(pos) && evaluate(world, index, inv, now, pos) != null;
    }

    private static Candidate evaluate(World world, TargetIndex index, MaterialManager.InvSnapshot inv,
                                      long now, BlockPos pos) {
        BlockState want = index.stateAt(pos);
        if (want == null) { index.drop(pos); return null; }
        if (!layerGate.test(pos)) return null;

        TargetBlock target = new TargetBlock(pos, want);
        // Ausser Sichtweite (Chunk nicht geladen): dort liest sich alles als Luft. Nicht
        // bewerten, sondern hinlaufen - z.B. zurueck zur Baustelle nach einer weiten Kistentour.
        if (!world.isPosLoaded(pos)) return new Candidate(target, false);
        BuildStatus status = WorldScanner.status(world, target);
        if (status == BuildStatus.CORRECT) { index.markCorrect(pos); return null; }
        if (status == BuildStatus.ADJUST) return new Candidate(target, false); // nur noch einstellen
        // Zweiter Teil eines Doppelblocks: entsteht mit dem ersten - solange der offen ist, nichts tun.
        BlockPos primary = SpecialBlocks.primaryPart(want, pos);
        if (primary != null && index.isOpen(primary)) return null;
        SpecialBlocks.Recipe recipe = SpecialBlocks.recipeFor(want);
        // Schiene als Vorstufe (nur mit gewollten Nachbarn verbunden, die fehlenden kommen noch): liegt - sie biegt sich
        // von selbst richtig, wenn ihre Gleisnachbarn kommen.
        if (status == BuildStatus.WRONG_BLOCK && RailSim.isRail(want) && railFit(world, index, pos, null) == RailFit.PARTIAL) {
            index.markRailPartial(pos);
            return null;
        }
        if (status == BuildStatus.WRONG_BLOCK) {
            // Falscher Block: nur wegbrechen, wenn danach auch gesetzt werden kann -
            // sonst entsteht ein Loch, das bis zum Restock offen bleibt.
            if (!BuilderConfig.get().replaceWrong) { index.drop(pos); return null; }
            // Hier steht kurz ein Hilfsblock fuer einen Nachbarn: erst, wenn der steht (dann baut er ihn selbst ab).
            if (helperHeld.test(pos)) { index.defer(pos, 40, now, TargetIndex.Reason.DEPENDS); return null; }
            // Schiene mit falscher Form: neu legen nur, wenn sie dann richtig herauskommt. Zweimal - laesst sie
            // sich so nicht legen (Form passt nicht zu den Nachbarn), bleibt sie, wie sie ist.
            BlockState here = world.getBlockState(pos);
            if (RailSim.isRail(want) && here.isOf(want.getBlock())) {
                if (index.hadLastChance(pos) || index.isRailLoose(pos) || index.railRebuilds(pos) >= MAX_RAIL_REBUILDS) {
                    coconut.builder.BuilderCore.LOG.info("[Builder] Schiene bei {} bleibt {} (soll {}) - laesst sich hier so nicht legen",
                        pos.toShortString(), RailSim.shape(here), RailSim.shape(want));
                    index.setRailLoose(pos); // nicht immer wieder nachpruefen und neu legen
                    index.markCorrect(pos);
                    return null;
                }
                if (!railReady(world, index, pos, want, null)) {
                    index.requestRailHelper(railFix(world, index, pos, want));
                    index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
                    return null;
                }
            }
            if (!inv.canBuild(recipe)) { index.defer(pos, 120, now, TargetIndex.Reason.NO_MATERIAL); return null; }
            // Nur das Wasser fehlt noch (durchnaesster Block steht trocken): das ist eine Quelle wie
            // jede andere - erst wenn ihr Fliessbereich eingefasst ist.
            if (recipe.post() == SpecialBlocks.Post.WATERLOG && WorldScanner.matches(world.getBlockState(pos), want, true)
                && waterMustWait(world, index, pos, want, now)) return null;
            // Wo Wasser hin soll, steht noch etwas (oft ein Hilfsblock): erst wegbrechen, wenn das
            // Wasser auch gleich hinein darf - der Hilfsblock wird bis dahin vielleicht noch gebraucht.
            if (isFluid(want) && waterMustWait(world, index, pos, want, now)) return null;
            // Steht schon Wasser daran (z.B. tote Koralle unter dem Becken): das Loch beim Abbauen liesse
            // es hineinlaufen - nur, wenn es von dort nirgends weiter kann (sonst Flut in noch offene Zellen).
            if (!isFluid(want) && !WorldScanner.matches(world.getBlockState(pos), want, true) // wird wirklich abgebaut
                && waterAbove(world, pos) && holeWouldLeak(world, index, pos)) {
                index.defer(pos, 200, now, TargetIndex.Reason.LATER);
                return null;
            }
            return new Candidate(target, false);
        }
        // Material (und Hacke/Schaufel/Wassereimer) zuerst: ohne lohnt weder das Warten auf
        // eine Auflage noch ein Hilfsblock - und nur so loest fehlendes Material den Restock aus.
        if (!inv.canBuild(recipe)) { index.defer(pos, 120, now, TargetIndex.Reason.NO_MATERIAL); return null; }
        // Wasser/Lava zuletzt: erst wenn ringsum alles andere steht, sonst laeuft es aus und spuelt
        // Redstone, Fackeln oder Pflanzen weg.
        if (isFluid(want) && waterMustWait(world, index, pos, want, now)) return null;
        // Lebende Koralle stirbt 3-5 s nach dem Setzen, wenn kein Wasser an ihr ist. Kommt laut
        // Schematic Wasser daneben: erst das Wasser (es laeuft solange in die noch leere Zelle,
        // siehe flowNotContained), dann die Koralle hinein - wie ein Spieler es macht. Nur bei
        // Stillstand (letzte Chance) doch trocken setzen; tot zaehlt sie dann, bis Wasser kommt.
        // Hat die Zelle aber eine offene Seite ins Freie, liefe das Wasser dort hinaus: dann umgekehrt -
        // die Koralle, sobald ihr Becken damit dicht ist, und gleich danach das Wasser (der Builder
        // setzt es als naechstes, lange bevor sie abstirbt).
        if (SpecialBlocks.needsWater(want) && !SpecialBlocks.touchesWater(world, pos)
            && index.waterNear(pos) && !index.hadLastChance(pos)
            && !(leaksWithoutBlock(world, index, pos, net.minecraft.fluid.Fluids.WATER)
                 && inv.canBuild(SpecialBlocks.recipeFor(net.minecraft.block.Blocks.WATER.getDefaultState()))
                 && waterReadyOnceClosed(world, index, pos, now))) {
            index.defer(pos, 100, now, TargetIndex.Reason.LATER);
            return null;
        }
        // Ausloeser (Observer, Stromquellen) ebenfalls zuletzt - sonst laeuft die Maschine schon beim Bauen los.
        // Bei Stillstand (letzte Chance) doch setzen - worauf er wartet, kommt dann nicht mehr.
        if (SpecialBlocks.isTrigger(want) && !index.hadLastChance(pos) && openOtherNear(world, index, pos)) {
            index.defer(pos, 100, now, TargetIndex.Reason.LATER);
            return null;
        }
        // Ein Observer meldet jede Aenderung vor seinem Gesicht: erst, wenn dort steht, was hin soll - sonst
        // gibt er beim Weiterbauen einen Puls (Kolben fahren aus, die Maschine laeuft los). Ausser der Block
        // dort braucht den Observer selbst als Halt (Schiene, Teppich obendrauf).
        if (want.isOf(net.minecraft.block.Blocks.OBSERVER) && !index.hadLastChance(pos)) {
            BlockPos watched = pos.offset(want.get(net.minecraft.state.property.Properties.FACING));
            BlockState ww = index.stateAt(watched);
            if (ww != null && index.isRailPartial(watched)) {
                index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS); // Vorstufe davor biegt sich noch
                return null;
            }
            if (ww != null && !isFluid(ww) && index.isOpen(watched) && !WorldScanner.done(world, watched, ww)) {
                // Haelt er sich nur am Observer fest (kein anderer offener Nachbar, an dem er haengen koennte)?
                boolean needsObserver = !SpecialBlocks.baseState(ww).canPlaceAt(world, watched);
                for (Direction d : Direction.values()) {
                    if (!needsObserver) break;
                    BlockPos n = watched.offset(d);
                    if (!n.equals(pos) && index.isOpen(n)) needsObserver = false;
                }
                if (!needsObserver) {
                    // Wie eine Auflage: sobald der Block davor steht, ist der Observer sofort wieder dran.
                    index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
                    return null;
                }
            }
        }

        // Schiene neben einem frueheren Gleis: erst, wenn das "voll" ist (seine Gleisnachbarn liegen) - sonst biegt es sich
        // zu ihr (Gleisfeld, parallele Gleise, U-Schleifen). Wartet ohne Zaehlen; wird frei, wenn die Schienen liegen.
        // Auch bei letzter Chance: sonst kaemen alle gesperrten Schienen auf einmal (lose) und verboegen sich gegenseitig -
        // es reicht, dass die Wurzel des Staus lose kommt, dann oeffnet sich die Sperre Gleis fuer Gleis.
        if (RailSim.isRail(want) && railPlan != null && !index.isRailLoose(pos)
            && !railPlan.gate(pos, q -> !index.isOpen(q))) {
            index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
            return null;
        }
        // Schiene: ihre Form entsteht beim Setzen aus den Nachbarn (und bleibt). Nur setzen, wenn jetzt genau die
        // gewuenschte Form herauskommt und kein fertiges Gleis daneben verbogen wird - sonst warten, bis die
        // Nachbarn so weit sind (z.B. das Nachbargleis "voll", dann verbindet es sich nicht mehr).
        if (RailSim.isRail(want) && SpecialBlocks.baseState(want).canPlaceAt(world, pos)
            && !index.isRailLoose(pos) && !railReady(world, index, pos, want, null)) {
            if (index.hadLastChance(pos)) {
                // Letzte Chance (Stillstand): so gut es geht legen - auch der Loeser nimmt dann jede Form, die nichts
                // Fertiges verbiegt (vorher sagte der Planer "geh", der Loeser fand keinen Klick, und das Dach kam darueber).
                index.setRailLoose(pos);
                coconut.builder.BuilderCore.LOG.info("[Builder] Schiene bei {} kommt bei Stillstand so nicht als {} heraus - legt sie trotzdem",
                    pos.toShortString(), RailSim.shape(want));
            } else {
                // Kann Warten noch helfen (ringsum steht eine Gleisschiene aus, eine Hilfsschiene liegt noch)? Dann warten,
                // ohne zu zaehlen. Sonst: mit Abhilfe (Hilfsschiene, kurzer Abbau) auf die warten; ohne nach
                // RAIL_WAITS_LOOSE kurzen Runden trotzdem legen (die Form passt nicht zu den Nachbarn).
                boolean helps = railWaitHelps(world, index, pos);
                index.countRailWait(pos, helps, now, DEPEND_WAIT);
                TargetIndex.RailHelp fix = railFix(world, index, pos, want);
                if (fix == null && !helps && index.railWaits(pos) >= RAIL_WAITS_LOOSE) {
                    // Weder Warten noch Hilfsschiene noch kurzer Abbau bringen sie so hin (die Form passt nicht zu den
                    // Nachbarn - so etwas entsteht nur mit WorldEdit/Debug-Stab): trotzdem legen, so gut es geht.
                    index.setRailLoose(pos);
                    coconut.builder.BuilderCore.LOG.info("[Builder] Schiene bei {} laesst sich als {} nicht legen (Nachbarn verbinden sich) - legt sie trotzdem",
                        pos.toShortString(), RailSim.shape(want));
                    return new Candidate(target, false);
                }
                index.requestRailHelper(fix);
                index.defer(pos, fix == null && !helps ? RAIL_RETRY : DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
                return null;
            }
        }

        // Braucht einen Nachbarn als Halt (Wand fuer Fackel/Knopf, Boden fuer Tuer/Pflanze/Teppich),
        // der noch gebaut wird? Dann auf ihn warten - er kommt sofort dran, wenn der Nachbar steht.
        if (!SpecialBlocks.baseState(want).canPlaceAt(world, pos) && hasOpenSchematicNeighbor(index, pos)) {
            index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
            return null;
        }
        // Sand, Kies & Co. fielen herunter, solange der Block darunter fehlt.
        if (SpecialBlocks.falls(want) && freeBelow(world, pos) && index.isOpen(pos.down())) {
            index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
            return null;
        }
        // Wuerde dieser Block die letzte freie Seite eines noch offenen Nachbarn schliessen, kaeme
        // an den nie mehr ein Klick heran (eingemauerter Knopf, Fackel in der Nische ...) - erst der.
        if (closesLastOpening(world, index, pos, want)) {
            index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
            return null;
        }
        // Auch bei letzter Chance: die Schiene darunter bekommt dann selbst die letzte Chance (notfalls lose) - ein Dach
        // darueber versiegelte sie (Bambus-Modul, Lauf 9d: 19 Schienen unter dem Dach nie gelegt).
        if (coversOpenRail(world, index, pos, want)) {
            index.defer(pos, DEPEND_WAIT, now, TargetIndex.Reason.DEPENDS);
            return null;
        }

        if (!hasSolidNeighbor(world, pos)) {
            // Keine Auflage zum Anklicken. Hat der Block noch offene Schematic-Nachbarn, kommt
            // die Auflage oft beim Weiterbauen -> erst ein-, zweimal zurueckstellen. Wartet er
            // dann immer noch (z.B. schwebende Teile, die nur aneinander haengen und sich
            // gegenseitig blockieren), mit einem Hilfsblock daneben bauen, falls ein freier
            // Nachbar selbst Halt hat. Sonst weiter warten bzw. - ohne offene Nachbarn, die
            // Auflage kaeme nie - aussortieren.
            boolean waitWorth = hasOpenSchematicNeighbor(index, pos);
            if (waitWorth && index.supportWaits(pos) < SUPPORT_WAITS) index.defer(pos, 40, now, TargetIndex.Reason.NO_SUPPORT);
            else if (helperSpot(world, index, pos)) return new Candidate(target, false);
            else if (waitWorth) index.defer(pos, 40, now, TargetIndex.Reason.NO_SUPPORT);
            else index.drop(pos);
            return null;
        }
        return new Candidate(target, false);
    }

    /** Wie eine Schiene liegt: in Endform, als gueltige Vorstufe (biegt sich noch richtig) oder falsch. */
    enum RailFit { FINAL, PARTIAL, WRONG }

    /**
     * Wie liegt die Bauplan-Schiene bei {@code p}? {@code over}: gedachte Zustaende statt der Welt (darf null sein).
     * Vorstufe: richtiger Schienenblock, nur mit gewollten Gleisnachbarn verbunden, noch nicht mit allen, und wo einer
     * fehlt, liegt noch keine Schiene (siehe {@link RailPlan#partialOk}) - wie im Offline-Modell.
     */
    static RailFit railFit(World world, TargetIndex index, BlockPos p, java.util.Map<BlockPos, BlockState> over) {
        BlockState want = index.stateAt(p);
        BlockState cur = stateIn(world, p, over);
        if (want == null || !RailSim.isRail(want) || !cur.isOf(want.getBlock())) return RailFit.WRONG;
        if (WorldScanner.matches(cur, want)) return RailFit.FINAL;
        if (railPlan == null) return RailFit.WRONG;
        List<BlockPos> m = RailSim.connections(world, p, over);
        // "steht aus": dort liegt noch keine Schiene - und sie ist nicht aufgegeben (sonst bliebe die Vorstufe fuer immer so)
        return railPlan.partialOk(p, m, n -> !RailSim.isRail(stateIn(world, n, over)) && !index.isDropped(n), RailSim.shape(want))
            ? RailFit.PARTIAL : RailFit.WRONG;
    }

    private static BlockState stateIn(World world, BlockPos p, java.util.Map<BlockPos, BlockState> over) {
        BlockState s = over == null ? null : over.get(p);
        return s != null ? s : world.getBlockState(p);
    }

    /**
     * Kann Warten der Schiene bei {@code pos} noch helfen? Ja, solange ein Gleisnachbar - von ihr oder von einer
     * beruehrten Schiene, die schon liegt - noch nicht liegt: dann aendert sich ringsum noch etwas.
     */
    static boolean railWaitHelps(World world, TargetIndex index, BlockPos pos) {
        if (railPlan == null) return false;
        // Eine eigene Hilfsschiene daneben geht wieder weg, sobald ihr Ziel liegt (fremde Schienen bleiben)
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos m = pos.offset(d);
            for (BlockPos q : new BlockPos[] {m, m.up(), m.down()}) {
                if (index.stateAt(q) == null && RailSim.isRail(world.getBlockState(q)) && (helperHeld.test(q) || ownHelper.test(q))) return true;
            }
        }
        // Aufgegebene Gleisnachbarn kommen nicht mehr
        for (BlockPos n : railPlan.links(pos)) if (!RailSim.isRail(world.getBlockState(n)) && !index.isDropped(n)) return true;
        for (BlockPos q : railPlan.contacts(pos)) {
            if (!RailSim.isRail(world.getBlockState(q))) continue;
            for (BlockPos n : railPlan.links(q)) if (!RailSim.isRail(world.getBlockState(n)) && !index.isDropped(n)) return true;
        }
        return false;
    }

    /**
     * Ergebnis einer gedachten Schiene: {@code exact} = Endform (sonst Vorstufe), die Zustaende danach (neue Schiene
     * und umgebogene Nachbarn) und die Startformen beim Setzen (Blickrichtung: NORTH_SOUTH/EAST_WEST), die dahin fuehren.
     */
    record RailTry(boolean exact, java.util.Map<BlockPos, BlockState> after, java.util.Set<net.minecraft.block.enums.RailShape> starts,
                   java.util.Set<net.minecraft.block.enums.RailShape> partialStarts) {}

    /**
     * Kaeme die Schiene {@code want} bei {@code pos} jetzt richtig heraus (fuer eine der beiden Blickrichtungen
     * beim Setzen), ohne eine fertige Nachbarschiene (oder Vorstufe) zu verbiegen? {@code extra}: gedachte weitere
     * Schienen. Endform geht vor; sonst (mit {@code allowPartial}) eine gueltige Vorstufe. null = weder noch.
     */
    static RailTry railTry(World world, TargetIndex index, BlockPos pos, BlockState want,
                           java.util.Map<BlockPos, BlockState> extra, boolean allowPartial) {
        boolean water = world.getFluidState(pos).getFluid() == net.minecraft.fluid.Fluids.WATER;
        java.util.EnumSet<net.minecraft.block.enums.RailShape> ok = java.util.EnumSet.noneOf(net.minecraft.block.enums.RailShape.class);
        java.util.EnumSet<net.minecraft.block.enums.RailShape> part = java.util.EnumSet.noneOf(net.minecraft.block.enums.RailShape.class);
        java.util.Map<BlockPos, BlockState> okAfter = null, partAfter = null;
        for (net.minecraft.block.enums.RailShape start : RAIL_STARTS) {
            BlockState placed = RailSim.withShape(want.getBlock().getDefaultState(), start);
            if (placed.contains(net.minecraft.state.property.Properties.WATERLOGGED)) {
                placed = placed.with(net.minecraft.state.property.Properties.WATERLOGGED, water);
            }
            java.util.Map<BlockPos, BlockState> after = RailSim.place(world, pos, placed, extra);
            BlockState mine = after.get(pos);
            if (mine == null) continue;
            // Gesamtlage danach (RailSim.place laesst unveraenderte gedachte Schienen weg - fuer die Verbindungen zaehlen sie)
            java.util.Map<BlockPos, BlockState> overlay = after;
            if (extra != null) { overlay = new java.util.HashMap<>(extra); overlay.putAll(after); }
            if (!railNeighborsOk(world, index, pos, after, extra, overlay)) continue;
            if (RailSim.shape(mine) == RailSim.shape(want)) {
                ok.add(start);
                if (okAfter == null) okAfter = after;
            } else if (allowPartial && railFit(world, index, pos, overlay) == RailFit.PARTIAL) {
                part.add(start);
                if (partAfter == null) partAfter = after;
            }
        }
        if (!ok.isEmpty()) return new RailTry(true, okAfter, ok, part);
        if (!part.isEmpty()) return new RailTry(false, partAfter, part, part);
        return null;
    }

    private static final net.minecraft.block.enums.RailShape[] RAIL_STARTS = {
        net.minecraft.block.enums.RailShape.NORTH_SOUTH, net.minecraft.block.enums.RailShape.EAST_WEST};

    /**
     * Duerfen die Nachbarschienen so umbiegen, wie {@code after} es sagt (Setzen bei {@code pos})? Gedachte Schienen
     * ({@code extra}): stimmten sie, duerfen sie nicht falsch werden. Echte: siehe {@link #railChangeOk}.
     * {@code overlay}: die ganze Lage danach (extra plus after).
     */
    static boolean railNeighborsOk(World world, TargetIndex index, BlockPos pos, java.util.Map<BlockPos, BlockState> after,
                                   java.util.Map<BlockPos, BlockState> extra, java.util.Map<BlockPos, BlockState> overlay) {
        for (var e : after.entrySet()) {
            BlockPos k = e.getKey();
            if (k.equals(pos)) continue;
            if (extra != null && extra.containsKey(k)) {
                BlockState was = extra.get(k), tw = index.stateAt(k);
                if (tw != null && RailSim.isRail(tw) && RailSim.isRail(was) && WorldScanner.matches(was, tw)
                    && !WorldScanner.matches(e.getValue(), tw)) return false;
                continue;
            }
            if (!railChangeOk(world, index, k, e.getValue(), overlay)) return false;
        }
        return true;
    }

    /** Endform oder Vorstufe moeglich? (Siehe {@link #railTry}.) */
    static boolean railReady(World world, TargetIndex index, BlockPos pos, BlockState want, java.util.Map<BlockPos, BlockState> extra) {
        return railTry(world, index, pos, want, extra, true) != null;
    }

    /** Nur die Endform (fuer Hilfsschienen und kurzen Abbau - die sind genau dafuer da). */
    static boolean railReadyExact(World world, TargetIndex index, BlockPos pos, BlockState want, java.util.Map<BlockPos, BlockState> extra) {
        return railTry(world, index, pos, want, extra, false) != null;
    }

    /** Wie {@link #railReadyExact}, liefert aber die Zustaende danach (neue Schiene und umgebogene Nachbarn) oder null. */
    static java.util.Map<BlockPos, BlockState> railResult(World world, TargetIndex index, BlockPos pos, BlockState want,
                                                          java.util.Map<BlockPos, BlockState> extra) {
        RailTry t = railTry(world, index, pos, want, extra, false);
        return t == null ? null : t.after();
    }

    /**
     * Fuer den Loeser: mit welchen Startformen (Blickrichtung beim Setzen) darf die Bauplan-Schiene bei {@code pos}
     * jetzt kommen? Endform, sonst Vorstufe; bei "trotzdem legen" jede, die nichts Fertiges verbiegt (gibt es keine:
     * jede). null = keine Bauplan-Schiene (Hilfsschiene: der Loeser rechnet selbst). Das Ergebnis haengt nur von der
     * Startform ab, nicht vom Klickpunkt - darum einmal je Tick und Stelle gerechnet.
     */
    static java.util.Set<net.minecraft.block.enums.RailShape> railStarts(World world, TargetIndex index, BlockPos pos) {
        BlockState want = index.stateAt(pos);
        if (want == null || !RailSim.isRail(want)) return null;
        long t = world.getTime();
        if (t != startsTick || world != startsWorld || index != startsIndex) {
            startsCache.clear();
            startsTick = t;
            startsWorld = world;
            startsIndex = index;
        }
        boolean loose = index.isRailLoose(pos);
        BlockPos key = pos.toImmutable();
        StartsEntry cached = startsCache.get(key);
        if (cached != null && cached.loose() == loose) return cached.starts();
        java.util.Set<net.minecraft.block.enums.RailShape> out;
        java.util.Set<net.minecraft.block.enums.RailShape> fallback = java.util.Set.of();
        if (loose) {
            out = java.util.EnumSet.noneOf(net.minecraft.block.enums.RailShape.class);
            for (net.minecraft.block.enums.RailShape start : RAIL_STARTS) {
                java.util.Map<BlockPos, BlockState> after = RailSim.place(world, pos,
                    RailSim.withShape(want.getBlock().getDefaultState(), start), null);
                if (railNeighborsOk(world, index, pos, after, null, after)) out.add(start);
            }
            if (out.isEmpty()) out = java.util.EnumSet.of(RAIL_STARTS[0], RAIL_STARTS[1]);
        } else {
            RailTry r = railTry(world, index, pos, want, null, true);
            out = r == null ? java.util.EnumSet.noneOf(net.minecraft.block.enums.RailShape.class) : r.starts();
            fallback = r == null || !r.exact() ? java.util.Set.of() : r.partialStarts();
        }
        startsCache.put(key, new StartsEntry(loose, out, fallback));
        return out;
    }

    /**
     * Startformen, mit denen die Schiene bei {@code pos} wenigstens als Vorstufe kaeme, obwohl auch die Endform ginge - fuer den
     * Loeser, wenn von seinem Platz aus nur die andere Blickrichtung geht (leer = keine). Nach {@link #railStarts}.
     */
    static java.util.Set<net.minecraft.block.enums.RailShape> railFallbackStarts(World world, TargetIndex index, BlockPos pos) {
        StartsEntry e = startsCache.get(pos);
        return e == null ? java.util.Set.of() : e.fallback();
    }

    private record StartsEntry(boolean loose, java.util.Set<net.minecraft.block.enums.RailShape> starts,
                               java.util.Set<net.minecraft.block.enums.RailShape> fallback) {}
    private static final java.util.Map<BlockPos, StartsEntry> startsCache = new java.util.HashMap<>();
    private static long startsTick = Long.MIN_VALUE;
    private static World startsWorld;
    private static TargetIndex startsIndex;

    /** Nach einem eigenen Klick hat sich die Welt geaendert - die Startformen neu rechnen. */
    static void railStartsChanged() { startsCache.clear(); }

    /**
     * Darf die Schiene bei {@code p} diese Form bekommen ({@code overlay}: die ganze Lage danach, darf null sein)? Stimmt
     * sie laut Schematic gerade, muss sie stimmen bleiben; ist sie eine Vorstufe, muss sie danach Endform oder weiter
     * gueltige Vorstufe sein (sonst verbiegt eine neue Schiene sie zu einem ungewollten Nachbarn). War sie ohnehin falsch: ja.
     */
    static boolean railChangeOk(World world, TargetIndex index, BlockPos p, BlockState next, java.util.Map<BlockPos, BlockState> overlay) {
        BlockState want = index.stateAt(p);
        if (want == null || !RailSim.isRail(want)) return true;
        BlockState cur = world.getBlockState(p);
        if (WorldScanner.matches(cur, want)) return WorldScanner.matches(next, want);
        if (railFit(world, index, p, null) != RailFit.PARTIAL) return true; // war ohnehin falsch
        java.util.Map<BlockPos, BlockState> o = overlay;
        if (o == null || o.get(p) != next) {
            o = overlay == null ? new java.util.HashMap<>() : new java.util.HashMap<>(overlay);
            o.put(p, next);
        }
        return railFit(world, index, p, o) != RailFit.WRONG;
    }

    /**
     * Abhilfe fuer eine Schiene, die so nicht richtig herauskaeme: erst eine Hilfsschiene (siehe
     * {@link #railHelperFor}), sonst eine fertige Nachbarschiene kurz abbauen, die im Weg ist (sie kam zu frueh -
     * z.B. das Stichgleis vor dem Gleis, an dem es endet). Zustand Luft = "kurz abbauen".
     */
    static TargetIndex.RailHelp railFix(World world, TargetIndex index, BlockPos pos, BlockState want) {
        TargetIndex.RailHelp h = railHelperFor(world, index, pos, want);
        if (h != null) return h;
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos n = pos.offset(d);
            BlockState ns = world.getBlockState(n);
            BlockState nw = index.stateAt(n);
            if (!RailSim.isRail(ns) || nw == null || !WorldScanner.matches(ns, nw) || index.isHeld(n)) continue;
            if (!index.railRemovalAllowed(n)) continue; // jede Schiene hoechstens einmal - sonst pendelt es zwischen zwei Gleisen
            // Nur, wenn Warten nichts bringt: alle anderen Gleisnachbarn, die der Nachbar laut Plan bekommt, liegen schon -
            // "voll" wuerde er nur ueber uns. (Parallele Gleise: erst das Nachbargleis fertig, dann geht es von selbst.)
            boolean waitHelps = false;
            for (Direction e : RailSim.ends(RailSim.shape(nw))) {
                BlockPos m = n.offset(e);
                if (m.getX() == pos.getX() && m.getZ() == pos.getZ()) continue;
                for (BlockPos q : new BlockPos[] {m, m.up(), m.down()}) {
                    BlockState qw = index.stateAt(q);
                    if (qw != null && RailSim.isRail(qw) && index.isOpen(q)) waitHelps = true;
                }
            }
            // ... ausser es wartet schon oft vergeblich (zwei Gleise warten gegenseitig aufeinander - Verklemmung).
            if (waitHelps && index.railStalls(pos) < RAIL_WAITS_BEFORE_REMOVAL) continue;
            java.util.Map<BlockPos, BlockState> without = new java.util.HashMap<>();
            without.put(n, net.minecraft.block.Blocks.AIR.getDefaultState());
            java.util.Map<BlockPos, BlockState> afterMine = railResult(world, index, pos, want, without);
            if (afterMine != null) {
                // ... und die abgebaute kaeme danach selbst wieder richtig hin (sonst pendelt es nur).
                java.util.Map<BlockPos, BlockState> both = new java.util.HashMap<>(without);
                both.putAll(afterMine);
                both.remove(n);
                both.put(n, net.minecraft.block.Blocks.AIR.getDefaultState());
                if (!railReadyExact(world, index, n, nw, both)) continue;
                return new TargetIndex.RailHelp(n, pos, net.minecraft.block.Blocks.AIR.getDefaultState(), null);
            }
        }
        return null;
    }

    /**
     * Haengt es an einem Gleisende daneben (hat erst eine Verbindung, wuerde sich also zur neuen Schiene
     * biegen)? Dann eine Hilfsschiene hinter dieses Ende: damit ist es "voll" und bleibt, wie es soll - die
     * neue Schiene kommt richtig heraus, und die Hilfsschiene geht danach wieder weg (Schienen aendern sich
     * beim Abbauen nicht). Liefert {Hilfsstelle, Ziel, Zustand der Hilfsschiene} oder null.
     */
    static TargetIndex.RailHelp railHelperFor(World world, TargetIndex index, BlockPos pos, BlockState want) {
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos n = pos.offset(d);
            BlockState ns = world.getBlockState(n);
            BlockState nw = index.stateAt(n);
            if (!RailSim.isRail(ns) || nw == null || !RailSim.isRail(nw) || !WorldScanner.matches(ns, nw)) continue;
            // Zeigt die gewollte Form des Nachbarn zu uns? Dann ist die Verbindung ja gewollt.
            boolean toUs = false;
            for (Direction e : RailSim.ends(RailSim.shape(nw))) if (e == d.getOpposite()) toUs = true;
            if (toUs) continue;
            for (Direction e : RailSim.ends(RailSim.shape(nw))) {
                BlockPos h = n.offset(e);
                if (h.equals(pos) || index.stateAt(h) != null) continue;           // Schematic-Stelle: nicht anfassen
                TargetIndex.RailHelp help = railHelperAt(world, index, pos, want, n, ns, nw, e, h, null);
                // Neben dem Gleisende kein Boden, aber eine Ebene tiefer: dort hin - das Ende verbindet sich schraeg
                // nach unten und ist dann ebenfalls "voll" (Gleisfeld am Rand einer Ebene)
                if (help == null && freeCell(world, h) && index.stateAt(h.down()) == null) {
                    help = railHelperAt(world, index, pos, want, n, ns, nw, e, h.down(), null);
                    // Auch darunter nichts (Gleisfeld in der Luft, Bambus-Modul oben): neben das Ende, vorher ein
                    // Stuetzblock darunter - angesetzt an den Block unter dem Gleisende
                    if (help == null) help = railHelperAt(world, index, pos, want, n, ns, nw, e, h, h.down());
                }
                if (help != null) return help;
            }
        }
        return null;
    }

    private static boolean freeCell(World world, BlockPos h) {
        BlockState hs = world.getBlockState(h);
        return (hs.isAir() || hs.isReplaceable()) && hs.getFluidState().isEmpty();
    }

    /**
     * Hilfsschiene genau bei {@code h} (hinter dem Gleisende {@code n} in Richtung {@code e}) - oder null. Mit
     * {@code support} (= {@code h.down()}) steht sie auf einem Stuetzblock, der vorher dorthin kommt.
     */
    private static TargetIndex.RailHelp railHelperAt(World world, TargetIndex index, BlockPos pos, BlockState want, BlockPos n,
                                                     BlockState ns, BlockState nw, Direction e, BlockPos h, BlockPos support) {
        if (h.equals(pos) || index.stateAt(h) != null || !freeCell(world, h) || helperFailed.test(h)) return null;
        if (RailSim.isRail(world.getBlockState(h.up())) || RailSim.isRail(world.getBlockState(h.down()))) return null;
        if (support != null) {
            // Stuetze: leere Zelle ausserhalb des Bauplans, anzusetzen an die Seite des Blocks unter dem Gleisende
            BlockPos under = n.down();
            if (index.stateAt(support) != null || !freeCell(world, support) || helperHeld.test(support) || helperFailed.test(support)
                || !net.minecraft.block.Block.isFaceFullSquare(world.getBlockState(under).getCollisionShape(world, under), e)) return null;
        } else if (!net.minecraft.block.Block.isFaceFullSquare(world.getBlockState(h.down()).getCollisionShape(world, h.down()), Direction.UP)) {
            return null;
        }
        BlockState rail = RailSim.withShape(net.minecraft.block.Blocks.RAIL.getDefaultState(),
            e.getAxis() == Direction.Axis.X ? net.minecraft.block.enums.RailShape.EAST_WEST : net.minecraft.block.enums.RailShape.NORTH_SOUTH);
        java.util.Map<BlockPos, BlockState> afterHelper = RailSim.place(world, h, rail, null);
        // Die Hilfsschiene darf nichts Fertiges verbiegen - und der Nachbar muss danach "voll" und richtig sein.
        if (!WorldScanner.matches(afterHelper.getOrDefault(n, ns), nw)) return null;
        for (var en : afterHelper.entrySet()) {
            if (en.getKey().equals(h) || en.getKey().equals(n)) continue;
            if (!railChangeOk(world, index, en.getKey(), en.getValue(), afterHelper)) return null;
        }
        return railReadyExact(world, index, pos, want, afterHelper) ? new TargetIndex.RailHelp(h, pos, afterHelper.get(h), support) : null;
    }

    /**
     * Jeder Klick auf einen Block (Setzen gegen einen Nachbarn, Bearbeiten, Abbauen) braucht einen
     * Blickstrahl, der durch eine freie Nachbarzelle hineinkommt. Ist {@code pos} fuer einen noch
     * offenen Nachbarn die einzige freie Zelle und soll hier ein voller Block hin, dann muss erst
     * der Nachbar fertig werden - sonst ist er eingeschlossen.
     */
    /**
     * Liegt direkt darunter eine noch offene Schiene des Bauplans (und kommt dieser Block mit Kollision darueber)? Dann
     * erst die Schiene - unter einer 1 hohen Decke kommt er an sie nur noch vom Rand aus heran (Bambus-Farm: Schienen
     * zwischen zwei Moosebenen). Lose gelegte Schienen sind nicht mehr offen - lose markierte, noch nicht gelegte schon.
     */
    private static boolean coversOpenRail(World world, TargetIndex index, BlockPos pos, BlockState want) {
        BlockPos b = pos.down();
        BlockState below = index.stateAt(b);
        if (below == null || !RailSim.isRail(below) || !index.isOpen(b)) return false; // lose gelegt = nicht mehr offen
        // ... und die Schiene kann ueberhaupt kommen (ihr Boden steht oder kommt noch) - sonst warteten beide aufeinander
        if (!SpecialBlocks.baseState(below).canPlaceAt(world, b) && !index.isOpen(b.down())) return false;
        return !want.getCollisionShape(world, pos).isEmpty();
    }

    private static boolean closesLastOpening(World world, TargetIndex index, BlockPos pos, BlockState want) {
        if (blocksRays(world, pos) || !net.minecraft.block.Block.isShapeFullCube(want.getOutlineShape(world, pos))) return false;
        for (Direction d : Direction.values()) {
            BlockPos n = pos.offset(d);
            if (!index.isOpen(n)) continue;
            BlockState nw = index.stateAt(n);
            if (nw == null || WorldScanner.matchesFully(world.getBlockState(n), nw)) continue;
            int free = 0;
            for (Direction e : Direction.values()) {
                if (!blocksRays(world, n.offset(e)) && ++free > 1) break;
            }
            if (free == 1) return true; // die einzige freie Zelle ist pos selbst
        }
        return false;
    }

    /** Laesst die Zelle keinen Blickstrahl durch (voller Umriss)? */
    private static boolean blocksRays(World world, BlockPos p) {
        BlockState s = world.getBlockState(p);
        return !s.isAir() && net.minecraft.block.Block.isShapeFullCube(s.getOutlineShape(world, p));
    }

    private static boolean freeBelow(World world, BlockPos pos) {
        BlockState b = world.getBlockState(pos.down());
        return b.isAir() || b.isReplaceable();
    }

    /** Kleiner Aufschlag fuer Bloecke, fuer die er sich weit umdrehen muesste (0..4). */
    private static double turnCost(Vec3d eye, Vec3d look, BlockPos pos) {
        Vec3d dir = Vec3d.ofCenter(pos).subtract(eye);
        double len = dir.length();
        if (len < 1e-6) return 0;
        double cos = Math.max(-1, Math.min(1, dir.dotProduct(look) / len));
        return Math.toDegrees(Math.acos(cos)) / 45.0;
    }

    /** Fernsuche: naechstgelegene noch offene Zellen der Ebene (zum Hinlaufen). */
    private static Optional<Candidate> fallback(World world, TargetIndex index, MaterialManager.InvSnapshot inv,
                                                long now, Vec3d eye, int layer, int pcx, int pcz) {
        List<Long> keys = new ArrayList<>(index.cellKeys(layer));
        keys.sort((a, b) -> Long.compare(cellDistSq(a, pcx, pcz), cellDistSq(b, pcx, pcz)));

        int examined = 0;
        for (Long key : keys) {
            if (examined++ >= FALLBACK_CELLS) break;
            Set<BlockPos> cell = index.cell(layer, (int) (key >> 32), (int) (long) key);
            if (cell == null) continue;
            Candidate nearest = null;
            double nearestD = Double.MAX_VALUE;
            for (BlockPos pos : new ArrayList<>(cell)) {
                if (!index.contains(pos)) continue;
                Candidate cand = evaluate(world, index, inv, now, pos);
                if (cand == null) continue;
                double d = eye.squaredDistanceTo(Vec3d.ofCenter(pos));
                if (d < nearestD) { nearestD = d; nearest = cand; }
            }
            if (nearest != null) return Optional.of(nearest);
        }
        return Optional.empty();
    }

    private static long cellDistSq(long key, int pcx, int pcz) {
        int cx = (int) (key >> 32), cz = (int) key;
        long dx = cx - pcx, dz = cz - pcz;
        return dx * dx + dz * dz;
    }

    /** Zell-Koordinaten in Chebyshev-Abstand {@code r} um (pcx,pcz). */
    private static List<int[]> ring(int pcx, int pcz, int r) {
        List<int[]> out = new ArrayList<>();
        if (r == 0) { out.add(new int[] {pcx, pcz}); return out; }
        for (int cx = pcx - r; cx <= pcx + r; cx++) {
            out.add(new int[] {cx, pcz - r});
            out.add(new int[] {cx, pcz + r});
        }
        for (int cz = pcz - r + 1; cz <= pcz + r - 1; cz++) {
            out.add(new int[] {pcx - r, cz});
            out.add(new int[] {pcx + r, cz});
        }
        return out;
    }

    /** Wasser- oder Lavaquelle (kein Block mit Wasser darin)? */
    static boolean isFluid(BlockState s) {
        return s.getBlock() instanceof net.minecraft.block.FluidBlock;
    }

    /**
     * Gibt es im Umkreis 2 noch offene Schematic-Bloecke (keine Fluessigkeit), die gerade selbst
     * baubar sind (Auflage da, nicht zurueckgestellt)? Nur auf die lohnt sich das Warten - wer
     * selbst wartet (evtl. sogar auf diesen Block), wird nicht abgewartet, sonst verklemmt es.
     */
    private static boolean openSolidNear(World world, TargetIndex index, BlockPos pos) {
        return openSolidNear(world, index, pos, null);
    }

    /** Wie oben, {@code except} zaehlt nicht mit (gilt schon als gesetzt). */
    private static boolean openSolidNear(World world, TargetIndex index, BlockPos pos, BlockPos except) {
        for (BlockPos q : BlockPos.iterate(pos.add(-2, -2, -2), pos.add(2, 2, 2))) {
            if (q.equals(pos) || q.equals(except) || !index.contains(q)) continue;
            BlockState w = index.stateAt(q);
            // Korallen warten ihrerseits aufs Wasser, Ausloeser (Observer ...) kommen ohnehin zuletzt -
            // auf beide nicht warten, sonst wartet jeder auf jeden. Randbloecke des Beckens prueft
            // flowNotContained ohnehin.
            if (w != null && !isFluid(w) && !SpecialBlocks.needsWater(w) && !SpecialBlocks.isTrigger(w)
                && placeableNow(world, q, w)) return true;
        }
        return false;
    }

    /** Laeuft Wasser in die Zelle, sobald sie frei ist (Wasser darueber oder seitlich daneben)? */
    private static boolean waterAbove(World world, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            if (world.getFluidState(pos.offset(d)).isIn(net.minecraft.registry.tag.FluidTags.WATER)) return true;
        }
        return false;
    }

    /** Liefe Wasser aus der (dann leeren) Zelle seitlich oder nach unten in eine freie Zelle weiter? */
    private static boolean holeWouldLeak(World world, TargetIndex index, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (d == Direction.UP) continue;
            BlockPos m = pos.offset(d);
            if (index.fluidAt(m, net.minecraft.fluid.Fluids.WATER)) continue; // dort soll ohnehin Wasser hin
            BlockState c = world.getBlockState(m);
            if (c.isAir() || c.isReplaceable()) return true;
        }
        return false;
    }

    /** Liesse sich der Block gerade setzen (Auflage da, Nachbar zum Anklicken)? Nur auf solche lohnt Warten. */
    private static boolean placeableNow(World world, BlockPos q, BlockState w) {
        return hasSolidNeighbor(world, q) && SpecialBlocks.baseState(w).canPlaceAt(world, q);
    }

    /**
     * Muss Wasser an {@code pos} (Quelle oder Durchnaessen eines Blocks) noch warten? Dann ist es
     * schon zurueckgestellt (bzw. nach zweimaligem Auslaufen aufgegeben - lieber kein Wasser als
     * eine Flut, z.B. wenn die Schematic mitten im Becken endet).
     */
    static boolean waterMustWait(World world, TargetIndex index, BlockPos pos, BlockState want, long now) {
        if (index.spills(pos) >= 2) { index.drop(pos); return true; }
        if (index.spillWait(pos, now) || openSolidNear(world, index, pos) || flowNotContained(world, index, pos, want)) {
            index.defer(pos, 100, now, TargetIndex.Reason.LATER);
            return true;
        }
        return false;
    }

    /** So viele Zellen verfolgt die Pruefung des Fliessbereichs hoechstens (groesser = gilt als nicht dicht). */
    private static final int FLOW_REGION_MAX = 4000;

    /**
     * Ist der Fliessbereich dieser Quelle noch nicht eingefasst? Die Schematic enthaelt das fertige
     * Wasser (Quellen, Fliessendes, Blasensaeulen): alle damit verbundenen Wasserzellen bilden den
     * Bereich, in den die Quelle laufen wird. Solange einer ihrer festen Nachbarn laut Schematic
     * noch fehlt, liefe das Wasser dort hinaus (und spuelte Redstone, Schienen, Fackeln weg) -
     * dann wartet die Quelle. Nur seitlich und nach unten: nach oben laeuft nichts (ein Deckel
     * darf nach dem Wasser kommen). Noch offene lebende Korallen gehoeren zum Bereich - dort
     * steht erst Wasser, dann kommt die Koralle hinein. Ein durchnaesster Block des Bereichs, der
     * noch gar nicht steht, laesst das Wasser in jede Richtung durch (erst die Treppe/Falltuer, die
     * es sonst lenkt) - dann wartet die Quelle ebenfalls; steht er trocken, haelt er Fliesswasser ab.
     */
    private static boolean flowNotContained(World world, TargetIndex index, BlockPos src, BlockState want) {
        return flowNotContained(world, index, src, want, null);
    }

    /**
     * Wasser-Nachbarquelle der Koralle {@code coral}, deren Becken dicht waere, sobald die Koralle steht
     * (null = keine). Die setzt der Builder direkt nach der Koralle.
     */
    static BlockPos waterAfterCoral(World world, TargetIndex index, BlockPos coral, long now) {
        for (Direction d : Direction.values()) {
            BlockPos n = coral.offset(d);
            BlockState nw = index.stateAt(n);
            if (nw == null || !isFluid(nw) || !index.isOpen(n)) continue;
            if (index.spills(n) >= 2 || index.spillWait(n, now)) continue;
            // Dieselben Bedingungen wie beim Setzen des Wassers (waterMustWait) - sonst stirbt die Koralle.
            if (openSolidNear(world, index, n, coral)) continue;
            if (!flowNotContained(world, index, n, nw, coral)) return n;
        }
        return null;
    }

    private static boolean waterReadyOnceClosed(World world, TargetIndex index, BlockPos coral, long now) {
        return waterAfterCoral(world, index, coral, now) != null;
    }

    /** Wie oben; {@code closed} gilt dabei schon als gesetzt (dicht). */
    private static boolean flowNotContained(World world, TargetIndex index, BlockPos src, BlockState want, BlockPos closed) {
        net.minecraft.fluid.Fluid fluid = want.getFluidState().getFluid();
        boolean water = fluid.matchesType(net.minecraft.fluid.Fluids.WATER);
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        queue.add(src);
        seen.add(src);
        while (!queue.isEmpty() && seen.size() <= FLOW_REGION_MAX) {
            BlockPos c = queue.poll();
            for (Direction d : Direction.values()) {
                if (d == Direction.UP) continue;
                BlockPos n = c.offset(d);
                if (!seen.add(n) || n.equals(closed)) continue;
                if (index.fluidAt(n, fluid)) {
                    if (missingWaterlogged(world, index, n) && leaksWithoutBlock(world, index, n, fluid)) return true;
                    queue.add(n);
                    continue;
                }
                BlockState nw = index.stateAt(n);
                if (water && nw != null && index.isOpen(n)) {
                    if (SpecialBlocks.needsWater(nw)) {
                        if (leaksWithoutBlock(world, index, n, fluid)) return true; // offene Zelle: Wasser liefe weiter
                        queue.add(n);
                        continue;
                    }
                }
                // Ein fester Rand des Wasserbereichs laut Schematic: steht er schon? Zaehlt nach der Welt, nicht
                // nach dem Index - auch ein aufgegebener Randblock fehlt (sonst liefe es dort hinaus).
                if (nw != null && (index.isOpen(n) || replaceable(world, n))) return true;
            }
        }
        return !queue.isEmpty(); // zu gross zum Pruefen: nicht als dicht werten
    }

    /** Soll bei {@code n} ein durchnaesster Block (Falltuer, Treppe, Seegurke ...) hin, der noch fehlt (auch aufgegeben)? */
    private static boolean missingWaterlogged(World world, TargetIndex index, BlockPos n) {
        BlockState nw = index.stateAt(n);
        return nw != null && !isFluid(nw) && replaceable(world, n);
    }

    /** Leer bzw. ersetzbar (Luft, Gras, Wasser ...) - Wasser koennte hineinlaufen. */
    private static boolean replaceable(World world, BlockPos p) {
        BlockState c = world.getBlockState(p);
        return c.isAir() || c.isReplaceable();
    }

    /**
     * Fehlt der Block bei {@code n} noch, lenkt er das Wasser nicht (eine untere Falltuer haelt es
     * sonst nach unten ab): liefe es von dort seitlich oder nach unten in eine Zelle, die weder zum
     * Wasser noch zur Schematic gehoert? Dann erst den Block.
     */
    private static boolean leaksWithoutBlock(World world, TargetIndex index, BlockPos n, net.minecraft.fluid.Fluid fluid) {
        for (Direction d : Direction.values()) {
            if (d == Direction.UP) continue;
            BlockPos m = n.offset(d);
            if (index.fluidAt(m, fluid) || index.isOpen(m)) continue;
            BlockState c = world.getBlockState(m);
            if (c.isAir() || c.isReplaceable()) return true;
        }
        return false;
    }

    /** Wie {@link #openSolidNear}, aber ohne andere Ausloeser (die warten ja selbst). */
    private static boolean openOtherNear(World world, TargetIndex index, BlockPos pos) {
        for (BlockPos q : BlockPos.iterate(pos.add(-2, -2, -2), pos.add(2, 2, 2))) {
            if (q.equals(pos) || !index.contains(q)) continue;
            BlockState w = index.stateAt(q);
            // Nur auf das warten, was sich jetzt setzen laesst - eine Schiene, die den Observer als
            // Auflage braucht, oder eine Koralle, die aufs Wasser wartet, warten ja selbst.
            if (w != null && !isFluid(w) && !SpecialBlocks.isTrigger(w) && !SpecialBlocks.needsWater(w)
                && placeableNow(world, q, w)) return true;
        }
        return false;
    }

    private static boolean hasOpenSchematicNeighbor(TargetIndex index, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (index.isOpen(pos.offset(d))) return true;
        }
        return false;
    }

    /** Gibt es einen freien Nicht-Schematic-Nachbarn, der selbst anklickbaren Halt hat? */
    private static boolean helperSpot(World world, TargetIndex index, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockPos n = pos.offset(d);
            BlockState ns = world.getBlockState(n);
            if (index.stateAt(n) != null || (!ns.isAir() && !ns.isReplaceable())) continue;
            for (Direction e : Direction.values()) {
                BlockPos m = n.offset(e);
                if (m.equals(pos)) continue;
                BlockState ms = world.getBlockState(m);
                if (!ms.isAir() && !ms.isReplaceable()) return true;
            }
        }
        return false;
    }

    static boolean hasSolidNeighbor(World world, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockState s = world.getBlockState(pos.offset(d));
            if (!s.isAir() && !s.isReplaceable()) return true;
        }
        return false;
    }

    private static int builtNeighbors(World world, BlockPos pos) {
        int n = 0;
        for (Direction d : Direction.values()) {
            BlockState s = world.getBlockState(pos.offset(d));
            if (!s.isAir() && !s.isReplaceable()) n++;
        }
        return n;
    }

    /** Nachbarn (Flaechen), die laut Schematic dieselbe Blockart sind, ob schon gebaut oder noch offen. */
    private static int sameKindNeighbors(World world, TargetIndex index, BlockPos pos, BlockState want) {
        int n = 0;
        for (Direction d : Direction.values()) {
            BlockState w = index.stateAt(pos.offset(d));
            if (w != null && w.getBlock() == want.getBlock()) n++;
        }
        return n;
    }

    /** Nachbarn, die laut Schematic dran sind UND schon korrekt stehen. */
    private static int correctNeighbors(World world, TargetIndex index, BlockPos pos) {
        int n = 0;
        for (Direction d : Direction.values()) {
            BlockPos nPos = pos.offset(d);
            BlockState want = index.stateAt(nPos);
            if (want == null) continue;
            if (WorldScanner.matches(world.getBlockState(nPos), want)) n++;
        }
        return n;
    }
}
