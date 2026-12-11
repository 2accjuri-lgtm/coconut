package coconut.modules.render;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class AncientSpotSearch {
    static final int MIN_Y = 13;
    static final int MAX_Y = 20;
    static final int HEIGHT = 5;
    private static final int MIN_WIDTH = 10;
    private static final int HEIGHT_MASK = (1 << HEIGHT) - 1;
    /** Ab diesem Bit steht je Hoehe, ob dort Lava ist (darunter: fest). */
    static final int LAVA_SHIFT = 8;
    /** Spalte gehoert schon zu einem Kasten (sichtbar oder besucht) - nicht nochmal vergeben. */
    static final int RESERVED = 1 << 30;
    /**
     * "Fast fest" (B2): Anteil fester Bloecke, den ein 10x10x5-Kasten mindestens braucht; Lava nie. 1 = komplett fest
     * (wie frueher: im gesprengten Nether gibt es so kaum Kaesten). Fuer den Simulator-Vergleich nicht final.
     */
    static double solidShare = 1;

    private AncientSpotSearch() {}

    static List<Spot> find(int[] columns, int width) {
        return solidShare >= 1 ? findSolid(columns, width) : findMostlySolid(columns, width, solidShare);
    }

    /**
     * Kaesten 10x10x5 mit mindestens {@code share} festen Bloecken und ohne Lava, die dichtesten zuerst, ohne
     * Ueberlappung (auch nicht mit schon gefundenen - deren Spalten sind 0 und werden nie wieder genommen).
     */
    static List<Spot> findMostlySolid(int[] columns, int width, double share) {
        List<Spot> spots = new ArrayList<>();
        if (width < MIN_WIDTH) return spots;
        int need = (int) Math.ceil(share * MIN_WIDTH * MIN_WIDTH * HEIGHT);
        boolean[] used = new boolean[columns.length];
        for (int i = 0; i < columns.length; i++) used[i] = (columns[i] & RESERVED) != 0;
        int w1 = width + 1;
        int[] solid = new int[w1 * w1], lava = new int[w1 * w1];
        List<int[]> candidates = new ArrayList<>();
        for (int y = MIN_Y; y + HEIGHT - 1 <= MAX_Y; y++) {
            int heightMask = HEIGHT_MASK << (y - MIN_Y);
            for (int z = 0; z < width; z++) {
                for (int x = 0; x < width; x++) {
                    int c = columns[z * width + x];
                    int i = (z + 1) * w1 + x + 1;
                    solid[i] = Integer.bitCount(c & heightMask) + solid[i - 1] + solid[i - w1] - solid[i - w1 - 1];
                    lava[i] = Integer.bitCount((c >>> LAVA_SHIFT) & heightMask) + lava[i - 1] + lava[i - w1] - lava[i - w1 - 1];
                }
            }
            for (int z = 0; z + MIN_WIDTH <= width; z++) {
                for (int x = 0; x + MIN_WIDTH <= width; x++) {
                    int s = window(solid, w1, x, z);
                    if (s >= need && window(lava, w1, x, z) == 0) candidates.add(new int[] {s, x, y, z});
                }
            }
        }
        // Dichte in 5-%-Stufen (25 von 500 Bloecken), dann nahe Y15, dann der Lage nach: so liegen gleich gute Kaesten
        // Kante an Kante, statt dass ein versetzter Kasten zwei moegliche blockiert
        candidates.sort((a, b) -> a[0] / 25 != b[0] / 25 ? Integer.compare(b[0] / 25, a[0] / 25)
            : a[2] != b[2] ? Integer.compare(Math.abs(a[2] - 15), Math.abs(b[2] - 15))
            : a[3] != b[3] ? Integer.compare(a[3], b[3]) : Integer.compare(a[1], b[1]));
        for (int[] c : candidates) {
            int x = c[1], z = c[3];
            if (!free(used, width, x, z)) continue;
            for (int row = z; row < z + MIN_WIDTH; row++) Arrays.fill(used, row * width + x, row * width + x + MIN_WIDTH, true);
            spots.add(new Spot(x, c[2], z, x + MIN_WIDTH, z + MIN_WIDTH));
        }
        return spots;
    }

    private static int window(int[] sum, int w1, int x, int z) {
        int x2 = x + MIN_WIDTH, z2 = z + MIN_WIDTH;
        return sum[z2 * w1 + x2] - sum[z * w1 + x2] - sum[z2 * w1 + x] + sum[z * w1 + x];
    }

    private static boolean free(boolean[] used, int width, int x, int z) {
        for (int row = z; row < z + MIN_WIDTH; row++) {
            for (int col = x; col < x + MIN_WIDTH; col++) if (used[row * width + col]) return false;
        }
        return true;
    }

    // Each column stores one bit per eligible block, starting at MIN_Y.
    static List<Spot> findSolid(int[] columns, int width) {
        List<Spot> spots = new ArrayList<>();
        int[] remaining = columns.clone();
        int[] rowRuns = new int[columns.length];

        for (int y = MIN_Y; y + HEIGHT - 1 <= MAX_Y; y++) {
            int heightMask = HEIGHT_MASK << (y - MIN_Y);
            for (int z = 0; z < width; z++) {
                int run = 0;
                for (int x = width - 1; x >= 0; x--) {
                    int index = z * width + x;
                    run = (remaining[index] & heightMask) == heightMask ? run + 1 : 0;
                    rowRuns[index] = run;
                }
            }

            for (int z = 0; z <= width - MIN_WIDTH; z++) {
                for (int x = 0; x <= width - MIN_WIDTH; x++) {
                    if (rowRuns[z * width + x] < MIN_WIDTH) continue;

                    Spot spot = largestFrom(rowRuns, width, x, y, z);
                    if (spot == null) continue;

                    spots.add(spot);
                    reserve(remaining, rowRuns, width, spot);
                }
            }
        }

        return spots;
    }

    private static Spot largestFrom(int[] rowRuns, int width, int x, int y, int z) {
        int rowWidth = width - x;
        int bestArea = 0;
        int bestWidth = 0;
        int bestDepth = 0;

        for (int row = z; row < width; row++) {
            rowWidth = Math.min(rowWidth, rowRuns[row * width + x]);
            if (rowWidth < MIN_WIDTH) break;

            int depth = row - z + 1;
            int area = rowWidth * depth;
            if (depth >= MIN_WIDTH && area > bestArea) {
                bestArea = area;
                bestWidth = rowWidth;
                bestDepth = depth;
            }
        }

        return bestArea == 0 ? null : new Spot(x, y, z, x + bestWidth, z + bestDepth);
    }

    private static void reserve(int[] remaining, int[] rowRuns, int width, Spot spot) {
        for (int z = spot.z(); z < spot.maxZ(); z++) {
            int start = z * width;
            Arrays.fill(remaining, start + spot.x(), start + spot.maxX(), 0);
            Arrays.fill(rowRuns, start + spot.x(), start + spot.maxX(), 0);

            // Runs starting to the left now stop at this outline.
            for (int x = spot.x() - 1; x >= 0 && rowRuns[start + x] > 0; x--) {
                rowRuns[start + x] = spot.x() - x;
            }
        }
    }

    record Spot(int x, int y, int z, int maxX, int maxZ) {}
}
