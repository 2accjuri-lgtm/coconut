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

    private AncientSpotSearch() {}

    // Each column stores one bit per eligible block, starting at MIN_Y.
    static List<Spot> find(int[] columns, int width) {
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
