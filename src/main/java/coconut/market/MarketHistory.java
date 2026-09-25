package coconut.market;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Das Gedaechtnis des Markts: nimmt gelesene Seiten auf, erkennt daraus Verkaeufe und
 * Lieferungen und gibt jedes Ereignis an einen Speicher weiter (siehe {@link MarketStore}).
 */
public final class MarketHistory {
    private final Map<String, ItemHistory> items = new HashMap<>();

    /** Bekommt jede neue Zeile fuer die Festplatte - {@code null}: nichts speichern. */
    private final Consumer<String> sink;

    public MarketHistory() {
        this(null);
    }

    public MarketHistory(Consumer<String> sink) {
        this.sink = sink;
    }

    public ItemHistory get(String itemKey) {
        return items.get(itemKey);
    }

    public Collection<ItemHistory> all() {
        return items.values();
    }

    ItemHistory getOrCreate(String itemKey) {
        return items.computeIfAbsent(itemKey, ItemHistory::new);
    }

    /** Eine gelesene Seite einarbeiten. */
    public void apply(ParsedPage page) {
        switch (page.kind()) {
            case AUCTIONS -> applyAuctions(page);
            case ORDERS -> applyOrders(page);
            case UNKNOWN -> {
            }
        }
    }

    // ------------------------------------------------------------------ Auktionen

    private void applyAuctions(ParsedPage page) {
        long now = page.observedAt();

        Map<String, List<Listing>> byItem = new HashMap<>();
        for (Listing listing : page.listings()) byItem.computeIfAbsent(listing.itemKey(), k -> new ArrayList<>()).add(listing);

        boolean inference = DemandAnalyzer.canInferSales(page);

        for (Map.Entry<String, List<Listing>> entry : byItem.entrySet()) {
            ItemHistory h = getOrCreate(entry.getKey());
            Listing first = entry.getValue().get(0);
            h.itemName = first.itemName();
            h.maxCount = first.maxCount();
            h.tradeable = first.tradeable();

            // Bekannte Angebote wiederfinden, fehlende im Sichtfenster sind verkauft
            List<Listing> vanished = DemandAnalyzer.detectVanished(h.activeListings, page, entry.getKey());
            for (Listing gone : vanished) {
                h.activeListings.remove(gone);
                ItemHistory.SaleEvent sale = new ItemHistory.SaleEvent(now, gone.count(), gone.unitPrice());
                h.sales.add(sale);
                write("V", now, h.itemKey, gone.count(), gone.unitPrice());
            }
            if (inference) h.inferenceAt(now);

            merge(h.activeListings, entry.getValue());
            h.activeListings.removeIf(l -> l.expiresAt() <= now);

            h.seenAt(now);
            h.observations++;

            ItemHistory.PriceSnapshot snap = PriceAnalyzer.snapshot(h, now);
            if (snap != null) {
                h.snapshots.add(snap);
                write("S", now, h.itemKey, h.itemName, h.maxCount, h.tradeable ? 1 : 0, inference ? 1 : 0,
                    snap.lowestUnit(), snap.medianUnit(), snap.listings(), snap.units());
            }
        }
    }

