package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientOreRangeTest {
    private static final BlockPos PLAYER = new BlockPos(-17, 15, 31);

    @Test
    void checksTheSameTenBlockLimitHorizontallyAndVertically() {
        assertTrue(DebrisTunnel.inOreRange(PLAYER, PLAYER.east(10), 10));
        assertTrue(DebrisTunnel.inOreRange(PLAYER, PLAYER.up(10), 10));
        assertFalse(DebrisTunnel.inOreRange(PLAYER, PLAYER.down(11), 10));
        assertFalse(DebrisTunnel.inOreRange(PLAYER, PLAYER.west(11), 40));
    }

    @Test
    void includesDiagonalsOnlyWhenTheyFitTheActualRadius() {
        assertTrue(DebrisTunnel.inOreRange(PLAYER, PLAYER.add(6, 8, 0), 10));
        assertFalse(DebrisTunnel.inOreRange(PLAYER, PLAYER.add(6, 8, 1), 10));
        assertFalse(DebrisTunnel.inOreRange(PLAYER, PLAYER.north(9), 8));
    }
}
