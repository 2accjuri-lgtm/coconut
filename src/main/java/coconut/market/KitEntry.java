package coconut.market;

import java.util.Locale;

/**
 * Ein Teil des Kits: welche Ware auf welchen Platz, wie viele und was sie hoechstens kosten darf.
 *
 * @param slot     Platz im Spielerinventar: 0-8 Hotbar, 9-35 Inventar, 36-39 Ruestung (Fuesse bis Kopf),
 *                 40 Nebenhand; -1 = egal wohin
 * @param ware     die Ware in der Textform von {@code ItemSpec} ("minecraft:splash_potion @potion ...")
 * @param count    Stueckzahl
 * @param maxUnit  Hoechstpreis pro Stueck; 0 = nicht gesetzt, dann wird nichts gekauft
 */
public record KitEntry(int slot, String ware, int count, double maxUnit) {
    public static final int OFFHAND = 40;

    /** Ruestung oder Hotbar (samt Nebenhand) - das kommt in die zweite Shulkerkiste. */
    public boolean armorOrHotbar() {
        return slot >= 0 && slot <= 8 || slot >= 36;
    }

    public String encode() {
        return slot + "|" + count + "|" + (maxUnit == Math.floor(maxUnit) ? Long.toString((long) maxUnit)
            : String.format(Locale.ROOT, "%.2f", maxUnit)) + "|" + ware;
    }

    /** @return der Eintrag, oder {@code null}, wenn der Text keiner ist */
    public static KitEntry decode(String text) {
        String[] p = text.split("\\|", 4);
        if (p.length < 4) return null;
        try {
            return new KitEntry(Integer.parseInt(p[0].trim()), p[3].trim(), Math.max(1, Integer.parseInt(p[1].trim())),
                Math.max(0, Double.parseDouble(p[2].trim())));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public KitEntry withCount(int n) {
        return new KitEntry(slot, ware, Math.max(1, n), maxUnit);
    }

    public KitEntry withMax(double max) {
        return new KitEntry(slot, ware, count, Math.max(0, max));
    }

    /** Lesbarer Platz: "Hotbar 3", "Kopf", "Inventar", "Nebenhand". */
    public String slotName() {
        if (slot >= 0 && slot <= 8) return "Hotbar " + (slot + 1);
        if (slot >= 9 && slot <= 35) return "Inventar";
        return switch (slot) {
            case 36 -> "Füße";
            case 37 -> "Beine";
            case 38 -> "Brust";
            case 39 -> "Kopf";
            case OFFHAND -> "Nebenhand";
            default -> "egal";
        };
    }
}
