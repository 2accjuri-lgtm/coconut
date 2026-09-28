package coconut.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Betraege lesen, Gewinn und Gebuehren rechnen. */
class MoneyAndProfitTest {
    @Test
    void parsesServerAmounts() {
        assertEquals(4444, Money.parse("$4,444"), 1e-9);
        assertEquals(100_000, Money.parse("$100,000"), 1e-9);
        assertEquals(1500, Money.parse("$1.5K"), 1e-9);
        assertEquals(2_000_000, Money.parse("$2M"), 1e-9);
        assertEquals(3_000_000_000.0, Money.parse("3b"), 1e-3);
        assertEquals(5, Money.parse("5"), 1e-9);
        assertEquals(12.5, Money.parse("$12.50"), 1e-9);
    }

    @Test
    void rejectsGarbage() {
        assertEquals(-1, Money.parse(null));
        assertEquals(-1, Money.parse(""));
        assertEquals(-1, Money.parse("$"));
        assertEquals(-1, Money.parse("abc"));
        assertEquals(-1, Money.parse("$-5"));
        assertEquals(-1, Money.parse("1.2.3"));
    }

    @Test
    void formatsLikeTheServer() {
        assertEquals("$4,444", Money.format(4444));
        assertEquals("$54.69", Money.format(54.6875));
        assertEquals("$5", Money.format(5));
    }
}
