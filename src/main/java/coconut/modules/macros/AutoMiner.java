package coconut.modules.macros;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.player.InvUtils;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.block.BlockState;
import net.minecraft.block.FallingBlock;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Graebt einen 1x1-Tunnel geradeaus auf der Hoehe, auf der du startest, in die Richtung, in die du
 * schaust. In den 1 hohen Gang kommt er mit einer Enderperle: Einstiegsfeld 2 hoch graben,
 * hineinstellen, zwei Felder 1 hoch davor, Perle auf deren Boden werfen - nach dem Teleport passt
 * er nur noch kriechend hinein und graebt kriechend weiter. Ohne {@code crawl}: 2 hoch, aufrecht.
 *
 * <p>Geradeaus bleiben Laufen und Abbauen durchgehend gedrueckt wie bei einem Spieler mit W + Maustaste:
 * der naechste Block voraus wird im Laufen abgebaut, angehalten wird nur fuer eine Gefahr.
 *
 * <p>Gefahren: geprueft werden nur die naechsten 3 Bloecke vor dir - die Welt ist obfuskiert, weiter
 * weg zeigt der Server falsche Bloecke. Kies/Sand (auch ueber dem Kopf), Lava und Wasser (auch
 * daneben, darueber, darunter) und Hoehlen (Luft daneben, darueber, kein Boden) werden umgangen:
 * er weicht seitlich auf eine sichere Spur aus und graebt dort weiter. Findet er keine, haelt er an.
 *
 * <p>Isst von selbst und repariert die Spitzhacke (Reparatur-Verzauberung + Erfahrungsflaschen, oder
 * ein Server-Befehl). Der Spieler-Melder loggt aus, sobald ein anderer Spieler geladen wird, und
 * schickt "(Spieler) found by (Account)" an eine Discord-Webhook.
 */
