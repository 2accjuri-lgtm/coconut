package coconut.builder.schematic;

/**
 * Litematicas eigenes Bit-Array. Anders als das Vanilla-Chunk-Format (ab 1.16
 * mit Polsterung pro Long) liegen die Eintraege hier <b>zusammenhaengend ueber
 * Long-Grenzen</b> gepackt, LSB-first. Verifiziert gegen die litemapy-Referenz.
 */
public final class LitematicaBitArray {
    private final long[] longs;
    private final int bitsPerEntry;
    private final long mask;

    public LitematicaBitArray(int bitsPerEntry, long[] longs) {
        this.bitsPerEntry = bitsPerEntry;
        this.longs = longs;
        this.mask = (1L << bitsPerEntry) - 1L;
    }

    /** Palettenindex am linearen Feldindex {@code index}. */
    public int get(long index) {
        long startOffset = index * (long) bitsPerEntry;
        int startArrIndex = (int) (startOffset >> 6);
        int endArrIndex = (int) (((index + 1L) * bitsPerEntry - 1L) >> 6);
        int startBitOffset = (int) (startOffset & 0x3FL);

        if (startArrIndex == endArrIndex) {
            return (int) ((longs[startArrIndex] >>> startBitOffset) & mask);
        }
        int endOffset = 64 - startBitOffset;
        return (int) (((longs[startArrIndex] >>> startBitOffset) | (longs[endArrIndex] << endOffset)) & mask);
    }

    /** Kleinste Bitzahl pro Eintrag fuer eine Palette dieser Groesse (min. 2). */
    public static int bitsFor(int paletteSize) {
        int bits = 2;
        while ((1 << bits) < paletteSize) bits++;
        return bits;
    }
}
