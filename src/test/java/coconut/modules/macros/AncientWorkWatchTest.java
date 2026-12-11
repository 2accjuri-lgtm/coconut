package coconut.modules.macros;

import org.junit.jupiter.api.Test;

import static coconut.modules.macros.AncientWorkWatch.Verdict.LEAVE;
import static coconut.modules.macros.AncientWorkWatch.Verdict.OK;
import static coconut.modules.macros.AncientWorkWatch.Verdict.RESET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientWorkWatchTest {
    private static AncientWorkWatch.Verdict run(AncientWorkWatch w, int ticks, long work, boolean exempt) {
        AncientWorkWatch.Verdict last = OK;
        for (int i = 0; i < ticks; i++) {
            var v = w.tick(work, exempt, 0, 15, 0);
            if (v != OK) return v;
            last = v;
        }
        return last;
    }

    @Test
    void normalWorkNeverTriggers() {
        var w = new AncientWorkWatch();
        long work = 0;
        // 650 neue Bloecke pro Minute = ~0,54 pro Tick, eine Stunde lang
        for (int t = 0; t < 72_000; t++) {
            if (t % 2 == 0) work++;
            assertEquals(OK, w.tick(work, false, 0, 15, 0));
        }
    }

    @Test
    void pendulumWithoutWorkResetsAfterTwoMinutesThenLeavesAfterOneMore() {
        var w = new AncientWorkWatch();
        // Pendeln: Position wechselt, Arbeit nicht
        for (int t = 1; t < AncientWorkWatch.STALL_TICKS; t++) assertEquals(OK, w.tick(500, false, t % 2, 15, 0));
        assertEquals(RESET, w.tick(500, false, 0, 15, 0));
        assertTrue(w.warned());
        for (int t = 1; t < AncientWorkWatch.LEAVE_TICKS; t++) assertEquals(OK, w.tick(500, false, t % 2, 15, 0));
        assertEquals(LEAVE, w.tick(500, false, 0, 15, 0));
    }

    @Test
    void realProgressAfterResetCancelsTheLeave() {
        var w = new AncientWorkWatch();
        assertEquals(RESET, run(w, AncientWorkWatch.STALL_TICKS, 0, false));
        assertEquals(OK, w.tick(AncientWorkWatch.MIN_WORK, false, 0, 15, 0));
        assertFalse(w.warned());
        assertEquals(0, w.idleTicks());
    }

    @Test
    void smallTricklesBelowTheThresholdAreNotProgress() {
        var w = new AncientWorkWatch();
        long work = 0;
        AncientWorkWatch.Verdict v = OK;
        for (int t = 0; t < AncientWorkWatch.STALL_TICKS && v == OK; t++) {
            if (t % 100 == 0) work++; // 24 Bloecke in 2 min: kein Fortschritt
            v = w.tick(work, false, 0, 15, 0);
        }
        assertEquals(RESET, v);
    }

    @Test
    void exemptTicksDoNotCount() {
        var w = new AncientWorkWatch();
        assertEquals(OK, run(w, AncientWorkWatch.STALL_TICKS * 3, 0, true));
        assertEquals(0, w.idleTicks());
    }

    @Test
    void counterResetIsRebasedAndKeepsTheIdleTime() {
        var w = new AncientWorkWatch();
        run(w, 1000, 5000, false);
        // DebrisTunnel.reset() (alter 90-s-Waechter) setzt den Zaehler auf 0: darf die Frist nicht zuruecksetzen
        assertEquals(OK, w.tick(0, false, 0, 15, 0));
        assertEquals(1001, w.idleTicks());
    }

    @Test
    void teleportStartsANewCount() {
        var w = new AncientWorkWatch();
        run(w, 2000, 0, false);
        w.tick(0, false, 5000, 15, 5000);
        assertEquals(1, w.idleTicks());
    }
}
