package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.DoubleSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.entity.ShieldUtils;
import coconut.util.entity.Target;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.AxeItem;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * Sperrt erhobene Schilde mit der Axt auf und schlaegt danach mit der Waffe nach.
 *
 * <p>Ablauf pro Ziel: Axt ziehen und im selben Tick zuschlagen (das Schild ist gesperrt),
 * im naechsten Tick zurueck auf die vorherige Waffe, nachschlagen, kurze Pause. Nur Spieler,
 * und nur Schilde, die einen Schlag von uns wirklich abfangen wuerden.
 *
 * <p>Damit nichts ins Leere geht:
 * <ul>
 *   <li>Angefangen wird nur, wenn er in Schlagreichweite ist - gemessen wie beim Server,
 *       von den Augen bis zu seiner Hitbox. Vorher lag die Suche bei sechs Bloecken: die Axt
 *       kam, der Schlag wurde verworfen, und man stand mit der Axt da.</li>
 *   <li>Jeder Schlag geht mit einer Drehung zum Ziel raus ({@link Rotations}). Server mit
 *       Anti-Cheat verwerfen Schlaege auf Ziele, die man nicht ansieht.</li>
 *   <li>Zurueck auf die Waffe geht es immer, auch wenn der Nachschlag ausfaellt - aber nur,
 *       wenn noch die Axt gewaehlt ist. Hat man selbst umgeschaltet, bleibt das so.</li>
 *   <li>Im Fall fuehrt Auto Mace; der Schildbrecher haelt sich dann raus, statt ihm die Mace
 *       aus der Hand zu nehmen.</li>
 * </ul>
 */
public class ShieldBreaker extends Module {
    /** Ticks zwischen dem Waffenwechsel und dem Nachschlag. */
    private static final int KILL_DELAY = 1;

    /** Ticks Pause, bevor das naechste Schild drankommt. */
    private static final int CYCLE_COOLDOWN = 4;

    /** Drehungs-Vorrang - wie bei Auto Mace. */
    private static final int ROTATION_PRIORITY = 60;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Wie weit ein erhobenes Schild aufgesperrt wird - hoechstens so weit, wie ein Spieler schlagen kann (3 Bloecke).")
        .defaultValue(3.0)
        .range(1.0, 3.0)
        .sliderRange(1.0, 3.0)
        .build());

    private PlayerEntity target = null;
    private int originalSlot = -1;
    private int axeSlot = -1;
    private int tickCounter = 0;
    private State state = State.IDLE;
    private int cooldownTicks = 0;
    private boolean warnedAxe;

    public ShieldBreaker() {
        super(Categories.Combat, "shield-breaker", "Sperrt Schilde mit der Axt auf und schlaegt mit der Waffe nach.");
    }

    @Override
    public void onActivate() {
        resetState();
        cooldownTicks = 0;
        warnedAxe = false;
    }

    @Override
    public void onDeactivate() {
        restoreSlot();
        resetState();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        if (cooldownTicks > 0) {
            cooldownTicks--;
            return;
        }

        switch (state) {
            case IDLE -> start();
            case SWITCHING_BACK -> switchBack();
            case KILLING -> killHit();
        }
    }

    /**
     * Sucht das naechste Ziel in Schlagreichweite, dessen Schild meinen Schlag abfangen
     * wuerde - unabhaengig davon, wohin ich selbst schaue. Gedreht wird fuer den Schlag.
     */
    private PlayerEntity findShieldUser() {
        PlayerEntity best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Entity entity : mc.world.getEntities()) {
            if (entity == mc.player || !(entity instanceof PlayerEntity player) || !player.isAlive()) continue;
            if (!ShieldUtils.wouldBlockMe(player) || !inReach(player)) continue;

            double distance = mc.player.distanceTo(entity);
            if (distance >= bestDistance) continue;

            best = player;
            bestDistance = distance;
        }

        return best;
    }

    /** Axt ziehen und im selben Tick zuschlagen. */
    private void start() {
        if (mc.player.isUsingItem() || mc.currentScreen != null) return;

        // Im Fall fuehrt Auto Mace - dort kommen Axt und Mace in einem Zug
        AutoMace mace = Modules.get(AutoMace.class);
        if (mace != null && mace.isBusy()) return;

        PlayerEntity found = findShieldUser();
        if (found == null) return;

        FindItemResult axe = InvUtils.findInHotbar(stack -> stack.getItem() instanceof AxeItem);
        if (!axe.found()) {
            if (!warnedAxe) {
                warnedAxe = true;
                warning("Keine Axt in der Hotbar.");
            }
            return;
        }

        warnedAxe = false;
        target = found;
        originalSlot = mc.player.getInventory().getSelectedSlot();
        axeSlot = axe.slot();

        // Wechsel und Schlag im selben Tick: der Client schickt den Slotwechsel vor dem Schlag,
        // der Server schlaegt also schon mit der Axt
        hit(found, axeSlot);
        enter(State.SWITCHING_BACK);
    }

    private void switchBack() {
        restoreSlot();
        enter(State.KILLING);
    }

    private void killHit() {
        if (++tickCounter < KILL_DELAY) return;

        if (target != null && target.isAlive() && inReach(target) && mc.currentScreen == null && !mc.player.isUsingItem()) {
            hit(target, -1);
        }

        resetState();
        cooldownTicks = CYCLE_COOLDOWN;
    }

    /** Zum Ziel drehen und zuschlagen - auf Wunsch vorher in einen Slot wechseln. */
    private void hit(PlayerEntity victim, int slot) {
        Rotations.rotate(Rotations.getYaw(victim), Rotations.getPitch(victim, Target.Body), ROTATION_PRIORITY, () -> {
            if (slot >= 0 && slot <= 8) InvUtils.swap(slot, false);
            mc.interactionManager.attackEntity(mc.player, victim);
            mc.player.swingHand(Hand.MAIN_HAND);
        });
    }

    /**
     * Zurueck auf die Waffe von vorher - nur, wenn noch die Axt gewaehlt ist, die das Modul
     * selbst gezogen hat.
     */
    private void restoreSlot() {
        if (mc.player == null || originalSlot == -1 || axeSlot == -1 || originalSlot == axeSlot) return;
        if (mc.player.getInventory().getSelectedSlot() != axeSlot) return;

        InvUtils.swap(originalSlot, false);
    }

    /** Reicht es fuer einen Schlag? Wie beim Server: von den Augen bis zur Hitbox. */
    private boolean inReach(Entity victim) {
        Vec3d eyes = mc.player.getEyePos();
        Box box = victim.getBoundingBox();

        double x = Math.clamp(eyes.x, box.minX, box.maxX);
        double y = Math.clamp(eyes.y, box.minY, box.maxY);
        double z = Math.clamp(eyes.z, box.minZ, box.maxZ);

        double reach = Math.min(range.get(), mc.player.getEntityInteractionRange());
        return eyes.squaredDistanceTo(x, y, z) <= reach * reach;
    }

    private void enter(State next) {
        state = next;
        tickCounter = 0;
    }

    private void resetState() {
        target = null;
        originalSlot = -1;
        axeSlot = -1;
        tickCounter = 0;
        state = State.IDLE;
    }

    @Override
    public String getInfoString() {
        return switch (state) {
            case IDLE -> null;
            case SWITCHING_BACK -> "sperrt";
            case KILLING -> "schlaegt";
        };
    }

    private enum State {
        IDLE,
        SWITCHING_BACK,
        KILLING
    }
}