    /** Neue Angebote aufnehmen, schon bekannte auffrischen (Beobachtungszeit). */
    private static void merge(List<Listing> known, List<Listing> seen) {
        for (Listing listing : seen) {
            boolean replaced = false;
            for (int i = 0; i < known.size(); i++) {
                if (known.get(i).sameAs(listing)) {
                    known.set(i, listing);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) known.add(listing);
        }
    }

    // ------------------------------------------------------------------ Orders

    private void applyOrders(ParsedPage page) {
        long now = page.observedAt();

        Map<String, List<BuyOrder>> byItem = new HashMap<>();
        for (BuyOrder order : page.orders()) byItem.computeIfAbsent(order.itemKey(), k -> new ArrayList<>()).add(order);

        for (Map.Entry<String, List<BuyOrder>> entry : byItem.entrySet()) {
            ItemHistory h = getOrCreate(entry.getKey());
            if (h.itemName.equals(h.itemKey)) h.itemName = entry.getValue().get(0).itemName();

            for (BuyOrder order : entry.getValue()) {
                BuyOrder previous = null;
                for (int i = 0; i < h.activeOrders.size(); i++) {
                    if (h.activeOrders.get(i).sameAs(order)) {
                        previous = h.activeOrders.get(i);
                        h.activeOrders.set(i, order);
                        break;
                    }
                }
                if (previous == null) {
                    h.activeOrders.add(order);
                    continue;
                }

                long delta = order.delivered() - previous.delivered();
                if (delta > 0) {
                    h.fills.add(new ItemHistory.FillEvent(now, delta, order.unitPrice()));
                    write("F", now, h.itemKey, delta, order.unitPrice());
                }
            }

            h.orderSeenAt(now);
            BuyOrder top = PriceAnalyzer.topOrder(h, now);
            write("O", now, h.itemKey, h.itemName, top == null ? 0 : top.unitPrice(), PriceAnalyzer.openOrderUnits(h, now));
        }
    }

    // ------------------------------------------------------------------ Aufraeumen und Laden

    /** Altes vergessen: Ereignisse ausserhalb des Rueckblicks, abgelaufene Angebote. */
    public void prune(long now, double lookbackHours) {
        long limit = now - (long) (lookbackHours * 3_600_000);
        for (ItemHistory h : items.values()) {
            h.snapshots.removeIf(s -> s.at() < limit);
            h.sales.removeIf(s -> s.at() < limit);
            h.fills.removeIf(f -> f.at() < limit);
            h.activeListings.removeIf(l -> l.expiresAt() <= now || l.seenAt() < limit);
            h.activeOrders.removeIf(o -> o.seenAt() < limit);
        }
    }

    // ------------------------------------------------------------------ Laufende Angebote sichern

    /**
     * Die laufenden Angebote und offenen Orders als Zeilen - fuer {@code active.tsv}. Der
     * Verlauf ({@code history.tsv}) haelt nur Zusammenfassungen; ohne diese Datei staende nach
     * jedem Neustart jedes Item ohne aktuellen Preis da, bis man das Auktionshaus neu durchblaettert.
     *
     * <pre>
     * L  item  name  stueck  stackgroesse  handelbar  preis  verkaeufer  laeuft-ab  gesehen
     * B  item  name  besitzer  stueckpreis  geliefert  ziel  gesehen
     * </pre>
     */
    public List<String> exportActive(long now) {
        List<String> out = new ArrayList<>();
        for (ItemHistory h : items.values()) {
            for (Listing l : h.activeListings) {
                if (l.expiresAt() <= now) continue;
                out.add(String.join("\t", "L", l.itemKey(), clean(l.itemName()), String.valueOf(l.count()), String.valueOf(l.maxCount()),
                    l.tradeable() ? "1" : "0", String.valueOf(l.price()), clean(l.seller()), String.valueOf(l.expiresAt()), String.valueOf(l.seenAt())));
            }
            for (BuyOrder o : h.activeOrders) {
                out.add(String.join("\t", "B", o.itemKey(), clean(o.itemName()), clean(o.owner()), String.valueOf(o.unitPrice()),
                    String.valueOf(o.delivered()), String.valueOf(o.target()), String.valueOf(o.seenAt())));
            }
        }
        return out;
    }

    /**
     * Eine Zeile aus {@link #exportActive} zurueckholen. Abgelaufene Angebote und Orders, die
     * aelter als der Rueckblick sind, bleiben weg; kaputte Zeilen werden uebersprungen.
     */
    public void importActive(String line, long now, double lookbackHours) {
        String[] f = line.split("\t");
        long limit = now - (long) (lookbackHours * 3_600_000);

        try {
            switch (f[0]) {
                case "L" -> {
                    Listing l = new Listing(f[1], f[2], Integer.parseInt(f[3]), Integer.parseInt(f[4]), f[5].equals("1"),
                        Double.parseDouble(f[6]), f[7], Long.parseLong(f[8]), Long.parseLong(f[9]));
                    if (l.expiresAt() <= now || l.seenAt() < limit) return;

                    ItemHistory h = getOrCreate(l.itemKey());
                    if (h.itemName.equals(h.itemKey)) h.itemName = l.itemName();
                    if (h.activeListings.stream().noneMatch(l::sameAs)) h.activeListings.add(l);
                    h.seenAt(l.seenAt());
                }
                case "B" -> {
                    BuyOrder o = new BuyOrder(f[1], f[2], f[3], Double.parseDouble(f[4]), Long.parseLong(f[5]),
                        Long.parseLong(f[6]), Long.parseLong(f[7]));
                    if (o.seenAt() < limit) return;

                    ItemHistory h = getOrCreate(o.itemKey());
                    if (h.itemName.equals(h.itemKey)) h.itemName = o.itemName();
                    if (h.activeOrders.stream().noneMatch(o::sameAs)) h.activeOrders.add(o);
                    h.orderSeenAt(o.seenAt());
                }
                default -> {
                }
            }
        } catch (RuntimeException ignored) {
            // kaputte Zeile - ueberspringen
        }
    }

    private static String clean(String text) {
        return text == null ? "" : text.replace('\t', ' ').replace('\n', ' ');
    }

    /** Eine gespeicherte Zeile wieder einspielen (siehe {@link MarketStore}). */
    public void replay(String line) {
        String[] f = line.split("\t");
        if (f.length < 3) return;

        try {
            long at = Long.parseLong(f[1]);
            ItemHistory h = getOrCreate(f[2]);
            switch (f[0]) {
                case "S" -> {
                    h.itemName = f[3];
                    h.maxCount = Integer.parseInt(f[4]);
                    h.tradeable = f[5].equals("1");
                    if (f[6].equals("1")) h.inferenceAt(at);
                    h.snapshots.add(new ItemHistory.PriceSnapshot(at, Double.parseDouble(f[7]), Double.parseDouble(f[8]),
                        Integer.parseInt(f[9]), Long.parseLong(f[10])));
                    h.seenAt(at);
                    h.observations++;
                }
                case "V" -> h.sales.add(new ItemHistory.SaleEvent(at, Long.parseLong(f[3]), Double.parseDouble(f[4])));
                case "F" -> h.fills.add(new ItemHistory.FillEvent(at, Long.parseLong(f[3]), Double.parseDouble(f[4])));
                case "O" -> {
                    if (h.itemName.equals(h.itemKey)) h.itemName = f[3];
                    h.orderSeenAt(at);
                }
                default -> {
                }
            }
        } catch (RuntimeException ignored) {
            // kaputte Zeile (z. B. Absturz mitten im Schreiben) - ueberspringen
        }
    }

    private void write(String type, long at, String key, Object... fields) {
        if (sink == null) return;

        StringBuilder sb = new StringBuilder(type).append('\t').append(at).append('\t').append(key);
        for (Object field : fields) sb.append('\t').append(String.valueOf(field).replace('\t', ' '));
        sink.accept(sb.toString());
    }
}
