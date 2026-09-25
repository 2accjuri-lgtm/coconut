package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.Utils;
import coconut.util.entity.Target;
import coconut.util.misc.Keybind;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import coconut.util.world.BlockUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.block.Blocks;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/**
 * Der Dreischlag, genau in dieser Reihenfolge:
 *
 * <ol>
 *   <li>Schlag mit dem Knockback-Schwert - er fliegt hoch.</li>
 *   <li>Obsidian schraeg hinter ihn, Kristall darauf, Kristall zuenden. Alles noch im Damage
 *       Tick des Schlags.</li>
 *   <li>Ein Schlag mit irgendwas, waehrend er in der Luft ist - ein neuer Damage Hit.</li>
 *   <li>Obsidian in die Richtung, in die er fliegt, und zweimal darauf crystallen.</li>
 * </ol>
 *
 * <p>Warum der Takt so ist, liegt an den Damage Ticks. Nach einem vollen Treffer ist er zehn
 * Ticks lang halb unverwundbar: ein neuer Treffer wird nicht dazugerechnet, sondern zaehlt
 * nur, wenn er hoeher ist, und dann nur mit dem, was er ueber den bisherigen hinausgeht.
 * <ul>
 *   <li>Der erste Kristall geht innerhalb dieses Fensters hoch - er ersetzt den Schwertschlag
 *       durch den hoeheren Kristallschaden.</li>
 *   <li>Der zweite Schlag kommt, sobald das Fenster abgelaufen ist. Innerhalb davon wuerde der
 *       Server ihn verwerfen, weil er schwaecher ist als der Kristall. Danach ist er ein neuer
 *       Damage Hit, und sein Fenster beginnt bei seinem kleinen Schaden - die beiden Kristalle
 *       darauf zaehlen damit fast voll.</li>
 * </ul>
 *
 * <p>Jede Handlung bekommt ihren eigenen Tick, dazwischen liegt {@code action-delay} - so
 * schnell wie ein guter Spieler, aber nie zwei Dinge im selben Moment. Die drei Handlungen
 * nach dem ersten Schlag muessen in dessen Fenster passen; darum ist der Abstand dort auf
 * drei Ticks begrenzt, auch wenn {@code action-delay} hoeher steht.
 *
 * <p>Wohin er fliegt, wird aus seiner Geschwindigkeit vorausgerechnet - fuer den Moment, in dem
 * der Kristall hochgeht. Losgelegt wird nur, wenn er hoechstens {@code range} Bloecke entfernt
 * ist. Danach darf man ihm hinterherlaufen: die Bewegung bleibt frei, und der Schlag in der Luft
 * wartet, bis er wieder in Reichweite ist.
 */
public class AutoTripleTap extends Module {
    /** So lange wird auf eine gesetzte Kristall-Entity gewartet, bevor der Ablauf endet. */
    private static final int CRYSTAL_WAIT = 10;

    /** Mindestabstand zwischen zwei Schwertschlaegen in Ticks - Sperre gegen Doppelschlaege. */
    private static final int MIN_GAP = 4;

    /**
     * Wie lange nach dem zweiten Schlag hoechstens auf den Rueckstoss gewartet wird.
     *
     * <p>Wohin er fliegt, erfaehrt der Client erst mit dem Geschwindigkeits-Paket des Servers,
     * je nach Leitung ein bis drei Ticks nach dem Schlag. Laenger zu warten lohnt nicht: der
     * Obsidian soll kommen, solange er noch fliegt.
     */
    private static final int KNOCK_WAIT = 3;

    /** Groesster Abstand zwischen den Handlungen im ersten Damage Tick: 3 x 3 = 9 < 10. */
    private static final int FIRST_TICK_DELAY = 3;

    /** Wie lange der Hotkey scharf bleibt, wenn die Waffe beim Druck noch laedt. */
    private static final int ARMED_WAIT = 20;

    /** Was den Ablauf ausloest. */
    private enum Start {
        /** Erst auf Tastendruck. */
        Hotkey,
        /** Von selbst, sobald jemand nah genug ist. */
        Automatisch,
        /** Solange die Angriffstaste gehalten wird. */
        Angriffstaste
    }

    private enum Stage {
        /** Nichts zu tun. */
        IDLE,
        /** Erster Schlag ist raus - jetzt der Obsidian schraeg hinter ihn. */
        PLACE_ONE,
        /** Kristall auf den ersten Obsidian. */
        CRYSTAL_ONE,
        /** Den ersten Kristall sprengen. */
        BREAK_ONE,
        /** Zweiter Schlag, waehrend er in der Luft ist. */
        HIT_TWO,
        /** Obsidian in die Richtung, in die er gerade fliegt. */
        PLACE_TWO,
        /** Kristall auf den zweiten Obsidian. */
        CRYSTAL_TWO,
        /** Den zweiten Kristall sprengen. */
        BREAK_TWO,
        /** Noch ein Kristall auf denselben Obsidian. */
        CRYSTAL_THREE,
        /** Den dritten Kristall sprengen. */
        BREAK_THREE
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Nur wenn er hoechstens so weit weg ist, beginnt der Ablauf.")
        .defaultValue(2.0)
        .min(1.0)
        .max(4.0)
        .sliderRange(1.0, 3.5)
        .build());

