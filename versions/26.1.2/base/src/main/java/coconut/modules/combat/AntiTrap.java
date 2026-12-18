package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;

/**
 * Anti Trap: Loren, mit denen man eingesperrt wird, verschwinden bei einem selbst.
 *
 * <p>Fallen aus Truhen-Loren (oder anderen Loren) halten einen fest und fangen Klicks und
 * Schlaege ab. Das Modul entfernt sie clientseitig in einem Umkreis um einen: neue schon beim
 * Eintreffen des Spawn-Pakets (sie entstehen gar nicht erst, auch nicht in Paket-Buendeln),
 * vorhandene beim Einschalten und danach regelmaessig. Auf Wunsch werden Loren, die in einem
 * stecken, stattdessen zerschlagen - das sieht dann auch der Server; die bleiben dafuer sichtbar.
 *
 * <p><b>Ruestungsstaender</b> werden nie entfernt (Server wie HugoSMP bauen daraus Hologramme und
 * Anzeigen), aber fuer das Fadenkreuz ignoriert: sie haben dort keine Hitbox, man zielt durch sie
 * hindurch. Steht man in einem, geht der Rechtsklick so ans Essen statt an ihn
 * ({@code ClientPlayerEntityMixin}). <b>Nie angefasst:</b> TNT-Loren (die muss man sehen) und die
 * Lore, in der man selbst sitzt.
 *
 * <p>Vorlagen: {@code AntiTrap} aus Glazed/Hydra (entfernt Ruestungsstaender und Truhen-Loren)
 * und aus dem Vie-Client (dazu Schlagen, wenn man drinsteckt).
 *
 * <p>Clientseitig entfernte Loren kommen nach dem Ausschalten erst wieder, wenn der Server sie
 * neu schickt - etwa nach kurzem Wegsein aus der Sichtweite.
 */
