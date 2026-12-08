package coconut.modules.render;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static coconut.modules.render.AncientSpotSearch.MIN_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AncientSpotTrackerTest {
    private static final int WIDTH = 20;

    @Test
    void keepsAnOutlineAcrossEmptyScansAndReservesItsFootprint() {
        AncientSpotTracker tracker = new AncientSpotTracker();
        tracker.discover(solid(), WIDTH, -30, 10, spot -> false);
        var original = new AncientSpotSearch.Spot(-30, MIN_Y, 10, -10, 30);

        tracker.discover(new int[WIDTH * WIDTH], WIDTH, -15, 10, spot -> false);
        tracker.update(spot -> true, spot -> false);
        assertEquals(List.of(original), tracker.visible());

        tracker.discover(solid(), WIDTH, -15, 10, spot -> false);
        assertEquals(List.of(original, new AncientSpotSearch.Spot(-10, MIN_Y, 10, 5, 30)),
            tracker.visible());
    }

    @Test
    void hidesOutOfRangeOutlinesAndCanFindThemWhenTheyReturn() {
        AncientSpotTracker tracker = new AncientSpotTracker();
        tracker.discover(solid(), WIDTH, 0, 0, spot -> false);

        tracker.update(spot -> false, spot -> false);
        assertEquals(List.of(), tracker.visible());

        tracker.discover(solid(), WIDTH, 0, 0, spot -> false);
        assertEquals(List.of(new AncientSpotSearch.Spot(0, MIN_Y, 0, 20, 20)), tracker.visible());
    }

    @Test
    void enteringAnOutlinePermanentlyHidesItsFootprintUntilReset() {
        AncientSpotTracker tracker = new AncientSpotTracker();
        tracker.discover(solid(), WIDTH, 0, 0, spot -> false);

        tracker.update(spot -> true, spot -> true);
        assertEquals(List.of(), tracker.visible());

        tracker.update(spot -> false, spot -> false);
        tracker.discover(solid(), WIDTH, 0, 0, spot -> false);
        assertEquals(List.of(), tracker.visible());

        tracker.clear();
        tracker.discover(solid(), WIDTH, 0, 0, spot -> false);
        assertEquals(1, tracker.visible().size());
    }

    @Test
    void neverShowsASpotThePlayerIsAlreadyInside() {
        AncientSpotTracker tracker = new AncientSpotTracker();
        tracker.discover(solid(), WIDTH, 0, 0, spot -> true);
        tracker.discover(solid(), WIDTH, 0, 0, spot -> false);

        assertEquals(List.of(), tracker.visible());
    }

    private static int[] solid() {
        int[] columns = new int[WIDTH * WIDTH];
        Arrays.fill(columns, 0b11111);
        return columns;
    }
}
