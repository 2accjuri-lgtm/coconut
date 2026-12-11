package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientResetWatchTest {
    @Test
    void everyBreakResetIsProtected() {
        var w = new AncientResetWatch();
        for (int i = 0; i < 8; i++) {
            BlockPos p = new BlockPos(i % 5, 15, 0);
            w.broke(i * 1000L, p);
            w.reset(i * 1000L + 200, p);
        }
        assertTrue(w.protectedArea(9000));
    }

    @Test
    void twentyPercentResetsAreNotProtection() {
        var w = new AncientResetWatch();
        for (int i = 0; i < 400; i++) {
            BlockPos p = new BlockPos(i, 15, 0);
            w.broke(i * 400L, p);
            if (i % 5 == 0) w.reset(i * 400L + 100, p);
        }
        assertFalse(w.protectedArea(160_000));
    }

    @Test
    void oneStubbornBlockIsNotProtection() {
        var w = new AncientResetWatch();
        BlockPos p = new BlockPos(0, 15, 0);
        for (int i = 0; i < 20; i++) {
            w.broke(i * 1000L, p);
            w.reset(i * 1000L + 200, p);
        }
        assertFalse(w.protectedArea(21_000), "immer derselbe Block: meiden, nicht /rtp");
    }

    @Test
    void oldResetsExpire() {
        var w = new AncientResetWatch();
        for (int i = 0; i < 10; i++) {
            BlockPos p = new BlockPos(i, 15, 0);
            w.broke(i, p);
            w.reset(i + 1, p);
        }
        assertTrue(w.protectedArea(1000));
        assertFalse(w.protectedArea(AncientResetWatch.WINDOW_MS + 100));
    }
}
