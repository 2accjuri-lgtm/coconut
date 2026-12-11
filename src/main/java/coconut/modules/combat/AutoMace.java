package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.entity.EntityUtils;
import coconut.util.entity.ShieldUtils;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.AxeItem;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.RaycastContext;

/**
 * Wechselt fuer den Schlag aus der Luft auf die Mace und danach zurueck.
 *
 * <p>Zwei Dinge muessen zusammenkommen, sonst ist der Schlag wertlos. Erstens die
 * Fallhoehe, an der der Schadensbonus der Mace haengt. Zweitens - und das wurde vorher
 * uebersehen - der Angriffs-Cooldown: Vanilla multipliziert <em>auch den Mace-Bonus</em>
 * mit dem Ladestand der Waffe. Wer zu frueh zuschlaegt, trifft fuer einen Bruchteil, und
 * die Wucht bleibt ganz aus.
 *
 * <p>Die Mace laedt langsam, rund 33 Ticks. Darum wird sie fruehzeitig in die Hand
 * genommen und gewartet, bis sie voll ist, statt im Fallen blind zu klicken.
 *
 * <p>Haelt das Ziel ein Schild hoch, kommen Axt und Mace im selben Tick (Stun Slam): der
 * Server arbeitet beide Schlaege nacheinander ab. Der Axthieb prallt am Schild ab und sperrt
 * es dabei sofort, die Mace direkt dahinter trifft durch. Frueher lag ein Tick dazwischen -
 * bei schnellem Fall stand man da schon am Boden, und die Mace hatte keine Wucht mehr.
 * Der Fallbonus der Mace haengt nicht am Ladebalken; dass der Axthieb ihn zuruecksetzt,
 * kostet nur den kleinen Grundschaden.
 *
 * <p>Solange das Modul den Ablauf fuehrt, wird der gewoehnliche Klick abgefangen (siehe
 * {@code MinecraftClientMixin}) - sonst schlaegt Vanilla dazwischen und setzt genau den
 * Cooldown zurueck, auf den gewartet wird. Darum beginnt der Ablauf schon im Anflug
 * (zehn Bloecke) und nicht erst auf Schlagweite: die letzten Bloecke sind genau
 * die Strecke, auf der ein Faustschlag alles zunichte macht.
 *
 * <p>Wann geschlagen wird: immer am Anfang des Ticks, von der Stelle aus, die der Server
 * kennt - wie ein gewoehnlicher Klick. Faellt man an ihm vorbei oder landet gleich, ist das
 * die letzte Gelegenheit: im Aufkomm-Tick selbst setzt das Bewegungspaket die Fallhoehe beim
 * Server auf null, bevor ein spaeterer Schlag ankaeme.
 *
 * <p>Ein Schlag beendet den Fall nicht. Solange man in der Luft ist, geht es danach weiter:
 * zurueck auf die Anflug-Waffe, Ladebalken fuellen, und wieder zuschlagen - wichtig, wenn
 * beide in der Luft sind. Ob der Schlag gesessen hat, sagt das Schadenspaket des Servers.
 * Hat er gesessen, hat der Server die eigene Fallhoehe auf null gesetzt, und der naechste
 * Smash kommt, sobald seitdem wieder {@code min-height} gefallen ist. Kam keine Bestaetigung,
 * ging er daneben - die Fallhoehe ist beim Server noch da, also sofort nochmal.
 *
 * <p>Ist er im Fallen im Blick und in Reichweite, wird immer geschlagen, sobald beim Server
 * ein Smash moeglich ist (mehr als 1,5 Bloecke) - die Mindesthoehe gilt nur fuer die fruehe
 * Uebernahme im Anflug. Neben ihm in der Luft wird dabei nicht auf den vollen Ladebalken
 * gewartet: naeher kommt man dort nicht mehr, man wuerde nur zusehen, wie er wegdriftet.
 *
 * <p>Mit {@code no-aim} aus wird weder gesucht noch gedreht: getroffen wird nur, wen du
 * wirklich ansiehst.
 *
 * <p>Mit {@code no-aim} an laeuft der Schlag genau so ab, nur dass das Modul fuer dich
 * hinschaut: jeden Tick geht mit dem Bewegungspaket ein Blick auf ihn raus - berechnet von
 * dort, wo du <em>nach</em> der Bewegung bist, auf die Stelle, an der <em>er</em> dann ist.
 * Geschlagen wird am Anfang des naechsten Ticks, sobald dieser beim Server bekannte Blick
 * seine Hitbox trifft - dieselbe Stelle, derselbe Zeitpunkt, dieselbe Pruefung wie von Hand.
 * Frueher wurde erst nach der Bewegung geschlagen, mit einem Blick von der alten Stelle aus;
 * im schnellen Fall ging der ueber ihn hinweg, und ein Anti-Cheat verwarf den Schlag.
 */
public class AutoMace extends Module {
    /**
     * Nach so vielen Ticks, in denen es nicht abwaerts geht, wird abgebrochen. Gezaehlt wird
     * nur das Steigen und Schweben - ein langer Fall bricht nicht mehr mittendrin ab. Vorher
     * lief die Uhr ab dem Absprung, und nach einem hohen Windkugel-Sprung gab es einen Tick
     * Aussetzer, in dem der gewoehnliche Klick den Ladebalken zuruecksetzte.
     */
    private static final int TIMEOUT = 40;

    /**
     * Ab dieser waagerechten Entfernung wird die Waffe fuer den Anflug gezogen. Weiter weg
     * ist noch nicht klar, ob man ueberhaupt bei ihm landet - wuerde dort schon gewechselt,
     * saehe das nach wahllosem Slotwechsel aus, wenn man danach doch vorbeifaellt.
     */
    private static final double ARM_DISTANCE = 4.0;

