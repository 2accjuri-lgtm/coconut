package coconut.modules.macros;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FarmerRepairPlanTest {
    @Test
    void allowsAnXpPurchaseWithOneFreeSlotAndRespectsCooldown() {
        assertTrue(FarmerRepairPlan.canBuyXp(true, 0, 1));
        assertFalse(FarmerRepairPlan.canBuyXp(true, 0, 0));
        assertFalse(FarmerRepairPlan.canBuyXp(false, 0, 4));
        assertFalse(FarmerRepairPlan.canBuyXp(true, 20, 4));
    }

    @Test
    void repairIsDueAtTheConfiguredThresholdOrWhenTheGuardStopsMining() {
        assertFalse(FarmerRepairPlan.due(0.21, 20, false));
        assertTrue(FarmerRepairPlan.due(0.20, 20, false));
        assertTrue(FarmerRepairPlan.due(0.19, 20, false));
        assertTrue(FarmerRepairPlan.due(0.21, 20, true));
    }
}
