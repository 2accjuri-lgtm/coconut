package coconut.modules.macros;

import coconut.modules.macros.SimWorld.Kind;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * "Jedes Debris holen", Fall fuer Fall: eine kleine Hoehle in festem Netherrack, darin ein Debris an einer schwierigen
 * Stelle, der Bot startet 6 Bloecke daneben. Nach 3 min muss es abgebaut und aufgehoben sein.
 */
class SimCasesTest {
    private static final int Y = 15, CX = 8;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"lava_dahinter", "decke", "unter_dem_boden", "kies_darueber", "in_der_wand", "lava_darueber",
        "lava_darunter", "schwebend_im_krater", "schwebend_hoch"})
    void minesAndCollectsTheDebris(String which) {
        SimRun.Scenario sc = new SimRun.Scenario(which, SimNether.Params.of(1, 0));
        sc.minutes = 3;
        sc.start = new BlockPos(2, Y, 0);
        BlockPos[] debris = new BlockPos[1];
        sc.shape = w -> {
            for (int x = w.x0; x < w.x0 + w.sx; x++) {
                for (int z = w.z0; z < w.z0 + w.sz; z++) {
                    for (int y = 0; y < w.sy; y++) w.put(x, y, z, y <= 2 ? Kind.BEDROCK : Kind.NETHERRACK);
                }
            }
            w.put(2, Y, 0, Kind.AIR);
            w.put(2, Y + 1, 0, Kind.AIR);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int y = Y; y <= Y + 1; y++) w.put(CX + dx, y, dz, Kind.AIR);
            BlockPos d = switch (which) {
                case "lava_dahinter" -> { w.put(CX + 3, Y, 0, Kind.LAVA); yield new BlockPos(CX + 2, Y, 0); }
                case "decke" -> new BlockPos(CX, Y + 2, 0);
                case "unter_dem_boden" -> new BlockPos(CX, Y - 1, 0);
                case "kies_darueber" -> { w.put(CX + 2, Y + 2, 0, Kind.GRAVEL); yield new BlockPos(CX + 2, Y + 1, 0); }
                // Eingeschlossene Lava (neben offener Hoehle waere sie laengst ausgelaufen)
                case "lava_darueber" -> { w.put(CX + 3, Y + 1, 0, Kind.LAVA); yield new BlockPos(CX + 3, Y, 0); }
                case "lava_darunter" -> { w.put(CX, Y - 2, 0, Kind.LAVA); yield new BlockPos(CX, Y - 1, 0); }
                // Nach Sprengungen: Debris haengt frei in der Luft, Boden des Kraters weiter unten
                case "schwebend_im_krater", "schwebend_hoch" -> {
                    for (int x = CX - 3; x <= CX + 3; x++) for (int z = -3; z <= 3; z++) for (int y = Y; y <= Y + 6; y++) w.put(x, y, z, Kind.AIR);
                    yield new BlockPos(CX, which.equals("schwebend_hoch") ? Y + 4 : Y + 3, 0);
                }
                default -> new BlockPos(CX, Y, 2);
            };
            w.put(d.getX(), d.getY(), d.getZ(), Kind.DEBRIS);
            debris[0] = d;
            w.initialReveal();
        };
        SimRun run = new SimRun(sc);
        SimRun.Result r = run.run();
        String detail = which + ": " + r;
        assertEquals(0, r.missed, detail);
        assertEquals(1, r.debrisCollected, detail);
    }
}
