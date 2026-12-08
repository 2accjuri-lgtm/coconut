package coconut.gui;

import coconut.config.Config;
import coconut.stats.Statistics;
import coconut.util.misc.Names;
import coconut.util.render.color.SettingColor;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class StatisticsView {
    private static final int GAP = 7;
    private static final int BUTTON_HEIGHT = 22;
    private static final NumberFormat NUMBER = NumberFormat.getNumberInstance(Locale.GERMANY);
    private static final NumberFormat AMOUNT = NumberFormat.getNumberInstance(Locale.GERMANY);

    static {
        AMOUNT.setMaximumFractionDigits(2);
    }

    private record Button(int x, int y, int width, Runnable action) {}
    private record Card(String label, String value, int color) {}
    private final List<Button> buttons = new ArrayList<>();
    private boolean blockChart;
    private long confirmUntil;
    private long nextRefresh;
    private Statistics.Snapshot snapshot;

    void render(DrawContext ctx, int x, int y, int width, int height, int mx, int my, Runnable settings) {
        buttons.clear();
        Config cfg = Config.get();
        long now = System.nanoTime();
        if (snapshot == null || now >= nextRefresh) {
            snapshot = Statistics.snapshot();
            nextRefresh = now + 250_000_000L;
        }

        int left = x;
        for (Statistics.Period period : Statistics.Period.values()) {
            int w = Theme.textWidth(period.toString()) + 15;
            button(ctx, left, y, w, period.toString(), cfg.statsPeriod.get() == period, mx, my, () -> {
                cfg.statsPeriod.set(period);
                nextRefresh = 0;
            });
            left += w + 4;
        }
        boolean confirming = confirmUntil != 0 && now < confirmUntil;
        String setup = "Einstellungen";
        String reset = confirming ? "Bestätigen" : "Reset";
        int setupWidth = Theme.textWidth(setup) + 15;
        int resetWidth = Theme.textWidth(reset) + 15;
        button(ctx, x + width - setupWidth, y, setupWidth, setup, false, mx, my, settings);
        button(ctx, x + width - setupWidth - resetWidth - 4, y, resetWidth, reset, confirming, mx, my, () -> {
            long clickedAt = System.nanoTime();
            if (confirmUntil != 0 && clickedAt < confirmUntil) {
                Statistics.reset();
                nextRefresh = 0;
                confirmUntil = 0;
            } else confirmUntil = clickedAt + 3_000_000_000L;
        });

        int moneyColor = color(cfg.statsMoneyColor.get());
        int blockColor = color(cfg.statsBlockColor.get());
        List<Card> cards = new ArrayList<>(4);
        if (cfg.statsMoney.get()) {
            cards.add(new Card("Kontostand", money(snapshot.balance()), moneyColor));
            double net = snapshot.earned() - snapshot.spent();
            cards.add(new Card("Netto", Double.isFinite(snapshot.balance()) ? signedMoney(net) : "—",
                net < 0 ? Theme.DANGER : Theme.TEXT));
        }
        if (cfg.statsBlocks.get()) cards.add(new Card("Abgebaut", NUMBER.format(snapshot.blocks()), blockColor));
        if (cfg.statsDeaths.get()) cards.add(new Card("Tode", NUMBER.format(snapshot.deaths()), Theme.TEXT));
        if (cards.isEmpty()) cards.add(new Card("Spielzeit", duration(snapshot.elapsed()), Theme.TEXT));
        drawCards(ctx, cards, x, y + 29, width);

        int chartY = y + 77;
        boolean money = cfg.statsMoney.get();
        boolean blocks = cfg.statsBlocks.get();
        boolean ranking = blocks && cfg.statsRanking.get();
        int chartHeight = ranking ? 111 : height - 99;
        if (money || blocks) drawChart(ctx, x, chartY, width, chartHeight, mx, my, money, blocks, moneyColor, blockColor);
        if (ranking) drawRanking(ctx, x, chartY + chartHeight + 7, width, height - 213, blockColor);

        Theme.textTrimmed(ctx, Statistics.inWorld() ? "Spielzeit  " + duration(snapshot.elapsed())
            : snapshot.elapsed() > 0 ? "Letzte Sitzung  " + duration(snapshot.elapsed()) : "Tritt einer Welt bei, um Daten zu sammeln.",
            x + 1, y + height - 11, width, Theme.TEXT_DIM);
    }

    private static void drawCards(DrawContext ctx, List<Card> cards, int x, int y, int width) {
        int cell = (width - (cards.size() - 1) * GAP) / cards.size();
        for (int i = 0; i < cards.size(); i++) {
            Card card = cards.get(i);
            int w = i == cards.size() - 1 ? width - i * (cell + GAP) : cell;
            int left = x + i * (cell + GAP);
            Theme.card(ctx, left, y, w, 41, 7, Theme.CARD, Theme.BORDER_SOFT);
            Theme.textTrimmed(ctx, card.label(), left + 9, y + 7, w - 18, Theme.TEXT_DIM);
            Theme.textTrimmed(ctx, card.value(), left + 9, y + 23, w - 18, card.color());
        }
    }

    private void drawChart(DrawContext ctx, int x, int y, int width, int height, int mx, int my,
                           boolean money, boolean blocks, int moneyColor, int blockColor) {
        boolean bars = blocks && (!money || blockChart);
        Theme.card(ctx, x, y, width, height, 7, Theme.CARD, Theme.BORDER_SOFT);
        Theme.text(ctx, bars ? "Abbauverlauf" : "Geldverlauf", x + 9, y + 9, Theme.TEXT);
        if (money && blocks) {
            button(ctx, x + width - 113, y + 4, 48, "Geld", !bars, mx, my, () -> blockChart = false);
            button(ctx, x + width - 60, y + 4, 50, "Blöcke", bars, mx, my, () -> blockChart = true);
        }

        int left = x + 10, right = x + width - 10;
        int top = y + 33, bottom = y + height - 21;
        if (bottom <= top) return;
        for (int i = 0; i <= 2; i++) {
            int gridY = top + (bottom - top) * i / 2;
            Theme.rect(ctx, left, gridY, right - left, 1, Theme.BORDER_SOFT);
        }

        List<Statistics.Point> points = snapshot.points();
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (var point : points) {
            double value = bars ? point.blocks() : point.balance();
            if (Double.isFinite(value)) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }
        }
        if (bars) min = 0;
        if (!Double.isFinite(max) || (bars && max == 0)) {
            String message = bars ? "In diesem Zeitraum wurden keine Blöcke erfasst."
                : "Kein Kontostand im Scoreboard erkannt.";
            Theme.textMiddle(ctx, message, x + width / 2, top + (bottom - top - 8) / 2, Theme.TEXT_DIM);
        } else {
            drawPoints(ctx, points, bars, left, right, top, bottom, min, max, bars ? blockColor : moneyColor, mx, my);
        }

        String footer;
        if (bars) {
            long rate = snapshot.span() == 0 ? 0 : Math.round(60.0 * snapshot.blocks() / snapshot.span());
            footer = NUMBER.format(rate) + " Blöcke/min  ·  " + duration(snapshot.bucketSeconds()) + " je Balken";
        } else if (Statistics.inWorld() && !Statistics.balanceAvailable()) {
            footer = Double.isFinite(snapshot.balance()) ? "Letzter bekannter Stand" : "Geld-Zeile in den Einstellungen anpassen";
        } else {
            footer = "Plus " + money(snapshot.earned()) + "  ·  Minus " + money(snapshot.spent());
        }
        Theme.textTrimmed(ctx, footer, left, bottom + 7, right - left, Theme.TEXT_DIM);
    }

    private static void drawPoints(DrawContext ctx, List<Statistics.Point> points, boolean bars, int left, int right,
                                   int top, int bottom, double min, double max, int color, int mx, int my) {
        double step = (right - left) / (double) points.size();
        int lastX = 0, lastY = 0;
        boolean previous = false;
        int hover = Theme.hovered(mx, my, left, top, right - left, bottom - top + 1)
            ? Math.min(points.size() - 1, (int) ((mx - left) / step)) : -1;
        String tooltip = null;
        for (int i = 0; i < points.size(); i++) {
            Statistics.Point point = points.get(i);
            double value = bars ? point.blocks() : point.balance();
            if (!Double.isFinite(value)) {
                previous = false;
                continue;
            }

            int px = left + (int) (step * (i + 0.5));
            int py = max == min ? (top + bottom) / 2
                : bottom - (int) Math.round((bottom - top) * ((value - min) / (max - min)));
            if (bars) {
                int barWidth = Math.max(2, Math.min(20, (int) step - 2));
                if (py < bottom) Theme.rect(ctx, px - barWidth / 2, py, barWidth, bottom - py, color);
            } else if (previous) {
                Theme.line(ctx, lastX, lastY, px, py, 1.5F, color);
            } else {
                Theme.rect(ctx, px - 1, py - 1, 3, 3, color);
            }
            if (i == hover) {
                Theme.rect(ctx, px, top, 1, bottom - top + 1, Theme.TEXT_DIM);
                tooltip = duration(point.second()) + "  ·  " + (bars ? NUMBER.format(point.blocks()) + " Blöcke" : money(value));
            }
            lastX = px;
            lastY = py;
            previous = true;
        }

        if (tooltip != null) {
            int w = Theme.textWidth(tooltip) + 10;
            int tx = Math.max(left, Math.min(mx + 8, right - w));
            Theme.card(ctx, tx, top + 2, w, 17, 4, Theme.TOOLTIP, Theme.BORDER);
            Theme.text(ctx, tooltip, tx + 5, top + 6, Theme.TEXT);
        }
    }

    private void drawRanking(DrawContext ctx, int x, int y, int width, int height, int color) {
        Theme.card(ctx, x, y, width, height, 7, Theme.CARD, Theme.BORDER_SOFT);
        Theme.text(ctx, "Meist abgebaute Blöcke", x + 9, y + 7, Theme.TEXT);
        var ranking = snapshot.byBlock().entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
            .limit(3).toList();
        if (ranking.isEmpty()) {
            Theme.text(ctx, "Keine Daten für den gewählten Blockfilter.", x + 9, y + 27, Theme.TEXT_DIM);
            return;
        }
        int nameWidth = width / 3;
        int barWidth = width - nameWidth - 80;
        long highest = ranking.getFirst().getValue();
        for (int i = 0; i < ranking.size(); i++) {
            var entry = ranking.get(i);
            int row = y + 19 + i * 13;
            String name = Names.get(Registries.BLOCK.get(Identifier.of(entry.getKey())));
            Theme.textTrimmed(ctx, name, x + 9, row, nameWidth, Theme.TEXT_DIM);
            Theme.round(ctx, x + nameWidth + 18, row + 2, barWidth, 4, 2, Theme.TRACK);
            Theme.round(ctx, x + nameWidth + 18, row + 2,
                Math.max(2, (float) (barWidth * (entry.getValue() / (double) highest))), 4, 2, color);
            Theme.textRight(ctx, NUMBER.format(entry.getValue()), x + width - 9, row, Theme.TEXT);
        }
    }

    private void button(DrawContext ctx, int x, int y, int width, String label, boolean selected, int mx, int my, Runnable action) {
        boolean hovered = Theme.hovered(mx, my, x, y, width, BUTTON_HEIGHT);
        Theme.card(ctx, x, y, width, BUTTON_HEIGHT, 6,
            selected ? Theme.ACCENT_SOFT : hovered ? Theme.CARD_HOVER : Theme.CARD,
            selected ? Theme.ACCENT : Theme.BORDER_SOFT);
        Theme.textMiddle(ctx, label, x + width / 2, y + 7, selected || hovered ? Theme.TEXT : Theme.TEXT_DIM);
        buttons.add(new Button(x, y, width, action));
    }

    boolean click(double mx, double my, int button) {
        if (button != 0) return false;
        for (Button entry : buttons) {
            if (Theme.hovered(mx, my, entry.x(), entry.y(), entry.width(), BUTTON_HEIGHT)) {
                entry.action().run();
                return true;
            }
        }
        return false;
    }

    private static int color(SettingColor color) {
        return color.a << 24 | color.r << 16 | color.g << 8 | color.b;
    }

    private static String money(double value) {
        if (!Double.isFinite(value)) return "—";
        double abs = Math.abs(value);
        if (abs >= 1_000_000_000) return AMOUNT.format(value / 1_000_000_000) + " Mrd. $";
        if (abs >= 1_000_000) return AMOUNT.format(value / 1_000_000) + " Mio. $";
        return AMOUNT.format(value) + " $";
    }

    private static String signedMoney(double value) {
        return (value > 0 ? "+" : "") + money(value);
    }

    private static String duration(long seconds) {
        if (seconds >= 3600) return "%d:%02d:%02d".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60);
        return "%d:%02d".formatted(seconds / 60, seconds % 60);
    }
}