    /** Ab dieser Entfernung uebernimmt das Modul den Anflug und haelt gewoehnliche Klicks zurueck. */
    private static final double APPROACH_RANGE = 10.0;

    /** Wie voll der Ladebalken mindestens sein muss. */
    private static final double CHARGE_THRESHOLD = 0.95;

    /** Ticks bis zum Zurueckwechseln - zu frueh, und der Server sieht die falsche Waffe. */
    private static final int SWITCH_BACK_DELAY = 2;

    /** Ticks Pause nach dem Aufkommen. In der Luft gibt es keine Pause - dort wird nachgeschlagen. */
    private static final int COOLDOWN = 4;

    /** Ab dieser Fallhoehe beim Server zaehlt ein Schlag als Mace-Smash (Vanilla: mehr als 1,5). */
    private static final double SMASH_MIN = 1.5;

    /** Drehungs-Vorrang - wie beim Schildbrecher. */
    private static final int ROTATION_PRIORITY = 60;

    /** Ohne no-aim: so weit darf der Blick fuer den Anflug neben ihm liegen (Bloecke). */
    private static final double AIM_MARGIN = 0.5;

    /** Was waehrend des Anflugs in der Hand liegt. */
    private enum Approach {
        /** Schlagbereit bleiben - die Mace kommt erst fuer den Schlag. */
        Schwert,
        /** Die Mace von Anfang an ziehen. */
        Mace,
        /** Nichts anfassen. */
        Aktuelle
    }

    private enum State {
        /** Nichts zu tun. */
        IDLE,
        /** Mace liegt in der Hand, es fehlt noch Ladung oder Fallhoehe. */
        WINDING_UP,
        /** Geschlagen - gleich zurueck auf die alte Waffe. */
        DONE
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // --- Wichtig: wann und wie das Modul zuschlaegt

    private final Setting<Double> minHeight = sgGeneral.add(new DoubleSetting.Builder()
        .name("min-height")
        .description("Wie tief man insgesamt faellt - vom hoechsten Punkt bis zum Boden unter dem Ziel. Ab hier wird gemaced, sobald er in Reichweite ist, auch schraeg von der Seite - ein blosser Sprung reicht nicht. Ist ein Spieler im Fallen in Reichweite (auch neben dir in der Luft), wird immer geschlagen, sobald ein Smash moeglich ist (mehr als 1,5 Bloecke Fall) - auch nach einem Treffer im selben Fall nochmal; ging ein Schlag daneben, sofort.")
        .defaultValue(3.0)
        .min(0.0)
        .max(20.0)
        .sliderRange(1.0, 8.0)
        .build());

