package coconut.modules.macros;

final class AncientDescentProgress {
    private static final int RECOVERY_TICKS = 160;
    private int bestDistance = Integer.MAX_VALUE;
    private int failedAt = -1;

    void reset() {
        bestDistance = Integer.MAX_VALUE;
        failedAt = -1;
    }

    void observe(int y) {
        int distance = AncientRockSearch.preferredDistance(y);
        if (distance < bestDistance) {
            bestDistance = distance;
            failedAt = -1;
        }
    }

    boolean exhausted(int age, int y) {
        observe(y);
        if (failedAt < 0) failedAt = age;
        return age - failedAt >= RECOVERY_TICKS;
    }
}
