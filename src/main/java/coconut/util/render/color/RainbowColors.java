package coconut.util.render.color;

import coconut.Coconut;
import coconut.event.events.world.TickEvent;
import coconut.setting.ColorSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.config.Config;
import coconut.util.misc.UnorderedArrayList;
import java.util.List;
import coconut.event.EventHandler;

public class RainbowColors {
    private static final List<Setting<SettingColor>> colorSettings = new UnorderedArrayList<>();
    private static final List<Setting<List<SettingColor>>> colorListSettings = new UnorderedArrayList<>();
    private static final List<SettingColor> colors = new UnorderedArrayList<>();
    private static final List<Runnable> listeners = new UnorderedArrayList<>();
    public static final RainbowColor GLOBAL = new RainbowColor();

    private RainbowColors() {
    }

    public static void init() {
        Coconut.EVENTS.subscribe(RainbowColors.class);
    }

    public static void addSetting(Setting<SettingColor> setting) {
        colorSettings.add(setting);
    }

    public static void addSettingList(Setting<List<SettingColor>> setting) {
        colorListSettings.add(setting);
    }

    public static void removeSetting(Setting<SettingColor> setting) {
        colorSettings.remove(setting);
    }

    public static void removeSettingList(Setting<List<SettingColor>> setting) {
        colorListSettings.remove(setting);
    }

    public static void add(SettingColor color) {
        colors.add(color);
    }

    public static void register(Runnable runnable) {
        listeners.add(runnable);
    }

    @EventHandler
    private static void onTick(TickEvent.Post event) {
        GLOBAL.setSpeed(Config.get().rainbowSpeed.get() / 100.0);
        GLOBAL.getNext();

        for (Setting<SettingColor> setting : colorSettings) {
            if (setting.module == null || setting.module.isActive()) {
                setting.get().update();
            }
        }

        for (Setting<List<SettingColor>> setting : colorListSettings) {
            if (setting.module == null || setting.module.isActive()) {
                for (SettingColor color : setting.get()) {
                    color.update();
                }
            }
        }

        for (SettingColor color : colors) {
            color.update();
        }

        for (SettingGroup group : Config.get().settings) {
            for (Setting<?> setting : group) {
                if (setting instanceof ColorSetting) ((SettingColor) setting.get()).update();
            }
        }

        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
