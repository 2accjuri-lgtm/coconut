package coconut.builder.path;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.GameOptions;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import coconut.builder.build.Aim;

import java.util.List;

/**
 * Verfolgt einen mit {@link PathFinder} berechneten Weg per Tastensteuerung
 * (Vorwaerts + Springen). Eigenstaendig, ohne Fremdmod. Beim Ankommen oder bei
 * Steckenbleiben werden die Tasten sauber wieder losgelassen.
 *
 * <p>Kantenplaetze: Mit {@link #startTo(World, ClientPlayerEntity, BlockPos, Vec3d)}
 * kann das Ziel eine genaue Position sein, auch ein Stueck ueber die Blockkante
 * hinaus. Dann laeuft er erst zur Blockmitte und schiebt sich geduckt an die
 * Kante (wie ein Spieler beim Bridgen). Solange er nicht sicher auf festem Boden
 * steht, bleibt er geduckt - so faellt er nicht herunter.
 */
public final class LocalPather {
    private static final int BASE_TICKS = 60;       // Grundbudget je Weg
    private static final int TICKS_PER_BLOCK = 8;   // Gehen ~4,3 Bloecke/s -> reichlich Puffer
    private static final int STUCK_TICKS = 40;       // ~2 s ohne Fortschritt
    private static final int EDGE_TICKS = 40;        // so lange darf das Heranschieben dauern
    private static final double SPRINT_MIN = 3.5;    // erst ab so viel Abstand zum Wegpunkt sprinten
    /** Ab hier das Ziel mit kurzen Tastendruecken anrutschen (statt schleichen). */
    private static final double FINE_RANGE = 0.8;
    /** Nachrutschen nur kurz - und nur, wenn die Hitbox noch im Block steckt, der gleich gesetzt wird. */
    private static final int FINE_TICKS = 60;
    /** So genau muss er am Ende eines Weges ankommen (keine Blockmitte mehr noetig). */
    private static final double END_TOLERANCE = 0.45;
    /** ... und so genau an einem Platz, von dem aus ein Klick vorausberechnet wurde. */
    private static final double PRECISE_TOLERANCE = 0.12;
    /** Blick nach unten beim Laufen: so bleibt der Blick nah an dem, was er gleich setzt (kein Hoch und Runter). */
    private static final float WALK_PITCH_MIN = 10f, WALK_PITCH_MAX = 45f;
    /** Zwischenpunkt auf gerader Strecke: so nah genuegt, dann schon zum naechsten. */
    private static final double PASS_TOLERANCE = 0.65;
    /** Zwischenpunkt, an dem der Weg abknickt: genauer anlaufen, sonst schneidet er die Ecke. */
    private static final double TURN_TOLERANCE = 0.35;
    /** Ab dieser Blickabweichung wird beim Laufen nicht mehr vorwaerts gedrueckt. */
    private static final float FACING_LIMIT = 60f;
    /** ... neben einem Abgrund nur so viel. */
    private static final float FACING_LIMIT_EDGE = 20f;

    private List<BlockPos> path;
    private int idx;
    private boolean active;
    private boolean failed;
    private String failReason = "";
    /** Der Weg fuehrt nur naeher heran (Ziel noch nicht erreichbar) - danach weitersuchen. */
    private boolean partial;

    /** Genaue Endposition (Kante) oder null = Blockmitte reicht. */
    private Vec3d exact;
    /** Block, in dem die Hitbox am Ende nicht stecken darf (z.B. der gleich zu setzende). */
    private BlockPos avoid;

    /** Am Ende nicht in diesem Block stehen (null = egal). Gilt fuer den naechsten Weg. */
    public void setAvoid(BlockPos p) { avoid = p; }
    /**
     * Am Ende genau (auf 0,2) ankommen - fuer Standplaetze, von denen aus ein Klick vorausberechnet
     * wurde: 0,45 daneben stimmt der Blickwinkel sonst nicht mehr. Gilt fuer den naechsten Weg.
     */
    public void setPrecise(boolean p) { preciseEnd = p; }
    private boolean preciseEnd;
    private boolean edgePhase;
    private int edgeTicks;
    /** Nach dem Heranschieben geduckt bleiben (der Builder setzt gleich von hier). */
    private boolean holdSneak;

    private Vec3d lastPos;
    private int doorTicks;
    private int lastDoorClick = -100;
    private int fineTicks;
    private int stuck;
    private int elapsed;
    private int budget;
    /** Letzter Wegpunkt, den er schon hinter sich hat (fuer den Knick-Winkel). */
    private BlockPos prevNode;
    /** Kurzer ebener Weg: ohne Drehen seitwaerts/rueckwaerts laufen. */
    private boolean strafe;
    /** Bis zu dieser Weglaenge (Manhattan) wird ohne Drehen gelaufen. */
    private static final int STRAFE_MAX = 4;
    /** Ab diesem Anteil der Richtung wird eine Taste gedrueckt (~sin 22,5 Grad -> 8 Richtungen). */
    private static final double STRAFE_AXIS = 0.38;

