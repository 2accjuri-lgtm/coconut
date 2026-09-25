package coconut.license;

import coconut.Coconut;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;

/**
 * Holt den Aktivierungsbildschirm nach vorn, sobald das Hauptmenue wirklich steht.
 *
 * <p>Warum nicht einfach beim Aufbau des Menues? Weil Minecraft beim ersten Start noch
 * eigene Fenster davorschiebt - das Aktivierungsfenster ginge darin unter. Ein Blick pro
 * Tick kostet nichts und trifft den richtigen Moment zuverlaessig.
 *
 * <p>Nur einmal pro Sitzung: wer das Fenster wegklickt, soll es nicht wieder vorgesetzt
 * bekommen. Der Knopf im Menue bleibt ja.
 */
public final class LicenseGate {
    private static boolean shown;

    private LicenseGate() {}

    public static void tick() {
        if (shown || LicenseManager.unlocked()) return;

        MinecraftClient mc = Coconut.mc;
        if (mc == null || !(mc.currentScreen instanceof TitleScreen menu)) return;

        shown = true;
        mc.setScreen(new LicenseScreen(menu, Coconut::startFeatures));
    }
}