    private final Setting<Boolean> autoTrigger = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-trigger")
        .description("Von selbst zuschlagen, ohne Angriffstaste.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> noAim = sgGeneral.add(new BoolSetting.Builder()
        .name("no-aim")
        .description("An: das naechste Ziel nehmen und unsichtbar zu ihm schauen - geschlagen wird wie von Hand, sobald der Blick beim Server auf ihm liegt. Aus: nur treffen, wen du wirklich ansiehst - keine Zielsuche, keine Drehung.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> throughBlocks = sgGeneral.add(new BoolSetting.Builder()
        .name("through-blocks")
        .description("Aus: nur schlagen, wenn kein Block zwischen dir und ihm ist - wie von Hand. An: auch durch Waende und Bloecke.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> onlyPlayers = sgGeneral.add(new BoolSetting.Builder()
        .name("only-players")
        .description("Nur Spieler treffen, keine Mobs.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> breakShield = sgGeneral.add(new BoolSetting.Builder()
        .name("break-shield")
        .description("Haelt das Ziel ein Schild hoch, im Fallen erst mit der Axt aufsperren.")
        .defaultValue(true)
        .build());

    private final Setting<Approach> approachWeapon = sgGeneral.add(new EnumSetting.Builder<Approach>()
        .name("approach-weapon")
        .description("Was im Anflug in der Hand liegt. Haelt das Ziel ein Schild, kommt ohnehin die Axt dran.")
        .defaultValue(Approach.Schwert)
        .build());

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Reichweite der Zielsuche - hoechstens so weit, wie ein Spieler schlagen kann (3 Bloecke).")
        .visible(() -> autoTrigger.get() || noAim.get())
        .defaultValue(3.0)
        .min(1.0)
        .max(3.0)
        .sliderRange(1.0, 3.0)
        .build());

    private State state = State.IDLE;
    private Entity target;
    private int previousSlot = -1;
    private int waitTicks;
    private int stateTicks;
    private boolean wasAirborne;
    private boolean warnedAxe;

    /** Der Slot, den das Modul zuletzt selbst gewaehlt hat - nur den setzt es auch zurueck. */
    private int ownSlot = -1;

    /**
     * Was der Server zuletzt bekommen hat: Blick und Position aus den ausgehenden
     * Bewegungspaketen. Mit no-aim wird daran geprueft, ob ein Schlag jetzt sitzt - so wie
     * von Hand der eigene Blick zaehlt.
     */
    private float sentYaw;
    private float sentPitch;
    private Vec3d sentPos;

    /**
     * Fallhoehe beim Server. Trifft ein Smash, setzt der Server die eigene Fallhoehe auf null
     * ({@code MaceItem.postDamageEntity} -> {@code onLanding}), der Client zaehlt aber weiter.
     * Darum wird mitgeschrieben, bei welcher Client-Fallhoehe der letzte bestaetigte Smash war;
     * was danach gefallen ist, ist das, was der Server fuer den naechsten Schlag kennt.
     */
    private volatile double fallAtSmash;

    /** Client-Fallhoehe beim letzten Schlag, solange der Server ihn nicht bestaetigt hat; sonst -1. */
    private volatile double pendingFall = -1;

    /** Wen der letzte Schlag getroffen haben soll - dessen Schadenspaket bestaetigt ihn. */
    private volatile int struckId = -1;

    /** Schlaege in diesem Sprung - ab dem zweiten zaehlt die Fallhoehe seit dem letzten Treffer. */
    private int airStrikes;

    /** Ticks seit dem letzten Schlag. */
    private int sinceStrike;

    public AutoMace() {
        super(Categories.Combat, "auto-mace", "Schlaegt im Fallen mit der Mace zu.");
    }

    @Override
    public void onActivate() {
        reset();

        if (mc.player != null) {
            sentYaw = mc.player.getYaw();
            sentPitch = mc.player.getPitch();
            sentPos = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        }
        resetFall();
    }

    /**
     * Bestaetigt einen Schlag: der Server meldet Schaden am Ziel, verursacht von uns. Dann hat
     * er auch unsere Fallhoehe zurueckgesetzt. Kommt nichts, ging der Schlag daneben (Reichweite,
     * Anti-Cheat, Unverwundbarkeit) - die Fallhoehe ist beim Server noch da, und es wird sofort
     * nochmal versucht.
     */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (!(event.packet instanceof EntityDamageS2CPacket packet) || mc.player == null) return;
        if (pendingFall < 0 || packet.entityId() != struckId || packet.sourceCauseId() != mc.player.getId()) return;

        fallAtSmash = pendingFall;
        pendingFall = -1;
    }

    /** Blick und Position mitschreiben, die beim Server ankommen. */
    @EventHandler
    private void onSend(PacketEvent.Send event) {
        if (!(event.packet instanceof PlayerMoveC2SPacket packet) || mc.player == null) return;

        if (packet.changesLook()) {
            sentYaw = packet.getYaw(sentYaw);
            sentPitch = packet.getPitch(sentPitch);
        }
        if (packet.changesPosition()) {
            sentPos = new Vec3d(packet.getX(0), packet.getY(0), packet.getZ(0));
        }
    }

    @Override
    public void onDeactivate() {
        restoreSlot();

        reset();
    }

    private void reset() {
        state = State.IDLE;
        target = null;
        previousSlot = -1;
        waitTicks = 0;
        stateTicks = 0;
        wasAirborne = false;
        warnedAxe = false;
        ownSlot = -1;
    }

    /** Am Boden (oder im Wasser) faengt die Fallhoehe beim Server wieder bei null an. */
    private void resetFall() {
        fallAtSmash = 0;
        pendingFall = -1;
        struckId = -1;
        airStrikes = 0;
        sinceStrike = 0;
    }

    /** Was der Server als Fallhoehe kennt: alles seit dem letzten bestaetigten Smash. */
    private double serverFall() {
        double fall = Math.max(0.0, mc.player.fallDistance);
        return fall >= fallAtSmash ? fall - fallAtSmash : fall;
    }

    /** Im Wasser, an der Leiter oder im Flug gibt es keinen Fallbonus. */
    private boolean noFallBonus() {
        return mc.player.isTouchingWater() || mc.player.isClimbing() || mc.player.getAbilities().flying || mc.player.isGliding();
    }

    /** So lange darf die Bestaetigung eines Schlags brauchen - ein Hin und Zurueck plus Reserve. */
    private int confirmTicks() {
        return MathHelper.clamp(2 + EntityUtils.getPing(mc.player) / 50, 2, 10);
    }

    /** Fuehrt das Modul gerade einen Anflug? Dann halten sich andere Kampfmodule raus. */
    public boolean isBusy() {
        return isActive() && state != State.IDLE;
    }

    /**
     * Ob der gewoehnliche Klick zurueckgehalten werden soll. Sobald das Modul einen Ablauf
     * fuehrt, wuerde ein Vanilla-Schlag nur den Cooldown zuruecksetzen, auf den es wartet.
     */
    public boolean handlesAttack() {
        if (!isActive() || state == State.IDLE || mc.player == null) return false;

        // Am Boden wartet das Modul nur - dort darf gewoehnlich zugeschlagen werden
        return !mc.player.isOnGround();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.currentScreen != null) {
            // Auch mit offenem Menue zurueck auf die alte Waffe - sonst bleibt die Mace in der Hand
            if (state != State.IDLE) {
                restoreSlot();
                reset();
            }
            return;
        }

        // Aufgekommen: der Server faengt wieder bei null an. Hat der Client selbst zurueckgesetzt
        // (Wasser, Leiter), gilt das auch fuer die Rechnung seit dem letzten Smash.
        if (mc.player.isOnGround() || mc.player.fallDistance + 1e-6 < fallAtSmash) resetFall();
        sinceStrike++;

        if (waitTicks > 0) {
            waitTicks--;
            return;
        }

        stateTicks++;

        switch (state) {
            case DONE -> afterStrike();
            case WINDING_UP -> windUp();
            case IDLE -> begin();
        }
    }

    // ------------------------------------------------------------------ Die einzelnen Schritte

    /** Ziel suchen und entscheiden, ob zuerst das Schild dran ist. */
    private void begin() {
        Entity found = findTarget();
        if (found == null) return;

        if (mc.player.isOnGround()) return;

        // Ein Sprung bringt gut einen Block - das ist keine Mace-Hoehe. Erst ab hier wird
        // uebernommen; darunter bleibt der gewoehnliche Klick unangetastet. Ausnahme: man faellt
        // schon, ein Smash ist beim Server moeglich und er ist in Reichweite - etwa neben ihm in
        // der Luft. Dann fehlt nur die "Resthoehe bis zu seinem Boden", und die zaehlt dort nicht.
        boolean closeInAir = falling() && serverFall() > SMASH_MIN && inReach(found, false);
        if (!closeInAir && fallHeight(found) < minHeight.get()) return;

        target = found;
        previousSlot = mc.player.getInventory().getSelectedSlot();
        enter(State.WINDING_UP);
        windUp();
    }