    public boolean isActive() { return active; }
    /** Steht er gerade vor einer Tuer und oeffnet sie? */
    public boolean openingDoor() { return active && doorTicks > 0; }
    /** Wegpunkt, auf den er gerade zulaeuft (null ohne Weg) - ein tiefer liegender ist der gewollte Abstieg. */
    public BlockPos nextNode() { return active && path != null && idx < path.size() ? path.get(idx) : null; }
    public boolean isFailed() { return failed; }
    /** Warum der letzte Weg scheiterte (kein Weg / Zeitbudget / steckt fest). */
    public String failReason() { return failReason; }
    /** Fuehrt der aktuelle bzw. letzte Weg nur naeher heran statt bis ans Ziel? */
    public boolean isPartial() { return partial; }
    /** Letzter Wegpunkt des laufenden Weges (null ohne Weg). */
    public BlockPos destination() { return path == null || path.isEmpty() ? null : path.get(path.size() - 1); }

    /**
     * Weg zu einer Standposition in Reichweite von {@code target} suchen und loslaufen.
     * Liegt das Ziel ausser Sichtweite (Chunks nicht geladen) oder sehr weit weg, geht
     * es erst ein Stueck in seine Richtung ({@link #isPartial()}); danach erneut aufrufen.
     */
    public void start(World world, ClientPlayerEntity player, BlockPos target, double reach) {
        preciseEnd = false; // "in Reichweite" - kein bestimmter Platz
        PathFinder.Path p = PathFinder.findToward(world, startNode(world, player), target, reach);
        begin(player, p == null ? null : p.nodes(), null);
        partial = p != null && p.partial();
    }

    /** Genau auf den Standplatz {@code feet} laufen (z.B. um von dort aus legal zu klicken). */
    public void startTo(World world, ClientPlayerEntity player, BlockPos feet) {
        begin(player, toCell(player, PathFinder.findTo(world, startNode(world, player), feet), feet), null);
    }

    /** Auf {@code feet} laufen und sich dann geduckt genau nach {@code exactPos} schieben. */
    public void startTo(World world, ClientPlayerEntity player, BlockPos feet, Vec3d exactPos) {
        begin(player, toCell(player, PathFinder.findTo(world, startNode(world, player), feet), feet), exactPos);
    }

    /**
     * "Schon da" heisst fuer die Suche: das Startfeld ist das Ziel. Haengt die Koerpermitte aber noch
     * ueber einem Nachbarfeld (geduckt an einer Kante), muss er trotzdem auf das Feld - sonst
     * glaubt der Aufrufer, er stuende dort, und schickt ihn endlos wieder los.
     */
    private List<BlockPos> toCell(ClientPlayerEntity player, List<BlockPos> path, BlockPos feet) {
        if (path == null || !path.isEmpty() || player.getBlockPos().equals(feet)) return path;
        preciseEnd = true;
        return List.of(feet);
    }

    /**
     * Einen schon berechneten Weg ablaufen (z.B. aus einer {@link PathFinder.Flood}) - optional
     * am Ende geduckt genau nach {@code exactPos} schieben.
     */
    public void follow(ClientPlayerEntity player, List<BlockPos> nodes, Vec3d exactPos) {
        begin(player, nodes, exactPos);
    }

