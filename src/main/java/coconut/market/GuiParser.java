package coconut.market;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Liest Auktions- und Order-Seiten aus reinem Text (siehe {@code docs/market/GUI-Analyse.md}).
 *
 * <p>Erkannt wird am Inhalt, nicht am Fenstertitel: ein Angebot hat "Preis:", "Verkaeufer:"
 * und "Laeuft ab in:", eine Order hat "Preis pro Stueck:" und "x/y Geliefert". Umlaute
 * duerfen auch als ae/oe/ue kommen. Schweizerdeutsch (Spielsprache) wird mitgelesen: "Order vo",
 * "Priis pro Stück", "Glieferet".
 * Unvollstaendige Plaetze werden nicht geraten, sondern als
 * ungueltig gezaehlt.
 */
public final class GuiParser {
    private static final String AMOUNT = "(\\$?\\s*[\\d.,]+\\s*[kKmMbB]?)";

    private static final Pattern PRICE = Pattern.compile("^Preis:\\s*" + AMOUNT + "\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SELLER = Pattern.compile("^Verk(?:ä|ae)ufer:\\s*(\\S+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPIRES = Pattern.compile("^L(?:ä|ae)uft ab in:\\s*(.+)$", Pattern.CASE_INSENSITIVE);

    private static final Pattern ORDER_OWNER = Pattern.compile("^Order von?\\s+(\\S+)", Pattern.CASE_INSENSITIVE);

    /** Die eigene Order heisst auf HugoSMP so - sie ist keine Konkurrenz und kein Marktpreis. */
    private static final Pattern OWN_ORDER = Pattern.compile("^Deine Order\\b", Pattern.CASE_INSENSITIVE);

    /**
     * Die Knoepfe, die zwischen Markt und eigener Ansicht umschalten. Aktiv ist die Zeile mit
     * {@code >}; nur die erste Wahl ("Alle Auktionen anzeigen", "Alle Orders") zeigt den Markt.
     */
    private static final Pattern VIEW_BUTTON = Pattern.compile("^Deine (Auktionen|Orders)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_PRICE = Pattern.compile("^Pr(?:ei|ii)s pro St(?:ü|ue)ck:\\s*" + AMOUNT, Pattern.CASE_INSENSITIVE);

    /** ANNAHME: Die Seitennummer steht in einem Knopf-Tooltip als "Seite 3" oder "Seite 3/12". */
    private static final Pattern PAGE = Pattern.compile("\\bSeite\\s*(\\d+)(?:\\s*/\\s*\\d+)?", Pattern.CASE_INSENSITIVE);

    private static final Pattern DELIVERED = Pattern.compile("^" + AMOUNT + "\\s*/\\s*" + AMOUNT + "\\s+G(?:e)?liefer(?:e)?t", Pattern.CASE_INSENSITIVE);

    private GuiParser() {}

    public static ParsedPage parse(List<SlotSnapshot> slots, long now) {
        List<Listing> listings = new ArrayList<>();
        List<BuyOrder> orders = new ArrayList<>();
        ParsedPage.Sort sort = ParsedPage.Sort.UNKNOWN;
        ParsedPage.StackFilter filter = ParsedPage.StackFilter.UNKNOWN;
        int page = 0;
        int invalid = 0;
        boolean ownView = false;

        for (SlotSnapshot slot : slots) {
            if (slot == null || slot.lore() == null) continue;

            if (isViewButton(slot)) {
                ownView = showsOwnView(slot.lore());
                continue;
            }

            // Die eigene Order steht zwischen den anderen - weder Konkurrenz noch unlesbar
            if (slot.name() != null && OWN_ORDER.matcher(slot.name().trim()).find()) continue;

            if (page == 0) page = readPage(slot);

            if (isAuctionFilter(slot)) {
                sort = readSort(slot.lore());
                filter = readStackFilter(slot.lore());
                continue;
            }

            if (looksLikeListing(slot)) {
                Listing listing = parseListing(slot, now);
                if (listing != null) listings.add(listing);
                else invalid++;
                continue;
            }

            if (looksLikeOrder(slot)) {
                BuyOrder order = parseOrder(slot, now);
                if (order != null) orders.add(order);
                else invalid++;
            }
        }

        // Eigene Ansicht: eigene Angebote waeren sonst Marktpreise und eigenes Zurueckholen ein "Verkauf"
        if (ownView) {
            return new ParsedPage(ParsedPage.Kind.OWN, List.of(), List.of(), ParsedPage.Sort.UNKNOWN,
                ParsedPage.StackFilter.UNKNOWN, 0, 0, now);
        }

        ParsedPage.Kind kind;
        if (!listings.isEmpty() || !orders.isEmpty()) kind = listings.size() >= orders.size() ? ParsedPage.Kind.AUCTIONS : ParsedPage.Kind.ORDERS;
        // Leere Auktionsseite: nur der Filter-Knopf verraet, wo man ist
        else kind = sort != ParsedPage.Sort.UNKNOWN ? ParsedPage.Kind.AUCTIONS : ParsedPage.Kind.UNKNOWN;

        return new ParsedPage(kind, List.copyOf(listings), List.copyOf(orders), sort, filter, page, invalid, now);
    }

    // ------------------------------------------------------------------ Angebote

    private static boolean looksLikeListing(SlotSnapshot slot) {
        return slot.lore().stream().anyMatch(line -> PRICE.matcher(line.trim()).find() || SELLER.matcher(line.trim()).find());
    }

    /** @return das Angebot, oder {@code null}, wenn eine Angabe fehlt oder unlesbar ist */
    public static Listing parseListing(SlotSnapshot slot, long now) {
        double price = -1;
        String seller = null;
        long expiresIn = -1;

        for (String raw : slot.lore()) {
            String line = raw.trim();
            Matcher m;
            if ((m = PRICE.matcher(line)).find()) price = Money.parse(m.group(1));
            else if ((m = SELLER.matcher(line)).find()) seller = m.group(1);
            else if ((m = EXPIRES.matcher(line)).find()) expiresIn = TimeText.parseSeconds(m.group(1));
        }

        if (price <= 0 || seller == null || expiresIn < 0 || slot.count() <= 0 || slot.itemKey() == null) return null;

        return new Listing(slot.itemKey(), slot.itemName(), slot.count(), Math.max(1, slot.maxCount()), slot.tradeable(),
            price, seller, now + expiresIn * 1000, now);
    }

    // ------------------------------------------------------------------ Orders

    private static boolean looksLikeOrder(SlotSnapshot slot) {
        return slot.name() != null && ORDER_OWNER.matcher(slot.name().trim()).find()
            || slot.lore().stream().anyMatch(line -> UNIT_PRICE.matcher(line.trim()).find());
    }

    /** Die eigene Order: "Deine Order" mit Preis, Lieferstand und wie viel abzuholen ist. */
    public record OwnOrder(int slot, String itemKey, double unitPrice, long delivered, long target, long toCollect) {}

    private static final Pattern TO_COLLECT = Pattern.compile("^Items abholen:\\s*" + AMOUNT, Pattern.CASE_INSENSITIVE);

    /** @return die eigene Order auf diesem Platz, oder {@code null} */
    public static OwnOrder parseOwnOrder(SlotSnapshot slot) {
        if (slot.name() == null || !OWN_ORDER.matcher(slot.name().trim()).find() || slot.itemKey() == null) return null;

        double unitPrice = -1;
        double delivered = -1;
        double target = -1;
        double collect = 0;
        for (String raw : slot.lore()) {
            String line = raw.trim();
            Matcher m;
            if ((m = UNIT_PRICE.matcher(line)).find()) unitPrice = unitPrice(line, m.group(1));
            else if ((m = DELIVERED.matcher(line)).find()) {
                // Stueckzahlen: Punkte sind dort Tausendertrenner ("12.345/1.000.000 Geliefert")
                delivered = Money.parseCount(m.group(1));
                target = Money.parseCount(m.group(2));
            } else if ((m = TO_COLLECT.matcher(line)).find()) collect = Money.parse(m.group(1));
        }
        if (unitPrice <= 0 || delivered < 0 || target <= 0) return null;

        return new OwnOrder(slot.slot(), slot.itemKey(), unitPrice, (long) delivered, (long) target, Math.max(0, (long) collect));
    }

    /** Die mit {@code >} markierte Zeile eines Umschalt-Knopfs (Filter, Ansicht), ohne das Zeichen; sonst "". */
    public static String marked(List<String> lore) {
        for (String raw : lore) {
            String line = raw.trim();
            if (line.startsWith(">")) return line.substring(1).trim();
        }
        return "";
    }

    /** Stueckpreis; Schweizerdeutsch schreibt Punkte als Tausendertrenner ("Priis pro Stück: $378.001"). */
    private static double unitPrice(String line, String amount) {
        boolean swiss = line.regionMatches(true, 0, "Priis", 0, 5) && amount.trim().matches("\\$?\\s*\\d{1,3}(\\.\\d{3})+");
        return swiss ? Money.parseCount(amount) : Money.parse(amount);
    }

    public static BuyOrder parseOrder(SlotSnapshot slot, long now) {
        Matcher owner = slot.name() == null ? null : ORDER_OWNER.matcher(slot.name().trim());
        if (owner == null || !owner.find()) return null;

        double unitPrice = -1;
        double delivered = -1;
        double target = -1;
        for (String raw : slot.lore()) {
            String line = raw.trim();
            Matcher m;
            if ((m = UNIT_PRICE.matcher(line)).find()) unitPrice = unitPrice(line, m.group(1));
            else if ((m = DELIVERED.matcher(line)).find()) {
                // Stueckzahlen: Punkte sind dort Tausendertrenner ("12.345/1.000.000 Geliefert")
                delivered = Money.parseCount(m.group(1));
                target = Money.parseCount(m.group(2));
            }
        }

        if (unitPrice <= 0 || delivered < 0 || target <= 0 || delivered > target || slot.itemKey() == null) return null;

        return new BuyOrder(slot.itemKey(), slot.itemName(), owner.group(1), unitPrice, (long) delivered, (long) target, now);
    }

    /** Seitennummer aus Name oder Tooltip eines Platzes (kein Angebot); 0, wenn keine. */
    static int readPage(SlotSnapshot slot) {
        List<String> lines = new ArrayList<>();
        if (slot.name() != null) lines.add(slot.name());
        lines.addAll(slot.lore());
        for (String line : lines) {
            if (line.contains("Preis") || line.contains("Priis") || line.startsWith("Order vo")) return 0;
            Matcher m = PAGE.matcher(line);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------ Markt oder eigene Ansicht

    private static boolean isViewButton(SlotSnapshot slot) {
        return slot.name() != null && VIEW_BUTTON.matcher(slot.name().trim()).matches();
    }

    /** Steht die Auswahl nicht auf der ersten Zeile ("Alle ..."), zeigt die Seite nur Eigenes. */
    static boolean showsOwnView(List<String> lore) {
        for (String raw : lore) {
            String line = raw.trim();
            if (!line.startsWith(">")) continue;

            return !line.substring(1).trim().toLowerCase(Locale.ROOT).startsWith("alle");
        }
        return false;
    }

    // ------------------------------------------------------------------ Filter-Knopf

    private static boolean isAuctionFilter(SlotSnapshot slot) {
        return slot.name() != null && slot.name().trim().equalsIgnoreCase("Filter")
            && slot.lore().stream().anyMatch(line -> line.toLowerCase(Locale.ROOT).contains("sortierung"));
    }

    /** Die Zeile mit {@code >} ist die aktive. */
    public static ParsedPage.Sort readSort(List<String> lore) {
        for (String raw : lore) {
            String line = raw.trim();
            if (!line.startsWith(">")) continue;

            String value = line.substring(1).trim().toLowerCase(Locale.ROOT);
            if (value.startsWith("neueste")) return ParsedPage.Sort.NEWEST;
            if (value.startsWith("älteste") || value.startsWith("aelteste")) return ParsedPage.Sort.OLDEST;
            if (value.startsWith("niedrigster")) return ParsedPage.Sort.LOWEST_PRICE;
            if (value.startsWith("höchster") || value.startsWith("hoechster")) return ParsedPage.Sort.HIGHEST_PRICE;
        }
        return ParsedPage.Sort.UNKNOWN;
    }

    static ParsedPage.StackFilter readStackFilter(List<String> lore) {
        for (String raw : lore) {
            String line = raw.trim();
            if (!line.startsWith(">")) continue;

            String value = line.substring(1).trim().toLowerCase(Locale.ROOT);
            if (value.equals("alle")) return ParsedPage.StackFilter.ALL;
            if (value.startsWith("nur ganze")) return ParsedPage.StackFilter.FULL_STACKS;
            if (value.startsWith("nur einzelne")) return ParsedPage.StackFilter.SINGLE_ITEMS;
        }
        return ParsedPage.StackFilter.UNKNOWN;
    }
}
