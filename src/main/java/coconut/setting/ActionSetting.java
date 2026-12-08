package coconut.setting;

import net.minecraft.nbt.NbtCompound;

import java.util.function.Supplier;

/**
 * Ein Knopf in der Click-GUI: zeigt rechts einen kurzen Stand (z. B. "nichts platziert") und
 * fuehrt beim Anklicken eine Aktion aus (z. B. ein eigenes Fenster oeffnen). Hat keinen Wert,
 * der gespeichert wird.
 */
public class ActionSetting extends Setting<String> {
    private final Supplier<String> summary;
    private final Runnable action;

    public ActionSetting(String name, String description, Supplier<String> summary, Runnable action, IVisible visible) {
        super(name, description, "", null, null, visible);
        this.summary = summary;
        this.action = action;
    }

    /** Kurzer Stand rechts neben dem Namen. */
    public String summary() {
        String s = summary == null ? null : summary.get();
        return s == null || s.isBlank() ? "Öffnen" : s;
    }

    public void run() {
        if (action != null) action.run();
    }

    @Override
    protected String parseImpl(String string) {
        return "";
    }

    @Override
    protected boolean isValueValid(String value) {
        return true;
    }

    @Override
    protected NbtCompound save(NbtCompound tag) {
        return tag;
    }

    @Override
    protected String load(NbtCompound tag) {
        return get();
    }

    public static class Builder extends Setting.SettingBuilder<ActionSetting.Builder, String, ActionSetting> {
        private Supplier<String> summary;
        private Runnable action;

        public Builder() {
            super("");
        }

        public Builder summary(Supplier<String> summary) {
            this.summary = summary;
            return this;
        }

        public Builder action(Runnable action) {
            this.action = action;
            return this;
        }

        @Override
        public ActionSetting build() {
            return new ActionSetting(name, description, summary, action, visible);
        }
    }
}
