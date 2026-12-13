package coconut.util.misc;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.network.packet.c2s.play.ChatCommandSignedC2SPacket;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.network.packet.c2s.play.CommandExecutionC2SPacket;

/**
 * Meldet dem Server das eigene Inventar wieder als geschlossen, nachdem ein Modul darin geklickt hat.
 *
 * <p>Ein normaler Spieler klickt im Inventar nur bei offenem Inventar und schickt beim Schliessen
 * "Inventar zu". Module (Farmer, Auto Totem, Auto Eat ...) klicken ohne offenes Fenster und schicken
 * das nie. HugoSMP haelt das Inventar dann fuer offen und fuehrt Befehle mit Menue (/rtp, /order)
 * nicht mehr aus - bis zum naechsten Verbinden. Darum nach solchen Klicks einmal "Inventar zu", wie
 * es der Spieler beim Schliessen auch schicken wuerde: zu Beginn des naechsten Ticks, spaetestens
 * direkt vor dem naechsten Befehl. Nie, solange ein Server-Menue offen ist - das "zu" wuerde es schliessen.
 */
public final class InventoryCloseSync {
    private static boolean pending;
    private static boolean sending;

    private InventoryCloseSync() {}

    public static void init() {
        Coconut.EVENTS.subscribe(InventoryCloseSync.class);
    }

    @EventHandler
    private static void onSend(PacketEvent.Send event) {
        if (event.packet instanceof ClickSlotC2SPacket click) {
            if (click.syncId() == 0 && !playerInventoryOpen()) pending = true;
        } else if (event.packet instanceof CloseHandledScreenC2SPacket) {
            // Jedes "zu" schliesst beim Server alles, auch das Inventar
            pending = false;
        } else if (pending && !sending && (event.packet instanceof CommandExecutionC2SPacket
            || event.packet instanceof ChatCommandSignedC2SPacket)) {
            flush();
        }
    }

    @EventHandler
    private static void onTick(TickEvent.Pre event) {
        if (pending) flush();
    }

    private static void flush() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.getNetworkHandler() == null) {
            pending = false;
            return;
        }
        // Spieler hat sein Inventar selbst offen: das Spiel schickt das "zu" beim Schliessen
        if (playerInventoryOpen()) {
            pending = false;
            return;
        }
        // Ein Server-Menue ist offen: warten, bis es zu ist (sein "zu" erledigt das mit)
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) return;
        pending = false;
        sending = true;
        try {
            mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(0));
        } finally {
            sending = false;
        }
    }

    private static boolean playerInventoryOpen() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.currentScreen instanceof InventoryScreen || mc.currentScreen instanceof CreativeInventoryScreen;
    }
}
