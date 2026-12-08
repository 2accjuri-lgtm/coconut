package coconut.builder.team;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.util.math.BlockPos;
import coconut.builder.config.BuilderConfig;
import coconut.builder.schematic.Schematic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Team: mehrere Bots (Spieler mit dieser Mod) teilen sich einen Bau- oder Abbaubereich. Auf jedem Client
 * steht dieselbe Namensliste ({@code /sb team Name1 Name2 ...}); mit dabei ist, wer gerade online ist
 * (Spielerliste). Nach Namen sortiert bekommt jeder einen Streifen entlang der laengeren Seite - ohne
 * Absprache, weil alle dasselbe rechnen. Geht einer offline, teilen die anderen neu auf und uebernehmen
 * seinen Rest.
 */
public final class Team {
    private Team() {}

    /** Eigener Name (klein geschrieben), null ohne Spieler. */
    public static String self() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player == null ? null : mc.player.getGameProfile().name().toLowerCase(Locale.ROOT);
    }

    /** Wer vom Team gerade mitarbeitet (online), sortiert, immer mit einem selbst. Ohne Team: nur man selbst. */
    public static List<String> active() {
        String me = self();
        List<String> out = new ArrayList<>();
        if (me == null) return out;
        out.add(me);
        List<String> team = BuilderConfig.get().team;
        if (team == null || team.isEmpty()) return out;
        List<String> online = new ArrayList<>();
        if (testOnline != null) {
            online.addAll(testOnline);
        } else {
            ClientPlayNetworkHandler net = MinecraftClient.getInstance().getNetworkHandler();
            if (net == null) return out;
            for (PlayerListEntry e : net.getPlayerList()) online.add(e.getProfile().name());
        }
        for (String name : online) {
            String n = name.toLowerCase(Locale.ROOT);
            if (!out.contains(n) && team.stream().anyMatch(t -> t.equalsIgnoreCase(n))) out.add(n);
        }
        out.sort(null);
        return out;
    }

    /** Nur fuer Selbsttests: diese Namen gelten als online (statt der Spielerliste). null = echte Liste. */
    public static java.util.Set<String> testOnline;

    /** {eigener Teil (0-basiert), Anzahl Teile}. */
    public static int[] part() {
        List<String> a = active();
        String me = self();
        return new int[] {Math.max(0, a.indexOf(me)), Math.max(1, a.size())};
    }

    /** Kurzbeschreibung fuer GUI/Meldungen, leer ohne Team. */
    public static String describe() {
        List<String> a = active();
        if (a.size() <= 1) return "";
        int[] p = part();
        return "Teil " + (p[0] + 1) + " von " + p[1] + " (" + String.join(", ", a) + ")";
    }

    /** Streifen {von, bis} (inklusive) des Bereichs [lo, hi] fuer Teil k von n - gleich lang. */
    public static int[] strip(int lo, int hi, int k, int n) {
        int len = hi - lo + 1;
        int from = lo + (int) ((long) len * k / n);
        int to = lo + (int) ((long) len * (k + 1) / n) - 1;
        return new int[] {from, Math.max(from, to)};
    }

    /**
     * Der eigene Teil einer (platzierten) Schematic: Streifen entlang der laengeren Seite, so geschnitten,
     * dass jeder ungefaehr gleich viele Bloecke bekommt. Ohne Team die ganze Schematic.
     */
    public static Schematic partOf(Schematic s) {
        int[] p = part();
        if (p[1] <= 1 || s == null || s.isEmpty()) return s;
        boolean alongX = s.maxX() - s.minX() >= s.maxZ() - s.minZ();
        TreeMap<Integer, Integer> per = new TreeMap<>();
        for (BlockPos q : s.blocks().keySet()) per.merge(alongX ? q.getX() : q.getZ(), 1, Integer::sum);
        // Jede Scheibe gehoert dem Teil, in dessen Anteil ihr erster Block faellt (von vorne gezaehlt).
        long total = s.size(), before = 0;
        java.util.Set<Integer> mine = new java.util.HashSet<>();
        for (Map.Entry<Integer, Integer> e : per.entrySet()) {
            if ((int) Math.min(p[1] - 1, before * p[1] / total) == p[0]) mine.add(e.getKey());
            before += e.getValue();
        }
        Schematic out = new Schematic(s.name());
        for (Map.Entry<BlockPos, BlockState> e : s.blocks().entrySet()) {
            if (mine.contains(alongX ? e.getKey().getX() : e.getKey().getZ())) out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    /** Kennung der jetzigen Aufteilung - aendert sie sich (jemand kommt/geht), wird neu aufgeteilt. */
    public static String key() {
        return String.join(",", active());
    }
}
