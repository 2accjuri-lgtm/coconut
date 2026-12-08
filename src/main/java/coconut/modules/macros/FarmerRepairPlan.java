package coconut.modules.macros;

final class FarmerRepairPlan {
    private FarmerRepairPlan() {}

    static boolean due(double remaining, int thresholdPercent, boolean miningBlockedByDurability) {
        return miningBlockedByDurability || remaining <= thresholdPercent / 100.0;
    }

    static boolean canBuyXp(boolean enabledAndDue, int shopCooldown, int freeSlots) {
        return enabledAndDue && shopCooldown == 0 && freeSlots > 0;
    }
}
