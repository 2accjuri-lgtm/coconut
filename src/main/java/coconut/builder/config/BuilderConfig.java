package coconut.builder.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import coconut.builder.BuilderCore;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Die wenigen Einstellungen des Builders, gespeichert ueber die Coconut-Module (siehe BuilderSettings).
 *
 * <p>Bewusst knapp: nur, was man wirklich umschalten will. Alles andere (Farben,
 * Deckkraft, Laufweite zur Kiste, Hilfsbloecke ...) ist fest eingestellt. Die GUI
 * zeigt genau diese Felder; {@code /sb set <name> <wert>} geht per Reflection auf
 * dieselben Felder.
 */
public final class BuilderConfig {
    public enum BuildMode {
        /** Laeuft selbst, holt Material, raeumt auf. */
        FULL_AUTO("Alles automatisch"),
        /** Setzt nur, was in Reichweite liegt - du laeufst selbst. */
        SEMI_AUTO("Nur setzen, du läufst");

        public final String label;

        BuildMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // ------------------------------------------------------------------ Bauen
    public BuildMode buildMode = BuildMode.FULL_AUTO;
    /** Falsche Bloecke an Zielpositionen abbauen und richtig neu setzen. */
    public boolean replaceWrong = true;
    /** Vor dem Bauen alles im Bereich abbauen, was dort nicht hingehoert. */
    public boolean mineOut = false;
    /** Nur bestimmte Ebenen bauen ({@link #layerNumber} bis {@link #layerTo}) und dann aufhoeren. */
    public boolean singleLayer = false;
    /** Erste Ebene bei {@link #singleLayer}: 1 = unterste Ebene der Schematic. */
    public int layerNumber = 1;
    /** Letzte Ebene bei {@link #singleLayer} (kleiner als die erste = nur die erste). */
    public int layerTo = 1;

    // ------------------------------------------------------------------ Abbau (Area-Miner)
    public enum MineMode {
        /** Spitzhacke, die auf dem Server 3x3 abbaut: je 3 Schichten als Tunnel mit 3x3-Querschnitten. */
        GRID_3X3("3x3-Spitzhacke"),
        /** Block fuer Block mit dem jeweils besten Werkzeug. */
        NORMAL("Block für Block");

        public final String label;

        MineMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public MineMode mineMode = MineMode.GRID_3X3;
    /** Werkzeug vor dem Kaputtgehen mit XP-Flaschen reparieren (Mending). */
    public boolean autoMend = true;
    /** Beim Abbauen mit vollem Inventar Unnoetiges per /sell verkaufen (HugoSMP; Geld fuer XP-Flaschen & Co.). */
    public boolean sellWhenFull = true;
    /** Beim Abbauen mit vollem Inventar Bruchstein, Erde & Co. wegwerfen (ein Stapel bleibt fuers Ueberbruecken). */
    public boolean dropJunk = true;
    /** Abbau: Lava und Wasser, die in das Loch liefen, vorher mit einem Block zubauen (Seen/Hoehlen trocknen aus). */
    public boolean sealFluids = true;

    // ------------------------------------------------------------------ Team
    /** Namen der Bots, die sich Bau/Abbau teilen (auf jedem Client dieselbe Liste; leer = allein). */
    public java.util.List<String> team = new java.util.ArrayList<>();

    // ------------------------------------------------------------------ Kisten
    /** Fehlt Material, zu den markierten Kisten laufen und nachfuellen. */
    public boolean restockWhenEmpty = true;
    /** Dabei alles, was nicht mehr gebraucht wird, in die Kiste legen. */
    public boolean stockpileInChests = true;

    // ------------------------------------------------------------------ Vorschau
    public boolean showPreview = true;
    /** Nur die unterste Ebene zeigen, auf der noch etwas fehlt. */
    public boolean onlyCurrentLayer = false;
    /** Fehlende Bloecke auch durch Waende sehen. */
    public boolean seeThroughWalls = false;
    public int previewRange = 48;

    public static final int PREVIEW_RANGE_MIN = 16;
    public static final int PREVIEW_RANGE_MAX = 96;

    // ------------------------------------------------------------------ Laden/Speichern

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static BuilderConfig instance;

    public static BuilderConfig get() {
        if (instance == null) instance = load();
        return instance;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("autobuilder.json");
    }

