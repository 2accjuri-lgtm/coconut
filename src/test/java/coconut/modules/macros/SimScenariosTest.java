package coconut.modules.macros;

import coconut.modules.macros.SimWorld.Kind;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Function;

/**
 * Die zehn Szenarien aus docs/ancient-farmer/02-loesungen.md, je mehrere Zufallswelten. Laeuft nur mit
 * {@code ./gradlew simTest --offline} (Tag "sim"); Bericht in build/sim/report.txt.
 * <p>
 * Optionen: -Dsim.only=Name (Teil des Namens), -Dsim.minutes=60, -Dsim.seeds=3.
 */
@Tag("sim")
class SimScenariosTest {
    private static final int Y = 15;

    @Test
    void runAll() throws IOException {
        String only = System.getProperty("sim.only", "");
        int minutes = Integer.getInteger("sim.minutes", 60);
        int seeds = Integer.getInteger("sim.seeds", 3);
        Path out = Path.of(System.getProperty("sim.out", "build/sim"));
        Files.createDirectories(out);
        StringBuilder report = new StringBuilder();
        List<SimRun.Result> all = new ArrayList<>();
        for (var entry : list()) {
            String name = entry.name();
            if (!only.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(only.toLowerCase(Locale.ROOT))) continue;
            for (int s = 1; s <= seeds; s++) {
                SimRun.Scenario sc = entry.make().apply((long) s * 1_000_003L + name.hashCode());
                sc.minutes = minutes;
                long started = System.nanoTime();
                SimRun.Result r = new SimRun(sc).run();
                r.name = name + " #" + s;
                String text = r + String.format(Locale.ROOT, "   (Laufzeit %.1f s)%n", (System.nanoTime() - started) / 1e9);
                System.out.print(text);
                report.append(text);
                all.add(r);
                Files.writeString(out.resolve("report.txt"), report);
            }
        }
        report.append(summary(all));
        System.out.print(summary(all));
        Files.writeString(out.resolve("report.txt"), report);
    }

    private static String summary(List<SimRun.Result> all) {
        StringBuilder b = new StringBuilder("\n== Uebersicht\n");
        b.append(String.format(Locale.ROOT, "%-34s %7s %6s %6s %6s %6s %5s %5s %7s%n", "Szenario", "Debr/h", "gesehn", "verp.", "Pause", ">=2min", "rtp", "Lava", "max ms"));
        for (SimRun.Result r : all) {
            b.append(String.format(Locale.ROOT, "%-34s %7.1f %6d %6d %5.0fs %6d %5d %5d %7.1f%n", r.name, r.perHour(), r.seenReal, r.missed,
                r.longestIdle / 20.0, r.hangs120, r.rtps, r.lavaEntries, r.maxTickMs));
        }
        return b.toString();
    }

    record Entry(String name, Function<Long, SimRun.Scenario> make) {}

    static List<Entry> list() {
        return List.of(
            new Entry("01 dicht 10%", seed -> new SimRun.Scenario("dicht", SimNether.Params.of(seed, 0.10).air(0.10, 0.05))),
            new Entry("02 Krater 50%", seed -> new SimRun.Scenario("krater50", SimNether.Params.of(seed, 0.50))),
            new Entry("03 Krater 70%", seed -> new SimRun.Scenario("krater70", SimNether.Params.of(seed, 0.70).air(0.70, 0.12))),
            new Entry("04 gemischt Inseln", seed -> new SimRun.Scenario("gemischt", SimNether.Params.of(seed, 0.45).air(0.45, 0.42))),
            new Entry("05 Lavasee", SimScenariosTest::lavaLake),
            new Entry("06 Seelensand-Tal", seed -> new SimRun.Scenario("seelensand", SimNether.Params.of(seed, 0.45).soulSand(4, 2))),
            new Entry("07 Gruben und Klippen", SimScenariosTest::pits),
            new Entry("08 Server setzt zurueck", SimScenariosTest::resets),
            new Entry("09 falsches Magma", seed -> {
                var sc = new SimRun.Scenario("magma", SimNether.Params.of(seed, 0.5));
                sc.shape = w -> w.fakeMagma = 0.04;
                return sc;
            }),
            new Entry("10 schwieriges Debris", SimScenariosTest::hardDebris));
    }

