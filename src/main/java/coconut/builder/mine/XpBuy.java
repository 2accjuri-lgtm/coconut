package coconut.builder.mine;

import coconut.Coconut;
import coconut.market.KitEntry;
import coconut.market.Money;
import coconut.market.mc.KitRun;
import coconut.util.player.MacroScreens;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.text.Text;

import java.util.List;

/**
 * XP-Flaschen im {@code /shop} nachkaufen (HugoSMP), wenn ein Werkzeug mit Mending repariert werden muss, aber keine
 * Flaschen mehr da sind. Der Einkauf laeuft wie beim Auto Miner ueber {@link KitRun}. Klappt er nicht (kein Geld,
 * ausverkauft, kein Shop), erst nach {@value #RETRY_MS} ms wieder versuchen.
 */
public final class XpBuy {
    private static final String WARE = "minecraft:experience_bottle";
    /** So viele Flaschen, hoechstens so teuer pro Stueck. */
    private static final int AMOUNT = 64;
    private static final double MAX_PRICE = 500;
    private static final int CLICK_DELAY = 4;
    /** Nach einem Fehlschlag so lange warten (2 min). */
    private static final long RETRY_MS = 120_000;

    private final KitRun run = new KitRun(this::say, line -> {}, Coconut.FOLDER.resolve("market").resolve("gui"));
    private long retryAt;
    private String info = "";

    public boolean isActive() { return run.running(); }
    public String info() { return info; }

    /** Gerade nach einem Fehlschlag gesperrt? */
    public boolean blocked() { return System.currentTimeMillis() < retryAt; }

    /** Neuer Abbau: sofort wieder versuchen duerfen. */
    public void reset() { retryAt = 0; }

    /** Einkauf beginnen (falls nicht gesperrt). */
    public boolean start(ClientPlayerEntity p) {
        if (run.running() || blocked() || p == null) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.interactionManager.cancelBlockBreaking();
        MacroScreens.closePassive(mc); // der Einkauf braucht ein freies Fenster
        info = "Keine XP-Flaschen mehr – kauft im /shop nach";
        coconut.builder.BuilderCore.LOG.info("[Builder] Auto-Mend: keine XP-Flaschen - kauft {} im /shop", AMOUNT);
        chat(info);
        run.start(mc, new KitRun.Plan(List.of(new KitEntry(-1, WARE, AMOUNT, MAX_PRICE)), List.of(), true, false, 0,
            CLICK_DELAY, p.getGameProfile().name(), true));
        if (!run.running()) finish(p);
        return true;
    }

    public void tick(ClientPlayerEntity p) {
        run.tick(MinecraftClient.getInstance());
        if (!run.running()) finish(p);
    }

    public void stop() {
        if (run.running()) run.abort(MinecraftClient.getInstance(), "Area Miner gestoppt");
    }

    private void finish(ClientPlayerEntity p) {
        int have = AutoMend.bottles(p);
        if (have == 0) {
            retryAt = System.currentTimeMillis() + RETRY_MS;
            info = "XP-Flaschen kaufen hat nicht geklappt – neuer Versuch in 2 min";
        } else {
            info = "XP-Flaschen gekauft (" + have + ")" + (run.spent() > 0 ? " für " + Money.format(run.spent()) : "");
        }
        coconut.builder.BuilderCore.LOG.info("[Builder] Auto-Mend: {}", info);
        chat(info);
    }

    private void say(String line) {
        info = line.startsWith("Shop") ? line : "Shop: " + line;
        coconut.builder.BuilderCore.LOG.info("[Builder] {}", info);
    }

    private static void chat(String s) {
        var p = MinecraftClient.getInstance().player;
        if (p != null) p.sendMessage(Text.literal("§6[Area Miner] §f" + s), false);
    }
}
