package coconut.modules.macros;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientFarmerMotionTest {
    @Test
    void comparesYawAcrossTheWrapWithoutInventingAFullTurn() {
        assertEquals(2, AncientFarmerMotion.angleDelta(-179, 179));
        assertEquals(-2, AncientFarmerMotion.angleDelta(179, -179));
        assertEquals(10, AncientFarmerMotion.angleDelta(730, 0));
    }

    @Test
    void aStallRequiresAppliedInputGroundContactAndComparablePositions() {
        assertTrue(AncientFarmerMotion.isStallTick(true, true, true, 0.014));
        assertFalse(AncientFarmerMotion.isStallTick(true, true, true, 0.2));
        assertFalse(AncientFarmerMotion.isStallTick(false, true, true, 0));
        assertFalse(AncientFarmerMotion.isStallTick(true, false, true, 0));
        assertFalse(AncientFarmerMotion.isStallTick(true, true, false, 0));
    }
}
