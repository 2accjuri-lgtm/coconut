package coconut.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FlipPlannerTest {
    private static final String CRYSTAL = "minecraft:end_crystal";
    private static final FlipPlanner.Limits OPEN = new FlipPlanner.Limits(10, 0, 1e12, 2, "Me");

    private static FlipPlanner.Offer offer(int slot, String key, int count, double price, String seller) {
        return new FlipPlanner.Offer(slot, new Listing(key, "End Crystal", count, 64, true, price, seller, Fixtures.T0 + Fixtures.HOUR, Fixtures.T0));
    }

    @Test
    void taxIsProgressiveLikeTheServerShows() {
        // Aus der Aufnahme: Lieferwert $1,760,000 -> Steuer $42,700 (2.43 %)
        assertEquals(42_700, FlipPlanner.tax(1_760_000), 0.001);
        assertEquals(100, FlipPlanner.tax(10_000), 0.001);
        assertEquals(50, FlipPlanner.tax(5_000), 0.001);
        assertEquals(0, FlipPlanner.tax(0), 0.001);
    }

    @Test
    void buysCheapestAndUndercutsTheNextOne() {
        List<FlipPlanner.Offer> offers = List.of(
            offer(3, CRYSTAL, 1, 900_000, "A"),
            offer(0, CRYSTAL, 1, 600_000, "B"),
            offer(5, CRYSTAL, 1, 880_000, "C"));

        FlipPlanner.Result r = FlipPlanner.plan(offers, CRYSTAL, OPEN);
        assertNotNull(r.plan(), r.reason());
        assertEquals(0, r.plan().slot());
        // 880,000 * 0.995 = 875,600
        assertEquals(875_600, r.plan().resaleTotal());
        double net = 875_600 - 8_756 - FlipPlanner.tax(875_600);
        assertEquals(net - 600_000, r.plan().profit(), 0.001);
    }

    @Test
    void comparesUnitPricesAcrossStackSizes() {
        // 64 Stueck fuer 6,400 (100/Stk) ist billiger als 1 Stueck fuer 150
        List<FlipPlanner.Offer> offers = List.of(
            offer(1, "minecraft:bamboo", 1, 150, "A"),
            offer(2, "minecraft:bamboo", 64, 6_400, "B"),
            offer(4, "minecraft:bamboo", 1, 160, "C"));

        FlipPlanner.Result r = FlipPlanner.plan(offers, "minecraft:bamboo", OPEN);
        assertNotNull(r.plan(), r.reason());
        assertEquals(2, r.plan().slot());
        assertEquals((long) Math.floor(150 * 0.995 * 64), r.plan().resaleTotal());
    }

    @Test
    void skipsWhenProfitTooSmall() {
        List<FlipPlanner.Offer> offers = List.of(
            offer(0, CRYSTAL, 1, 860_000, "A"),
            offer(1, CRYSTAL, 1, 880_000, "B"),
            offer(2, CRYSTAL, 1, 880_000, "C"));

        FlipPlanner.Result r = FlipPlanner.plan(offers, CRYSTAL, OPEN);
        assertNull(r.plan());
        assertTrue(r.reason().startsWith("Gewinn nur"), r.reason());
    }

    @Test
    void needsEnoughOtherOffers() {
        List<FlipPlanner.Offer> offers = List.of(offer(0, CRYSTAL, 1, 100, "A"), offer(1, CRYSTAL, 1, 900_000, "B"));
        FlipPlanner.Result r = FlipPlanner.plan(offers, CRYSTAL, OPEN);
        assertNull(r.plan());
        assertTrue(r.reason().contains("zu wenige"), r.reason());
    }

    @Test
    void ignoresOwnOffersOtherItemsAndDamagedOnes() {
        List<FlipPlanner.Offer> offers = new ArrayList<>(List.of(
            offer(0, CRYSTAL, 1, 100_000, "me"),                    // eigenes Angebot
            offer(1, "minecraft:obsidian", 1, 1, "X"),              // anderes Item aus der Suche
            new FlipPlanner.Offer(2, new Listing(CRYSTAL, "End Crystal", 1, 64, false, 200_000, "Y", 0, 0)),
            offer(3, CRYSTAL, 1, 600_000, "A"),
            offer(4, CRYSTAL, 1, 880_000, "B"),
            offer(5, CRYSTAL, 1, 890_000, "C")));

        FlipPlanner.Result r = FlipPlanner.plan(offers, CRYSTAL, OPEN);
        assertNotNull(r.plan(), r.reason());
        assertEquals(3, r.plan().slot());
    }

    @Test
    void respectsPriceCapAndBudget() {
        List<FlipPlanner.Offer> offers = List.of(
            offer(0, CRYSTAL, 1, 600_000, "A"),
            offer(1, CRYSTAL, 1, 880_000, "B"),
            offer(2, CRYSTAL, 1, 880_000, "C"));

        FlipPlanner.Result capped = FlipPlanner.plan(offers, CRYSTAL, new FlipPlanner.Limits(10, 500_000, 1e12, 2, "Me"));
        assertNull(capped.plan());
        assertTrue(capped.reason().contains("Hoechstpreis"), capped.reason());

        FlipPlanner.Result broke = FlipPlanner.plan(offers, CRYSTAL, new FlipPlanner.Limits(10, 0, 599_999, 2, "Me"));
        assertNull(broke.plan());
        assertTrue(broke.reason().contains("Budget"), broke.reason());
    }
}
