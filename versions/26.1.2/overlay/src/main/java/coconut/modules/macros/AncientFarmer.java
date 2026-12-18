package coconut.modules.macros;

import coconut.event.EventHandler;
import coconut.event.events.render.Render2DEvent;
import coconut.gui.Icons;
import coconut.gui.Theme;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class AncientFarmer extends Farmer {
    private static final String DEBRIS_LABEL = "Ancient Debris";
    private static final String AVERAGE_LABEL = "Ø seit Start";
    private static final String PROJECTION_LABEL = "Nächste Stunde";
    private static final String NO_RATE = "–";
    /** Erst beim Zeichnen bauen: seit 26.1 gibt es vor dem Welt-Beitritt keine ItemStacks. */
    private static ItemStack debrisIcon;

    private final SettingGroup sgHud = settings.createGroup("Ingame-Statistik", false);
    private final Setting<Boolean> showStats = sgHud.add(new BoolSetting.Builder()
        .name("statistik-im-spiel").description("Zeigt eingesammelte Debris, den Laufdurchschnitt und die Prognose aus den letzten fünf Minuten.")
        .defaultValue(true).build());
    private final Setting<Integer> statsX = sgHud.add(new IntSetting.Builder()
        .name("statistik-x").description("Abstand zum linken Bildschirmrand.")
        .defaultValue(8).range(0, 4096).sliderRange(0, 800).visible(showStats::get).build());
    private final Setting<Integer> statsY = sgHud.add(new IntSetting.Builder()
        .name("statistik-y").description("Abstand zum oberen Bildschirmrand.")
        .defaultValue(8).range(0, 4096).sliderRange(0, 500).visible(showStats::get).build());

    private long nextHudUpdate;
    private int hudCount = -1;
    private String countText;
    private String averageText;
    private String forecastText;

    public AncientFarmer() {
        super(true, "ancient-farmer", "Farmt Ancient Debris mit normaler oder 3×3-Spitzhacke im Nether.",
            "ancient debris", "debris", "netherite");
    }

    @Override
    public void onActivate() {
        hudCount = -1;
        super.onActivate();
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (!showStats.get() || mc.player == null || mc.level == null || mc.options.hideGui) return;
        long now = System.nanoTime();
        int count = harvestedItems();
        if (hudCount != count || now - nextHudUpdate >= 0) {
            hudCount = count;
            nextHudUpdate = now + TimeUnit.SECONDS.toNanos(1);
            var rates = ancientRates(now);
            countText = String.format(Locale.GERMAN, "%,d", count);
            averageText = rates.available() ? String.format(Locale.GERMAN, "%,.1f /h", rates.sessionPerHour()) : NO_RATE;
            forecastText = rates.available() ? String.format(Locale.GERMAN, "≈ %,d", rates.nextHour()) : NO_RATE;
        }
        drawStats(event);
    }

    private void drawStats(Render2DEvent event) {
        Theme.refresh();
        int valueWidth = Math.max(Theme.textWidth(countText), Math.max(Theme.textWidth(averageText), Theme.textWidth(forecastText)));
        int labelWidth = Math.max(17 + Theme.textWidth(DEBRIS_LABEL),
            Math.max(Theme.textWidth(AVERAGE_LABEL), Theme.textWidth(PROJECTION_LABEL)));
        int width = Math.max(134, labelWidth + valueWidth + 26);
        int height = 50;
        int x = Math.min(statsX.get(), Math.max(0, event.screenWidth - width));
        int y = Math.min(statsY.get(), Math.max(0, event.screenHeight - height));
        GuiGraphicsExtractor ctx = event.drawContext;
        int background = Theme.withAlpha(Theme.WINDOW, Math.max(220, Theme.WINDOW >>> 24));
        Theme.card(ctx, x, y, width, height, Theme.RADIUS, background, Theme.BORDER);
        if (debrisIcon == null) debrisIcon = coconut.util.render.DisplayItemUtils.toStack(Items.ANCIENT_DEBRIS);
        Icons.item(ctx, debrisIcon, x + 14, y + 12, 14);
        Theme.text(ctx, DEBRIS_LABEL, x + 24, y + 8, Theme.TEXT);
        ctx.fill(x + 7, y + 22, x + width - 7, y + 23, Theme.BORDER);
        Theme.text(ctx, AVERAGE_LABEL, x + 7, y + 27, Theme.TEXT_DIM);
        Theme.text(ctx, PROJECTION_LABEL, x + 7, y + 38, Theme.TEXT_DIM);
        int right = x + width - 8;
        Theme.textRight(ctx, countText, right, y + 8, Theme.TEXT);
        Theme.textRight(ctx, averageText, right, y + 27, Theme.TEXT);
        Theme.textRight(ctx, forecastText, right, y + 38, Theme.TEXT);
    }

    public static void flushDiagnosticsAtShutdown() {
        AncientFarmer farmer = Modules.get(AncientFarmer.class);
        if (farmer != null) farmer.shutdownDiagnosticLog();
    }

    public static boolean wantsSpots() {
        AncientFarmer farmer = Modules.get(AncientFarmer.class);
        return farmer != null && farmer.isActive() && farmer.spotBudget() > 0;
    }

    public static boolean wasAncientFarmer(CompoundTag tag) {
        if (!tag.getStringOr("name", "").equals("farmer")) return false;
        for (var group : tag.getCompoundOrEmpty("settings").getListOrEmpty("groups")) {
            if (!(group instanceof CompoundTag compound)) continue;
            for (var value : compound.getListOrEmpty("settings")) {
                if (value instanceof CompoundTag setting && setting.getStringOr("name", "").equals("farm")
                    && setting.getStringOr("value", "").equalsIgnoreCase("Debris")) return true;
            }
        }
        return false;
    }
}
