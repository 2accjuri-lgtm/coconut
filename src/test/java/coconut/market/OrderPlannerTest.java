package coconut.market;

import static coconut.market.Fixtures.HOUR;
import static coconut.market.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OrderPlannerTest {
    private static final String CRYSTAL = "minecraft:end_crystal";
    private static final FlipPlanner.Limits LIMITS = new FlipPlanner.Limits(15, 5_000_000, 20_000_000, 2, "Me");

    private static Listing ah(double price, String seller) {
        return new Listing(CRYSTAL, "End Crystal", 1, 64, true, price, seller, T0 + HOUR, T0);
    }

    private static BuyOrder order(double unit, String owner, long delivered, long target) {
        return new BuyOrder(CRYSTAL, "Enderkristall", owner, unit, delivered, target, T0);
    }

    @Test
    void outbidsTheBestOrderWhenTheGapIsBigEnough() {
        // Auktionshaus 870k, beste Order 600k -> wir bieten 600k + 0,5 % = 603k
        OrderPlanner.Result r = OrderPlanner.plan(List.of(ah(870_000, "A"), ah(870_000, "B")),
            List.of(order(600_000, "X", 0, 40), order(550_000, "Y", 0, 10)), CRYSTAL, 64, LIMITS);

        assertNotNull(r.plan(), r.reason());
        assertEquals(603_000, r.plan().unitPrice(), 0.001);
        // 5m pro Order: floor(5,000,000 / (603,000 * 1.01)) = 8
        assertEquals(8, r.plan().amount());
        assertTrue(r.plan().profitPercent() >= 15, "" + r.plan().profitPercent());
    }

    @Test
    void skipsWhenOrdersAlreadyPayAlmostTheAuctionPrice() {
        // So sah es am 2026-09-28 aus: Order 880k, Auktionshaus 870k
        OrderPlanner.Result r = OrderPlanner.plan(List.of(ah(870_000, "A"), ah(870_000, "B")),
            List.of(order(880_000, "CPY07Z", 32, 40)), CRYSTAL, 64, LIMITS);

        assertNull(r.plan());
        assertTrue(r.reason().contains("zu wenig Abstand"), r.reason());
    }

    @Test
    void withoutCompetitionBidsTheHighestPriceThatKeepsTheMinimumProfit() {
        OrderPlanner.Result r = OrderPlanner.plan(List.of(ah(1_000, "A"), ah(1_100, "B")), List.of(), CRYSTAL, 64, LIMITS);

        assertNotNull(r.plan(), r.reason());
        double resale = 1_000 * (1 - FlipPlanner.UNDERCUT);
        double net = FlipPlanner.netProceeds(resale * 64) / 64;
        double cost = r.plan().unitPrice() * (1 + OrderPlanner.ORDER_FEE);
        assertTrue(net / cost - 1 >= 0.15, "Gewinn " + (net / cost - 1));
        // und es ist wirklich der hoechste solche Preis (auf ganze Dollar)
        assertTrue(net / ((r.plan().unitPrice() + 1) * (1 + OrderPlanner.ORDER_FEE)) - 1 < 0.15);
    }

    @Test
    void ignoresOwnAndFullOrders() {
        OrderPlanner.Result r = OrderPlanner.plan(List.of(ah(870_000, "A"), ah(870_000, "B")),
            List.of(order(860_000, "me", 0, 5), order(860_000, "Full", 40, 40), order(500_000, "X", 0, 3)), CRYSTAL, 64, LIMITS);

        assertNotNull(r.plan(), r.reason());
        assertEquals(502_500, r.plan().unitPrice(), 0.001);
    }

    @Test
    void capsAmountAtWhatFitsIntoTheInventory() {
        FlipPlanner.Limits rich = new FlipPlanner.Limits(15, 0, 1e12, 2, "Me");
        Listing cheap = new Listing("minecraft:cobblestone", "Cobblestone", 64, 64, true, 640, "A", T0 + HOUR, T0);
        Listing cheap2 = new Listing("minecraft:cobblestone", "Cobblestone", 64, 64, true, 700, "B", T0 + HOUR, T0);
        OrderPlanner.Result r = OrderPlanner.plan(List.of(cheap, cheap2), List.of(), "minecraft:cobblestone", 64, rich);

        assertNotNull(r.plan(), r.reason());
        assertEquals(OrderPlanner.MAX_STACKS * 64, r.plan().amount());
    }

    @Test
    void needsAuctionPricesAndMoney() {
        assertNull(OrderPlanner.plan(List.of(ah(870_000, "A")), List.of(), CRYSTAL, 64, LIMITS).plan());

        FlipPlanner.Limits poor = new FlipPlanner.Limits(15, 0, 100, 2, "Me");
        OrderPlanner.Result r = OrderPlanner.plan(List.of(ah(870_000, "A"), ah(870_000, "B")), List.of(), CRYSTAL, 64, poor);
        assertNull(r.plan());
        assertTrue(r.reason().contains("Budget"), r.reason());
    }

    @Test
    void cancelsTheOrderFromTheLogBecauseItIsOutbid() {
        // 2026-09-28 22:14: eigene Order 707,386, fremde 850k, Auktionshaus 860k
        String why = OrderPlanner.cancelReason(707_386, List.of(ah(860_000, "A"), ah(860_000, "B")),
            List.of(order(850_000, "X", 0, 40), order(707_386, "Me", 0, 1)), CRYSTAL, 64, LIMITS);
        assertNotNull(why);
        assertTrue(why.contains("ueberboten"), why);
    }

    @Test
    void cancelsWhenTheOrderWouldLoseMoney() {
        // Auktionshaus faellt auf 600k, unsere Order zahlt 603k
        String why = OrderPlanner.cancelReason(603_000, List.of(ah(600_000, "A"), ah(610_000, "B")),
            List.of(order(603_000, "Me", 0, 8)), CRYSTAL, 64, LIMITS);
        assertNotNull(why);
        assertTrue(why.contains("Verlust"), why);
    }

    @Test
    void keepsAGoodOrderAndOneWeCannotJudge() {
        List<Listing> market = List.of(ah(870_000, "A"), ah(870_000, "B"));
        assertNull(OrderPlanner.cancelReason(603_000, market, List.of(order(600_000, "X", 0, 40)), CRYSTAL, 64, LIMITS));
        // Nur ein Angebot und keine fremde Order: nichts sicher zu sagen - behalten
        assertNull(OrderPlanner.cancelReason(603_000, List.of(ah(870_000, "A")), List.of(), CRYSTAL, 64, LIMITS));
    }

    @Test
    void signTextIsAPlainNumber() {
        assertEquals("603000", OrderPlanner.signText(603_000));
        assertEquals("0.25", OrderPlanner.signText(0.25));
        assertEquals("5", OrderPlanner.signText(5));
    }

    @Test
    void readsOwnOrderLikeTheServerShowsIt() {
        // Aufnahme 2026-09-25 14:10:14, Platz 0
        SlotSnapshot slot = new SlotSnapshot(0, "minecraft:water_bucket", "Water Bucket", 1, 1, true, "Deine Order",
            List.of("Wassereimer", "Preis pro Stück: $100", "", "0/1 Geliefert", "$0/$100 Ausgezahlt", "", "Items abholen: 3", "",
                "Klicke, um Items abzuholen"));

        GuiParser.OwnOrder own = GuiParser.parseOwnOrder(slot);
        assertNotNull(own);
        assertEquals(100, own.unitPrice(), 0.001);
        assertEquals(1, own.target());
        assertEquals(3, own.toCollect());

        assertEquals("Offene Orders", GuiParser.marked(List.of("", "Alle Orders", "> Offene Orders", "Abgeschlossene Orders")));
    }
}
