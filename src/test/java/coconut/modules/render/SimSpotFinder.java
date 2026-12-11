package coconut.modules.render;

import net.minecraft.util.math.Box;

import java.util.ArrayList;
import java.util.List;

import static coconut.modules.render.AncientSpotSearch.HEIGHT;
import static coconut.modules.render.AncientSpotSearch.LAVA_SHIFT;
import static coconut.modules.render.AncientSpotSearch.MAX_Y;
import static coconut.modules.render.AncientSpotSearch.MIN_Y;

/**
 * Der Ancient Spot Finder fuer den Simulator: dieselbe Suche und dieselbe Verfolgung wie im Spiel, nur ueber die
 * Client-Sicht des Simulators statt ueber Minecraft-Chunks. Wie im Spiel braucht die Umfrage nach einem Chunkwechsel
 * etwas Zeit (2 Chunks je Tick, 81 Chunks).
 */
public final class SimSpotFinder {
    public interface View {
        /** Luft oder Lava (zaehlt nicht als fest). */
        boolean open(int x, int y, int z);
        boolean lava(int x, int y, int z);
        boolean loaded(int chunkX, int chunkZ);
    }

    private static final int RADIUS = 4;
    private static final int WIDTH = (2 * RADIUS + 1) * 16;
    private static final int SURVEY_TICKS = 41;
    private static final int RESCAN_TICKS = 40;

    private final AncientSpotTracker tracker = new AncientSpotTracker();
    private int cx = Integer.MIN_VALUE, cz, since, sinceScan;
    private Box player = new Box(0, 0, 0, 0, 0, 0);

    /** Wie im Spiel einstellbar (nur fuer den Vergleich im Simulator): 1 = komplett fest. */
    public static void solidShare(double share) {
        AncientSpotSearch.solidShare = share;
    }

    public void clear() {
        tracker.clear();
        cx = Integer.MIN_VALUE;
    }

    public void tick(View view, Box playerBox) {
        player = playerBox;
        int pcx = (int) Math.floor(playerBox.getCenter().x) >> 4, pcz = (int) Math.floor(playerBox.getCenter().z) >> 4;
        tracker.update(spot -> view.loaded(spot.x() >> 4, spot.z() >> 4), this::inside);
        if (pcx != cx || pcz != cz) {
            cx = pcx;
            cz = pcz;
            since = 0;
            sinceScan = RESCAN_TICKS;
        }
        since++;
        if (since < SURVEY_TICKS || ++sinceScan < RESCAN_TICKS) return;
        sinceScan = 0;
        int ox = (cx - RADIUS) * 16, oz = (cz - RADIUS) * 16;
        int[] columns = new int[WIDTH * WIDTH];
        for (int z = 0; z < WIDTH; z++) {
            for (int x = 0; x < WIDTH; x++) {
                if (!view.loaded((ox + x) >> 4, (oz + z) >> 4)) continue;
                int mask = 0;
                for (int y = MIN_Y; y <= MAX_Y; y++) {
                    if (view.lava(ox + x, y, oz + z)) mask |= 1 << (y - MIN_Y + LAVA_SHIFT);
                    if (!view.open(ox + x, y, oz + z)) mask |= 1 << (y - MIN_Y);
                }
                columns[z * WIDTH + x] = mask;
            }
        }
        tracker.discover(columns, WIDTH, ox, oz, this::inside);
    }

    public boolean ready() {
        return since >= SURVEY_TICKS;
    }

    public List<Box> spots() {
        List<Box> out = new ArrayList<>();
        for (var spot : tracker.visible()) out.add(box(spot));
        var here = tracker.visitedAt(this::inside);
        if (here != null) out.add(box(here));
        return out;
    }

    private boolean inside(AncientSpotSearch.Spot s) {
        return player.intersects(s.x(), s.y(), s.z(), s.maxX(), s.y() + HEIGHT, s.maxZ());
    }

    private static Box box(AncientSpotSearch.Spot s) {
        return new Box(s.x(), s.y(), s.z(), s.maxX(), s.y() + HEIGHT, s.maxZ());
    }
}