    private final Setting<Start> start = sgGeneral.add(new EnumSetting.Builder<Start>()
        .name("start")
        .description("Was den Ablauf ausloest.")
        .defaultValue(Start.Hotkey)
        .build());

    private final Setting<Keybind> startKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("start-key")
        .description("Taste, die den Ablauf beginnt.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_R))
        .action(this::arm)
        .build());

    private final Setting<Integer> actionDelay = sgGeneral.add(new IntSetting.Builder()
        .name("action-delay")
        .description("Ticks zwischen zwei Handlungen. 3 ist ein schneller, aber menschlicher Takt, 2 schon an der Grenze.")
        .defaultValue(3)
        .min(1)
        .max(6)
        .sliderRange(1, 5)
        .build());

    private final Setting<Boolean> onlyPlayers = sgGeneral.add(new BoolSetting.Builder()
        .name("only-players")
        .description("Nur auf Spieler losgehen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> kbSword = sgGeneral.add(new BoolSetting.Builder()
        .name("kb-sword")
        .description("Fuer die Schlaege ein Schwert mit Knockback nehmen. Ohne ein solches wird das naechstbeste genommen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> softReset = sgGeneral.add(new BoolSetting.Builder()
        .name("soft-reset")
        .description("Der zweite Schlag ohne Knockback-Schwert und ohne Sprint. Er fliegt weniger weit, die Kristalle danach treffen nah und fast voll.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Vor jedem Schlag und jedem Block hinsehen. Ohne das verwerfen Server mit Anti-Cheat den Treffer.")
        .defaultValue(true)
        .build());

    private final Setting<Double> placeRange = sgAdvanced.add(new DoubleSetting.Builder()
        .name("place-range")
        .description("Wie weit Obsidian und Kristall hoechstens weg sein duerfen.")
        .defaultValue(4.5)
        .min(1.0)
        .max(6.0)
        .sliderRange(3.0, 5.0)
        .build());

    private final Setting<Double> selfDistance = sgAdvanced.add(new DoubleSetting.Builder()
        .name("self-distance")
        .description("So weit muss ein Kristall mindestens von einem selbst weg sein. Klein, damit man ihm entgegenlaufen kann.")
        .defaultValue(1.0)
        .min(0.0)
        .max(6.0)
        .sliderRange(0.0, 4.0)
        .build());

    private final Setting<Double> threshold = sgAdvanced.add(new DoubleSetting.Builder()
        .name("cooldown")
        .description("Ladestand des Schwerts fuer den ersten Schlag. Der zweite wartet nicht darauf - dort zaehlt nur der Rueckstoss.")
        .defaultValue(0.9)
        .min(0.1)
        .max(1.0)
        .sliderRange(0.5, 1.0)
        .build());

    private final Setting<Boolean> damageTick = sgAdvanced.add(new BoolSetting.Builder()
        .name("damage-tick")
        .description("Den letzten Kristall erst zuenden, wenn das Fenster abgelaufen ist. Aus: beide Kristalle direkt hintereinander.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> onlyVisible = sgAdvanced.add(new BoolSetting.Builder()
        .name("only-visible")
        .description("Nur setzen, wo freie Sicht ist - durch Waende nimmt der Server den Klick nicht an.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> timeout = sgAdvanced.add(new IntSetting.Builder()
        .name("timeout")
        .description("Ticks, die ein Schritt haben darf - auch das Hinterherlaufen vor dem zweiten Schlag.")
        .defaultValue(40)
        .min(10)
        .max(120)
        .sliderRange(20, 60)
        .build());

    private final Setting<Integer> pause = sgAdvanced.add(new IntSetting.Builder()
        .name("pause")
        .description("Ticks Ruhe zwischen zwei Ablaeufen.")
        .defaultValue(10)
        .min(0)
        .max(100)
        .sliderRange(0, 40)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Jeden Schritt melden.")
        .defaultValue(true)
        .build());

    private Stage stage = Stage.IDLE;
    private Entity target;
    private BlockPos trapPos;

    /** Der Hotkey wurde gedrueckt - der naechste passende Moment gehoert dem Ablauf. */
    private boolean armed;
    private int armedTicks;

    /** Ticks, bis die naechste Handlung erlaubt ist. */
    private int actionWait;

    /** Ticks seit dem letzten Schwertschlag. */
    private int sinceStrike = MIN_GAP;

    /** Seine Geschwindigkeit im Moment des zweiten Schlags - daran wird der Rueckstoss erkannt. */
    private Vec3d velocityAtHit = Vec3d.ZERO;

    /** Wohin der erste Schlag ihn geworfen hat - danach richtet sich "hinter ihm". */
    private Direction hitDirection;

    /** Warum der letzte Kristall nicht gesetzt wurde - fuer die Meldung im Chat. */
    private String refusal = "";

    private int previousSlot = -1;
    private int stageTicks;
    private int pauseTicks;
    private boolean warned;

    public AutoTripleTap() {
        super(Categories.Combat, "auto-triple-tap", "Schwert, Obsidian und Kristall in einem Rutsch.", "triple", "tap");
    }

    @Override
    public void onActivate() {
        reset();
        pauseTicks = 0;
        warned = false;
        armed = false;
    }

    @Override
    public void onDeactivate() {
        if (previousSlot != -1) InvUtils.swap(previousSlot, false);

        reset();
    }

    private void reset() {
        stage = Stage.IDLE;
        target = null;
        trapPos = null;
        previousSlot = -1;
        stageTicks = 0;
        actionWait = 0;
    }

    private void enter(Stage next) {
        stage = next;
        stageTicks = 0;
    }

    /**
     * Nach jeder Handlung: die naechste erst nach {@code action-delay}.
     *
     * <p>Zwischen dem ersten Schlag und dem ersten Kristall liegen drei Handlungen - Obsidian,
     * Kristall, zuenden. Die muessen in dessen Damage Tick passen, also in neun Ticks. Dort ist
     * der Abstand darum hoechstens drei.
     */
    private void acted() {
        boolean firstTick = stage == Stage.IDLE || stage == Stage.PLACE_ONE || stage == Stage.CRYSTAL_ONE;
        int delay = firstTick ? Math.min(actionDelay.get(), FIRST_TICK_DELAY) : actionDelay.get();

        actionWait = delay - 1;
    }

    /**
     * Vom Hotkey: sofort losgehen - oder sagen, dass niemand nah genug ist.
     *
     * <p>Losgeschlagen wird nicht hier, sondern im naechsten Tick. Tastendruecke kommen
     * zwischen den Ticks an; wer von hier aus anfaengt, bringt die Reihenfolge durcheinander.
     */
    private void arm() {
        if (mc.player == null || mc.world == null) return;

        if (nearest() == null) {
            warning("Kein Gegner nah genug (hoechstens %.1f Bloecke).", range.get());
            return;
        }

        armed = true;
        armedTicks = 0;
    }

    /**
     * Ob der gewoehnliche Klick zurueckgehalten werden soll. Waehrend des Ablaufs wuerde ein
     * Vanilla-Schlag dazwischenfunken und den Takt durcheinanderbringen.
     */
    public boolean handlesAttack() {
        return isActive() && (stage != Stage.IDLE || armed);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.currentScreen != null) {
            if (stage != Stage.IDLE) reset();
            return;
        }

        if (sinceStrike < MIN_GAP) sinceStrike++;

        if (pauseTicks > 0) {
            pauseTicks--;
            return;
        }

        if (armed && stage == Stage.IDLE && ++armedTicks > ARMED_WAIT) {
            armed = false;
            if (chatInfo.get()) warning("Zu spaet - noch einmal druecken.");
        }

        stageTicks++;

        if (actionWait > 0) {
            actionWait--;
            return;
        }

        switch (stage) {
            case IDLE -> begin();
            case PLACE_ONE -> placeOne();
            case CRYSTAL_ONE -> crystal(Stage.BREAK_ONE, "eins");
            case BREAK_ONE -> detonate(Stage.HIT_TWO, "eins");
            case HIT_TWO -> hitTwo();
            case PLACE_TWO -> placeTwo();
            case CRYSTAL_TWO -> crystal(Stage.BREAK_TWO, "zwei");
            case BREAK_TWO -> detonate(Stage.CRYSTAL_THREE, "zwei");
            case CRYSTAL_THREE -> crystalThree();
            case BREAK_THREE -> {
                // Gesprengt wird erst im neuen Fenster - im alten zaehlt er nicht
                if (damageTick.get() && !windowOpen(target) && stageTicks <= timeout.get()) return;
                detonate(Stage.IDLE, "drei");
            }
        }
    }

    // ------------------------------------------------------------------ Die Schritte

    /** Erster Schlag - mit geladenem Schwert, denn hier zaehlt der Schaden noch. */
    private void begin() {
        Entity found = findTarget();
        if (found == null) return;
        if (!mc.player.canInteractWithEntity(found, 0.0)) return;
        if (mc.player.getAttackCooldownProgress(0.5F) < threshold.get()) return;

        FindItemResult sword = findSword();
        if (!sword.found()) {
            warnOnce("Kein Schwert in der Hotbar.");
            return;
        }

        if (!InvUtils.findInHotbar(Items.OBSIDIAN).found() || !InvUtils.findInHotbar(Items.END_CRYSTAL).found()) {
            armed = false;
            warnOnce("Obsidian und Endkristalle muessen in die Hotbar.");
            return;
        }

        // Der Waffenwechsel passiert erst im Rueckruf - hier liegt noch die alte Hand
        int held = mc.player.getInventory().getSelectedSlot();
        Direction direction = awayFromMe(found);
        if (!hit(found, sword.slot(), false)) return;

        hitDirection = direction;

        previousSlot = held;
        warned = false;
        armed = false;
        target = found;

        acted();
        enter(Stage.PLACE_ONE);
        if (chatInfo.get()) info("Schlag eins.");
    }

    /** Obsidian schraeg hinter ihn - in die Richtung, in die ihn der Schlag gerade wirft. */
    private void placeOne() {
        if (!valid(target) || stageTicks > timeout.get()) {
            abort("Abgebrochen.");
            return;
        }

        BlockPos spot = spotDiagonalBehind(target);
        if (spot == null || !placeAt(spot)) {
            abort("Kein Platz schraeg hinter ihm.");
            return;
        }

        trapPos = spot;
        acted();
        enter(Stage.CRYSTAL_ONE);
    }

    /** Kristall auf den gemerkten Obsidian - ein Versuch. */
    private void crystal(Stage next, String which) {
        if (!valid(target) || stageTicks > timeout.get()) {
            abort("Abgebrochen.");
            return;
        }

        if (!placeCrystal()) {
            abort("Kristall " + which + " passte nicht: " + refusal + ".");
            return;
        }

        acted();
        enter(next);
    }

    /**
     * Den Kristall sprengen, sobald er da ist.
     *
     * <p>Gesetzt wird er vom Server - der Client sieht die Entity erst ein, zwei Ticks
     * spaeter. Kommt sie gar nicht, endet der Ablauf.
     */
    private void detonate(Stage next, String which) {
        if (!breakCrystal()) {
            if (stageTicks > CRYSTAL_WAIT) abort("Kristall " + which + " kam nicht.");
            return;
        }

        acted();

        if (next == Stage.IDLE) {
            if (chatInfo.get()) info("Fertig.");
            finish();
            return;
        }

        enter(next);
    }

    /**
     * Der Schlag in der Luft - mit irgendwas, es soll nur ein Damage Hit sein.
     *
     * <p>Auf die Ladung wird nicht gewartet, wohl aber auf das Ende des ersten Damage Ticks:
     * darin waere der Schlag schwaecher als der Kristall und wuerde verworfen. Ist er ausser
     * Reichweite, wird ebenfalls gewartet - man kann ihm entgegenlaufen.
     */
    private void hitTwo() {
        if (!valid(target) || stageTicks > timeout.get()) {
            abort("Ausser Reichweite - fuer den zweiten Schlag naeher ran.");
            return;
        }

        if (!mc.player.canInteractWithEntity(target, 0.0)) return;
        if (!windowOpen(target)) return;

        int slot = softReset.get() ? softSlot() : findSword().slot();
        if (slot == -1) {
            abort("Kein Schwert in der Hotbar.");
            return;
        }

        if (!hit(target, slot, softReset.get())) return;

        velocityAtHit = target.getVelocity();
        acted();
        enter(Stage.PLACE_TWO);
        if (chatInfo.get()) info("Schlag zwei.");
    }

    /**
     * Obsidian in die Richtung, in die er in diesem Moment fliegt.
     *
     * <p>Erst wenn der Rueckstoss des zweiten Schlags angekommen ist - an einer neuen
     * Geschwindigkeit zu erkennen. Vorher waere die Flugrichtung noch die der Explosion.
     */
    private void placeTwo() {
        if (!valid(target) || stageTicks > timeout.get()) {
            abort("Abgebrochen.");
            return;
        }

        // Ruestung schluckt einen Teil des Rueckstosses - schon eine kleine neue Fahrt zaehlt
        Vec3d change = target.getVelocity().subtract(velocityAtHit);
        boolean knocked = change.x * change.x + change.z * change.z > 0.0025;
        if (!knocked && stageTicks < KNOCK_WAIT) return;

        BlockPos spot = spotAhead(target);
        if (spot == null || !placeAt(spot)) {
            abort("In seiner Flugrichtung kein Platz in Reichweite.");
            return;
        }

        trapPos = spot;
        acted();
        enter(Stage.CRYSTAL_TWO);
    }

    /** Noch ein Kristall auf denselben Obsidian. Gesprengt wird er erst im naechsten Fenster. */
    private void crystalThree() {
        crystal(Stage.BREAK_THREE, "drei");
    }

    private void finish() {
        if (previousSlot != -1) InvUtils.swap(previousSlot, false);

        reset();
        pauseTicks = pause.get();
    }

    private void abort(String why) {
        if (chatInfo.get()) info(why);
        finish();
    }

    // ------------------------------------------------------------------ Schlagen

    /**
     * Zuschlagen - auf Wunsch mit einer Drehung zum Ziel davor. Der Waffenwechsel gehoert
     * in den Rueckruf, sonst liegt im Moment des Schlags womoeglich etwas anderes in der Hand.
     */
    private boolean hit(Entity victim, int slot, boolean soft) {
        // Letzte Sperre gegen einen Doppelschlag, egal auf welchem Weg er kaeme
        if (sinceStrike < MIN_GAP) return false;
        sinceStrike = 0;

        Runnable action = () -> {
            InvUtils.swap(slot, false);

            // Ein Schlag aus dem Sprint wirft einen Block weiter - fuer den weichen Schlag
            // wird der Sprint vorher beendet, genau wie beim W-Tappen von Hand
            if (soft && mc.player.isSprinting()) {
                mc.player.setSprinting(false);
                mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.STOP_SPRINTING));
            }

            mc.interactionManager.attackEntity(mc.player, victim);
            mc.player.swingHand(Hand.MAIN_HAND);
        };

        if (rotate.get()) Rotations.rotate(Rotations.getYaw(victim), Rotations.getPitch(victim, Target.Body), 100, action);
        else action.run();

        return true;
    }

    /**
     * Die Hand fuer den weichen Schlag.
     *
     * <p>Der Obsidian liegt gleich danach ohnehin in der Hand - ein Schlag damit macht einen
     * Punkt Schaden und hat keinen Knockback-Zauber. Genau das soll er: das Schadensfenster
     * neu oeffnen, mit einer Schwelle so niedrig wie moeglich, und ihn dabei kaum wegstossen.
     */
    private int softSlot() {
        FindItemResult obsidian = InvUtils.find(stack -> stack.isOf(Items.OBSIDIAN), 0, 8);
        if (obsidian.found()) return obsidian.slot();

        FindItemResult empty = InvUtils.find(ItemStack::isEmpty, 0, 8);
        if (empty.found()) return empty.slot();

        return findSword().slot();
    }

    private FindItemResult findSword() {
        if (kbSword.get()) {
            FindItemResult kb = InvUtils.find(
                stack -> isSword(stack) && Utils.getEnchantmentLevel(stack, Enchantments.KNOCKBACK) > 0, 0, 8);
            if (kb.found()) return kb;
        }

        return InvUtils.find(this::isSword, 0, 8);
    }

    private boolean isSword(ItemStack stack) {
        return !stack.isEmpty() && stack.isIn(ItemTags.SWORDS);
    }

    // ------------------------------------------------------------------ Wohin der Obsidian kommt

    /**
     * Der erste Obsidian: schraeg hinter ihm - von mir aus gesehen hinter ihm und einen Block
     * zur Seite.
     *
     * <p>Gerechnet wird von dort, wo er gerade ist - so, wie man es sieht. Erst die Seite, die
     * naeher an mir liegt, dann die andere; passt keine, eine Reihe weiter hinten. Mehr nicht -
     * einen Block direkt hinter oder neben ihn gibt es hier nicht. Dass er bis zum Zuenden
     * nicht durch das Kristallfeld fliegt, prueft {@link #usable} mit seiner Flugbahn.
     */
    private BlockPos spotDiagonalBehind(Entity victim) {
        BlockPos base = BlockPos.ofFloored(victim.getX(), victim.getY(), victim.getZ());

        // Hinter ihm heisst: in der Richtung, in die ihn der Schlag geworfen hat. Von meiner
        // Position aus neu gerechnet, kippte das, sobald ich ihn beim Hinterherlaufen einhole.
        Direction back = hitDirection != null ? hitDirection : awayFromMe(victim);
        Direction near = nearerSide(base, back);
        Direction far = near.getOpposite();

        for (BlockPos candidate : List.of(
            base.offset(back).offset(near),
            base.offset(back).offset(far),
            base.offset(back, 2).offset(near),
            base.offset(back, 2).offset(far))) {

            BlockPos spot = ground(candidate);
            if (usable(victim, spot)) return spot;
        }

        return null;
    }

    /** Alles, was eine Stelle braucht: Platz, Halt, Reichweite, und er fliegt nicht hindurch. */
    private boolean usable(Entity victim, BlockPos spot) {
        if (inFlightPath(victim, spot.up())) return false;
        // Wer ihm hinterherlaeuft, ist beim Kristall-Setzen schon ein Stueck naeher dran
        double closing = mc.player.getVelocity().horizontalLength() * (actionDelay.get() + 1);
        if (mc.player.getEntityPos().distanceTo(Vec3d.ofCenter(spot.up())) < selfDistance.get() + closing) return false;
        if (!carries(spot) && !(suitable(spot) && BlockUtils.getPlaceSide(spot) != null)) return false;

        return crystalInReach(spot);
    }

    /**
     * Die Stelle fuer den Obsidian: vor ihm in seiner Flugrichtung, so nah wie moeglich.
     *
     * <p>Das ist der Kern vom "Ping Pong": eine Explosion stoesst ihn von sich weg. Geht der
     * Kristall vor ihm in Flugrichtung hoch, bremst ihn das und wirft ihn zurueck - er bleibt
     * in Reichweite, und der naechste Kristall trifft wieder nah. Kaeme die Explosion von
     * hinten oder von der Seite, schoebe sie ihn nur noch weiter weg; im Test flog er so von
     * zwei auf neun Bloecke, und die Kristalle danach verpufften.
     *
     * <p>Bis zur Explosion vergehen noch zwei Handlungen - Kristall setzen, Kristall sprengen.
     * So weit wird seine Flugbahn vorausgerechnet. Bewertet wird jede Stelle vor ihm im
     * Umkreis von zwei Bloecken: Abstand der Explosion zu seiner Koerpermitte, dazu ein
     * Aufschlag fuer jeden Block neben der Flugbahn. Ausgeschlossen ist, was nicht in
     * Reichweite liegt, woran kein Block haengen kann und wodurch er bis dahin fliegt.
     *
     * <p>Fliegt er gerade hoch, liegt unter ihm Luft. Dann rutscht die Stelle bis auf den Boden:
     * ein Block muss an etwas haengen, frei in der Luft nimmt ihn der Server nicht an.
     */
    private BlockPos spotAhead(Entity victim) {
        BlockPos ahead = bestSpot(victim, true);

        // Fliegt er so weit, dass vor ihm nichts mehr erreichbar ist - ohne Ruestung ist das
        // die Regel -, tut es auch die naechste Stelle in jeder anderen Richtung. Der
        // Ping-Pong-Effekt fehlt dann, aber die Explosion trifft ihn noch.
        return ahead != null ? ahead : bestSpot(victim, false);
    }

    private BlockPos bestSpot(Entity victim, boolean onlyAhead) {
        // Die Richtung zaehlt von dort, wo er jetzt ist - so sieht man es auch. Nur fuer die
        // Wahl zwischen mehreren Stellen wird vorausgerechnet, wo er beim Zuenden ist.
        Vec3d at = simulate(victim, 2 * actionDelay.get() + 1);
        Vec3d body = at.add(0.0, victim.getHeight() / 2.0, 0.0);
        Direction dir = flightDirection(victim);
        BlockPos base = BlockPos.ofFloored(victim.getX(), victim.getY(), victim.getZ());

        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;

        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (dx == 0 && dz == 0) continue;

                // Nur vor ihm in Flugrichtung - von dort stoesst ihn die Explosion zurueck
                int ahead = dx * dir.getOffsetX() + dz * dir.getOffsetZ();
                if (onlyAhead && ahead < 1) continue;

                Direction across = dir.rotateYClockwise();
                int lateral = Math.abs(dx * across.getOffsetX() + dz * across.getOffsetZ());

                BlockPos spot = ground(base.add(dx, 0, dz));
                if (!usable(victim, spot)) continue;

                // Nah an ihm, und moeglichst genau auf seiner Flugbahn - dann wirft ihn die
                // Explosion gerade zurueck statt seitlich weg
                double score = Vec3d.ofBottomCenter(spot.up()).distanceTo(body) + 0.5 * lateral;
                if (score < bestScore) {
                    best = spot;
                    bestScore = score;
                }
            }
        }

