package coconut.stats;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatisticsHistoryTest {
    @Test
    void treatsTheFirstBalanceAsABaselineAndTracksBothDirections() {
        var history = new StatisticsHistory();
        history.observeBalance(1, 150);
        history.observeBalance(4, 175);
        history.observeBalance(19, 170);
        history.observeBalance(22, 170);

        var snapshot = history.snapshot(30, 0, Set.of());
        assertEquals(170, snapshot.balance());
        assertEquals(25, snapshot.earned());
        assertEquals(5, snapshot.spent());
        assertEquals(175, snapshot.points().getFirst().balance());
        assertEquals(170, snapshot.points().getLast().balance());
    }

    @Test
    void appliesBlockFiltersToCountsAndChartAndUndoesCorrections() {
        var history = new StatisticsHistory();
        history.addBlock(1, "stone", 1);
        history.addBlock(19, "stone", 1);
        history.addBlock(19, "stone", -1);
        history.addBlock(22, "gravel", 1);
        history.death(40);

        var snapshot = history.snapshot(42, 0, Set.of("stone"));
        assertEquals(1, snapshot.blocks());
        assertEquals(1, snapshot.byBlock().get("stone"));
        assertEquals(1, snapshot.points().stream().mapToLong(Statistics.Point::blocks).sum());
        assertEquals(1, snapshot.deaths());
        assertEquals(2, history.snapshot(42, 0, Set.of()).blocks());
    }

    @Test
    void limitsTheWindowAndCarriesEarlierBalanceIntoTheChart() {
        var history = new StatisticsHistory();
        history.observeBalance(1, 100);
        history.addBlock(30, "stone", 1);
        history.observeBalance(910, 125);
        history.addBlock(925, "stone", 1);

        var snapshot = history.snapshot(1800, 900, Set.of());
        assertEquals(1, snapshot.blocks());
        assertEquals(25, snapshot.earned());
        assertEquals(900, snapshot.span());
        assertEquals(125, snapshot.points().getLast().balance());
        assertTrue(snapshot.points().size() <= 48);
    }

    @Test
    void ignoresBalanceChangesWhilePausedAndClearsOnlyMoneyOnSourceChange() {
        var history = new StatisticsHistory();
        history.observeBalance(1, 300);
        history.pauseBalance();
        history.observeBalance(2, 600);
        history.observeBalance(3, 620);
        history.addBlock(4, "stone", 1);
        assertEquals(20, history.snapshot(20, 0, Set.of()).earned());

        history.clearMoney();
        var snapshot = history.snapshot(20, 0, Set.of());
        assertTrue(Double.isNaN(snapshot.balance()));
        assertEquals(0, snapshot.earned());
        assertEquals(1, snapshot.blocks());
    }
}