    /**
     * Legt die Waffe fuer den Anflug in die Hand.
     *
     * <p>Die Mace schon zu ziehen hat einen Vorteil - der Ladestand misst dann die richtige
     * Waffe - und einen Nachteil: man steht mit gezogener Mace da und kann bis zum Schlag
     * nichts Sinnvolles tun. Mit dem Schwert bleibt man schlagbereit; die Mace kommt erst
     * im Moment des Schlags, und der Ladestand ist derselbe, weil der Cooldown am Spieler
     * haengt und nicht an der Waffe.
     */
    private void holdApproachWeapon(FindItemResult mace) {
        // Weit weg wird noch nichts angefasst - siehe ARM_DISTANCE
        if (horizontalDistance(target) > ARM_DISTANCE) return;

        // Hat er das Schild oben - oder zieht es gerade hoch -, kommt man gleich mit der Axt an:
        // der Hieb geht dann ohne Wechsel raus, die Mace im selben Tick hinterher
        if (shieldUp()) {
            FindItemResult axe = InvUtils.findInHotbar(stack -> stack.getItem() instanceof AxeItem);
            if (axe.found()) {
                hold(axe.slot());
                return;
            }
        }

        switch (approachWeapon.get()) {
            case Mace -> hold(mace.slot());
            case Schwert -> {
                FindItemResult sword = InvUtils.findInHotbar(stack -> stack.isIn(ItemTags.SWORDS));
                if (sword.found()) hold(sword.slot());
            }
            case Aktuelle -> {
            }
        }
    }

    /** Einen Slot waehlen und merken, dass es das Modul war. */
    private void hold(int slot) {
        if (slot < 0 || slot > 8) return;

        InvUtils.swap(slot, false);
        ownSlot = slot;
    }