    private static BuilderConfig load() {
        // Gespeichert wird in den Coconut-Einstellungen der Module (BuilderSettings) - hier nur Standardwerte.
        return new BuilderConfig();
    }

    /**
     * Einmalig: Einstellungen der frueheren eigenstaendigen Mod ({@code config/autobuilder.json}) in die
     * Coconut-Module uebernehmen. Danach liegt eine Marke in {@code coconut/builder/}, die Datei bleibt.
     */
    public static void migrateLegacy() {
        Path marker = coconut.Coconut.FOLDER.resolve("builder").resolve(".einstellungen-uebernommen");
        if (Files.exists(marker) || !Files.exists(file())) return;
        try (Reader r = Files.newBufferedReader(file())) {
            BuilderConfig old = GSON.fromJson(r, BuilderConfig.class);
            if (old != null) {
                old.clamp();
                instance = old;
                coconut.modules.builder.BuilderSettings.pull();
                coconut.builder.BuilderCore.LOG.info("[Builder] Einstellungen aus autobuilder.json übernommen");
            }
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, "autobuilder.json wurde übernommen");
        } catch (Exception e) {
            coconut.builder.BuilderCore.LOG.warn("[Builder] autobuilder.json nicht übernommen: {}", e.toString());
        }
    }

    private void clamp() {
        if (buildMode == null) buildMode = BuildMode.FULL_AUTO;
        if (mineMode == null) mineMode = MineMode.GRID_3X3;
        if (team == null) team = new java.util.ArrayList<>();
        previewRange = Math.max(PREVIEW_RANGE_MIN, Math.min(PREVIEW_RANGE_MAX, previewRange));
    }

    /** Aenderung aus dem Builder-Fenster in die Coconut-Einstellungen uebernehmen (die speichern). */
    public void save() {
        clamp();
        coconut.modules.builder.BuilderSettings.pull();
    }

    // ------------------------------------------------------------------ Reflection-Zugriff (/sb set)

    /** Namen aller einstellbaren Felder (fuer Tab-Vervollstaendigung und Liste). */
    public static List<String> keys() {
        List<String> out = new ArrayList<>();
        for (Field f : BuilderConfig.class.getDeclaredFields()) {
            if (settable(f)) out.add(f.getName());
        }
        return out;
    }

    private static boolean settable(Field f) {
        int m = f.getModifiers();
        Class<?> t = f.getType();
        return Modifier.isPublic(m) && !Modifier.isStatic(m) && (t.isPrimitive() || t.isEnum() || t == String.class);
    }

    private static Field field(String key) {
        for (Field f : BuilderConfig.class.getDeclaredFields()) {
            if (settable(f) && f.getName().equalsIgnoreCase(key)) return f;
        }
        return null;
    }

    public String describe(String key) {
        Field f = field(key);
        if (f == null) return null;
        try {
            return f.getName() + " = " + f.get(this);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    /** Setzt ein Feld aus Text. Liefert eine Fehlermeldung oder null bei Erfolg. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public String set(String key, String raw) {
        Field f = field(key);
        if (f == null) return "unbekannte Einstellung: " + key;
        String v = raw.trim();
        try {
            Class<?> t = f.getType();
            if (t == boolean.class) {
                if (v.equalsIgnoreCase("on") || v.equalsIgnoreCase("an")) v = "true";
                if (v.equalsIgnoreCase("off") || v.equalsIgnoreCase("aus")) v = "false";
                if (!v.equalsIgnoreCase("true") && !v.equalsIgnoreCase("false")) return "erwarte true/false";
                f.setBoolean(this, Boolean.parseBoolean(v));
            } else if (t == int.class) {
                f.setInt(this, Integer.parseInt(v));
            } else if (t.isEnum()) {
                f.set(this, Enum.valueOf((Class<Enum>) t, v.toUpperCase(Locale.ROOT).replace('-', '_')));
            } else {
                return "Typ nicht unterstuetzt: " + t.getSimpleName();
            }
        } catch (IllegalArgumentException e) {
            return "ungueltiger Wert fuer " + f.getName() + ": " + raw;
        } catch (IllegalAccessException e) {
            return "kein Zugriff auf " + f.getName();
        }
        save();
        return null;
    }
}
