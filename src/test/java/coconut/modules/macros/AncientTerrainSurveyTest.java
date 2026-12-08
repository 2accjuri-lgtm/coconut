package coconut.modules.macros;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AncientTerrainSurveyTest {
    @Test
    void distinguishesSafeFloorFromLavaInTheTravelDirections() {
        BlockPos feet = new BlockPos(-16, 15, 15);
        var result = AncientTerrainSurvey.sample(feet, cell -> {
            if (cell.equals(feet.north().down())) return AncientTerrainSurvey.Cell.LAVA;
            if (cell.getY() < feet.getY()) return AncientTerrainSurvey.Cell.ROCK;
            return AncientTerrainSurvey.Cell.OPEN;
        }, feet::equals);
        assertEquals(75, result.get("open"));
        assertEquals(50, result.get("rock"));
        assertEquals(1, result.get("safe_stands"));
        assertEquals(1, result.get("safe_in_band"));
        var directions = (Map<?, ?>) result.get("directions");
        assertEquals("l..r..r..", directions.get("north"));
        assertEquals("r..r..r..", directions.get("south"));
    }
}