    /**
     * Waffe ziehen und zuschlagen - sofort, am Anfang des Ticks, wie ein gewoehnlicher Klick.
     *
     * <p>Vanilla schaut beim Angriff nur auf die Entfernung, Server mit Anti-Cheat aber
     * auch darauf, wohin man blickt. Darum wird hier nie gedreht: der Schlag geht nur raus,
     * wenn der Blick schon sitzt - von Hand oder, mit no-aim, ueber {@link #aimAhead}. Kein
     * zusaetzliches Blickpaket, kein Schlag erst nach der Bewegung.
     */
    private void strike(Entity victim, int... slots) {
        // Der Wechsel gehoert in denselben Tick wie der Schlag: jeder Itemwechsel setzt beim
        // naechsten Tick des Servers den Ladebalken zurueck. Liegt die Mace einen Tick zu frueh
        // in der Hand, trifft sie mit leerem Balken.
        // Mehrere Plaetze heisst: nacheinander im selben Tick zuschlagen (Axt, dann Mace).
        for (int slot : slots) {
            if (slot >= 0 && slot <= 8) {
                InvUtils.swap(slot, false);
                ownSlot = slot;
            }
            mc.interactionManager.attackEntity(mc.player, victim);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
    }

    /**
     * Ladestand der Waffe, die gerade in der Hand liegt.
     *
     * <p>Die Mace kommt erst im Tick des Schlags in die Hand. Der Server rechnet den Schlag
     * dann noch mit den Werten der vorigen Waffe - auch mit ihrem Ladebalken. Mit dem
     * Schwert im Anflug ist der nach gut zwoelf Ticks voll, nicht erst nach den 33 der Mace.
     * Darauf zu warten, hiesse den Schlag im kurzen Fall oft ganz zu verpassen.
     */
    private float maceCharge() {
        return mc.player.getAttackCooldownProgress(0.5F);
    }

    /**
     * Hebt das Ziel ein Schild in unsere Richtung - auch wenn es noch aufzieht?
     *
     * <p>Nur {@code isBlocking()} zu fragen war zu spaet: wer das Schild erst kurz vor dem
     * Treffer hochnimmt, blockt beim Server schon, waehrend der Client noch die
     * Aufzieh-Verzoegerung abzaehlt. Dann kam keine Axt, und die Mace prallte ab.
     */
    private boolean shieldUp() {
        return breakShield.get() && target instanceof LivingEntity living && ShieldUtils.raisingAtMe(living);
    }

    /**
     * Geht es gerade abwaerts?
     *
     * <p>"In der Luft" waere zu frueh: der halbe Sprung besteht aus Steigen, und dabei ist
     * man vom Ziel weg statt darauf zu. Gezaehlt wird also erst, was wirklich faellt.
     */
    private boolean falling() {
        return !mc.player.isOnGround() && mc.player.getVelocity().y < 0.0;
    }

    /**
     * Mace in der Hand, warten auf Ladung und Fallhoehe.
     *
     * <p>Der Fall ist kurz - gut zwoelf Ticks aus sieben Bloecken -, die Mace laedt rund
     * dreiunddreissig. Wer also kurz vorher zugeschlagen hat, schafft es in diesem Sprung
     * nicht mehr auf volle Ladung. Dann wird kurz vor dem Aufkommen trotzdem geschlagen.
     *
     * <p>Sobald der Boden wieder da ist, wird in jedem Fall abgebrochen. Sonst haelt das
     * Modul die Mace fest und schluckt weiter die Klicks, obwohl nichts mehr kommt.
     */
    private void windUp() {
        // Im Wasser, an der Leiter oder im Flug gibt es keinen Fallbonus - dann nicht die Klicks schlucken
        if (noFallBonus()) {
            finish();
            return;
        }

        // Faellt man neben dem angepeilten Ziel auf ein anderes, wird das genommen
        retarget();

        if (!valid(target) || stateTicks > TIMEOUT) {
            finish();
            return;
        }

        // Die Uhr zaehlt nur, solange es nicht abwaerts geht
        if (falling()) stateTicks = 0;

        FindItemResult mace = InvUtils.findInHotbar(Items.MACE);
        if (!mace.found()) {
            finish();
            return;
        }

        holdApproachWeapon(mace);

        if (!mc.player.isOnGround()) wasAirborne = true;

        if (mc.player.isOnGround()) {
            if (wasAirborne) finish();
            return;
        }

        // no-aim schaut schon im ganzen Anflug zu ihm (auch noch im Steigen) - sonst kaeme der
        // Blick erst an, wenn er schon in Reichweite ist, und der erste Tick dort waere verschenkt
        if (noAim.get()) aimAhead(target);

        // Die Mindesthoehe hat der Anfang schon geprueft - sie gilt fuer den Fall, nicht fuer
        // den Schlag. Beim Schlag selbst kann man gar nicht mehr so hoch sein: die Reichweite
        // von drei Bloecken reicht von den Augen nur gut drei Bloecke ueber seinen Boden.
        // Also: sobald man faellt und er in Reichweite ist.
        if (!falling()) return;

        // Wer von oben angeflogen kommt, ist erst kurz vorher nah genug. Frueher zu klicken
        // sieht nach einem Schlag aus, wird vom Server aber wegen der Entfernung verworfen -
        // und der Cooldown ist trotzdem weg.
        // Nach der Bewegung noch in der Luft und in Reichweite? Sonst ist jetzt die letzte
        // Gelegenheit - vorbeigeflogen oder gleich am Boden.
        boolean reachNext = inReach(target, true) && !landsThisTick();

        // Geschlagen wird nur, wenn der Blick schon sitzt - von Hand der eigene, mit no-aim der,
        // den das Modul im letzten Bewegungspaket vorausgeschickt hat. Beides am Tickanfang, von
        // der Stelle aus, die der Server kennt.
        if (noAim.get() ? !serverLooksAt(target) : !lookingAt(target)) return;

        boolean lastChance = !reachNext;

        // Schon einmal in diesem Sprung geschlagen: nachschlagen, sobald wieder genug Fall da ist
        if (airStrikes > 0 && !readyForNextStrike(lastChance || aboutToLand())) return;

        // Schild oben oder im Aufziehen: Axt und Mace im selben Tick. Ob das Schild beim Server
        // schon blockt, ist dann egal - blockt es, sperrt die Axt es und die Mace trifft durch;
        // blockt es noch nicht, treffen eben beide. Gewartet wird nicht: der Mace-Schlag hinter
        // der Axt hat ohnehin keinen Ladebalken, und jeder Tick mehr bringt den Boden naeher.
        if (shieldUp()) {
            FindItemResult axe = InvUtils.findInHotbar(stack -> stack.getItem() instanceof AxeItem);
            if (axe.found()) {
                strike(target, axe.slot(), mace.slot());
                struck();
                return;
            }

            if (!warnedAxe) {
                warnedAxe = true;
                warning("Ziel blockt, aber keine Axt in der Hotbar.");
            }
        }

        // Reicht die Fallzeit nicht zum Laden, kurz vor dem Aufkommen (oder bevor man an ihm
        // vorbei ist) trotzdem schlagen - weniger Schaden, aber ein Treffer
        // Neben ihm (nicht mehr ueber ihm) kommt man nicht naeher - Warten auf den vollen Balken
        // heisst dort nur, dass er aus der Reichweite driftet. Also gleich schlagen.
        boolean charged = maceCharge() >= CHARGE_THRESHOLD;
        boolean besideWithSmash = beside(target) && serverFall() > SMASH_MIN;
        if (!charged && !lastChance && !aboutToLand() && !besideWithSmash) return;

        strike(target, mace.slot());
        struck();
    }

    /** Geschlagen: merken, fuer die Bestaetigung vormerken, gleich zurueck auf die alte Waffe. */
    private void struck() {
        airStrikes++;
        sinceStrike = 0;
        pendingFall = Math.max(0.0, mc.player.fallDistance);
        struckId = target.getId();

        enter(State.DONE);
        waitTicks = SWITCH_BACK_DELAY;
    }

    /**
     * Darf nach einem Schlag in diesem Sprung nochmal geschlagen werden? Gefragt wird erst,
     * wenn er schon im Blick und in Reichweite ist.
     *
     * <p>Hat der Server den letzten Treffer bestaetigt, ist seine Fallhoehe weg - dann, sobald
     * seitdem wieder ein Smash moeglich ist (mehr als 1,5 Bloecke). Frueher musste erst wieder
     * die ganze Mindesthoehe fallen; neben ihm in der Luft kam so kein Schlag, und die Klicks
     * waren trotzdem gesperrt. Kam keine Bestaetigung, ging der Schlag daneben und die
     * Fallhoehe ist noch da: dann sofort nochmal. Solange die Antwort noch unterwegs sein kann,
     * wird gewartet - ausser man kommt gleich auf, dann schadet ein zweiter Versuch nicht.
     */
    private boolean readyForNextStrike(boolean ending) {
        if (pendingFall >= 0 && sinceStrike < confirmTicks()) return ending;

        return serverFall() > SMASH_MIN;
    }

    /**
     * Ist man neben ihm statt ueber ihm - die Fuesse nach der Bewegung hoechstens einen halben
     * Block ueber seinem Kopf? Dann bringt weiteres Fallen einen nicht naeher heran.
     */
    private boolean beside(Entity victim) {
        return mc.player.getY() + mc.player.getVelocity().y <= victim.getBoundingBox().maxY + 0.5;
    }

    /**
     * Nach dem Schlag: noch in der Luft, geht es gleich weiter - zurueck auf die Waffe fuer den
     * Anflug, Ladebalken fuellen, und beim naechsten Stueck Fall wieder zuschlagen. Erst am
     * Boden ist der Ablauf vorbei. Frueher gab es nach jedem Schlag eine halbe Sekunde Pause,
     * und waren beide noch in der Luft, kam kein zweiter Versuch mehr.
     */
    private void afterStrike() {
        if (!valid(target)) target = findTarget();
        if (mc.player.isOnGround() || noFallBonus() || target == null) {
            finish();
            return;
        }

        if (restoreSlot()) ownSlot = previousSlot;
        enter(State.WINDING_UP);
    }

    /**
     * Noch wenige Ticks bis zum Aufkommen - danach gibt es keinen Fallbonus mehr.
     *
     * <p>Geprueft werden drei Ticks voraus und dabei nicht nur die Mitte, sondern die vier
     * Ecken der Hitbox: wer schraeg faellt, setzt zuerst mit einer Kante auf.
     */
    private boolean aboutToLand() {
        double fallSpeed = -mc.player.getVelocity().y;
        if (fallSpeed <= 0.0) return false;

        double minX = mc.player.getBoundingBox().minX;
        double maxX = mc.player.getBoundingBox().maxX;
        double minZ = mc.player.getBoundingBox().minZ;
        double maxZ = mc.player.getBoundingBox().maxZ;

        for (int i = 1; i <= 3; i++) {
            double y = mc.player.getY() - fallSpeed * i;

            for (double x : new double[] {minX, maxX}) {
                for (double z : new double[] {minZ, maxZ}) {
                    BlockPos below = BlockPos.ofFloored(x, y, z);
                    if (!mc.world.getBlockState(below).getCollisionShape(mc.world, below).isEmpty()) return true;
                }
            }
        }

        return false;
    }

    /** Zurueck auf die alte Waffe und Pause. */
    private void finish() {
        restoreSlot();

        int pause = state == State.DONE ? COOLDOWN : 0;
        reset();
        waitTicks = pause;
    }

    /**
     * Zurueck auf die Waffe von vorher - aber nur, wenn noch der Slot gewaehlt ist, den das
     * Modul selbst gesetzt hat. Hat man zwischendurch selbst umgeschaltet, bleibt das so.
     */
    private boolean restoreSlot() {
        if (previousSlot == -1 || ownSlot == -1) return false;
        if (mc.player != null && mc.player.getInventory().getSelectedSlot() != ownSlot) return false;

        InvUtils.swap(previousSlot, false);
        return true;
    }

    // ------------------------------------------------------------------ Messen

    /**
     * Reicht es fuer einen Schlag - gemessen nach der Bewegung dieses Ticks?
     *
     * <p>Der Schlag geht mit dem Bewegungspaket raus, und der Server prueft die Reichweite
     * an der Stelle, an der man dann ist. Im schnellen Fall sind das zwei, drei Bloecke
     * weiter unten als beim Tickanfang. Wer mit der alten Stelle rechnet, springt ueber das
     * kurze Fenster, in dem man ihn erreicht, einfach hinweg - erst recht, wenn er selbst
     * gerade in der Luft ist. Also werden beide Bewegungen vorausgerechnet.
     */
    private boolean inReach(Entity victim, boolean afterMove) {
        Vec3d eyes = mc.player.getEyePos();
        Box box = victim.getBoundingBox();
        if (afterMove) {
            eyes = eyes.add(mc.player.getVelocity());
            box = box.offset(motion(victim));
        }

        double x = Math.clamp(eyes.x, box.minX, box.maxX);
        double y = Math.clamp(eyes.y, box.minY, box.maxY);
        double z = Math.clamp(eyes.z, box.minZ, box.maxZ);

        return eyes.squaredDistanceTo(x, y, z) <= Math.pow(mc.player.getEntityInteractionRange(), 2);
    }

    /**
     * Mit no-aim: den Blick fuer das Bewegungspaket dieses Ticks auf ihn legen. Gerechnet
     * wird von dort, wo deine Augen <em>nach</em> der Bewegung sind, auf die Mitte seiner
     * Hitbox, wie sie <em>nach</em> seiner Bewegung liegt - denn genau von dort prueft der
     * Server im naechsten Tick den Schlag. Vom Tickanfang aus gerechnet ging der Blick im
     * schnellen Fall (zwei, drei Bloecke pro Tick) ueber ihn hinweg.
     */
    private void aimAhead(Entity victim) {
        Vec3d eyes = mc.player.getEyePos().add(mc.player.getVelocity());

        Vec3d body = victim.getBoundingBox().offset(motion(victim)).getCenter();

        Vec3d diff = body.subtract(eyes);
        double horizontal = Math.sqrt(diff.x * diff.x + diff.z * diff.z);
        float yaw = (float) Math.toDegrees(Math.atan2(diff.z, diff.x)) - 90.0F;
        float pitch = (float) -Math.toDegrees(Math.atan2(diff.y, horizontal));

        // Relativ zur aktuellen Drehung, damit der Gierwinkel nicht um 360 Grad springt
        yaw = mc.player.getYaw() + MathHelper.wrapDegrees(yaw - mc.player.getYaw());

        Rotations.rotate(yaw, MathHelper.clamp(pitch, -90.0F, 90.0F), ROTATION_PRIORITY);
    }

    /**
     * Wie weit er sich im letzten Tick bewegt hat. Andere Spieler haben bei uns keine
     * brauchbare Geschwindigkeit - dort steht oft noch der Rueckstoss vom letzten Treffer, der
     * laengst vorbei ist. Wer ihn schon einmal getroffen hatte und mit ihm in der Luft war,
     * rechnete seine Hitbox damit meterweit daneben.
     */
    private static Vec3d motion(Entity victim) {
        return new Vec3d(victim.getX() - victim.lastX, victim.getY() - victim.lastY, victim.getZ() - victim.lastZ);
    }

    /**
     * Mit no-aim das, was von Hand {@link #lookingAt} ist: trifft der Blick, den der Server
     * zuletzt bekommen hat, von der Stelle, die er kennt, seine Hitbox in Schlagreichweite?
     */
    private boolean serverLooksAt(Entity victim) {
        Vec3d pos = sentPos != null ? sentPos : new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        Vec3d eyes = pos.add(0.0, mc.player.getEyeHeight(mc.player.getPose()), 0.0);
        Vec3d end = eyes.add(mc.player.getRotationVector(sentPitch, sentYaw).multiply(mc.player.getEntityInteractionRange()));
        Box box = victim.getBoundingBox().expand(victim.getTargetingMargin());

        if (box.contains(eyes)) return true;
        Vec3d hit = box.raycast(eyes, end).orElse(null);
        return hit != null && !wallBetween(eyes, hit);
    }

    /**
     * Liegt ein Block zwischen {@code eyes} und {@code point}? Immer {@code false} mit {@code through-blocks}. Gerechnet
     * wie das Fadenkreuz von Vanilla (Umriss der Bloecke): was davor liegt, faengt den Schlag ab.
     */
    private boolean wallBetween(Vec3d eyes, Vec3d point) {
        if (throughBlocks.get()) return false;
        BlockHitResult hit = mc.world.raycast(new RaycastContext(eyes, point, RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE, mc.player));
        return hit.getType() == HitResult.Type.BLOCK && eyes.squaredDistanceTo(hit.getPos()) < eyes.squaredDistanceTo(point) - 1.0E-4;
    }

    /** Ist er von hier aus zu sehen (Kopf, Mitte oder Fuesse ohne Block dazwischen)? */
    private boolean visible(Entity victim) {
        if (throughBlocks.get()) return true;
        Vec3d eyes = mc.player.getEyePos();
        Box box = victim.getBoundingBox();
        Vec3d center = box.getCenter();
        for (Vec3d p : new Vec3d[] {center, new Vec3d(center.x, box.maxY - 0.1, center.z), new Vec3d(center.x, box.minY + 0.1, center.z)}) {
            if (!wallBetween(eyes, p)) return true;
        }
        return false;
    }

    /** Setzt man mit der Bewegung dieses Ticks auf? Dann zaehlt beim Server keine Fallhoehe mehr. */
    private boolean landsThisTick() {
        double dy = mc.player.getVelocity().y;
        return dy < 0.0 && !mc.world.isSpaceEmpty(mc.player, mc.player.getBoundingBox().offset(0.0, dy, 0.0));
    }

    /** Liegt er wirklich im Fadenkreuz, in Schlagreichweite? */
    private boolean lookingAt(Entity victim) {
        Vec3d hit = rayHits(victim, mc.player.getEntityInteractionRange(), victim.getTargetingMargin());
        return hit != null && !wallBetween(mc.player.getEyePos(), hit);
    }

    /** Wo der Blick seine (um {@code margin} vergroesserte) Hitbox trifft, oder {@code null}. */
    private Vec3d rayHits(Entity victim, double distance, double margin) {
        Vec3d eyes = mc.player.getEyePos();
        Vec3d end = eyes.add(mc.player.getRotationVec(1.0F).multiply(distance));
        Box box = victim.getBoundingBox().expand(margin);

        if (box.contains(eyes)) return eyes;
        return box.raycast(eyes, end).orElse(null);
    }

    /**
     * Wie tief der ganze Fall wird: was schon gefallen ist, plus was bis zu seinem Boden
     * noch fehlt.
     *
     * <p>Vorher zaehlte nur die Hoehe ueber ihm. Wer genau von oben kommt, ist dort noch
     * hoch, wenn er in Reichweite kommt. Wer schraeg anfliegt, ist bis dahin schon tief
     * unten - obwohl er weit gefallen ist. Dann uebernahm das Modul nie, und der Klick ging
     * als gewoehnlicher Schlag raus. Beim Server zaehlt fuer die Mace ohnehin die Fallstrecke.
     */
    private double fallHeight(Entity victim) {
        // Die Fallhoehe beim Server (nach einem Smash zaehlt nur, was seitdem gefallen ist).
        // Liegt er hoeher als man selbst - beide in der Luft -, kommt nichts dazu, zieht aber
        // auch nichts ab: frueher machte die negative Hoehe den ganzen Fall zunichte, und das
        // Modul uebernahm gar nicht.
        return serverFall() + Math.max(0.0, heightAbove(victim));
    }

    /**
     * Wie hoch man ueber ihm ist - gemessen bis zum Boden unter ihm, nach der Bewegung dieses
     * Ticks. Bei einer Einstellung von 2 heisst das: zwei Bloecke zwischen meinen Fuessen und
     * dem Boden, auf dem er steht, auch wenn er gerade hochspringt.
     */
    private double heightAbove(Entity victim) {
        return mc.player.getY() + mc.player.getVelocity().y - groundBelow(victim);
    }

    private double groundBelow(Entity victim) {
        if (victim.isOnGround()) return victim.getY();

        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int i = 0; i <= 8; i++) {
            pos.set(victim.getX(), victim.getY() - i, victim.getZ());
            VoxelShape shape = mc.world.getBlockState(pos).getCollisionShape(mc.world, pos);
            if (!shape.isEmpty()) return pos.getY() + shape.getMax(Direction.Axis.Y);
        }

        return victim.getY();
    }

