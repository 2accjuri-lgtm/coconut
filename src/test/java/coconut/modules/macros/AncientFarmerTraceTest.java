package coconut.modules.macros;

import com.google.gson.JsonParser;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AncientFarmerTraceTest {
    @TempDir Path temp;

    @Test
    void writesACompleteRunWithTickBreakdownAndCleanEnd() throws IOException {
        var trace = new AncientFarmerTrace();
        var error = new AtomicReference<IOException>();
        Path path = trace.start(temp, false, Map.of("pickaxe_mode", "Auto"), error::set);
        long now = trace.beginTick();
        trace.work("mining");
        trace.finishTick(now, "FARM", () -> Map.of());
        trace.event("block_finished", Map.of("debris", true));
        trace.stop("manual", Map.of("harvested", 1));
        trace.shutdown();

        assertNull(error.get());
        var rows = Files.readAllLines(path).stream()
            .map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
        assertEquals("session_start", rows.getFirst().get("event").getAsString());
        assertEquals("writer_end", rows.getLast().get("event").getAsString());
        assertEquals(0, rows.getLast().get("lost_rows").getAsInt());
        assertTrue(rows.stream().allMatch(row -> row.get("session").equals(rows.getFirst().get("session"))));
        var sample = rows.stream().filter(row -> row.get("event").getAsString().equals("sample")).findFirst().orElseThrow();
        assertEquals(1, sample.getAsJsonObject("activity").get("mining").getAsInt());
        assertEquals(1, sample.get("harvested").getAsInt());
    }

    @Test
    void coordinatesAreOnlyIncludedWhenEnabled() {
        var trace = new AncientFarmerTrace();
        Map<String, Object> fields = new LinkedHashMap<>();
        trace.position(fields, "feet", new BlockPos(12, 16, -24));
        assertFalse(fields.containsKey("feet"));
        trace.coordinates(true);
        trace.position(fields, "feet", new BlockPos(12, 16, -24));
        assertEquals(java.util.List.of(12, 16, -24), fields.get("feet"));
    }
}
