package coconut.modules.macros;

import org.junit.jupiter.api.Test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientHarvestRateTest {
    @Test
    void waitsForTheFirstMinuteAndUsesTheActualElapsedTime() {
        var stats = new AncientHarvestRate();
        stats.collected(SECONDS.toNanos(10), 3);

        assertFalse(stats.rates(SECONDS.toNanos(59), SECONDS.toNanos(59), 3).available());
        var rates = stats.rates(SECONDS.toNanos(75), SECONDS.toNanos(75), 3);
        assertTrue(rates.available());
        assertEquals(144, rates.sessionPerHour(), 0.001);
        assertEquals(144, rates.nextHour());
    }

    @Test
    void forecastUsesOnlyRecentPickupsWhileAverageKeepsEarlierOnes() {
        var stats = new AncientHarvestRate();
        stats.collected(SECONDS.toNanos(10), 12);
        stats.collected(SECONDS.toNanos(350), 4);

        var rates = stats.rates(SECONDS.toNanos(600), SECONDS.toNanos(600), 16);
        assertEquals(96, rates.sessionPerHour(), 0.001);
        assertEquals(48, rates.nextHour());
        assertEquals(0, stats.rates(SECONDS.toNanos(750), SECONDS.toNanos(750), 16).nextHour());
    }

    @Test
    void aNewRunClearsTheForecast() {
        var stats = new AncientHarvestRate();
        stats.collected(SECONDS.toNanos(160), 10);
        stats.reset();

        var rates = stats.rates(SECONDS.toNanos(250), SECONDS.toNanos(60), 0);
        assertTrue(rates.available());
        assertEquals(0, rates.sessionPerHour());
        assertEquals(0, rates.nextHour());
    }
}
