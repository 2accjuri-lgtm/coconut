package coconut.stats;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScoreboardBalanceTest {
    private final ScoreboardBalance balance = new ScoreboardBalance("Geld, Money, Balance, Stadt-Konto");

    @Test
    void readsInlineAndFormattedRightColumnAmounts() {
        assertEquals(14_500, balance.read("§aGeld: $14.5K", ""));
        assertEquals(1_250.75, balance.read("Money", "$1,250.75"));
        assertEquals(1_250.75, balance.read("» Geld: 1.250,75 $", ""));
        assertEquals(3300, balance.read("Stadt-Konto: 3 300", ""));
        assertEquals(-12.50, balance.read("Balance -12.50", ""));
        assertEquals(-12.50, balance.read("Balance: $-12.50", ""));
    }

    @Test
    void ignoresUnrelatedRowsAndInvalidAmounts() {
        assertTrue(Double.isNaN(balance.read("Money earned today: $23", "23")));
        assertTrue(Double.isNaN(balance.read("Money", "")));
        assertTrue(Double.isNaN(balance.read("Kills: $45", "")));
        assertTrue(Double.isNaN(balance.read("Money: 1.2.3", "")));
    }
}
