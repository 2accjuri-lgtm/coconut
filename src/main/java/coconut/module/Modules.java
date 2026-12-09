package coconut.module;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.game.GameJoinedEvent;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.game.OpenScreenEvent;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.modules.macros.AncientFarmer;
import coconut.modules.macros.AncientSearchRecording;
import coconut.util.misc.input.Input;
import coconut.util.misc.input.KeyAction;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Register aller Module.
 *
 * <p><b>Neues Modul hinzufuegen:</b> Klasse unter {@code coconut.modules.<kategorie>}
 * anlegen und in {@link #init()} eine Zeile {@code register(new MeinModul());} ergaenzen.
 * Mehr ist nicht noetig - GUI, Config und Keybind ziehen sich alles aus dem Register.
 */
public class Modules {
    private static final Map<Class<? extends Module>, Module> BY_CLASS = new LinkedHashMap<>();
    private static final Map<Category, List<Module>> BY_CATEGORY = new LinkedHashMap<>();
    private static final List<Module> ALL = new ArrayList<>();
    private static final List<Module> ACTIVE = new ArrayList<>();

    private static boolean ready;

    private Modules() {}

    // ------------------------------------------------------------------ Register

    public static void init() {
        for (Category category : Categories.ALL) BY_CATEGORY.put(category, new ArrayList<>());

        // --- Render
        register(new coconut.modules.render.blockesp.BlockESP(), "Esp");
        register(new coconut.modules.render.AncientSpotFinder(), "Esp");
        register(new coconut.modules.render.EntityESP(), "Esp");
        register(new coconut.modules.render.PlayerESP(), "Esp");
        register(new coconut.modules.render.CustomESP(), "Esp");
        register(new coconut.modules.render.AntiInvis(), "Player");
        register(new coconut.modules.render.Freecam(), "Player");
        register(new coconut.modules.render.Freelook(), "Player");
        register(new coconut.modules.render.ItemSize(), "Player");
        register(new coconut.modules.render.Nametags(), "Player");
        register(new coconut.modules.render.PearlPrediction(), "Player");
        register(new coconut.modules.render.HideScoreboard(), "Scoreboard");
        register(new coconut.modules.render.FakeScoreboard(), "Scoreboard");

        // --- Combat
        register(new coconut.modules.combat.AutoDrain(), "Cave");
        register(new coconut.modules.combat.AutoReplace(), "Cave");
        register(new coconut.modules.combat.CobwebCrit(), "Cave");
        register(new coconut.modules.combat.LeverProtect(), "Cave");
        register(new coconut.modules.combat.WebLever(), "Cave");
        register(new coconut.modules.combat.AntiTrap(), "General");
        register(new coconut.modules.combat.AutoCart(), "General");
        register(new coconut.modules.combat.AutoMace(), "General");
        register(new coconut.modules.combat.AutoPull(), "General");
        register(new coconut.modules.combat.AutoTotem(), "General");
        register(new coconut.modules.combat.DoubleBed(), "General");
        register(new coconut.modules.combat.ElyProtect(), "General");
        register(new coconut.modules.combat.InventoryShield(), "General");
        register(new coconut.modules.combat.KeyPearl(), "General");
        register(new coconut.modules.combat.SpearSwap(), "General");
        register(new coconut.modules.combat.PearlCatch(), "General");
        register(new coconut.modules.combat.ShieldBreaker(), "General");

        // --- Player
        register(new coconut.modules.render.SpotifyHud());
        register(new coconut.modules.combat.FastXp());
        register(new coconut.modules.player.FastPlace());
        register(new coconut.modules.player.AutoTool());
        register(new coconut.modules.player.DurabilityGuard());
        register(new coconut.modules.player.GuiWalk());
        register(new coconut.modules.player.HotbarRefill());
        register(new coconut.modules.player.AutoTrident());
        register(new coconut.modules.player.NameProtect());
        register(new coconut.modules.player.ProxyModule());

        // --- Macros
        register(new coconut.modules.combat.AutoInvsee());
        register(new coconut.modules.macros.HugoAHSeller());
        register(new coconut.modules.macros.DonutAHSeller());
        register(new coconut.modules.macros.AutoText());
        register(new coconut.modules.macros.SellMacro());
        register(new coconut.modules.macros.AhFlip());
        register(new coconut.modules.macros.KitBuyer());
        register(new coconut.modules.macros.AutoMiner());
        register(new coconut.modules.macros.Farmer());
        register(new AncientFarmer());
        register(new AncientSearchRecording());

        // --- Builder
        register(new coconut.modules.builder.AutoBuilder());
        register(new coconut.modules.builder.AreaMiner());

        // --- Fun
        register(new coconut.modules.fun.SwingSpeed());
        register(new coconut.modules.fun.FunVisuals());

        for (List<Module> group : BY_CATEGORY.values()) group.sort(Comparator.naturalOrder());

        Coconut.EVENTS.subscribe(Modules.class);
        ready = true;
        Coconut.LOG.info("{} Module registriert", ALL.size());
    }

    private static void register(Module module, String section) {
        module.section = section;
        register(module);
    }

    private static void register(Module module) {
        if (BY_CLASS.containsKey(module.getClass())) {
            throw new IllegalStateException("Modul doppelt registriert: " + module.name);
        }

        BY_CLASS.put(module.getClass(), module);
        ALL.add(module);
        BY_CATEGORY.computeIfAbsent(module.category, c -> new ArrayList<>()).add(module);
    }

    /** Erst nach {@link #init()} duerfen Mixins auf Module zugreifen. */
    public static boolean isReady() {
        return ready;
    }

    // ------------------------------------------------------------------ Zugriff

    @SuppressWarnings("unchecked")
    public static <T extends Module> T get(Class<T> klass) {
        return (T) BY_CLASS.get(klass);
    }

    public static Module get(String name) {
        for (Module module : ALL) {
            if (module.name.equalsIgnoreCase(name)) return module;
        }

        // Umbenannte Module fuehren ihren alten Namen als Alias - so bleibt die Konfiguration
        for (Module module : ALL) {
            for (String alias : module.aliases) {
                if (alias.equalsIgnoreCase(name)) return module;
            }
        }
        return null;
    }

    public static boolean isActive(Class<? extends Module> klass) {
        Module module = BY_CLASS.get(klass);
        return module != null && module.isActive();
    }

    public static List<Module> getAll() {
        return ALL;
    }

    public static List<Module> getGroup(Category category) {
        return BY_CATEGORY.getOrDefault(category, List.of());
    }

    public static List<Module> getActive() {
        synchronized (ACTIVE) {
            return new ArrayList<>(ACTIVE);
        }
    }

    public static void disableAll() {
        for (Module module : ALL) module.disable();
    }

    static void addActive(Module module) {
        synchronized (ACTIVE) {
            if (!ACTIVE.contains(module)) ACTIVE.add(module);
        }
    }

    static void removeActive(Module module) {
        synchronized (ACTIVE) {
            ACTIVE.remove(module);
        }
    }

    /** "kill-aura" -> "Kill Aura" */
    public static String nameToTitle(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        boolean upper = true;

        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);

            if (c == '-' || c == '_' || c == ' ') {
                sb.append(' ');
                upper = true;
            } else {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }

        return sb.toString();
    }

    // ------------------------------------------------------------------ Hotkeys
    //
    // Belegt werden die Tasten in der GUI (coconut.gui.Binder); hier wird nur ausgeloest.

    @EventHandler(priority = 100)
    private static void onKey(KeyEvent event) {
        if (event.action == KeyAction.Press && event.key() == GLFW.GLFW_KEY_ESCAPE && stopMacros()) {
            event.cancel();
            return;
        }

        if (event.action != KeyAction.Repeat) toggleBound(true, event.key(), event.modifiers(), event.action == KeyAction.Press);
    }

    /**
     * ESC ist die Notbremse fuer alles, was von selbst klickt: laeuft ein Makro, schaltet
     * der erste Druck es aus und oeffnet nicht das Pausemenue. Laeuft keines, passiert hier
     * nichts und ESC tut wie immer. Module mit {@code stopsOnEscape = false} (Auto Invsee)
     * laufen weiter - sonst waeren sie nach jedem Pausemenue aus.
     */
    private static boolean stopMacros() {
        if (Coconut.mc.currentScreen != null) return false;

        boolean stopped = false;
        for (Module module : ALL) {
            if (module.category != Categories.Macros || !module.isActive() || !module.stopsOnEscape) continue;

            module.toggle();
            module.sendToggledMsg();
            stopped = true;
        }

        return stopped;
    }

    @EventHandler(priority = 100)
    private static void onMouseClick(MouseClickEvent event) {
        if (event.action != KeyAction.Repeat) toggleBound(false, event.button(), 0, event.action == KeyAction.Press);
    }

    private static void toggleBound(boolean isKey, int value, int modifiers, boolean press) {
        if (Coconut.mc.currentScreen != null || Input.isKeyPressed(GLFW.GLFW_KEY_F3)) return;

        for (Module module : ALL) {
            if (!module.keybind.matches(isKey, value, modifiers)) continue;
            if (!press && !(module.toggleOnBindRelease && module.isActive())) continue;

            module.toggle();
            module.sendToggledMsg();
        }
    }

    @EventHandler(priority = 201)
    private static void onOpenScreen(OpenScreenEvent event) {
        for (Module module : ALL) {
            if (module.toggleOnBindRelease && module.isActive()) {
                module.toggle();
                module.sendToggledMsg();
            }
        }
    }

    // ------------------------------------------------------------------ Welt-Wechsel

    @EventHandler
    private static void onGameJoined(GameJoinedEvent event) {
        for (Module module : ALL) {
            if (module.isActive() && !module.runInMainMenu) {
                if (module.autoSubscribe) Coconut.EVENTS.subscribe(module);
                module.onActivate();
            }
        }
    }

    @EventHandler
    private static void onGameLeft(GameLeftEvent event) {
        for (Module module : ALL) {
            if (module.isActive() && !module.runInMainMenu) {
                if (module.autoSubscribe) Coconut.EVENTS.unsubscribe(module);
                module.onDeactivate();
            }
        }
    }

    // ------------------------------------------------------------------ Config

    public static NbtCompound toTag() {
        NbtCompound tag = new NbtCompound();
        NbtList modules = new NbtList();

        for (Module module : ALL) {
            NbtCompound moduleTag = module.toTag();
            if (moduleTag != null) modules.add(moduleTag);
        }

        tag.put("modules", modules);
        return tag;
    }

    public static void fromTag(NbtCompound tag) {
        NbtList saved = tag.getListOrEmpty("modules");
        boolean hasAncientFarmer = saved.stream().anyMatch(element -> element instanceof NbtCompound moduleTag
            && moduleTag.getString("name", "").equals("ancient-farmer"));
        for (NbtElement element : saved) {
            if (!(element instanceof NbtCompound moduleTag)) continue;

            if (AncientFarmer.wasAncientFarmer(moduleTag)) {
                if (!hasAncientFarmer) {
                    Module ancient = get(AncientFarmer.class);
                    if (ancient != null) ancient.fromTag(moduleTag);
                }
                continue;
            }
            Module module = get(moduleTag.getString("name", ""));
            if (module != null) module.fromTag(moduleTag);
        }
    }
}
