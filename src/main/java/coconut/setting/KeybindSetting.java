package coconut.setting;

import coconut.Coconut;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import java.util.function.Consumer;
import coconut.event.EventHandler;
import net.minecraft.nbt.NbtCompound;

public class KeybindSetting extends Setting<Keybind> {
    private final Runnable action;

    public KeybindSetting(
        String name,
        String description,
        Keybind defaultValue,
        Consumer<Keybind> onChanged,
        Consumer<Setting<Keybind>> onModuleActivated,
        IVisible visible,
        Runnable action
    ) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
        this.action = action;
        Coconut.EVENTS.subscribe(this);
    }



    @EventHandler(priority = 100)
    private void onKey(KeyEvent event) {
        if (event.action == KeyAction.Release && this.get().matches(event.input) && this.fires()) {
            this.action.run();
        }
    }

    @EventHandler(priority = 100)
    private void onMouseClick(MouseClickEvent event) {
        if (event.action == KeyAction.Release && this.get().matches(event.input) && this.fires()) {
            this.action.run();
        }
    }

    /**
     * Nur im Spiel selbst, nie mit offenem Bildschirm: sonst loest jeder belegte Buchstabe
     * beim Tippen im Chat mit aus - und schickt etwa ein {@code /invsee}, dessen Menue den
     * Chat schliesst. Auch das Belegen einer Taste in der GUI loest so nichts aus.
     */
    private boolean fires() {
        return this.action != null && Coconut.mc.currentScreen == null
            && (this.module == null || this.module.isActive());
    }

    @Override
    public void resetImpl() {
        if (this.value == null) {
            this.value = this.defaultValue.copy();
        } else {
            this.value.set(this.defaultValue);
        }

    }

    protected Keybind parseImpl(String str) {
        try {
            return Keybind.fromKey(Integer.parseInt(str.trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    protected boolean isValueValid(Keybind value) {
        return true;
    }

    @Override
    public NbtCompound save(NbtCompound tag) {
        tag.put("value", this.get().toTag());
        return tag;
    }

    public Keybind load(NbtCompound tag) {
        this.get().fromTag(tag.getCompoundOrEmpty("value"));
        return this.get();
    }

    public static class Builder extends Setting.SettingBuilder<KeybindSetting.Builder, Keybind, KeybindSetting> {
        private Runnable action;

        public Builder() {
            super(Keybind.none());
        }

        public KeybindSetting.Builder action(Runnable action) {
            this.action = action;
            return this;
        }

        public KeybindSetting build() {
            return new KeybindSetting(this.name, this.description, this.defaultValue, this.onChanged, this.onModuleActivated, this.visible, this.action);
        }
    }
}