    private double horizontalDistance(Entity victim) {
        double dx = victim.getX() - mc.player.getX();
        double dz = victim.getZ() - mc.player.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private void enter(State next) {
        state = next;
        stateTicks = 0;
    }

    // ------------------------------------------------------------------ Ziele

    /**
     * Wechselt auf ein anderes Ziel, wenn das angepeilte nicht (mehr) in Reichweite ist, ein
     * anderes aber schon. Vorher blieb das Modul am ersten Ziel haengen - wer zwischen zwei
     * Gegnern landete, schlug gar nicht.
     */
    private void retarget() {
        if (!noAim.get()) {
            // Ohne no-aim zaehlt nur, wen du ansiehst
            if (valid(target) && lookingAt(target)) return;
            for (Entity entity : mc.world.getEntities()) {
                if (isTarget(entity) && lookingAt(entity)) {
                    target = entity;
                    return;
                }
            }
            return;
        }

        if (valid(target) && (inReach(target, true) || inReach(target, false))) return;

        Entity best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity entity : mc.world.getEntities()) {
            if (!isTarget(entity) || !inReach(entity, true) && !inReach(entity, false)) continue;

            double distance = mc.player.distanceTo(entity);
            if (distance >= bestDistance) continue;

            best = entity;
            bestDistance = distance;
        }

        if (best != null) target = best;
    }

