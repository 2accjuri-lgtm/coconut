package coconut.module;

import coconut.Coconut;
import coconut.config.Config;
import coconut.setting.Settings;
import coconut.util.misc.ISerializable;
import coconut.util.misc.Keybind;
import coconut.util.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.Objects;

/**
 * Basisklasse fuer alle Module.
 *
 * <p>Ein Modul kennt nur sich selbst: seine Kategorie, seine Settings und seine
 * beiden Lifecycle-Hooks. Es weiss nichts von der GUI und nichts vom
 * {@link Modules}-Register - dadurch reicht fuer ein neues Modul eine einzige
 * Datei plus eine Zeile in {@link Modules#init()}.
 *
 * <pre>{@code
 * public class Beispiel extends Module {
 *     private final SettingGroup sgGeneral = settings.getDefaultGroup();
 *
 *     private final Setting<Boolean> etwas = sgGeneral.add(new BoolSetting.Builder()
 *         .name("etwas")
 *         .description("Tut etwas.")
 *         .defaultValue(true)
 *         .build());
 *
 *     public Beispiel() {
 *         super(Categories.Misc, "beispiel", "Kurzbeschreibung.");
 *     }
 *
 *     @Override
 *     public void onActivate() { ... }
 *
 *     @EventHandler
 *     private void onTick(TickEvent.Post event) { ... }
 * }
 * }</pre>
 *
 * Solange ein Modul aktiv ist, ist es automatisch beim Event-Bus registriert;
 * beim Ausschalten wird es wieder abgemeldet.
 */
public abstract class Module implements ISerializable<Module>, Comparable<Module> {
    protected final MinecraftClient mc = MinecraftClient.getInstance();

    public final Category category;
    public final String name;
    public final String title;
    public final String description;

    public final Settings settings = new Settings();
    public final Keybind keybind = Keybind.none();

    /** Beim Loslassen der Taste umschalten statt beim Druecken. */
    public boolean toggleOnBindRelease = false;
    /** Chat-Meldung beim Umschalten. */
    public boolean chatFeedback = true;
    /** Modul laeuft auch, wenn keine Welt geladen ist. */
    public boolean runInMainMenu = false;
    /** Beim Aktivieren automatisch am Event-Bus anmelden. */
    public boolean autoSubscribe = true;
    /** Macros: ESC (die Notbremse) schaltet das Modul aus. Aus fuer Module, die im Hintergrund an bleiben sollen. */
    public boolean stopsOnEscape = true;
    /** In die Config schreiben. */
    public boolean serialize = true;
    /** In der GUI nach oben sortieren. */
    public boolean favorite = false;

    private boolean active;

    /** Weitere Namen, unter denen das Modul in der Suche gefunden wird. */
    public final String[] aliases;

    /** Abschnitt innerhalb der Kategorie (siehe {@link Category#sections}); {@code null} = keiner. */
    public String section;

    public Module(Category category, String name, String description, String... aliases) {
        this.category = category;
        this.name = name;
        this.title = Modules.nameToTitle(name);
        this.description = description;
        this.aliases = aliases;
    }

    // ------------------------------------------------------------------ Lifecycle

    /** Wird aufgerufen, wenn das Modul eingeschaltet wird. */
    public void onActivate() {}

    /** Wird aufgerufen, wenn das Modul ausgeschaltet wird. */
    public void onDeactivate() {}

    /** Zusatztext hinter dem Modulnamen in der GUI, z.B. der aktive Modus. */
    public String getInfoString() {
        return null;
    }

    public void toggle() {
        if (!active) {
            active = true;
            Modules.addActive(this);
            settings.onActivated();

            if (runInMainMenu || mc.world != null) {
                if (autoSubscribe) Coconut.EVENTS.subscribe(this);
                onActivate();
            }
        } else {
            if (runInMainMenu || mc.world != null) {
                if (autoSubscribe) Coconut.EVENTS.unsubscribe(this);
                onDeactivate();
            }

            active = false;
            Modules.removeActive(this);
        }
    }

    public void enable() {
        if (!active) {
            toggle();
            sendToggledMsg();
        }
    }

    public void disable() {
        if (active) {
            toggle();
            sendToggledMsg();
        }
    }

    public boolean isActive() {
        return active;
    }

    public void sendToggledMsg() {
        if (!chatFeedbackOn()) return;

        ChatUtils.send(null, Text.empty()
            .append(Text.literal(title).formatted(Formatting.WHITE))
            .append(Text.literal(active ? " an" : " aus").formatted(active ? Formatting.GREEN : Formatting.RED)));
    }

    // ------------------------------------------------------------------ Chat

    /** Chat-Meldungen des Moduls - ist Chat-Feedback aus, bleibt der Chat komplett still. */
    private boolean chatFeedbackOn() {
        return chatFeedback && Config.get().chatFeedback.get();
    }

    public void info(Text message) {
        if (chatFeedbackOn()) ChatUtils.send(title, message);
    }

    public void info(String message, Object... args) {
        if (chatFeedbackOn()) ChatUtils.info(title, message, args);
    }

    public void warning(String message, Object... args) {
        if (chatFeedbackOn()) ChatUtils.warning(title, message, args);
    }

    public void error(String message, Object... args) {
        if (chatFeedbackOn()) ChatUtils.error(title, message, args);
    }

    // ------------------------------------------------------------------ Config

    @Override
    public NbtCompound toTag() {
        if (!serialize) return null;

        NbtCompound tag = new NbtCompound();
        tag.putString("name", name);
        tag.putBoolean("active", active);
        tag.putBoolean("favorite", favorite);
        tag.putBoolean("chatFeedback", chatFeedback);
        tag.putBoolean("toggleOnBindRelease", toggleOnBindRelease);
        tag.put("keybind", keybind.toTag());
        tag.put("settings", settings.toTag());
        return tag;
    }

    @Override
    public Module fromTag(NbtCompound tag) {
        keybind.fromTag(tag.getCompoundOrEmpty("keybind"));
        favorite = tag.getBoolean("favorite", false);
        chatFeedback = tag.getBoolean("chatFeedback", true);
        toggleOnBindRelease = tag.getBoolean("toggleOnBindRelease", false);
        settings.fromTag(tag.getCompoundOrEmpty("settings"));

        if (tag.getBoolean("active", false) != active) toggle();

        return this;
    }

    // ------------------------------------------------------------------ Object

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        return Objects.equals(name, ((Module) o).name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name);
    }

    @Override
    public int compareTo(Module o) {
        int bySection = Integer.compare(category.sectionIndex(section), o.category.sectionIndex(o.section));
        return bySection != 0 ? bySection : title.compareTo(o.title);
    }

    @Override
    public String toString() {
        return name;
    }
}
