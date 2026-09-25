package coconut.modules.player;

import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.mixin.KeyBindingAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.EnumSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;

/**
 * Laufen und springen, waehrend ein Inventar oder eine Kiste offen ist.
 *
 * <p>Die Tasten werden direkt abgefragt: bei offenem Menue kommen Tastendruecke sonst nie
 * bei den Bewegungstasten an. Nur in Inventaren und Behaeltern - im Chat oder in einem
 * Suchfeld wuerde jedes W sonst einen Schritt machen. Das Kreativinventar bleibt aussen
 * vor, weil es ein Suchfeld hat.
 *
 * <p>Im Modus {@code Grim} werden Inventarklicks zurueckgehalten, solange man sich bewegt,
 * und erst hinter dem naechsten Bewegungspaket nachgereicht. Anti-Cheats wie Grim werfen
 * sonst Klicks weg, die "waehrend des Laufens" kommen. Solange etwas wartet, steht man.
 */
public class GuiWalk extends Module {
    public enum Mode { Vanilla, Grim }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Vanilla laeuft einfach. Grim reicht Inventarklicks verzoegert nach - fuer Server mit Anti-Cheat.")
        .defaultValue(Mode.Vanilla)
        .build());

    private final Queue<Packet<?>> queued = new ConcurrentLinkedQueue<>();
    private boolean flushing;
    private boolean holding;

    public GuiWalk() {
        super(Categories.Player, "gui-walk", "Laufen, waehrend ein Inventar offen ist.", "inv-move", "inventory-walk");
    }

    @Override
    public void onActivate() {
        queued.clear();
        holding = false;
    }

    @Override
    public void onDeactivate() {
        flush();
        holding = false;
        if (walkable()) release();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || !walkable()) return;

        if (holding) {
            release();
            return;
        }

        press(mc.options.forwardKey);
        press(mc.options.backKey);
        press(mc.options.leftKey);
        press(mc.options.rightKey);
        press(mc.options.jumpKey);
    }

    @EventHandler
    private void onSend(PacketEvent.Send event) {
        if (flushing || mode.get() != Mode.Grim) return;

        Packet<?> packet = event.packet;
        // Nur Klicks aus einem offenen Menue - was andere Module ohne Menue klicken (Inventory
        // Shield, Auto Totem), hat seine eigene Reihenfolge und darf nicht warten
        boolean fromMenu = mc.currentScreen instanceof HandledScreen<?>;
        if (fromMenu && (packet instanceof ClickSlotC2SPacket || packet instanceof CloseHandledScreenC2SPacket)) {
            queued.add(packet);
            event.cancel();
            holding = true;
            if (mc.player != null) mc.player.setSprinting(false);
            return;
        }

        // Ist ein Bewegungspaket durch, darf der Rueckstand hinterher
        if (holding && packet instanceof PlayerMoveC2SPacket) {
            flush();
            holding = false;
        }
    }

    private boolean walkable() {
        return mc.currentScreen instanceof HandledScreen<?> && !(mc.currentScreen instanceof CreativeInventoryScreen);
    }

    private void flush() {
        if (mc.getNetworkHandler() == null) {
            queued.clear();
            return;
        }

        flushing = true;
        try {
            Packet<?> packet;
            while ((packet = queued.poll()) != null) mc.getNetworkHandler().sendPacket(packet);
        } finally {
            flushing = false;
        }
    }

    private void press(KeyBinding bind) {
        InputUtil.Key key = ((KeyBindingAccessor) bind).coconut$getKey();
        bind.setPressed(key.getCategory() == InputUtil.Type.KEYSYM && InputUtil.isKeyPressed(mc.getWindow(), key.getCode()));
    }

    private void release() {
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
    }
}