    /**
     * Wen es treffen soll.
     *
     * <p>Ohne {@code auto-trigger} muss die Angriffstaste gedrueckt sein - was dann
     * genommen wird, entscheidet {@code no-aim}: entweder das, was unter dem Fadenkreuz
     * liegt, oder schlicht das naechste Ziel in Reichweite. Letzteres hilft im Fallen,
     * wo der Blick selten sauber sitzt.
     */
    private Entity findTarget() {
        if (!autoTrigger.get() && !mc.options.attackKey.isPressed()) return null;

        return noAim.get() ? nearest() : aimed();
    }

    /**
     * Ohne no-aim: wen du im Anflug ansiehst. Weiter als die Schlagweite, sonst kaeme die
     * Uebernahme zu spaet (siehe {@link #nearest()}); geschlagen wird trotzdem nur, wenn er
     * wirklich im Fadenkreuz liegt.
     */
    private Entity aimed() {
        Entity best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Entity entity : mc.world.getEntities()) {
            if (!isTarget(entity)) continue;

            Vec3d hit = rayHits(entity, APPROACH_RANGE, AIM_MARGIN);
            if (hit == null || wallBetween(mc.player.getEyePos(), hit)) continue;

            double distance = mc.player.getEyePos().squaredDistanceTo(hit);
            if (distance >= bestDistance) continue;

            best = entity;
            bestDistance = distance;
        }

