package coconut.setting;

import net.minecraft.nbt.NbtCompound;

import java.util.function.Supplier;

/**
 * Ein Knopf in der Click-GUI ohne gespeicherten Wert: zeigt rechts einen kurzen Stand
 * (z. B. Koordinaten) und fuehrt beim Links- bzw. Rechtsklick eine Aktion aus.
 *
 * <p>Mit {@link Builder#cycle()} sieht er aus wie eine Enum-Auswahl ({@code ‹ Wert ›}) -
 * fuer Listen, die sich erst zur Laufzeit ergeben (Schematic-Dateien, gespeicherte Bereiche).
 */
public class ActionSetting extends Setting<String> {
    private final Supplier<String> summary;
    private final Runnable left;
    private final Runnable right;
    private final String hint;
    private final boolean cycle;

    public ActionSetting(String name, String description, Supplier<String> summary, Runnable left, Runnable right,
                         String hint, boolean cycle, IVisible visible) {
        super(name, description, "", null, null, visible);
        this.summary = summary;
        this.left = left;
        this.right = right;
        this.hint = hint;
        this.cycle = cycle;
    }

    /** Kurzer Stand rechts neben dem Namen. */
    public String summary() {
        String s = summary == null ? null : summary.get();
        return s == null || s.isBlank() ? "–" : s;
    }

    public boolean cycle() {
        return cycle;
    }

    /** Erklaerung der Klicks fuer den Tooltip, z. B. "Links: anschauen, Rechts: unter dir". */
    public String hint() {
        return hint;
    }

    public boolean hasRight() {
        return right != null;
    }

    public void click(int button) {
        Runnable r = button == 1 ? right : left;
        if (r != null) r.run();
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
        private Runnable left;
        private Runnable right;
        private String hint;
        private boolean cycle;

        public Builder() {
            super("");
        }

        public Builder summary(Supplier<String> summary) {
            this.summary = summary;
            return this;
        }

        /** Linksklick. */
        public Builder action(Runnable action) {
            this.left = action;
            return this;
        }

        /** Rechtsklick (optional). */
        public Builder rightAction(Runnable action) {
            this.right = action;
            return this;
        }

        public Builder hint(String hint) {
            this.hint = hint;
            return this;
        }

        /** Als Auswahl zeichnen ({@code ‹ Wert ›}): links weiter, rechts zurueck. */
        public Builder cycle() {
            this.cycle = true;
            return this;
        }

        @Override
        public ActionSetting build() {
            return new ActionSetting(name, description, summary, left, right, hint, cycle, visible);
        }
    }
}
