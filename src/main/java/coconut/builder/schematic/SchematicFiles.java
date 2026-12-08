package coconut.builder.schematic;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Der Ordner {@code schematics/} im Spielverzeichnis - fuer Befehle und GUI. */
public final class SchematicFiles {
    private SchematicFiles() {}

    public static final String EXT = ".litematic";

    public static Path dir() {
        return FabricLoader.getInstance().getGameDir().resolve("schematics");
    }

    /** Namen ohne Endung, alphabetisch. */
    public static List<String> list() {
        List<String> out = new ArrayList<>();
        Path dir = dir();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            s.map(p -> p.getFileName().toString())
                .filter(n -> n.endsWith(EXT))
                .map(n -> n.substring(0, n.length() - EXT.length()))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .forEach(out::add);
        } catch (IOException ignored) {
        }
        return out;
    }

    /** Datei zu einem Namen - im Ordner, sonst als Pfad verstanden. Null wenn nicht vorhanden. */
    public static Path resolve(String name) {
        String n = name.trim();
        if (!n.endsWith(EXT)) n = n + EXT;
        Path p = dir().resolve(n);
        if (Files.exists(p)) return p;
        p = Path.of(n);
        return Files.exists(p) ? p : null;
    }

    public static Path target(String name) {
        return dir().resolve(name + EXT);
    }

    /** Ordner im Datei-Explorer oeffnen (legt ihn vorher an). */
    public static void openFolder() throws IOException {
        Files.createDirectories(dir());
        Util.getOperatingSystem().open(dir());
    }

    /** Macht aus Nutzereingabe einen gueltigen Dateinamen. */
    public static String safeName(String raw) {
        return raw.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
    }
}
