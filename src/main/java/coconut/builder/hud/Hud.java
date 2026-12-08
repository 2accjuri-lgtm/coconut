package coconut.builder.hud;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import coconut.builder.build.Builder;
import coconut.builder.build.ClearIndex;
import coconut.builder.config.BuilderConfig;

/** Kleines Overlay oben links: Schematic, Fortschritt, Modus, Status. */
public final class Hud {
    private Hud() {}

    private static long lastCompute;
    private static int[] cached = {0, 0};

    public static void render(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.currentScreen instanceof coconut.builder.gui.BuilderScreen) return;
        Builder b = Builder.INSTANCE;
        if (b.schematic() == null) return;
        BuilderConfig cfg = BuilderConfig.get();

        long now = System.currentTimeMillis();
        if (now - lastCompute > 500 && b.placed() != null && mc.world != null) {
            cached = b.progress(mc.world);
            lastCompute = now;
        }

        int x = 4, y = 4;
        int titleColor = b.isRunning() ? 0xFF55FF55 : 0xFFFFFFFF;
        line(ctx, mc, "Auto Builder – " + b.schematic().name() + " [" + cfg.buildMode.label + "]", x, y, titleColor);
        y += 11;
        if (b.placed() == null) {
            line(ctx, mc, "Noch nicht platziert (" + coconut.builder.input.Keys.openKeyName() + " drücken)", x, y, 0xFFFFB020);
            return;
        }
        line(ctx, mc, cached[0] + " / " + cached[1] + (b.isMining() ? " Blöcke abgebaut" : " Blöcke fertig"), x, y, 0xFFC0C0C0);
        y += 11;
        String time = b.eta().text();
        if (!time.isEmpty()) {
            line(ctx, mc, "Zeit " + time, x, y, 0xFFC0C0C0);
            y += 11;
        }
        String section = b.sectionText();
        if (!section.isEmpty() && b.isRunning()) {
            line(ctx, mc, section, x, y, 0xFFC0C0C0);
            y += 11;
        }
        String team = coconut.builder.team.Team.describe();
        if (!team.isEmpty()) {
            line(ctx, mc, "Team: " + team, x, y, 0xFFC0C0C0);
            y += 11;
        }
        ClearIndex clear = b.clearIndex();
        if (clear != null && !b.isMining()) {
            line(ctx, mc, "Freiräumen: " + clear.done() + " abgebaut, " + clear.remaining() + " übrig", x, y, 0xFFC060FF);
            y += 11;
        }
        line(ctx, mc, b.info(), x, y, b.restocking() ? 0xFF55FF55 : 0xFFA0A0FF);
    }

    private static void line(DrawContext ctx, MinecraftClient mc, String text, int x, int y, int color) {
        ctx.drawTextWithShadow(mc.textRenderer, Text.literal(text), x, y, color);
    }
}
