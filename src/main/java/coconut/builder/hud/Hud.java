package coconut.builder.hud;

import coconut.builder.build.Builder;
import coconut.builder.build.ClearIndex;
import coconut.builder.config.BuilderConfig;
import coconut.gui.Theme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Statuskarte oben rechts im Coconut-Stil: Titel mit Statuspunkt, Fortschrittsbalken,
 * Zeit und was der Builder gerade tut - ohne Koordinaten.
 */
public final class Hud {
    private Hud() {}

    private static final int W = 196;
    private static final int PAD = 8;
    private static final int LINE = 11;
    private static final int BAR = 4;
    private static final int MARGIN = 6;
    private static final int GREEN = 0xFF7BD88F;
    private static final int YELLOW = 0xFFFFC857;

    /** "bei 12, 64, -300", "zu 1, 2, 3" ... und alle anderen Koordinaten-Tripel. */
    private static final Pattern COORDS_WITH_WORD =
        Pattern.compile("\\s+(bei|zu|an|von|auf|um)\\s+-?\\d+,\\s*-?\\d+,\\s*-?\\d+");
    private static final Pattern COORDS = Pattern.compile("\\s*\\(?-?\\d+,\\s*-?\\d+,\\s*-?\\d+\\)?");

    private static long lastCompute;
    private static int[] cached = {0, 0};

    public static void render(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.options.hudHidden || mc.currentScreen instanceof coconut.gui.ClickGuiScreen) return;
        Builder b = Builder.INSTANCE;
        boolean mining = b.isRunning() && b.isMining();
        if (!mining && b.schematic() == null) return;
        BuilderConfig cfg = BuilderConfig.get();
        Theme.refresh();

        // Werte sammeln
        String title = mining ? "Abbau" : "Auto Builder";
        String mode = mining ? cfg.mineMode.label : cfg.buildMode.label;
        String name = mining ? null : b.schematic().name();
        int done, total;
        String unit;
        if (mining) {
            ClearIndex ci = b.clearIndex();
            done = ci == null ? 0 : ci.done();
            total = ci == null ? 0 : ci.done() + ci.remaining();
            unit = "abgebaut";
        } else {
            long now = System.currentTimeMillis();
            if (now - lastCompute > 500 && b.placed() != null && mc.world != null) {
                cached = b.progress(mc.world);
                lastCompute = now;
            }
            done = cached[0];
            total = cached[1];
            unit = "fertig";
        }
        boolean placed = mining || b.placed() != null;
        int dot = b.isRunning() ? GREEN : placed ? YELLOW : Theme.DANGER;

        int textW = W - PAD * 2;
        List<String> status = new ArrayList<>();
        if (!placed) {
            status.addAll(wrap("Noch nicht platziert – Click-GUI › Auto Builder › Platzieren", textW));
        } else {
            String info = clean(b.info());
            if (!info.isEmpty()) {
                List<String> l = wrap(info, textW);
                status.addAll(l.subList(0, Math.min(2, l.size())));
            }
        }
        List<String> extra = new ArrayList<>();
        if (placed) {
            String section = clean(b.sectionText());
            if (!section.isEmpty() && b.isRunning()) extra.add(section);
            String team = coconut.builder.team.Team.describe();
            if (!team.isEmpty()) extra.add("Team: " + team);
            ClearIndex clear = b.clearIndex();
            if (clear != null && !mining && !b.isMining()) extra.add("Freiräumen: " + clear.done() + " ab, " + clear.remaining() + " übrig");
        }
        String time = placed ? b.eta().text() : "";

        // Hoehe
        int h = PAD + LINE;                       // Titel
        if (name != null) h += LINE;              // Schematic
        if (placed && total > 0) h += 6 + BAR + 4 + LINE; // Balken + Zahlen
        if (!time.isEmpty()) h += LINE;
        if (!status.isEmpty()) h += 4 + status.size() * LINE;
        h += extra.size() * LINE;
        h += PAD - 2;

        int x = mc.getWindow().getScaledWidth() - W - MARGIN;
        int y = MARGIN;
        Theme.card(ctx, x, y, W, h, Theme.WINDOW_RADIUS, Theme.WINDOW, Theme.BORDER);
        int cx = x + PAD;
        int cy = y + PAD;

        // Kopf: Statuspunkt, Titel, Modus rechts
        Theme.circle(ctx, cx + 3, cy + Theme.FONT_HEIGHT / 2f, 3, dot);
        Theme.text(ctx, title, cx + 11, cy, Theme.TEXT);
        int modeW = Theme.textWidth(mode) + 10;
        Theme.round(ctx, x + W - PAD - modeW, cy - 2, modeW, Theme.FONT_HEIGHT + 4, (Theme.FONT_HEIGHT + 4) / 2f, Theme.ACCENT_SOFT);
        Theme.textMiddle(ctx, mode, x + W - PAD - modeW / 2, cy, Theme.ACCENT);
        cy += LINE;

        if (name != null) {
            Theme.textTrimmed(ctx, name, cx, cy, textW, Theme.TEXT_DIM);
            cy += LINE;
        }

        if (placed && total > 0) {
            cy += 6;
            double f = Math.max(0, Math.min(1, done / (double) total));
            Theme.round(ctx, cx, cy, textW, BAR, BAR / 2f, Theme.TRACK);
            if (f > 0) Theme.round(ctx, cx, cy, Math.max(BAR, (int) Math.round(textW * f)), BAR, BAR / 2f, Theme.ACCENT);
            cy += BAR + 4;
            Theme.text(ctx, done + " / " + total + " " + unit, cx, cy, Theme.TEXT);
            Theme.textRight(ctx, Math.round(f * 100) + " %", x + W - PAD, cy, Theme.ACCENT);
            cy += LINE;
        }
        if (!time.isEmpty()) {
            Theme.textTrimmed(ctx, "Zeit " + time, cx, cy, textW, Theme.TEXT_DIM);
            cy += LINE;
        }
        if (!status.isEmpty()) {
            cy += 4;
            int color = !placed ? YELLOW : b.restocking() ? GREEN : Theme.TEXT;
            for (String s : status) {
                Theme.text(ctx, s, cx, cy, color);
                cy += LINE;
            }
        }
        for (String s : extra) {
            Theme.textTrimmed(ctx, s, cx, cy, textW, Theme.TEXT_DIM);
            cy += LINE;
        }
    }

    /** Koordinaten aus den Status-Texten des Builders streichen. */
    public static String clean(String s) {
        if (s == null) return "";
        s = COORDS_WITH_WORD.matcher(s).replaceAll("");
        s = COORDS.matcher(s).replaceAll("");
        return s.replaceAll("\\s{2,}", " ").replace(" –  ", " – ").trim();
    }

    private static List<String> wrap(String text, int maxW) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String next = line.isEmpty() ? word : line + " " + word;
            if (Theme.textWidth(next) <= maxW || line.isEmpty()) {
                line.setLength(0);
                line.append(next);
            } else {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (!line.isEmpty()) out.add(line.toString());
        return out;
    }
}