public class AntiTrap extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> armorStandsPassThrough = sgGeneral.add(new BoolSetting.Builder()
        .name("pass-through-armor-stands")
        .description("Ruestungsstaender haben fuer dein Fadenkreuz keine Hitbox: du zielst und klickst durch sie hindurch - stehst du in einem, kannst du trotzdem essen, schlagen und Bloecke setzen. Sichtbar bleiben sie.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> chestMinecarts = sgGeneral.add(new BoolSetting.Builder()
        .name("chest-minecarts")
        .description("Truhen-Loren entfernen - die uebliche Falle.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> otherMinecarts = sgGeneral.add(new BoolSetting.Builder()
        .name("other-minecarts")
        .description("Auch normale, Trichter-, Ofen-, Spawner- und Befehlsblock-Loren entfernen. TNT-Loren nie.")
        .defaultValue(true)
        .build());

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Nur Loren in diesem Umkreis um dich (Bloecke). Weiter weg bleibt alles, wie es ist.")
        .defaultValue(8.0)
        .range(2.0, 64.0)
        .sliderRange(2.0, 32.0)
        .build());

    private final Setting<Boolean> breakStuck = sgGeneral.add(new BoolSetting.Builder()
        .name("break-stuck")
        .description("Loren, die in dir stecken, zusaetzlich zerschlagen - dann sind sie auch beim Server weg.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> notify = sgGeneral.add(new BoolSetting.Builder()
        .name("notify")
        .description("Im Chat melden, wie viele Loren entfernt wurden.")
        .defaultValue(true)
        .build());

    /** Alle so viele Ticks den Umkreis durchsehen. */
    private static final int SWEEP_INTERVAL = 10;

    /** So nah muss eine neue Lore sein, damit sie mit break-stuck stehen bleibt und zerschlagen wird. */
    private static final double STUCK_DISTANCE = 1.5;

    /** Zwischen zwei Schlaegen auf Fallen-Loren. */
    private static final int BREAK_COOLDOWN = 4;

    private int sweepIn;
    private int breakIn;
    private int removedSinceNotice;

    /** Fuer das Fadenkreuz: sollen Ruestungsstaender gerade keine Hitbox haben? */
    public static boolean passThroughArmorStands() {
        AntiTrap module = Modules.get(AntiTrap.class);
        return module != null && module.isActive() && module.armorStandsPassThrough.get();
    }

    public AntiTrap() {
        super(Categories.Combat, "anti-trap", "Entfernt Loren-Fallen um dich herum; durch Ruestungsstaender zielst du hindurch.", "trap", "falle", "minecart");
    }

    @Override
    public void onActivate() {
        sweepIn = 0;
        breakIn = 0;
        removedSinceNotice = 0;
        if (mc.level != null && mc.player != null) sweep();
    }

    /** Neue Fallen-Loren gar nicht erst entstehen lassen. */
    @EventHandler
    private void onReceive(PacketEvent.Receive event) {
        if (!(event.packet instanceof ClientboundAddEntityPacket packet) || mc.player == null) return;
        if (!isTrapType(packet.getType())) return;
        double distance = mc.player.distanceToSqr(packet.getX(), packet.getY(), packet.getZ());
        if (distance > range.get() * range.get()) return;
        // Mit break-stuck bleiben Loren direkt an einem da - die werden zerschlagen, nicht versteckt
        if (breakStuck.get() && distance <= STUCK_DISTANCE * STUCK_DISTANCE) return;

        event.cancel();
        removedSinceNotice++;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;

        if (breakIn > 0) breakIn--;
        if (breakStuck.get() && breakIn == 0) breakStuck();

        if (--sweepIn <= 0) {
            sweepIn = SWEEP_INTERVAL;
            sweep();
        }

        if (removedSinceNotice > 0 && notify.get()) {
            info("%d Fallen-Lore%s entfernt.", removedSinceNotice, removedSinceNotice == 1 ? "" : "n");
        }
        removedSinceNotice = 0;
    }

    /** Vorhandene Fallen-Loren im Umkreis entfernen. */
    private void sweep() {
        double max = range.get() * range.get();
        List<Entity> remove = new ArrayList<>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!isTrap(entity) || mc.player.distanceToSqr(entity) > max) continue;
            if (breakStuck.get() && stuck(entity)) continue;   // die wird zerschlagen
            remove.add(entity);
        }
        for (Entity entity : remove) entity.discard();
        removedSinceNotice += remove.size();
    }

    /**
     * Steckt eine Lore in einem, wird sie zerschlagen - bevor der Sweep sie clientseitig
     * wegnimmt, also ueber die Liste der noch vorhandenen. Eine pro Durchgang.
     */
    private void breakStuck() {
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!isTrap(entity) || !stuck(entity)) continue;

            mc.gameMode.attack(mc.player, entity);
            mc.player.swing(InteractionHand.MAIN_HAND);
            breakIn = BREAK_COOLDOWN;
            return;
        }
    }

    /** Steckt die Lore in einem (oder klebt direkt dran)? */
    private boolean stuck(Entity entity) {
        return entity.getBoundingBox().intersects(mc.player.getBoundingBox().inflate(0.3));
    }

    /** Eine Fallen-Lore - nie die, in der man sitzt. */
    private boolean isTrap(Entity entity) {
        return entity instanceof AbstractMinecart && isTrapType(entity.getType()) && entity != mc.player.getVehicle();
    }

    /** Ruestungsstaender und TNT-Loren sind nie dabei. */
    private boolean isTrapType(EntityType<?> type) {
        if (type == EntityType.CHEST_MINECART) return chestMinecarts.get();
        return otherMinecarts.get() && (type == EntityType.MINECART || type == EntityType.HOPPER_MINECART
            || type == EntityType.FURNACE_MINECART || type == EntityType.SPAWNER_MINECART || type == EntityType.COMMAND_BLOCK_MINECART);
    }
}