        return best;
    }

    /**
     * Das naechste gueltige Ziel im Anflug.
     *
     * <p>Gesucht wird weiter, als geschlagen werden darf - und das aus einem handfesten
     * Grund: Wer von oben kommt, ist rechnerisch noch weit weg, waehrend Vanilla laengst
     * treffen wuerde. Uebernimmt das Modul erst spaet, geht vorher ein gewoehnlicher
     * Faustschlag raus, und der setzt denselben Cooldown zurueck, auf den die Mace wartet.
     * Ob wirklich geschlagen werden darf, entscheidet ohnehin erst die Vanilla-Pruefung
     * unmittelbar vor dem Schlag.
     */
    private Entity nearest() {
        Entity best = null;
        double bestDistance = Double.MAX_VALUE;
        double max = Math.max(range.get(), APPROACH_RANGE);

        for (Entity entity : mc.world.getEntities()) {
            if (!isTarget(entity)) continue;

            double distance = mc.player.distanceTo(entity);
            if (distance > max || distance >= bestDistance || !visible(entity)) continue;

            best = entity;
            bestDistance = distance;
        }

        return best;
    }

    private boolean isTarget(Entity entity) {
        if (entity == mc.player || !(entity instanceof LivingEntity living) || !living.isAlive()) return false;

        return !onlyPlayers.get() || entity instanceof PlayerEntity;
    }

    /**
     * Ob das Ziel noch taugt. Grosszuegig gemessen: waehrend des Falls ist es zwangslaeufig
     * noch weit weg, und der Anflug soll nicht abbrechen. Ob wirklich geschlagen werden
     * darf, entscheidet erst die Reichweite unmittelbar vor dem Schlag.
     */
    private boolean valid(Entity entity) {
        // Sterbende bleiben noch einen Moment sichtbar - auf die geht kein Fall mehr
        return entity instanceof LivingEntity living && living.isAlive() && !entity.isRemoved()
            && mc.player.distanceTo(entity) <= range.get() + 12.0;
    }

    @Override
    public String getInfoString() {
        return switch (state) {
            case WINDING_UP -> String.format(airStrikes > 0 ? "nachschlagen %.0f%%" : "laedt %.0f%%", mc.player == null ? 0 : maceCharge() * 100);
            case DONE -> "getroffen";
            case IDLE -> waitTicks > 0 ? "Pause" : null;
        };
    }
}
