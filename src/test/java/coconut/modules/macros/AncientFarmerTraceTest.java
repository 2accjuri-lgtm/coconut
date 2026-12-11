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
    void fullFileContinuesInTheNextPartWithoutLosingRows() throws IOException {
        var trace = new AncientFarmerTrace(4096);
        var error = new AtomicReference<IOException>();
        Path first = trace.start(temp, false, Map.of(), error::set);
        for (int i = 0; i < 200; i++) trace.event("row", Map.of("n", i, "pad", "x".repeat(40)));
        trace.stop("manual", Map.of());
        trace.shutdown();

        assertNull(error.get());
        String base = first.getFileName().toString().replace(".jsonl", "");
        var parts = new java.util.ArrayList<Path>();
        parts.add(first);
        for (int n = 2; Files.exists(temp.resolve(base + "-p" + n + ".jsonl")); n++) parts.add(temp.resolve(base + "-p" + n + ".jsonl"));
        assertTrue(parts.size() > 1, "sollte in mehrere Dateien gehen");
        var rows = new java.util.ArrayList<com.google.gson.JsonObject>();
        for (Path p : parts) {
            assertTrue(Files.size(p) <= 4096, "Datei zu gross: " + Files.size(p));
            Files.readAllLines(p).forEach(line -> rows.add(JsonParser.parseString(line).getAsJsonObject()));
        }
        var numbers = rows.stream().filter(r -> r.get("event").getAsString().equals("row")).map(r -> r.get("n").getAsInt()).toList();
        assertEquals(200, numbers.size());
        for (int i = 0; i < 200; i++) assertEquals(i, numbers.get(i));
        var end = rows.getLast();
        assertEquals("writer_end", end.get("event").getAsString());
        assertFalse(end.get("file_limit_reached").getAsBoolean());
        assertEquals(parts.size(), end.get("parts").getAsInt());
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