    /**
     * Startfeld fuer die Suche. Steht er geduckt an einer Kante, liegt seine Mitte
     * ueber Luft - dann vom Block aus suchen, auf dem er wirklich steht.
     */
    public static BlockPos startNode(World world, ClientPlayerEntity player) {
        BlockPos feet = player.getBlockPos();
        if (PathFinder.standable(world, feet)) return feet;
        Vec3d p = player.getEntityPos();
        BlockPos best = feet;
        double bestD = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos c = feet.add(dx, 0, dz);
                if (!PathFinder.standable(world, c)) continue;
                double d = p.squaredDistanceTo(PathFinder.standPos(world, c));
                if (d < bestD) { bestD = d; best = c; }
            }
        }
        return best;
    }

    private void begin(ClientPlayerEntity player, List<BlockPos> found, Vec3d exactPos) {
        BlockPos keepAvoid = avoid;
        boolean keepPrecise = preciseEnd;
        stop();
        avoid = keepAvoid;
        preciseEnd = keepPrecise;
        failed = false;
        partial = false;
        path = found;
        if (path == null) {
            failed = true;
            failReason = "kein Weg gefunden";
            return;
        }
        if (path.isEmpty() && exactPos == null && !inAvoid(player)) return; // steht schon richtig
        // Schon auf dem richtigen Feld und es geht nur noch um den genauen Punkt: nicht erst zur
        // Feldmitte und wieder zurueck, sondern gleich dorthin rutschen.
        boolean direct = path.isEmpty() && exactPos != null && player.isOnGround();
        if (path.isEmpty()) path = List.of(player.getBlockPos());
        idx = 0;
        active = true;
        exact = exactPos;
        edgePhase = false;
        edgeTicks = 0;
        holdSneak = false;
        budget = BASE_TICKS + TICKS_PER_BLOCK * length(player.getBlockPos(), path);
        // Kurzer, ebener Umstellweg: seitwaerts/rueckwaerts laufen, ohne den Blick vom Bau zu nehmen.
        strafe = length(player.getBlockPos(), path) <= STRAFE_MAX && path.size() <= 3;
        for (BlockPos n : path) {
            if (n.getY() != player.getBlockPos().getY() || PathFinder.doorAxis(player.getEntityWorld(), n) != null) strafe = false;
        }
        lastPos = player.getEntityPos();
        prevNode = player.getBlockPos();
        stuck = 0;
        fineTicks = 0;
        doorTicks = 0;
        lastDoorClick = -100;
        elapsed = 0;
        if (direct) {
            idx = path.size();
            GameOptions o = MinecraftClient.getInstance().options;
            if (o != null) finishPath(o);
        }
    }

    private static int length(BlockPos start, List<BlockPos> path) {
        int n = 0;
        BlockPos prev = start;
        for (BlockPos p : path) {
            n += prev.getManhattanDistance(p);
            prev = p;
        }
        return n;
    }

    /** Ist der Spieler nah genug an {@code target}? Dann kann das Laufen enden. */
    public boolean targetReached(ClientPlayerEntity player, BlockPos target, double reach) {
        Vec3d eye = player.getEyePos();
        return eye.squaredDistanceTo(Vec3d.ofCenter(target)) <= reach * reach;
    }

    public void step(ClientPlayerEntity player) {
        if (!active) return;
        GameOptions o = MinecraftClient.getInstance().options;
        if (edgePhase) { stepEdge(player, o); return; }

        if (path == null || idx >= path.size()) { finishPath(o); return; }
        if (++elapsed > budget) { fail("Zeitbudget"); return; }

        BlockPos node = path.get(idx);
        double cx = node.getX() + 0.5, cz = node.getZ() + 0.5;
        Vec3d pos = player.getEntityPos();
        double dx = cx - pos.x, dz = cz - pos.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);

        // Knoten erreicht -> naechsten nehmen. Am Ende genuegt "ungefaehr da" - nur wenn die
        // Hitbox noch im Block steckt, der gleich gesetzt wird, rutscht er kurz nach.
        boolean last = idx == path.size() - 1;
        // Neben einem Abgrund aber doch genau (und geduckt) anrutschen - sonst traegt ihn der
        // Schwung ueber die Kante.
        boolean edgeRisk = last && !partial && dropNear(player);
        double tolerance = last && !partial ? (preciseEnd ? PRECISE_TOLERANCE : edgeRisk ? 0.2 : END_TOLERANCE)
            : (sharpTurn(prevNode, node, last ? null : path.get(idx + 1)) ? TURN_TOLERANCE : PASS_TOLERANCE);
        // Zwischenpunkte mit Hoehenwechsel (Stufe, Treppe): steht er schon auf dem Feld, gleich
        // weiter - nicht erst zur Mitte laufen (sonst Zickzack auf Treppen und Stufen).
        boolean onNode = !last && node.getY() != prevNode.getY() && player.getBlockPos().equals(node) && player.isOnGround();
        if ((horiz < tolerance || onNode) && Math.abs(player.getY() - node.getY()) < 1.2) {
            prevNode = node;
            idx++;
            if (idx >= path.size()) {
                if (inAvoid(player) && fineTicks < FINE_TICKS / 3) { idx--; fineStep(player, o, dx, dz); return; }
                finishPath(o);
                return;
            }
            node = path.get(idx);
            cx = node.getX() + 0.5; cz = node.getZ() + 0.5;
            dx = cx - pos.x; dz = cz - pos.z;
            horiz = Math.sqrt(dx * dx + dz * dz);
            last = idx == path.size() - 1;
        }
        boolean precise = last && !partial;
        boolean supported = supported(player);
        if (precise && horiz < FINE_RANGE && supported && (edgeRisk || preciseEnd || inAvoid(player))) {
            fineStep(player, o, dx, dz);
            return;
        }
        releaseStrafe(o);

        // Geschlossene Tuer / Zauntor direkt voraus: stehen bleiben und oeffnen.
        BlockPos door = closedDoorAhead(player, dx, dz, horiz);
        if (door != null) {
            openDoor(player, o, door);
            lastPos = pos;
            stuck = 0;
            return;
        }
        doorTicks = 0;

        if (strafe) {
            // Blick bleibt, wo er ist; die Laufrichtung kommt aus vor/zurueck/links/rechts (8 Richtungen).
            double yawR = Math.toRadians(player.getYaw());
            double fx = -Math.sin(yawR), fz = Math.cos(yawR);
            double rx = -fz, rz = fx;
            double len = Math.max(1e-6, horiz);
            double f = (dx * fx + dz * fz) / len, s = (dx * rx + dz * rz) / len;
            o.forwardKey.setPressed(f > STRAFE_AXIS);
            o.backKey.setPressed(f < -STRAFE_AXIS);
            o.rightKey.setPressed(s > STRAFE_AXIS);
            o.leftKey.setPressed(s < -STRAFE_AXIS);
            boolean onFarmS = PathFinder.onFarmland(player.getEntityWorld(), player.getBlockPos());
            // Im Wasser steht er nicht auf dem Boden - aus dem Wasser heraus klettert man mit Springen gegen die Kante.
            o.jumpKey.setPressed(player.horizontalCollision && (player.isOnGround() || player.isTouchingWater()) && !onFarmS);
            o.sprintKey.setPressed(false);
            if (player.isSprinting()) player.setSprinting(false);
            o.sneakKey.setPressed(player.isOnGround() && !supported && !player.isTouchingWater() || wouldFall(player, null));
            if (pos.squaredDistanceTo(lastPos) < 0.0009) {
                if (++stuck > STUCK_TICKS) { fail("steckt fest"); return; }
            } else {
                stuck = 0;
            }
            lastPos = pos;
            return;
        }

        // Weich zum Knoten drehen (Aim), erst gehen wenn wir ungefaehr hinschauen -
        // so laeuft er nicht in die falsche Richtung, waehrend er sich noch dreht.
        float yaw = (float) MathHelper.wrapDegrees(Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        // Neigung beim Laufen: die bisherige behalten (nur in einem ruhigen Bereich) - nicht jedes
        // Mal auf "geradeaus" und beim naechsten Block wieder nach unten.
        Aim.set(yaw, MathHelper.clamp(player.getPitch(), WALK_PITCH_MIN, WALK_PITCH_MAX));
        // Neben einem Abgrund erst loslaufen, wenn er fast genau hinschaut (sonst laeuft er schraeg
        // ueber die Kante) - und dort nie sprinten.
        boolean danger = dangerNear(player);
        boolean facing = Aim.yawError() < (danger ? FACING_LIMIT_EDGE : FACING_LIMIT);

        // Springen nur, wenn die Stufe hoeher ist als das, was Minecraft von selbst hochsteigt -
        // und erst kurz davor (sonst landet er vor der Stufe und muss nochmal springen).
        double nodeFeet = PathFinder.feetY(player.getEntityWorld(), node);
        boolean needUp = (Double.isNaN(nodeFeet) ? node.getY() > player.getBlockPos().getY()
            : nodeFeet - player.getY() > PathFinder.STEP) && (horiz < 1.35 || player.horizontalCollision);
        // Aus einer Kollision heraus nur springen, wenn er nicht auf Ackerboden steht - Springen
        // (und die Landung) zertritt ihn, und der Stiel darauf faellt ab.
        boolean onFarm = PathFinder.onFarmland(player.getEntityWorld(), player.getBlockPos());
        // Aus einer Kollision heraus nur springen, wenn er dort auch landen kann - sonst traegt ihn der Sprung
        // ueber eine Kante (vom Dach eines Baus 5 tief hinunter statt den geplanten Abstieg zu nehmen).
        boolean bumpJump = player.horizontalCollision && (player.isOnGround() || player.isTouchingWater()) && !onFarm
            && (player.isTouchingWater() || jumpLandsSafe(player, dx, dz, horiz));
        boolean jump = facing && (needUp || bumpJump);

        o.forwardKey.setPressed(facing);
        o.jumpKey.setPressed(jump);
        // Geduckt nur, solange er nicht sicher auf festem Boden steht (z.B. beim
        // Loslaufen von einer Kante) - sonst aufrecht. Fuehrt der Weg absichtlich nach
        // unten, nicht ducken: geduckt kaeme er nicht ueber die Kante.
        boolean dropping = node.getY() < player.getBlockPos().getY();
        // Nur am Boden: in der Luft (Sprung) bringt Ducken nichts, er landete nur geduckt und langsam.
        // Im Wasser nie: geduckt sinkt man und kommt nicht mehr ueber die Kante hinaus.
        boolean sneak = player.isOnGround() && !supported && !dropping && !player.isTouchingWater();
        // Letzte Sicherung: liefe er so in einen Abgrund (tiefer als eine Stufe, nicht der gewollte Abstieg), jetzt ducken.
        if (!sneak && wouldFall(player, dropping ? node : null)) sneak = true;
        o.sneakKey.setPressed(sneak);
        // Auf langen geraden Stuecken sprinten; vor Ecken und am Ziel wieder gehen,
        // damit er nicht ueber den Wegpunkt hinausschiesst.
        boolean sprint = facing && !sneak && !danger && horiz > (precise ? SPRINT_MIN + 1.5 : SPRINT_MIN)
            && player.getHungerManager().getFoodLevel() > 6;
        o.sprintKey.setPressed(sprint);
        if (!sprint && player.isSprinting()) player.setSprinting(false);

        // Steckenbleiben nur werten, wenn wir tatsaechlich zu laufen versuchen
        if (facing && pos.squaredDistanceTo(lastPos) < 0.0009) {
            if (++stuck > STUCK_TICKS) { fail("steckt fest"); return; }
        } else {
            stuck = 0;
        }
        lastPos = pos;
    }

    /** Knickt der Weg an {@code node} um mehr als ~30 Grad ab (oder wechselt die Hoehe)? */
    private static boolean sharpTurn(BlockPos prev, BlockPos node, BlockPos next) {
        if (prev == null || next == null) return false;
        if (next.getY() != node.getY() || prev.getY() != node.getY()) return true;
        double ax = node.getX() - prev.getX(), az = node.getZ() - prev.getZ();
        double bx = next.getX() - node.getX(), bz = next.getZ() - node.getZ();
        double la = Math.hypot(ax, az), lb = Math.hypot(bx, bz);
        if (la < 1e-6 || lb < 1e-6) return false;
        return (ax * bx + az * bz) / (la * lb) < 0.866;
    }

    /**
     * Das letzte Stueck zum Standplatz: nicht umdrehen und nicht schleichen, sondern mit
     * kurzen Tastendruecken (vor/zurueck/seitwaerts, relativ zum Blick) auf die
     * Blockmitte rutschen - erst wieder antippen, wenn er fast steht.
     */
    private void fineStep(ClientPlayerEntity player, GameOptions o, double dx, double dz) {
        o.jumpKey.setPressed(false);
        o.sprintKey.setPressed(false);
        // Ziel ist die Feldmitte (0,5 von jeder Kante): mit kurzen Stoessen im Stand schiesst er nie
        // ueber den Rand - Ducken ist hier nur noetig, wenn die Mitte selbst schon ueber Luft haengt.
        boolean careful = !supported(player) && !player.isTouchingWater() || wouldFall(player, null);
        o.sneakKey.setPressed(careful);
        if (player.isSprinting()) player.setSprinting(false);
        if (++fineTicks > FINE_TICKS) { releaseStrafe(o); o.forwardKey.setPressed(false); finishPath(o); return; }
        pulseToward(player, o, dx, dz, careful, 0.08);
    }

    /**
     * Kurze Tastenstoesse (vor/zurueck/seitwaerts relativ zum Blick) in Richtung (dx, dz) - erst
     * wieder, wenn er fast steht; geduckt ({@code held}) darf die Taste gehalten werden.
     */
    private static void pulseToward(ClientPlayerEntity player, GameOptions o, double dx, double dz, boolean held, double dead) {
        boolean pulse = held || player.getVelocity().horizontalLength() < 0.05;
        double yaw = Math.toRadians(player.getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);   // vorwaerts
        double rx = -fz, rz = fx;                          // rechts
        double f = dx * fx + dz * fz, s = dx * rx + dz * rz;
        o.forwardKey.setPressed(pulse && f > dead);
        o.backKey.setPressed(pulse && f < -dead);
        o.rightKey.setPressed(pulse && s > dead);
        o.leftKey.setPressed(pulse && s < -dead);
    }

    /** Liegt direkt neben ihm eine Kante (daneben frei und kein Boden)? */
    private static boolean dropNear(ClientPlayerEntity player) {
        World w = player.getEntityWorld();
        BlockPos f = player.getBlockPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos c = f.add(dx, 0, dz);
                if (w.getBlockState(c).blocksMovement()) continue; // Wand - da faellt man nicht
                BlockPos below = c.down();
                if (w.getBlockState(below).getCollisionShape(w, below).isEmpty()) return true;
            }
        }
        return false;
    }

    /** Die Zelle, in die er gleich hineinlaeuft, ist eine geschlossene Holztuer / ein Zauntor? */
    private static BlockPos closedDoorAhead(ClientPlayerEntity player, double dx, double dz, double horiz) {
        if (horiz < 1e-3) return null;
        World w = player.getEntityWorld();
        Vec3d p = player.getEntityPos();
        double ux = dx / horiz, uz = dz / horiz;
        for (double dist : new double[] {0.6, 1.1}) {
            if (dist > horiz + 0.6) break;
            BlockPos c = BlockPos.ofFloored(p.x + ux * dist, p.y + 0.2, p.z + uz * dist);
            if (c.equals(player.getBlockPos())) continue;
            if (PathFinder.closedDoor(w.getBlockState(c))) return c;
        }
        return null;
    }

    /** Stehen bleiben, auf die Tuer schauen, per Rechtsklick oeffnen, warten bis sie auf ist. */
    private void openDoor(ClientPlayerEntity player, GameOptions o, BlockPos door) {
        o.forwardKey.setPressed(false);
        o.jumpKey.setPressed(false);
        o.sprintKey.setPressed(false);
        o.sneakKey.setPressed(false); // geduckt wuerde der Block in der Hand gesetzt statt die Tuer geoeffnet
        if (player.isSprinting()) player.setSprinting(false);
        if (++doorTicks > 100) { PathFinder.markDoorStuck(door); fail("Tür geht nicht auf"); return; }
        World w = player.getEntityWorld();
        double reach = coconut.builder.build.PlacementSolver.reach(player);
        java.util.Optional<net.minecraft.util.hit.BlockHitResult> hit =
            coconut.builder.build.Sight.visibleHit(w, player, player.getEyePos(), door, reach);
        if (hit.isEmpty()) return;
        float[] look = coconut.builder.build.PlacementSolver.lookAt(player.getEyePos(), hit.get().getPos());
        Aim.set(look[0], look[1]);
        if (!Aim.settled() || !player.isOnGround() || player.getVelocity().horizontalLengthSquared() > 0.0004) return;
        // Geduckt mit etwas in der Hand oeffnet Minecraft keine Tuer (der Klick setzt bzw. benutzt das Item)
        if (player.isSneaking()) return;
        if (doorTicks - lastDoorClick < 10) return; // Antwort abwarten
        coconut.builder.build.PlacementEngine.selectNonBlockHand();
        coconut.builder.build.PlacementEngine.useBlock(hit.get());
        lastDoorClick = doorTicks;
    }

    private static void releaseStrafe(GameOptions o) {
        o.backKey.setPressed(false);
        o.leftKey.setPressed(false);
        o.rightKey.setPressed(false);
    }

    /** Weg zu Ende: fertig, oder noch genau auf den Punkt (an einer Kante geduckt) schieben. */
    private void finishPath(GameOptions o) {
        o.sprintKey.setPressed(false);
        releaseStrafe(o);
        if (exact == null) { stop(); return; }
        edgePhase = true;
        edgeTicks = 0;
        edgeStill = 0;
        o.forwardKey.setPressed(false);
        o.jumpKey.setPressed(false);
        MinecraftClient mc = MinecraftClient.getInstance();
        exactOverFloor = mc.world != null && floorAt(mc.world, exact);
        o.sneakKey.setPressed(!exactOverFloor);
    }

    /** Liegt der Zielpunkt ueber festem Boden (dann ist Ducken beim Anrutschen unnoetig)? */
    private boolean exactOverFloor;
    /** Ticks, die er beim Anrutschen trotz gedrueckter Taste nicht vorankam. */
    private int edgeStill;

    private static boolean floorAt(World world, Vec3d p) {
        // Die ganze Hitbox (0,6 breit) muss auf Boden stehen - sonst ist es doch eine Kante.
        for (double ox : new double[] {-0.3, 0.3}) {
            for (double oz : new double[] {-0.3, 0.3}) {
                BlockPos b = BlockPos.ofFloored(p.x + ox, p.y - 0.1, p.z + oz);
                if (world.getBlockState(b).getCollisionShape(world, b).isEmpty()) return false;
            }
        }
        return true;
    }

    private void stepEdge(ClientPlayerEntity player, GameOptions o) {
        Vec3d pos = player.getEntityPos();
        double dx = exact.x - pos.x, dz = exact.z - pos.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        o.jumpKey.setPressed(false);
        if (exactOverFloor) {
            // Fester Boden unter dem ganzen Zielpunkt: aufrecht mit kurzen Stoessen hin, nicht geduckt
            // (ausser ein Stoss truege ihn doch ueber eine Kante).
            o.sneakKey.setPressed(wouldFall(player, null));
            // Ein Tastenstoss schiebt ~0,1 weiter - genauer als 0,09 pendelte er nur hin und her.
            if (horiz < 0.09 || ++edgeTicks > EDGE_TICKS) {
                releaseStrafe(o);
                o.forwardKey.setPressed(false);
                active = false;
                return;
            }
            pulseToward(player, o, dx, dz, false, 0.04);
            lastPos = pos;
            return;
        }
        o.sneakKey.setPressed(!player.isTouchingWater());
        // Angekommen - oder das Schleichen haelt ihn an der Kante fest (weiter geht nicht). Stillstand
        // zaehlt nur, solange er wirklich eine Laufttaste drueckt.
        boolean pushing = o.forwardKey.isPressed() || o.backKey.isPressed() || o.leftKey.isPressed() || o.rightKey.isPressed();
        if (pushing && pos.squaredDistanceTo(lastPos) < 0.00002) edgeStill++;
        else edgeStill = 0;
        boolean stopped = edgeStill > 4;
        if (horiz < 0.06 || stopped || ++edgeTicks > EDGE_TICKS) {
            o.forwardKey.setPressed(false);
            releaseStrafe(o);
            active = false;
            holdSneak = true;
            return;
        }
        // Nicht zum Punkt umdrehen: geduckt mit den Tasten relativ zum jetzigen Blick hinrutschen.
        // Beim Bridgen heisst das rueckwaerts an die Kante, der Blick bleibt auf der Flaeche, an die
        // gleich gesetzt wird - wie ein Spieler, statt sich fuer jeden Block zweimal umzudrehen.
        pulseToward(player, o, dx, dz, true, 0.02);
        lastPos = pos;
    }

    /** Tiefer darf er nie ungewollt fallen: eine Stufe hinunter ist harmlos, zwei kommt er nicht mehr hoch. */
    private static final double SAFE_DROP = 1.3;
    /** So viele Ticks voraus wird geschaut, wo die Hitbox gleich ist (Tasten wirken erst im naechsten Tick). */
    private static final double LOOKAHEAD_TICKS = 3.0;

    /**
     * Stuende er, so wie er gerade laeuft, in ein paar Ticks mit der ganzen Hitbox ueber einem Abgrund
     * (tiefer als {@link #SAFE_DROP})? Dann muss er sich jetzt ducken - geduckt laesst Minecraft ihn
     * nicht ueber die Kante. Ein absichtlicher Abstieg ({@code allowed}, der naechste Wegpunkt liegt
     * tiefer) zaehlt nicht.
     */
    public static boolean wouldFall(ClientPlayerEntity player, BlockPos allowed) {
        if (!player.isOnGround() || player.isTouchingWater()) return false;
        World w = player.getEntityWorld();
        Vec3d p = player.getEntityPos(), v = player.getVelocity();
        double hx = v.x, hz = v.z;
        double len = Math.sqrt(hx * hx + hz * hz);
        // Mindestens ein kleines Stueck in Laufrichtung - aus dem Stand beschleunigt er erst noch.
        double ahead = Math.max(len * LOOKAHEAD_TICKS, 0.25);
        if (len < 1e-4) {
            // Aus dem Stand: in die Richtung, in die ihn die gedrueckten Lauftasten gleich schieben (auch
            // seitwaerts/rueckwaerts - beim Anrutschen an eine Kante schaut er woanders hin), sonst geradeaus.
            double yaw = Math.toRadians(player.getYaw());
            double fx = -Math.sin(yaw), fz = Math.cos(yaw);
            GameOptions o = MinecraftClient.getInstance().options;
            int f = (o.forwardKey.isPressed() ? 1 : 0) - (o.backKey.isPressed() ? 1 : 0);
            int s = (o.rightKey.isPressed() ? 1 : 0) - (o.leftKey.isPressed() ? 1 : 0);
            if (f == 0 && s == 0) f = 1;
            hx = f * fx + s * -fz;
            hz = f * fz + s * fx;
            len = Math.sqrt(hx * hx + hz * hz);
        }
        double x = p.x + hx / len * ahead, z = p.z + hz / len * ahead;
        // Gewollter Abstieg zum naechsten Wegpunkt: so tief darf es dort hinuntergehen - aber nicht tiefer
        // (daneben kann ein Abgrund liegen, in den ihn der Schwung sonst traegt).
        double maxDrop = SAFE_DROP;
        if (allowed != null && Math.abs(x - (allowed.getX() + 0.5)) < 1.0 && Math.abs(z - (allowed.getZ() + 0.5)) < 1.0) {
            double feet = PathFinder.feetY(w, allowed);
            maxDrop = Math.max(SAFE_DROP, p.y - (Double.isNaN(feet) ? allowed.getY() : feet) + 0.3);
        }
        for (double ox : new double[] {-0.29, 0.29}) {
            for (double oz : new double[] {-0.29, 0.29}) {
                if (floorWithin(w, x + ox, p.y, z + oz, maxDrop)) return false;
            }
        }
        return true;
    }

    /**
     * Steht er so knapp an einer Kante, dass ihn schon {@code slide} Bloecke Rutschen in eine Richtung
     * ueber einen Abgrund (tiefer als {@link #SAFE_DROP}) braechten? Dann gehoert er geduckt - geduckt
     * laesst Minecraft ihn nicht ueber die Kante, auch nicht mit Restschwung.
     */
    public static boolean nearEdge(ClientPlayerEntity player, double slide) {
        if (!player.isOnGround() || player.isTouchingWater()) return false;
        World w = player.getEntityWorld();
        net.minecraft.util.math.Box b = player.getBoundingBox();
        double feet = player.getY();
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.Type.HORIZONTAL) {
            net.minecraft.util.math.Box m = b.offset(d.getOffsetX() * slide, 0, d.getOffsetZ() * slide);
            boolean floor = false;
            for (int x = MathHelper.floor(m.minX); x <= MathHelper.floor(m.maxX - 1e-6) && !floor; x++) {
                for (int z = MathHelper.floor(m.minZ); z <= MathHelper.floor(m.maxZ - 1e-6) && !floor; z++) {
                    if (floorWithin(w, x + 0.5, feet, z + 0.5, SAFE_DROP)) floor = true;
                }
            }
            if (!floor) return true;
        }
        return false;
    }

    /** Liegt unter (x, z) innerhalb von {@code maxDrop} unter den Fuessen Boden? Wasser zaehlt nicht als Boden. */
    private static boolean floorWithin(World w, double x, double feetY, double z, double maxDrop) {
        int bx = MathHelper.floor(x), bz = MathHelper.floor(z);
        int top = MathHelper.floor(feetY + 0.5);
        int bottom = MathHelper.floor(feetY - maxDrop - 0.01);
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int y = top; y >= bottom; y--) {
            m.set(bx, y, bz);
            net.minecraft.util.shape.VoxelShape s = w.getBlockState(m).getCollisionShape(w, m);
            if (s.isEmpty()) {
                if (!w.getFluidState(m).isEmpty()) return false; // Wasser/Lava: darin landen ist kein Stand
                continue;
            }
            double t = y + s.getMax(net.minecraft.util.math.Direction.Axis.Y);
            if (t > feetY + 0.6) return true; // Wand: dorthin geht es gar nicht
            return t >= feetY - maxDrop - 1e-3;
        }
        return false;
    }

    /**
     * Landet ein Sprung in Richtung (dx, dz) auf etwas Festem - oben auf dem Hindernis oder hoechstens
     * {@link #SAFE_DROP} tiefer als jetzt? Geprueft knapp einen Block voraus, mit der ganzen Hitbox.
     */
    private static boolean jumpLandsSafe(ClientPlayerEntity player, double dx, double dz, double horiz) {
        if (horiz < 1e-4) return true;
        World w = player.getEntityWorld();
        Vec3d p = player.getEntityPos();
        double x = p.x + dx / horiz * 0.9, z = p.z + dz / horiz * 0.9;
        for (double ox : new double[] {-0.29, 0.29}) {
            for (double oz : new double[] {-0.29, 0.29}) {
                if (floorWithin(w, x + ox, p.y + 1.0, z + oz, SAFE_DROP + 1.0)) return true;
            }
        }
        return false;
    }

    /** Ist rund um ihn (1 Block) irgendwo ein Abgrund tiefer als {@link #SAFE_DROP}? Dann vorsichtig laufen. */
    private static boolean dangerNear(ClientPlayerEntity player) {
        if (player.isTouchingWater()) return false;
        World w = player.getEntityWorld();
        Vec3d p = player.getEntityPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                if (!floorWithin(w, p.x + dx * 0.9, p.y, p.z + dz * 0.9, SAFE_DROP)) return true;
            }
        }
        return false;
    }

    /** Steht die Mitte des Spielers ueber festem Boden? (sonst geduckt bleiben) */
    private static boolean supported(ClientPlayerEntity player) {
        World world = player.getEntityWorld();
        Vec3d p = player.getEntityPos();
        BlockPos below = BlockPos.ofFloored(p.x, p.y - 0.1, p.z);
        return !world.getBlockState(below).getCollisionShape(world, below).isEmpty();
    }

    /** Laufen abbrechen und als gescheitert melden (stop() allein setzt failed zurueck). */
    private void fail(String reason) {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (p != null) {
            BlockPos node = path != null && idx < path.size() ? path.get(idx) : null;
            coconut.builder.BuilderCore.LOG.info("[Builder] DIAG Laeufer: {} bei {} (Wegpunkt {}/{} {}, Blickfehler {}, genau {}, seitwaerts {}, Tuer {}, Zeit {}/{}, geduckt {})",
                reason, p.getEntityPos(), idx, path == null ? -1 : path.size(), node == null ? "-" : node.toShortString(),
                String.format("%.1f", Aim.yawError()), preciseEnd, strafe, doorTicks, elapsed, budget, p.isSneaking());
        }
        stop();
        failed = true;
        failReason = reason;
    }

    /** Steckt die Hitbox (noch) im Block, der frei bleiben muss? */
    private boolean inAvoid(ClientPlayerEntity player) {
        return avoid != null && player.getBoundingBox().intersects(new net.minecraft.util.math.Box(avoid));
    }

    public void stop() {
        active = false;
        failed = false;
        edgePhase = false;
        avoid = null;
        preciseEnd = false;
        GameOptions o = MinecraftClient.getInstance().options;
        if (o != null) {
            o.forwardKey.setPressed(false);
            o.jumpKey.setPressed(false);
            o.sprintKey.setPressed(false);
            releaseStrafe(o);
            if (!holdSneak) o.sneakKey.setPressed(false);
        }
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (p != null && p.isSprinting()) p.setSprinting(false);
        holdSneak = false;
    }
}
