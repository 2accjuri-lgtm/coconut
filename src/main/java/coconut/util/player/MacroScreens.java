package coconut.util.player;

import coconut.gui.CoconutScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;

/**
 * Fuer Makros (Auto Miner, Farmer): welche Fenster halten sie nicht an, und worauf schaut der Spieler.
 *
 * <p>Chat, eigenes Inventar, Pausenmenue (geht beim Verlassen des Spielfensters auf) und die Coconut-GUI
 * sind "passiv" - der Spieler tippt oder schaut nur, das Makro laeuft weiter (Tasten werden ohnehin jeden
 * Tick selbst gesetzt). Server-Menues (Shop, Order, Kisten) und Lade-/Todesbildschirme halten es an.
 */
public final class MacroScreens {
    private MacroScreens() {}

    public static boolean passive(Screen s) {
        return s == null || s instanceof ChatScreen || s instanceof InventoryScreen || s instanceof GameMenuScreen || s instanceof CoconutScreen;
    }

    /** Ein passives Fenster schliessen - Shop, Order und /rtp brauchen ein freies Fenster. */
    public static void closePassive(MinecraftClient mc) {
        if (mc.currentScreen == null || !passive(mc.currentScreen)) return;
        if (mc.currentScreen instanceof InventoryScreen && mc.player != null) mc.player.closeHandledScreen();
        else mc.setScreen(null);
    }

    /**
     * Der Block, auf den der Spieler gerade schaut - selbst berechnet aus dem aktuellen Blick. Das
     * Vanilla-Fadenkreuz wird bei offenem Fenster nicht verlaesslich nachgefuehrt.
     */
    public static BlockHitResult look(MinecraftClient mc) {
        if (mc.player == null) return null;
        HitResult hit = mc.player.raycast(mc.player.getBlockInteractionRange(), 1.0f, false);
        return hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK ? b : null;
    }
}