        return best;
    }

    /**
     * Fliegt er durch das Feld, in das der Kristall soll?
     *
     * <p>Geprueft wird jeder Tick bis zur Explosion, mit seiner vollen Hitbox - und einem
     * Zehntelblock Rand, denn der Server ist dem Client immer ein Stueck voraus. Streift er
     * das Feld auch nur, nimmt der Server den Kristall nicht an.
     */
    private boolean inFlightPath(Entity victim, BlockPos field) {
        Box target = new Box(field).expand(0.1);

        for (int tick = 0; tick <= 2 * actionDelay.get() + 1; tick++) {
            Vec3d then = simulate(victim, tick);
            Box body = victim.getBoundingBox().offset(then.subtract(victim.getX(), victim.getY(), victim.getZ()));
            if (body.intersects(target)) return true;
        }

        return false;
    }

    /** Die Stelle so weit absenken, bis darunter etwas Festes ist - hoechstens vier Bloecke. */
    private BlockPos ground(BlockPos pos) {
        for (int i = 0; i < 4 && !solid(pos.down()) && !base(pos); i++) pos = pos.down();

        return pos;
    }

    /** Wohin er gerade fliegt; steht er still, die Richtung von mir weg. */
    private Direction flightDirection(Entity victim) {
        Vec3d velocity = victim.getVelocity();
        if (velocity.x * velocity.x + velocity.z * velocity.z < 0.01) return awayFromMe(victim);

        return Direction.getFacing(velocity.x, 0.0, velocity.z);
    }

    /**
     * Wo er in ein paar Ticks ist - Schritt fuer Schritt wie im Spiel.
     *
     * <p>Jeder Tick: erst bewegen, dann bremsen. In der Luft zieht die Schwerkraft 0,08 ab,
     * die Luft nimmt 2 % der Fallgeschwindigkeit und 9 % der Seitwaertsfahrt; am Boden reibt
     * er mit 0,546 pro Tick. Eine Wand haelt ihn auf, ein Block unter den Fuessen faengt ihn.
     */
    private Vec3d simulate(Entity victim, int ticks) {
        double x = victim.getX(), y = victim.getY(), z = victim.getZ();
        Vec3d velocity = victim.getVelocity();
        double vx = velocity.x, vy = velocity.y, vz = velocity.z;

        for (int tick = 0; tick < ticks; tick++) {
            boolean grounded = vy <= 0.0 && solid(BlockPos.ofFloored(x, y - 0.05, z));

            if (grounded) {
                vy = 0.0;
                if (vx * vx + vz * vz < 0.0005) break;
            }

            // Eine Wand auf Hueft-Hoehe haelt ihn auf
            if (solid(BlockPos.ofFloored(x + vx, y + 0.5, z + vz))) {
                vx = 0.0;
                vz = 0.0;
            }

            x += vx;
            z += vz;

            if (!grounded) {
                y += vy;

                // In einen Block hineingefallen: obendrauf setzen
                BlockPos feet = BlockPos.ofFloored(x, y, z);
                if (vy < 0.0 && solid(feet)) y = feet.getY() + 1;

                vy = (vy - 0.08) * 0.98;
            }

            double friction = grounded ? 0.546 : 0.91;
            vx *= friction;
            vz *= friction;
        }

        return new Vec3d(x, y, z);
    }

    /** Welche der beiden Seiten naeher an mir liegt - die ist sicherer in Reichweite. */
    private Direction nearerSide(BlockPos base, Direction dir) {
        Direction right = dir.rotateYClockwise();
        Direction left = dir.rotateYCounterclockwise();

        Vec3d eyes = mc.player.getEyePos();
        double toRight = eyes.squaredDistanceTo(Vec3d.ofCenter(base.offset(right)));
        double toLeft = eyes.squaredDistanceTo(Vec3d.ofCenter(base.offset(left)));

        return toRight <= toLeft ? right : left;
    }

    /** In welche Richtung der Gegner von mir aus gesehen liegt. */
    private Direction awayFromMe(Entity victim) {
        double dx = victim.getX() - mc.player.getX();
        double dz = victim.getZ() - mc.player.getZ();

        return Math.abs(dx) > Math.abs(dz)
            ? (dx > 0 ? Direction.EAST : Direction.WEST)
            : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
    }

    // ------------------------------------------------------------------ Bloecke

    /** Einmal Obsidian setzen. Steht dort schon einer, ist nichts zu tun. */
    private boolean placeAt(BlockPos pos) {
        if (base(pos)) return true;

        FindItemResult obsidian = InvUtils.findInHotbar(Items.OBSIDIAN);
        if (!obsidian.found()) {
            warnOnce("Kein Obsidian in der Hotbar.");
            return false;
        }

        // Ohne sichtbaren Armschwung: sichtbar schlaegt nur das Schwert. Das Paket fuer den
        // Schwung geht trotzdem raus, wie bei einem echten Klick.
        return BlockUtils.place(pos, obsidian, rotate.get(), 60, false, true);
    }

    /**
     * Liegt der Block in Reichweite?
     *
     * <p>Gemessen bis zur naechsten Stelle des Blocks, nicht bis zu seiner Mitte - so misst auch
     * das Spiel selbst, ob ein Klick einen Block noch erreicht.
     */
    private boolean inReach(BlockPos pos) {
        Vec3d eyes = mc.player.getEyePos();
        double x = Math.clamp(eyes.x, pos.getX(), pos.getX() + 1.0);
        double y = Math.clamp(eyes.y, pos.getY(), pos.getY() + 1.0);
        double z = Math.clamp(eyes.z, pos.getZ(), pos.getZ() + 1.0);

        return eyes.distanceTo(new Vec3d(x, y, z)) <= placeRange.get();
    }

    /**
     * Kann ich den Kristall auf diesem Block spaeter auch anschlagen?
     *
     * <p>Das ist die engere Grenze: einen Block setzen darf man auf 4,5 Bloecke, eine Entity
     * schlagen nur auf 3. Ein Kristall, der weiter weg steht, laesst sich setzen, aber nie
     * sprengen - genau das war auf echten Servern der haeufigste Abbruch. Gemessen wird bis
     * zu seiner Hitbox, und die ist gross: zwei Bloecke breit, zwei hoch.
     */
    private boolean crystalInReach(BlockPos pos) {
        BlockPos field = pos.up();
        Box crystal = new Box(field.getX() - 0.5, field.getY(), field.getZ() - 0.5,
            field.getX() + 1.5, field.getY() + 2.0, field.getZ() + 1.5);

        Vec3d eyes = mc.player.getEyePos();
        double x = Math.clamp(eyes.x, crystal.minX, crystal.maxX);
        double y = Math.clamp(eyes.y, crystal.minY, crystal.maxY);
        double z = Math.clamp(eyes.z, crystal.minZ, crystal.maxZ);

        return eyes.distanceTo(new Vec3d(x, y, z)) <= mc.player.getEntityInteractionRange();
    }

    /** Traegt hier schon ein Block, auf den ein Kristall passt? */
    private boolean carries(BlockPos pos) {
        if (!base(pos)) return false;
        if (!free(pos.up())) return false;
        if (!inReach(pos)) return false;

        return !onlyVisible.get() || BlockUtils.hasLineOfSight(pos.up());
    }

    /** Taugt die Stelle fuer einen neuen Obsidian, auf dem gleich ein Kristall stehen soll? */
    private boolean suitable(BlockPos pos) {
        if (!BlockUtils.canPlace(pos, true)) return false;
        if (!free(pos.up())) return false;
        if (!inReach(pos)) return false;

        return !onlyVisible.get() || BlockUtils.hasLineOfSight(pos);
    }

    /** Obsidian und Bedrock sind die einzigen Bloecke, auf denen ein Kristall steht. */
    private boolean base(BlockPos pos) {
        return mc.world.getBlockState(pos).isOf(Blocks.OBSIDIAN) || mc.world.getBlockState(pos).isOf(Blocks.BEDROCK);
    }

    /** Luft und kein Koerper - so will es der Kristall. */
    private boolean free(BlockPos pos) {
        return mc.world.isAir(pos) && mc.world.getOtherEntities(null, new Box(pos)).isEmpty();
    }

    private boolean solid(BlockPos pos) {
        return !mc.world.getBlockState(pos).getCollisionShape(mc.world, pos).isEmpty();
    }

    // ------------------------------------------------------------------ Kristall

    /** Kristall auf den gemerkten Obsidian - geklickt wird auf dessen Oberseite. */
    private boolean placeCrystal() {
        if (trapPos == null || !base(trapPos)) return refuse("kein Obsidian - der Server hat ihn nicht angenommen");

        BlockPos above = trapPos.up();
        if (!mc.world.isAir(above)) return refuse("Block ueber dem Obsidian");

        List<Entity> inside = mc.world.getOtherEntities(null, new Box(above));
        if (!inside.isEmpty()) return refuse(inside.get(0) == mc.player ? "du stehst im Feld" : "er steht im Feld");

        Vec3d top = Vec3d.ofCenter(trapPos).add(0.0, 0.5, 0.0);
        if (!inReach(trapPos)) return refuse("ausser Reichweite");
        if (mc.player.getEntityPos().distanceTo(Vec3d.ofCenter(above)) < selfDistance.get()) return refuse("zu nah an dir");
        if (onlyVisible.get() && !BlockUtils.hasLineOfSight(above)) return refuse("keine freie Sicht");

        FindItemResult crystal = InvUtils.findInHotbar(Items.END_CRYSTAL);
        if (!crystal.found()) {
            warnOnce("Keine Endkristalle in der Hotbar.");
            return refuse("keine Kristalle");
        }

        BlockHitResult bhr = new BlockHitResult(top, Direction.UP, trapPos, false);
        Hand hand = crystal.isOffhand() ? Hand.OFF_HAND : Hand.MAIN_HAND;
        int slot = crystal.slot();

        // Danach zurueck auf die Waffe - sonst bleibt man mit Kristallen in der Hand stehen
        Runnable action = () -> {
            if (hand == Hand.MAIN_HAND) InvUtils.swap(slot, true);
            BlockUtils.interact(bhr, hand, false);
            if (hand == Hand.MAIN_HAND) InvUtils.swapBack();
        };

        if (rotate.get()) Rotations.rotate(Rotations.getYaw(top), Rotations.getPitch(top), 50, action);
        else action.run();

        return true;
    }

    private boolean refuse(String why) {
        refusal = why;
        return false;
    }

    /** Den Kristall ueber dem gemerkten Obsidian anschlagen, falls er schon da ist. */
    private boolean breakCrystal() {
        if (trapPos == null) return false;

        for (Entity entity : mc.world.getOtherEntities(mc.player, new Box(trapPos.up()).expand(0.5))) {
            if (!(entity instanceof EndCrystalEntity) || entity.isRemoved()) continue;
            if (!mc.player.canInteractWithEntity(entity, 0.0)) continue;

            // Auch hier nur das Paket - sichtbar bleibt allein der Schwertschlag
            Runnable action = () -> {
                mc.interactionManager.attackEntity(mc.player, entity);
                mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(Hand.MAIN_HAND));
            };

            if (rotate.get()) Rotations.rotate(Rotations.getYaw(entity), Rotations.getPitch(entity, Target.Body), 90, action);
            else action.run();

            return true;
        }

        return false;
    }

    // ------------------------------------------------------------------ Ziel

    private Entity findTarget() {
        switch (start.get()) {
            case Hotkey -> {
                if (!armed) return null;
            }
            case Angriffstaste -> {
                if (!mc.options.attackKey.isPressed()) return null;
            }
            case Automatisch -> {
            }
        }

        return nearest();
    }

    /**
     * Der naechste gueltige Gegner innerhalb von {@code range}.
     *
     * <p>Mit einem Viertelblock Spielraum: wer zwei Bloecke vor einem steht, ist mal 1,98 und
     * mal 2,02 entfernt - an einer harten Grenze wuerde der Druck mal gehen und mal nicht.
     */
    private Entity nearest() {
        Entity best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Entity entity : mc.world.getEntities()) {
            if (!isTarget(entity)) continue;

            double distance = mc.player.distanceTo(entity);
            if (distance > range.get() + 0.25 || distance >= bestDistance) continue;

            best = entity;
            bestDistance = distance;
        }

        return best;
    }

    private boolean isTarget(Entity entity) {
        if (entity == mc.player || !(entity instanceof LivingEntity living) || !living.isAlive()) return false;

        return !onlyPlayers.get() || entity instanceof PlayerEntity;
    }

    /** Solange er lebt und nicht voellig davongeflogen ist, laeuft der Ablauf weiter. */
    private boolean valid(Entity entity) {
        return entity != null && !entity.isRemoved() && entity.isAlive() && mc.player.distanceTo(entity) <= 12.0;
    }

    /** Ist seine Unverwundbarkeit abgelaufen? {@code hurtTime} zaehlt nach einem Treffer von zehn auf null. */
    private boolean windowOpen(Entity victim) {
        return !(victim instanceof LivingEntity living) || living.hurtTime == 0;
    }

    private void warnOnce(String message) {
        if (!chatInfo.get() || warned) return;

        warned = true;
        warning(message);
    }

    @Override
    public String getInfoString() {
        return switch (stage) {
            case IDLE -> pauseTicks > 0 ? "Pause" : null;
            case PLACE_ONE -> "Obsidian 1";
            case CRYSTAL_ONE -> "Kristall 1";
            case BREAK_ONE -> "Sprengen 1";
            case HIT_TWO -> "Schlag 2";
            case PLACE_TWO -> "Obsidian 2";
            case CRYSTAL_TWO -> "Kristall 2";
            case BREAK_TWO -> "Sprengen 2";
            case CRYSTAL_THREE -> "Kristall 3";
            case BREAK_THREE -> "Sprengen 3";
        };
    }
}
