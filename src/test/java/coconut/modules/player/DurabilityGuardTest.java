package coconut.modules.player;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurabilityGuardTest {
    @Test
    void blocksAtAndBelowTheConfiguredThreshold() {
        assertFalse(DurabilityGuard.shouldBlock(true, 100, 89, 10));
        assertTrue(DurabilityGuard.shouldBlock(true, 100, 89, 11));
        assertTrue(DurabilityGuard.shouldBlock(true, 100, 90, 10));
        assertTrue(DurabilityGuard.shouldBlock(true, 100, 91, 10));
    }

    @Test
    void leavesUnselectedAndNonDamageableItemsUsable() {
        assertFalse(DurabilityGuard.shouldBlock(false, 100, 99, 10));
        assertFalse(DurabilityGuard.shouldBlock(true, 0, 0, 10));
    }
}