    /** Lavasee auf Tunnelhoehe (Ufer rundum) und Lavafaelle von der Decke. */
    private static SimRun.Scenario lavaLake(long seed) {
        var sc = new SimRun.Scenario("lavasee", SimNether.Params.of(seed, 0.4).lava(2.0, 0.5));
        sc.shape = w -> {
            Random r = new Random(seed);
            for (int lake = 0; lake < 6; lake++) {
                int cx = -100 + r.nextInt(200), cz = -100 + r.nextInt(200), rad = 8 + r.nextInt(12);
                for (int x = cx - rad; x <= cx + rad; x++) {
                    for (int z = cz - rad; z <= cz + rad; z++) {
                        if ((x - cx) * (x - cx) + (z - cz) * (z - cz) > rad * rad) continue;
                        for (int y = Y - 4; y <= Y + 5; y++) w.put(x, y, z, y <= Y ? Kind.LAVA : Kind.AIR);
                    }
                }
            }
            for (int fall = 0; fall < 60; fall++) {
                int x = -120 + r.nextInt(240), z = -120 + r.nextInt(240);
                for (int y = Y + 8; y >= 1 && w.truth(x, y, z) != Kind.LAVA; y--) {
                    if (w.truth(x, y, z) == Kind.AIR || y >= Y + 6) w.put(x, y, z, Kind.LAVA);
                    else break;
                }
            }
            w.initialReveal();
        };
        return sc;
    }

    /** Gruben 1-6 tiefer und Klippen 1-6 hoeher als die Tunnelhoehe; Start unten in einer Grube (A16). */
    private static SimRun.Scenario pits(long seed) {
        var sc = new SimRun.Scenario("gruben", SimNether.Params.of(seed, 0.3));
        sc.shape = w -> {
            Random r = new Random(seed);
            for (int i = 0; i < 70; i++) {
                int cx = -130 + r.nextInt(260), cz = -130 + r.nextInt(260), sx = 3 + r.nextInt(6), sz = 3 + r.nextInt(6);
                int floor = i == 0 ? Y - 4 : Y + (r.nextBoolean() ? -(1 + r.nextInt(6)) : 1 + r.nextInt(6));
                if (i == 0) {
                    cx = 0;
                    cz = 0;
                }
                for (int x = cx; x < cx + sx; x++) {
                    for (int z = cz; z < cz + sz; z++) {
                        for (int y = floor; y <= Y + 8; y++) w.put(x, y, z, Kind.AIR);
                        if (r.nextInt(5) == 0) w.put(x, floor - 1, z, Kind.SOUL_SAND);
                        if (r.nextInt(9) == 0) w.put(x, floor, z, Kind.NETHERRACK); // Stufe
                    }
                }
                if (r.nextBoolean()) w.put(cx - 1, floor + 1, cz, Kind.GRAVEL);
            }
            w.initialReveal();
        };
        sc.start = new BlockPos(2, Y - 4, 2);
        return sc;
    }

    /** 20 % aller Abbauten setzt der Server zurueck; dazu eine Schutzzone 40x40, in der jeder Abbau zurueckgeht. */
    private static SimRun.Scenario resets(long seed) {
        var sc = new SimRun.Scenario("zurueck", SimNether.Params.of(seed, 0.4));
        Random r = new Random(seed);
        sc.rules = e -> e.protectedBlock = p -> Math.abs(p.getX()) < 20 && Math.abs(p.getZ()) < 20 || r.nextDouble() < 0.2;
        sc.start = null;
        sc.shape = w -> {
            for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) for (int y = Y; y <= Y + 2; y++) w.put(x, y, z, Kind.AIR);
            w.put(0, Y - 1, 0, Kind.NETHERRACK);
            w.initialReveal();
        };
        sc.start = new BlockPos(0, Y, 0);
        return sc;
    }

    /** Debris neben Lava, an der Decke, unter dem Fuss, hinter Kies, in einer Wand - rund um den Start. */
    private static SimRun.Scenario hardDebris(long seed) {
        var sc = new SimRun.Scenario("schwierig", SimNether.Params.of(seed, 0.35));
        sc.shape = w -> {
            Random r = new Random(seed);
            for (int i = 0; i < 40; i++) {
                int x = -60 + r.nextInt(120), z = -60 + r.nextInt(120);
                // kleine Hoehle auf Tunnelhoehe, darin das Debris an einer schwierigen Stelle
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int y = Y; y <= Y + 1; y++) w.put(x + dx, y, z + dz, Kind.AIR);
                switch (i % 5) {
                    case 0 -> { w.put(x + 2, Y, z, Kind.DEBRIS); w.put(x + 3, Y, z, Kind.LAVA); }
                    case 1 -> w.put(x, Y + 2, z, Kind.DEBRIS);
                    case 2 -> w.put(x, Y - 1, z, Kind.DEBRIS);
                    case 3 -> { w.put(x + 2, Y + 1, z, Kind.DEBRIS); w.put(x + 2, Y + 2, z, Kind.GRAVEL); }
                    default -> w.put(x, Y, z + 2, Kind.DEBRIS);
                }
            }
            w.initialReveal();
        };
        return sc;
    }
}
