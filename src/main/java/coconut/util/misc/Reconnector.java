package coconut.util.misc;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.Text;

/**
 * Verbindet neu mit demselben Server - fuer Bots, wenn der Server fuer dieses Konto keine Menues mehr oeffnet.
 *
 * <p>Trennt die Verbindung, wartet kurz und verbindet wieder. Klappt das Verbinden nicht, wird es alle 30 s
 * erneut versucht, bis man wieder in einer Welt ist. Module, die an bleiben, machen danach selbst weiter.
 */
public final class Reconnector {
    /** Nach dem Trennen so lange warten, bevor neu verbunden wird (der Server soll den Logout erst verarbeiten). */
    static final long CONNECT_DELAY_MS = 5_000;
    /** Klappt das Verbinden nicht, nach so langer Zeit nochmal. */
    static final long RETRY_MS = 30_000;
    /** Hoechstens so oft neu verbinden (sonst eine Schleife, wenn es nichts bringt). */
    static final long COOLDOWN_MS = 5 * 60_000;

    private static ServerInfo server;
    private static long connectAt;
    private static long lastReconnectAt = -COOLDOWN_MS;
    private static boolean subscribed;
    /** Schon einmal ein Verbinden gestartet - ist man danach in einer Welt, ist das Neuverbinden fertig. */
    private static boolean connecting;

    private Reconnector() {}

    /** Ob gerade neu verbunden wird (getrennt, aber noch nicht wieder drin). */
    public static boolean pending() {
        return server != null;
    }

    /** Ob ein Neuverbinden gerade erlaubt waere (Mehrspieler, nicht schon dabei, Pause abgelaufen). */
    public static boolean canReconnect(long now) {
        MinecraftClient mc = MinecraftClient.getInstance();
        return server == null && mc.getNetworkHandler() != null && !mc.isInSingleplayer()
            && mc.getCurrentServerEntry() != null && now - lastReconnectAt >= COOLDOWN_MS;
    }

    /** Trennt und verbindet neu. false, wenn es gerade nicht geht (siehe {@link #canReconnect}). */
    public static boolean reconnect(String why) {
        MinecraftClient mc = MinecraftClient.getInstance();
        long now = System.currentTimeMillis();
        if (!canReconnect(now)) return false;
        ServerInfo entry = mc.getCurrentServerEntry();
        server = entry;
        connecting = false;
        lastReconnectAt = now;
        connectAt = now + CONNECT_DELAY_MS;
        if (!subscribed) {
            Coconut.EVENTS.subscribe(Reconnector.class);
            subscribed = true;
        }
        Coconut.LOG.info("Reconnect zu {}: {}", entry.address, why);
        // Nur die Verbindung schliessen - das Spiel raeumt im naechsten Tick selbst auf (wie bei einem Kick)
        mc.getNetworkHandler().getConnection().disconnect(Text.literal("Coconut: Reconnect - " + why));
        return true;
    }

    @EventHandler
    private static void onTick(TickEvent.Post event) {
        ServerInfo target = server;
        if (target == null) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        long now = System.currentTimeMillis();
        if (mc.world != null) {
            // Wieder drin - oder die Trennung kam nie an: dann nicht ewig haengen bleiben
            if (connecting || now >= connectAt) {
                server = null;
                connecting = false;
            }
            return;
        }
        if (now < connectAt || mc.currentScreen instanceof ConnectScreen) return;
        connectAt = now + RETRY_MS;
        connecting = true;
        try {
            ConnectScreen.connect(new TitleScreen(), mc, ServerAddress.parse(target.address), target, false, null);
        } catch (RuntimeException e) {
            Coconut.LOG.warn("Reconnect fehlgeschlagen: {}", e.toString());
        }
    }
}
