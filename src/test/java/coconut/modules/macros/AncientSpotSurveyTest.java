package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static coconut.modules.macros.AncientSpotSurvey.Decision.READY;
import static coconut.modules.macros.AncientSpotSurvey.Decision.RELOCATE;
import static coconut.modules.macros.AncientSpotSurvey.Decision.SEARCH_AROUND;
import static coconut.modules.macros.AncientSpotSurvey.Decision.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AncientSpotSurveyTest {
    @Test
    void oneVisibleBoxIsEnoughAfterSettling() {
        var survey = new AncientSpotSurvey();
        assertEquals(WAIT, survey.assess(10, true, 1, AncientSpotSurvey.DEFAULT_MINIMUM));
        assertEquals(READY, survey.assess(50, true, 1, AncientSpotSurvey.DEFAULT_MINIMUM));
        assertEquals(SEARCH_AROUND, survey.afterRouteMiss(250, true, 1, AncientSpotSurvey.DEFAULT_MINIMUM));
    }

    @Test
    void waitsForLateBoxesBeforeRejectingTheLanding() {
        var survey = new AncientSpotSurvey();
        assertEquals(WAIT, survey.assess(50, true, 0, 5));
        assertEquals(WAIT, survey.assess(190, true, 3, 5));
        assertEquals(READY, survey.assess(195, true, 5, 5));
        assertEquals(READY, survey.assess(300, true, 1, 5));
    }

    @Test
    void rejectsASparseLandingOnlyWhenTheFinderHasScannedItAndRestartsAfterRtp() {
        var survey = new AncientSpotSurvey();
        assertEquals(WAIT, survey.assess(40, false, 0, 5));
        assertEquals(SEARCH_AROUND, survey.assess(280, false, 0, 5));
        assertEquals(RELOCATE, survey.assess(281, true, 4, 5));
        survey.reset();
        assertEquals(WAIT, survey.assess(400, true, 4, 5));
        assertEquals(RELOCATE, survey.assess(560, true, 4, 5));
    }

    @Test
    void searchesLocallyIfTheFinderIsLateAndAcceptsBoxesWhenTheyArrive() {
        var survey = new AncientSpotSurvey();
        assertEquals(WAIT, survey.assess(40, false, 0, 1));
        assertEquals(WAIT, survey.assess(199, false, 0, 1));
        assertEquals(SEARCH_AROUND, survey.assess(200, false, 0, 1));
        assertEquals(READY, survey.assess(220, true, 1, 1));
    }

    @Test
    void neverRelocatesARegionThatStillHasTwelveBoxesEvenWithoutAnImmediateRoute() {
        var survey = new AncientSpotSurvey();
        assertEquals(SEARCH_AROUND, survey.afterRouteMiss(100, true, 12, 5));
        assertEquals(SEARCH_AROUND, survey.afterRouteMiss(1000, true, 12, 5));
    }

    @Test
    void aLateFinderScanOrReturningBoxesRestartsTheSparseWait() {
        var survey = new AncientSpotSurvey();
        assertEquals(WAIT, survey.afterRouteMiss(100, true, 4, 5));
        assertEquals(WAIT, survey.afterRouteMiss(300, false, 0, 5));
        assertEquals(WAIT, survey.afterRouteMiss(301, true, 4, 5));
        assertEquals(SEARCH_AROUND, survey.afterRouteMiss(460, true, 5, 5));
        assertEquals(WAIT, survey.afterRouteMiss(461, true, 4, 5));
        assertEquals(RELOCATE, survey.afterRouteMiss(621, true, 4, 5));
    }

    @Test
    void countsDistinctNearbyBoxesWithUsableHeight() {
        BlockPos at = new BlockPos(-1, 15, 0);
        var boxes = new ArrayList<Box>(List.of(new Box(0, 13, 0, 10, 18, 10),
            new Box(12, 14, 0, 22, 19, 10), new Box(24, 15, 0, 34, 20, 10),
            new Box(-20, 14, 0, -10, 19, 10), new Box(-12, 14, 12, -2, 19, 22),
            new Box(60, 14, 0, 70, 19, 10), new Box(0, 17, -20, 10, 22, -10)));
        boxes.add(boxes.getFirst());
        assertEquals(5, AncientSpotSurvey.nearby(at, boxes));
    }
}
