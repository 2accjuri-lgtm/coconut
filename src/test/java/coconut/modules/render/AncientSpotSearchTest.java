package coconut.modules.render;

import org.junit.jupiter.api.Test;

import java.util.List;

import static coconut.modules.render.AncientSpotSearch.MAX_Y;
import static coconut.modules.render.AncientSpotSearch.MIN_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AncientSpotSearchTest {
    private static final int SAMPLE_WIDTH = 25;

    @Test
    void findsABoxAcrossBothChunkEdgesAtTheHighestPossibleY() {
        int[] columns = sample(15, 16, 15, 10, 10, MAX_Y);

        assertEquals(List.of(new AncientSpotSearch.Spot(15, 16, 15, 25, 25)),
            AncientSpotSearch.findSolid(columns, SAMPLE_WIDTH));
    }

    @Test
    void rejectsAnInvalidBlockInsideTheOnlyPossibleBox() {
        int[] columns = sample(0, MIN_Y, 0, 10, 10, MIN_Y + 4);
        columns[4 * SAMPLE_WIDTH + 5] &= ~(1 << 2);

        assertEquals(List.of(), AncientSpotSearch.findSolid(columns, SAMPLE_WIDTH));
    }

    @Test
    void marksALargerRectangleWithOneOutline() {
        int[] columns = sample(1, MIN_Y, 2, 14, 12, MIN_Y + 4);

        assertEquals(List.of(new AncientSpotSearch.Spot(1, MIN_Y, 2, 15, 14)),
            AncientSpotSearch.findSolid(columns, SAMPLE_WIDTH));
    }

    @Test
    void startsAtY13AndMarksOverlappingLayersOnlyOnce() {
        int[] columns = sample(0, MIN_Y, 0, 10, 10, MAX_Y);

        assertEquals(List.of(new AncientSpotSearch.Spot(0, 13, 0, 10, 10)),
            AncientSpotSearch.findSolid(columns, SAMPLE_WIDTH));
    }

    @Test
    void rejectsNineBlockWideAreasAndFourBlockHighAreas() {
        assertEquals(List.of(), AncientSpotSearch.findSolid(sample(0, MIN_Y, 0, 9, 10, MAX_Y), SAMPLE_WIDTH));
        assertEquals(List.of(), AncientSpotSearch.findSolid(sample(0, MIN_Y, 0, 10, 10, MIN_Y + 3), SAMPLE_WIDTH));
    }

    @Test
    void marksOneLargeRectangleAcrossSeveralChunks() {
        int width = 96;
        int[] columns = sample(width, 2, MIN_Y, 14, 64, 47, MIN_Y + 4);

        assertEquals(List.of(new AncientSpotSearch.Spot(2, MIN_Y, 14, 66, 61)),
            AncientSpotSearch.findSolid(columns, width));
    }

    @Test
    void expandsTowardTheLargestValidRectangleFromTheStart() {
        int width = 64;
        int[] columns = sample(width, 0, MIN_Y, 0, 15, 40, MIN_Y + 4);
        int[] ledge = sample(width, 0, MIN_Y, 0, 25, 10, MIN_Y + 4);
        for (int i = 0; i < columns.length; i++) columns[i] |= ledge[i];

        assertEquals(new AncientSpotSearch.Spot(0, MIN_Y, 0, 15, 40),
            AncientSpotSearch.findSolid(columns, width).getFirst());
    }

    @Test
    void rejectsPartialOverlapBetweenOtherwiseValidBoxes() {
        int width = 25;
        int[] columns = sample(width, 0, MIN_Y, 0, 10, 10, MIN_Y + 4);
        int[] overlapping = sample(width, 5, 16, 5, 10, 10, MAX_Y);
        for (int i = 0; i < columns.length; i++) columns[i] |= overlapping[i];

        assertEquals(List.of(new AncientSpotSearch.Spot(0, MIN_Y, 0, 10, 10)),
            AncientSpotSearch.findSolid(columns, width));
    }

    @Test
    void mostlySolidAcceptsAFewHolesButNoLava() {
        int[] columns = sample(0, MIN_Y, 0, 10, 10, MIN_Y + 4);
        // 9 Spalten ganz offen = 45 von 500 Zellen (9 %): noch gut
        for (int i = 0; i < 9; i++) columns[i * SAMPLE_WIDTH + 3] = 0;
        assertEquals(List.of(new AncientSpotSearch.Spot(0, MIN_Y, 0, 10, 10)),
            AncientSpotSearch.findMostlySolid(columns, SAMPLE_WIDTH, 0.9));
        // eine Zelle Lava: nie
        columns[5 * SAMPLE_WIDTH + 5] = columns[5 * SAMPLE_WIDTH + 5] & ~1 | 1 << AncientSpotSearch.LAVA_SHIFT;
        assertEquals(List.of(), AncientSpotSearch.findMostlySolid(columns, SAMPLE_WIDTH, 0.9));
    }

    @Test
    void mostlySolidRejectsTooManyHolesAndReservedColumns() {
        int[] columns = sample(0, MIN_Y, 0, 10, 10, MIN_Y + 4);
        for (int i = 0; i < 10; i++) columns[i * SAMPLE_WIDTH + i] = 0; // Diagonale + 1 = 11 Spalten = 11 %
        columns[5] = 0;
        assertEquals(List.of(), AncientSpotSearch.findMostlySolid(columns, SAMPLE_WIDTH, 0.9));
        int[] full = sample(0, MIN_Y, 0, 10, 10, MIN_Y + 4);
        full[5 * SAMPLE_WIDTH + 5] = AncientSpotSearch.RESERVED; // mitten drin: jedes 90-%-Fenster enthaelt sie
        assertEquals(List.of(), AncientSpotSearch.findMostlySolid(full, SAMPLE_WIDTH, 0.9));
    }

    @Test
    void mostlySolidTakesTheDensestBoxesWithoutOverlap() {
        int[] columns = sample(0, MIN_Y, 0, 20, 10, MIN_Y + 4);
        for (int i = 0; i < 5; i++) columns[i * SAMPLE_WIDTH + 2] = 0; // Loecher in Spalte 2 (Fenster x 0..2: 95 %)
        // Das erste ganz feste Fenster (x 3..12) geht vor; danach passt keins mehr ohne Ueberlappung
        assertEquals(List.of(new AncientSpotSearch.Spot(3, MIN_Y, 0, 13, 10)),
            AncientSpotSearch.findMostlySolid(columns, SAMPLE_WIDTH, 0.9));
    }

    private static int[] sample(int x, int y, int z, int width, int depth, int maxY) {
        return sample(SAMPLE_WIDTH, x, y, z, width, depth, maxY);
    }

    private static int[] sample(int gridWidth, int x, int y, int z, int width, int depth, int maxY) {
        int[] columns = new int[gridWidth * gridWidth];
        int mask = ((1 << (maxY - y + 1)) - 1) << (y - MIN_Y);
        for (int row = z; row < z + depth; row++) {
            for (int col = x; col < x + width; col++) columns[row * gridWidth + col] = mask;
        }
        return columns;
    }
}