public class AutoMiner extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgDetector = settings.createGroup("Player Detector");

    private final Setting<Boolean> crawl = sgGeneral.add(new BoolSetting.Builder()
        .name("crawl")
        .description("1x1-Tunnel: mit einer Enderperle in den Gang springen und kriechend graben. Aus: 2 hoch, aufrecht.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> eatAt = sgGeneral.add(new IntSetting.Builder()
        .name("eat-at")
        .description("Essen, sobald der Hunger so tief ist (20 = voll). Nimmt normales Essen aus dem Inventar.")
        .defaultValue(14)
        .range(1, 19)
        .sliderRange(1, 19)
        .build());

    private final Setting<Integer> repairAt = sgGeneral.add(new IntSetting.Builder()
        .name("repair-at")
        .description("Spitzhacke reparieren, wenn nur noch so viel Prozent Haltbarkeit uebrig sind.")
        .defaultValue(20)
        .range(1, 90)
        .sliderRange(1, 90)
        .build());

    private final Setting<String> repairCommand = sgGeneral.add(new StringSetting.Builder()
        .name("repair-command")
        .description("Leer: Erfahrungsflaschen werfen (Spitzhacke braucht Reparatur). Sonst dieser Befehl, z. B. /repair.")
        .defaultValue("")
        .build());

    private final Setting<Boolean> detector = sgDetector.add(new BoolSetting.Builder()
        .name("player-detector")
        .description("Sobald ein anderer Spieler in Sichtweite geladen wird: ausloggen und an die Webhook melden.")
        .defaultValue(true)
        .build());

    private final Setting<String> webhook = sgDetector.add(new StringSetting.Builder()
        .name("webhook")
        .description("Discord-Webhook-URL fuer die Meldung \"(Spieler) found by (Account)\". Leer = nur ausloggen.")
        .defaultValue("")
        .visible(detector::get)
        .build());

    /** So viele Bloecke vor dir werden geprueft - weiter weg luegt die obfuskierte Welt. */
    private static final int LOOKAHEAD = 3;
    /** So weit weicht er hoechstens seitlich aus. */
    private static final int MAX_SIDESTEP = 3;
    /** Geradeaus wird hoechstens so viele Felder voraus abgebaut - der Rest passiert im Laufen. */
    private static final int MINE_AHEAD = 2;
    private static final int STUCK_TICKS = 200;
    private static final int EAT_TIMEOUT = 80;
    private static final int REPAIR_TIMEOUT = 400;
    private static final int COMMAND_COOLDOWN = 600;
    /** So lange auf die Landung der Perle warten, bevor er es nochmal versucht. */
    private static final int PEARL_WAIT = 50;
    private static final int PEARL_TRIES = 3;
    /** Ging ein Block nach einem Versuch nicht kaputt: so lange Pause, dann neu (1 s). */
    private static final int RETRY_PAUSE = 20;

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private enum State { MINE, EAT, REPAIR }

    private State state = State.MINE;
    private Direction dir;
    private int laneY;
    /** Felder (Fusshoehe), die als naechstes betreten werden - normal eins geradeaus, beim Ausweichen die Seitenschritte. */
    private final ArrayDeque<BlockPos> route = new ArrayDeque<>();
    /** Selbst gegrabene Luft - zaehlt nicht als Hoehle. */
    private final Set<BlockPos> dug = new HashSet<>();
    private int stuck;
    private BlockPos lastFeet;
    private int timer;
    private int foodBefore;
    private int commandCooldown;
    private boolean sideLeftFirst;
    /** Einstieg in den 1x1-Gang: von hier aus wird geplant (null = kein Einstieg im Gang). */
    private BlockPos entry;
    private int pearlWait;
    private int pearlTries;
    /** Block, an dem gerade gegraben wird, und wie lange schon. */
    private BlockPos breaking;
    private int breakingTicks;
    private int retryPause;
    /** Fehlversuche je Block - nach 5 gilt er als nicht abbaubar und wird umgangen. */
    private final java.util.Map<BlockPos, Integer> fails = new java.util.HashMap<>();

    public AutoMiner() {
        super(Categories.Macros, "auto-miner", "Graebt einen Tunnel geradeaus, umgeht Kies, Lava und Hoehlen, isst, repariert, meldet Spieler.",
            "miner", "tunnel", "strip mining", "auto mine");
    }

    @Override
    public void onActivate() {
        if (mc.player == null) {
            toggle();
            return;
        }
        dir = mc.player.getHorizontalFacing();
        laneY = mc.player.getBlockPos().getY();
        route.clear();
        dug.clear();
        BlockPos feet = mc.player.getBlockPos();
        dug.add(feet);
        dug.add(feet.up());
        state = State.MINE;
        stuck = 0;
        lastFeet = feet;
        commandCooldown = 0;
        entry = null;
        pearlWait = 0;
        pearlTries = 0;
        breaking = null;
        retryPause = 0;
        fails.clear();
        info("Grabe nach %s auf Hoehe %d (%s).", dirName(dir), laneY, crawl.get() ? "1x1, kriechend" : "2 hoch");
    }

    @Override
    public void onDeactivate() {
        releaseKeys();
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
    }

    private void releaseKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.useKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        if (commandCooldown > 0) commandCooldown--;

        if (detector.get() && checkPlayers()) return;

        if (mc.currentScreen != null) {
            releaseKeys();
            return;
        }
        if (mc.player.getBlockPos().getY() < laneY - 1) {
            stop("Gefallen - Tunnel verlassen.");
            return;
        }

        switch (state) {
            case EAT -> eatTick();
            case REPAIR -> repairTick();
            case MINE -> {
                if (needsFood()) {
                    startEating();
                    return;
                }
                if (needsRepair()) {
                    startRepair();
                    return;
                }
                mineTick();
            }
        }
    }

    // ------------------------------------------------------------------ Graben

    private void mineTick() {
        BlockPos feet = new BlockPos(mc.player.getBlockPos().getX(), laneY, mc.player.getBlockPos().getZ());
        if (feet.equals(lastFeet)) {
            if (++stuck > STUCK_TICKS) {
                stop("Kommt seit 10 s nicht weiter.");
                return;
            }
        } else {
            stuck = 0;
            lastFeet = feet;
        }

        if (crawl.get() && !crawling()) {
            entryTick(feet);
            return;
        }
        entry = null;

        // Erreichtes Feld aus der Route nehmen
        while (!route.isEmpty() && reached(route.peekFirst())) route.removeFirst();

        // Ausweichen: Feld fuer Feld erst frei graben (2 hoch: oben zuerst), dann hineinlaufen bzw. -kriechen
        if (!route.isEmpty()) {
            BlockPos target = route.peekFirst();
            if (dig(false, cells(target))) return;
            walkTo(target);
            return;
        }
        runStraight(feet);
    }

    /**
     * Geradeaus: W und Abbauen bleiben gedrueckt - das naechste noch geschlossene Feld (hoechstens
     * {@link #MINE_AHEAD} voraus) wird im Laufen abgebaut. Angehalten wird nur fuer eine Gefahr:
     * dann vor dem Feld stehen bleiben und seitlich ausweichen.
     */
    private void runStraight(BlockPos feet) {
        for (int k = 1; k <= MINE_AHEAD; k++) {
            BlockPos cell = feet.offset(dir, k);
            BlockPos stand = cell.offset(dir.getOpposite());
            BlockPos[] cells = cells(cell);
            if (open(cells)) {
                // Schon frei: weiter, solange beim Graben nichts Gefaehrliches daneben aufgetaucht ist
                if (safeCell(cell, dir, !crawl.get())) continue;
                evade(stand);
                return;
            }
            if (!safeAhead(stand, dir)) {
                evade(stand);
                return;
            }
            holdForward(feet);
            dig(true, cells);
            return;
        }
        holdForward(feet);
    }

    /** Fuss- und (aufrecht) Kopfblock eines Feldes - oben zuerst, damit der Kopf frei ist. */
    private BlockPos[] cells(BlockPos cell) {
        return crawl.get() ? new BlockPos[] {cell} : new BlockPos[] {cell.up(), cell};
    }

    /** Selbst frei gegraben (fremde Luft zaehlt nicht - das ist eine Hoehle). */
    private boolean open(BlockPos... cells) {
        for (BlockPos c : cells) {
            BlockState s = mc.world.getBlockState(c);
            if (!(s.isAir() || s.getCollisionShape(mc.world, c).isEmpty()) || !dug.contains(c)) return false;
        }
        return true;
    }

    /** Gefahr hinter {@code stand}: den Abbau abbrechen, dort anhalten und von dort seitlich ausweichen. */
    private void evade(BlockPos stand) {
        mc.interactionManager.cancelBlockBreaking();
        breaking = null;
        if (sidestep(stand) && !reached(stand)) route.addFirst(stand);
    }

    /** W gedrueckt halten, Blick fest geradeaus; seitliches Abdriften per Seitwaertsschritt ausgleichen. */
    private void holdForward(BlockPos feet) {
        setYawIfNeeded(dir.getPositiveHorizontalDegrees());
        Vec3d center = Vec3d.ofBottomCenter(feet), pos = mc.player.getEntityPos();
        Direction right = dir.rotateYClockwise();
        double side = (center.x - pos.x) * right.getOffsetX() + (center.z - pos.z) * right.getOffsetZ();
        mc.options.forwardKey.setPressed(true);
        mc.options.backKey.setPressed(false);
        mc.options.rightKey.setPressed(side > 0.1);
        mc.options.leftKey.setPressed(side < -0.1);
    }

    /**
     * Die Felder frei graben. {@code walking}: dabei weiterlaufen (geradeaus), sonst stehen bleiben.
     * @return true, solange noch gegraben wird (oder abgebrochen wurde).
     * Ein unzerstoerbarer Block loescht die Route - dann wird neu geplant (und ausgewichen).
     */
    private boolean dig(boolean walking, BlockPos... cells) {
        if (retryPause > 0) {
            retryPause--;
            releaseKeys();
            return true;
        }
        for (BlockPos cell : cells) {
            BlockState s = mc.world.getBlockState(cell);
            if (s.isAir() || s.getCollisionShape(mc.world, cell).isEmpty()) {
                dug.add(cell.toImmutable());
                continue;
            }
            // Schon einmal als abgebaut gesehen, jetzt wieder da: der Server hat den Versuch nicht angenommen
            if (dug.remove(cell)) {
                failedAttempt(cell, "Server hat den Block zurueckgesetzt");
                return true;
            }
            if (!walking) {
                mc.options.forwardKey.setPressed(false);
                mc.options.backKey.setPressed(false);
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(false);
            }
            if (s.getHardness(mc.world, cell) < 0) {
                route.clear();
                return true;
            }
            if (!selectPickaxe()) {
                stop("Keine brauchbare Spitzhacke mehr.");
                return true;
            }
            Direction face = aimAt(cell);
            if (!cell.equals(breaking)) {
                breaking = cell.toImmutable();
                breakingTicks = 0;
            }
            // Dauert es deutlich laenger als es duerfte, war der Versuch erfolglos
            float delta = s.calcBlockBreakingDelta(mc.player, mc.world, cell);
            int expected = delta > 0 ? (int) Math.ceil(1 / delta) : 200;
            if (++breakingTicks > expected * 3 / 2 + 10) {
                failedAttempt(cell, "nach " + breakingTicks + " Ticks nicht kaputt");
                return true;
            }
            // Wie Vanilla bei gehaltener Maustaste: Fortschritt, Partikel, Schwung
            if (mc.interactionManager.updateBlockBreakingProgress(cell, face)) {
                mc.world.spawnBlockBreakingParticle(cell, face);
                mc.player.swingHand(Hand.MAIN_HAND);
            }
            stuck = Math.max(0, stuck - 1);
            if (mc.world.getBlockState(cell).isAir()) dug.add(cell.toImmutable());
            return true;
        }
        return false;
    }

    /** Ein Versuch ist fehlgeschlagen: abbrechen, 1 s warten, dann denselben Block neu anfangen. */
    private void failedAttempt(BlockPos cell, String why) {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        breaking = null;
        if (fails.merge(cell.toImmutable(), 1, Integer::sum) >= 5) {
            info("Block bei %d %d %d laesst sich nicht abbauen - wird umgangen.", cell.getX(), cell.getY(), cell.getZ());
            route.clear();
            return;
        }
        retryPause = RETRY_PAUSE;
        stuck = Math.max(0, stuck - RETRY_PAUSE);
        info("Block bei %d %d %d: %s - 1 s Pause, dann neu.", cell.getX(), cell.getY(), cell.getZ(), why);
    }

    /** Zur Mitte des Feldes laufen bzw. kriechen. */
    private void walkTo(BlockPos target) {
        Vec3d goal = Vec3d.ofBottomCenter(target);
        Vec3d pos = mc.player.getEntityPos();
        double dx = goal.x - pos.x, dz = goal.z - pos.z;
        // Blick fest geradeaus in die Schrittrichtung - abweichen wird seitlich ausgeglichen, nicht mit dem Kopf
        Direction step = Direction.getFacing(dx, 0, dz);
        Vec3d fwd = new Vec3d(step.getOffsetX(), 0, step.getOffsetZ());
        Vec3d right = new Vec3d(-fwd.z, 0, fwd.x);
        setYawIfNeeded(step.getPositiveHorizontalDegrees());
        double along = dx * fwd.x + dz * fwd.z, side = dx * right.x + dz * right.z;
        mc.options.forwardKey.setPressed(along > 0.12);
        mc.options.backKey.setPressed(along < -0.12);
        mc.options.rightKey.setPressed(side > 0.1);
        mc.options.leftKey.setPressed(side < -0.1);
    }

    /** Gierwinkel nur setzen, wenn er spuerbar abweicht - sonst bleibt der Kopf ruhig. */
    private void setYawIfNeeded(float yaw) {
        if (Math.abs(MathHelper.wrapDegrees(mc.player.getYaw() - yaw)) > 1) mc.player.setYaw(yaw);
    }

    /**
     * Auf den Block zielen, ohne den Kopf unnoetig zu bewegen: trifft das Fadenkreuz ihn schon, bleibt
     * alles wie es ist. Sonst geradeaus in Blockrichtung (fester Gierwinkel) und nur die Neigung so,
     * dass die zugewandte Flaeche getroffen wird.
     * @return die Seite, an der abgebaut wird
     */
    private Direction aimAt(BlockPos cell) {
        if (mc.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult hit
            && hit.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK && hit.getBlockPos().equals(cell)) {
            return hit.getSide();
        }
        Direction face = facing(cell);
        Vec3d point = Vec3d.ofCenter(cell).add(face.getOffsetX() * 0.5, face.getOffsetY() * 0.5, face.getOffsetZ() * 0.5);
        Vec3d d = point.subtract(mc.player.getEyePos());
        Direction horizontal = Direction.getFacing(d.x, 0, d.z);
        setYawIfNeeded(horizontal.getPositiveHorizontalDegrees());
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        if (Math.abs(mc.player.getPitch() - pitch) > 3) mc.player.setPitch(pitch);
        return face;
    }

    private boolean crawling() {
        return mc.player.getPose() == EntityPose.SWIMMING && !mc.player.isTouchingWater();
    }

    /**
     * Einstieg in den 1x1-Gang: E = wo du stehst, Feld 1 davor 2 hoch graben und hineinstellen,
     * Felder 2 und 3 nur 1 hoch graben, dann die Perle auf den Boden von Feld 2 werfen. Nach der
     * Landung passt nur noch die Kriech-Haltung - ab da wird normal (kriechend) gegraben.
     */
    private void entryTick(BlockPos feet) {
        if (entry == null) {
            entry = feet;
            pearlTries = 0;
            pearlWait = 0;
            BlockPos c1 = entry.offset(dir), c2 = entry.offset(dir, 2), c3 = entry.offset(dir, 3);
            if (!safeCell(c1, dir, true) || !safeCell(c2, dir, false) || !safeCell(c3, dir, false)) {
                stop("Einstieg nicht sicher (Kies, Lava oder Hoehle direkt vor dir) - stell dich woanders hin.");
                return;
            }
            if (findPearl() < 0) {
                stop("Keine Enderperle fuer den Einstieg in den 1x1-Gang.");
                return;
            }
            info("Einstieg: graben, dann mit der Perle in den Gang.");
        }
        BlockPos c1 = entry.offset(dir), c2 = entry.offset(dir, 2), c3 = entry.offset(dir, 3);

        // Perle unterwegs: auf die Landung warten
        if (pearlWait > 0) {
            mc.options.forwardKey.setPressed(false);
            if (--pearlWait == 0 && ++pearlTries >= PEARL_TRIES) stop("Perle ist %d-mal nicht im Gang gelandet.".formatted(PEARL_TRIES));
            return;
        }

        if (dig(false, c1.up(), c1)) return;
        if (!reached(c1)) {
            walkTo(c1);
            return;
        }
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        if (dig(false, c2, c3)) return;

        // Die Landung kostet Herzen - mit wenig Leben nicht werfen, erst warten
        if (mc.player.getHealth() < 8) {
            if (stuck % 100 == 0) info("Warte mit der Perle, bis du mehr Leben hast.");
            stuck = 0;
            return;
        }

        // Werfen: steil auf den Boden in der Mitte von Feld 2
        int pearl = findPearl();
        if (pearl < 0) {
            stop("Keine Enderperle mehr.");
            return;
        }
        int pick = mc.player.getInventory().getSelectedSlot();
        if (pearl >= 9) {
            int spare = pick == 8 ? 7 : 8;
            InvUtils.move().from(pearl).toHotbar(spare);
            pearl = spare;
        }
        look(Vec3d.ofBottomCenter(c2).add(0, -0.05, 0));
        mc.player.getInventory().setSelectedSlot(pearl);
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        mc.player.swingHand(Hand.MAIN_HAND);
        mc.player.getInventory().setSelectedSlot(pick);
        pearlWait = PEARL_WAIT;
    }

    private int findPearl() {
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(Items.ENDER_PEARL)) return i;
        return -1;
    }

    private boolean reached(BlockPos cell) {
        Vec3d c = Vec3d.ofBottomCenter(cell);
        Vec3d p = mc.player.getEntityPos();
        return Math.hypot(c.x - p.x, c.z - p.z) < 0.25;
    }

    /** Seitlich auf die naechste Spur ausweichen, auf der die 3 Bloecke voraus sicher sind. @return false = gestoppt */
    private boolean sidestep(BlockPos feet) {
        Direction left = dir.rotateYCounterclockwise(), right = dir.rotateYClockwise();
        Direction[] sides = sideLeftFirst ? new Direction[] {left, right} : new Direction[] {right, left};
        for (int s = 1; s <= MAX_SIDESTEP; s++) {
            for (Direction side : sides) {
                boolean ok = true;
                for (int j = 1; j <= s && ok; j++) ok = safeCell(feet.offset(side, j), side, !crawl.get());
                if (!ok || !safeAhead(feet.offset(side, s), dir)) continue;
                for (int j = 1; j <= s; j++) route.add(feet.offset(side, j));
                sideLeftFirst = side == right; // naechstes Mal zuerst die andere Seite
                info("Gefahr voraus - weiche %d nach %s aus.", s, side == left ? "links" : "rechts");
                return true;
            }
        }
        stop("Gefahr voraus und kein sicherer Weg daneben.");
        return false;
    }

    private boolean safeAhead(BlockPos feet, Direction d) {
        for (int k = 1; k <= LOOKAHEAD; k++) {
            if (!safeCell(feet.offset(d, k), d, !crawl.get())) return false;
        }
        return true;
    }

    /**
     * Ist das Feld sicher zu graben und zu betreten ({@code tall}: Fuss + Kopf, sonst nur 1 hoch)?
     * Unsicher: Kies/Sand im Feld oder darueber, Fluessigkeit im Feld oder daneben/darueber/darunter,
     * Luft daneben/darueber (Hoehle) oder kein Boden darunter, unzerstoerbare Bloecke.
     */
    private boolean safeCell(BlockPos pos, Direction moving, boolean tall) {
        BlockPos head = tall ? pos.up() : pos;
        for (BlockPos c : tall ? new BlockPos[] {pos, head} : new BlockPos[] {pos}) {
            BlockState s = mc.world.getBlockState(c);
            if (!s.getFluidState().isEmpty()) return false;
            if (s.getBlock() instanceof FallingBlock) return false;
            if (!s.isAir() && s.getHardness(mc.world, c) < 0) return false;
            if (fails.getOrDefault(c, 0) >= 5) return false;
            if (s.isAir() && !dug.contains(c)) return false; // fremde Luft = Hoehle
        }
        BlockState above = mc.world.getBlockState(head.up());
        if (!above.getFluidState().isEmpty() || above.getBlock() instanceof FallingBlock) return false;
        if (above.isAir() && !dug.contains(head.up())) return false;

        BlockState floor = mc.world.getBlockState(pos.down());
        if (!floor.getFluidState().isEmpty() || floor.isAir() || !floor.isSideSolidFullSquare(mc.world, pos.down(), Direction.UP)) return false;

        Direction l = moving.rotateYCounterclockwise(), r = moving.rotateYClockwise();
        for (BlockPos c : tall ? new BlockPos[] {pos.offset(l), pos.offset(r), head.offset(l), head.offset(r)} : new BlockPos[] {pos.offset(l), pos.offset(r)}) {
            BlockState s = mc.world.getBlockState(c);
            if (!s.getFluidState().isEmpty()) return false;
            if (s.isAir() && !dug.contains(c)) return false;
        }
        return true;
    }

    private Direction facing(BlockPos cell) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d d = Vec3d.ofCenter(cell).subtract(eye);
        return Direction.getFacing(-d.x, -d.y, -d.z);
    }

    private void look(Vec3d target) {
        Vec3d d = target.subtract(mc.player.getEyePos());
        mc.player.setYaw((float) Math.toDegrees(Math.atan2(-d.x, d.z)));
        mc.player.setPitch((float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z))));
    }

    // ------------------------------------------------------------------ Spitzhacke

    private static boolean isPickaxe(ItemStack s) {
        return !s.isEmpty() && s.isIn(ItemTags.PICKAXES);
    }

    private static double durability(ItemStack s) {
        return s.isDamageable() ? 1 - s.getDamage() / (double) s.getMaxDamage() : 1;
    }

    /** Beste Spitzhacke, die noch ueber der Reparaturgrenze liegt (oder, falls keine, irgendeine ueber 3 %). */
    private int bestPickaxe(boolean allowLow) {
        int best = -1;
        double bestScore = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isPickaxe(s)) continue;
            double d = durability(s);
            if (d < (allowLow ? 0.03 : repairAt.get() / 100.0)) continue;
            double score = s.getItem() == Items.NETHERITE_PICKAXE ? 5 : s.getItem() == Items.DIAMOND_PICKAXE ? 4 : s.getItem() == Items.IRON_PICKAXE ? 3 : 1;
            score += d * 0.5;
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    private boolean selectPickaxe() {
        int slot = bestPickaxe(false);
        if (slot < 0) slot = bestPickaxe(true);
        if (slot < 0) return false;
        if (slot >= 9) {
            int hotbar = mc.player.getInventory().getSelectedSlot();
            InvUtils.move().from(slot).toHotbar(hotbar);
            slot = hotbar;
        }
        mc.player.getInventory().setSelectedSlot(slot);
        return true;
    }

    private boolean needsRepair() {
        ItemStack held = mc.player.getMainHandStack();
        if (!isPickaxe(held) || durability(held) >= repairAt.get() / 100.0) return false;
        // Eine andere gute Spitzhacke? Dann einfach die nehmen
        if (bestPickaxe(false) >= 0) return false;
        return canRepair(held);
    }

    private boolean canRepair(ItemStack pick) {
        if (!repairCommand.get().isBlank()) return commandCooldown == 0;
        boolean mending = pick.getEnchantments().getEnchantmentEntries().stream().anyMatch(e -> e.getKey().matchesKey(Enchantments.MENDING));
        return mending && findXp() >= 0;
    }

    private int findXp() {
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(Items.EXPERIENCE_BOTTLE)) return i;
        return -1;
    }

    private void startRepair() {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        if (!repairCommand.get().isBlank()) {
            String cmd = repairCommand.get().trim();
            if (cmd.startsWith("/")) cmd = cmd.substring(1);
            mc.getNetworkHandler().sendChatCommand(cmd);
            commandCooldown = COMMAND_COOLDOWN;
            info("Spitzhacke: /%s", cmd);
            return;
        }
        info("Repariere die Spitzhacke mit Erfahrungsflaschen.");
        state = State.REPAIR;
        timer = REPAIR_TIMEOUT;
    }

    /** Nach unten schauen und Flaschen werfen - die Spitzhacke bleibt in der Hand, damit die Erfahrung sie repariert. */
    private void repairTick() {
        ItemStack pick = mc.player.getMainHandStack();
        if (!isPickaxe(pick) || durability(pick) >= 0.97 || --timer <= 0) {
            state = State.MINE;
            return;
        }
        int xp = findXp();
        if (xp < 0) {
            info("Keine Erfahrungsflaschen mehr.");
            state = State.MINE;
            return;
        }
        int pickSlot = mc.player.getInventory().getSelectedSlot();
        if (xp >= 9) {
            int spare = pickSlot == 8 ? 7 : 8;
            InvUtils.move().from(xp).toHotbar(spare);
            xp = spare;
        }
        mc.player.setPitch(90);
        if (timer % 2 == 0) {
            mc.player.getInventory().setSelectedSlot(xp);
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            mc.player.getInventory().setSelectedSlot(pickSlot);
        }
    }

    // ------------------------------------------------------------------ Essen

    private boolean needsFood() {
        return mc.player.getHungerManager().getFoodLevel() <= eatAt.get() && findFood() >= 0;
    }

    private static boolean goodFood(ItemStack s) {
        if (s.isEmpty() || s.get(DataComponentTypes.FOOD) == null) return false;
        return !s.isOf(Items.ROTTEN_FLESH) && !s.isOf(Items.SPIDER_EYE) && !s.isOf(Items.POISONOUS_POTATO) && !s.isOf(Items.PUFFERFISH)
            && !s.isOf(Items.CHICKEN) && !s.isOf(Items.SUSPICIOUS_STEW) && !s.isOf(Items.CHORUS_FRUIT)
            && !s.isOf(Items.ENCHANTED_GOLDEN_APPLE) && !s.isOf(Items.GOLDEN_APPLE);
    }

    private int findFood() {
        for (int i = 0; i < 36; i++) if (goodFood(mc.player.getInventory().getStack(i))) return i;
        return -1;
    }

    private void startEating() {
        mc.interactionManager.cancelBlockBreaking();
        releaseKeys();
        int food = findFood();
        if (food >= 9) {
            int spare = mc.player.getInventory().getSelectedSlot() == 8 ? 7 : 8;
            InvUtils.move().from(food).toHotbar(spare);
            food = spare;
        }
        mc.player.getInventory().setSelectedSlot(food);
        foodBefore = mc.player.getHungerManager().getFoodLevel();
        timer = EAT_TIMEOUT;
        state = State.EAT;
    }

    private void eatTick() {
        boolean done = mc.player.getHungerManager().getFoodLevel() > foodBefore || --timer <= 0 || !goodFood(mc.player.getMainHandStack());
        if (done) {
            mc.options.useKey.setPressed(false);
            state = State.MINE;
            return;
        }
        mc.options.useKey.setPressed(true);
        if (!mc.player.isUsingItem()) mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
    }

    // ------------------------------------------------------------------ Spieler-Melder

    /** @return true, wenn ausgeloggt wurde */
    private boolean checkPlayers() {
        List<String> found = new ArrayList<>();
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player || p.getUuid().equals(mc.player.getUuid())) continue;
            found.add(p.getGameProfile().name());
        }
        if (found.isEmpty()) return false;

        String account = mc.getSession().getUsername();
        String names = String.join(", ", found);
        sendWebhook(names + " found by " + account);
        releaseKeys();
        mc.interactionManager.cancelBlockBreaking();
        toggle();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().getConnection().disconnect(Text.literal("Auto Miner: " + names + " gefunden - ausgeloggt."));
        }
        return true;
    }

    private void sendWebhook(String message) {
        String url = webhook.get().trim();
        if (url.isEmpty()) return;
        String json = "{\"content\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
            HTTP.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (IllegalArgumentException e) {
            warning("Webhook-URL ungueltig.");
        }
    }

    // ------------------------------------------------------------------ Helfer

    private void stop(String why) {
        warning("Gestoppt: %s", why);
        releaseKeys();
        mc.interactionManager.cancelBlockBreaking();
        toggle();
    }

    private static String dirName(Direction d) {
        return switch (d) {
            case NORTH -> "Norden";
            case SOUTH -> "Sueden";
            case EAST -> "Osten";
            default -> "Westen";
        };
    }

    @Override
    public String getInfoString() {
        return dir == null ? null : dirName(dir) + " y" + laneY;
    }
}
