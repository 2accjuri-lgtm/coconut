package coconut.config;

import coconut.Coconut;
import coconut.gui.ClickGuiScreen;
import coconut.module.Modules;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtSizeTracker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Laedt und speichert alles in NBT-Dateien unter {@code .minecraft/coconut/}.
 *
 * <p>Der laufende Stand liegt in {@code config.nbt}. Zusaetzlich lassen sich
 * ueber das Config-Menue benannte Kopien in {@code configs/<name>.nbt} ablegen
 * und wieder laden - so kann man mehrere Profile halten.
 */
public class ConfigManager {
    private static final int CONFIG_VERSION = 1;

    private ConfigManager() {}

    private static Path file() {
        return Coconut.FOLDER.resolve("config.nbt");
    }

    private static Path configsDir() {
        return Coconut.FOLDER.resolve("configs");
    }

    /** Alphabetisch sortierte Namen aller gespeicherten Profile. */
    public static List<String> listSaved() {
        List<String> names = new ArrayList<>();
        Path dir = configsDir();
        if (!Files.isDirectory(dir)) return names;
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".nbt"))
                .forEach(p -> {
                    String n = p.getFileName().toString();
                    names.add(n.substring(0, n.length() - 4));
                });
        } catch (IOException e) {
            Coconut.LOG.error("Configs konnten nicht gelistet werden", e);
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /** Macht aus einer Eingabe einen unbedenklichen Dateinamen. */
    public static String sanitize(String name) {
        String clean = name.trim().replaceAll("[^A-Za-z0-9 _.-]", "").trim();
        return clean.isEmpty() ? "" : clean.toLowerCase(Locale.ROOT).length() > 40 ? clean.substring(0, 40) : clean;
    }

    /** Speichert den aktuellen Stand als benanntes Profil. */
    public static boolean saveAs(String name) {
        String safe = sanitize(name);
        if (safe.isEmpty()) return false;
        try {
            Files.createDirectories(configsDir());
            NbtIo.writeCompressed(snapshot(), configsDir().resolve(safe + ".nbt"));
            return true;
        } catch (IOException e) {
            Coconut.LOG.error("Config '{}' konnte nicht gespeichert werden", safe, e);
            return false;
        }
    }

    /** Laedt ein benanntes Profil in den laufenden Stand. */
    public static boolean loadNamed(String name) {
        Path path = configsDir().resolve(sanitize(name) + ".nbt");
        if (!Files.exists(path)) return false;
        try {
            apply(NbtIo.readCompressed(path, NbtSizeTracker.ofUnlimitedBytes()));
            save();
            return true;
        } catch (IOException e) {
            Coconut.LOG.error("Config '{}' konnte nicht geladen werden", name, e);
            return false;
        }
    }

    public static boolean delete(String name) {
        try {
            return Files.deleteIfExists(configsDir().resolve(sanitize(name) + ".nbt"));
        } catch (IOException e) {
            Coconut.LOG.error("Config '{}' konnte nicht geloescht werden", name, e);
            return false;
        }
    }

    public static boolean exists(String name) {
        return Files.exists(configsDir().resolve(sanitize(name) + ".nbt"));
    }

    private static NbtCompound snapshot() {
        NbtCompound tag = new NbtCompound();
        tag.putInt("v", CONFIG_VERSION);
        tag.put("config", Config.get().toTag());
        tag.put("modules", Modules.toTag());
        tag.put("gui", ClickGuiScreen.toTag());
        return tag;
    }

    private static void apply(NbtCompound tag) {
        if (tag == null) return;
        Config.get().fromTag(tag.getCompoundOrEmpty("config"));
        Modules.fromTag(tag.getCompoundOrEmpty("modules"));
        ClickGuiScreen.fromTag(tag.getCompoundOrEmpty("gui"));
    }

    public static void load() {
        Path path = file();
        if (!Files.exists(path)) return;

        try {
            NbtCompound tag = NbtIo.readCompressed(path, NbtSizeTracker.ofUnlimitedBytes());
            apply(tag);
            migrate(tag == null ? 0 : tag.getInt("v", 0));
        } catch (IOException e) {
            Coconut.LOG.error("Config konnte nicht geladen werden", e);
        }
    }

    /** Einmalige Anpassungen an alte gespeicherte Configs. */
    private static void migrate(int version) {
        if (version >= CONFIG_VERSION) return;
        // v1: die Minecraft-Schrift ist jetzt Standard - alte Profile ziehen mit
        Config.get().guiFont.set(Config.GuiFont.Minecraft);
        save();
    }

    public static void save() {
        try {
            Files.createDirectories(Coconut.FOLDER);

            NbtIo.writeCompressed(snapshot(), file());
        } catch (IOException e) {
            Coconut.LOG.error("Config konnte nicht gespeichert werden", e);
        }
    }
}
