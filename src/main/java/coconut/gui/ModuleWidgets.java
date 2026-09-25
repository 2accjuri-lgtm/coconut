package coconut.gui;

import coconut.module.Module;
import net.minecraft.client.gui.DrawContext;

/**
 * Die Zeilen, die in den Settings jedes Moduls ganz oben stehen und nicht aus
 * einem {@link coconut.setting.Setting} kommen: an/aus, Tastenbelegung, Halte-Modus.
 */
public class ModuleWidgets {
    private ModuleWidgets() {
    }

    /** Schaltet das Modul selbst an und aus. */
    public static class Enabled extends SettingWidget {
        private final Module module;

        public Enabled(Module module) {
            super(null);
            this.module = module;
        }

        @Override
        public boolean canReset() {
            return true;
        }

        @Override
        public String tooltip() {
            return module.description;
        }

        @Override
        public boolean isChanged() {
            return module.isActive();
        }

        @Override
        public void resetValue() {
            if (module.isActive()) {
                module.toggle();
                module.sendToggledMsg();
            }
        }

        @Override
        protected String defaultLabel() {
            return "aus";
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            drawName(ctx, "Aktiviert", 32);
            drawSwitch(ctx, module.isActive(), right());
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (button != 0 || !hovered(mx, my)) return false;
            module.toggle();
            module.sendToggledMsg();
            return true;
        }
    }

    /** Zeigt die belegte Taste und nimmt per Klick eine neue entgegen. */
    public static class Bind extends SettingWidget {
        private final Module module;

        public Bind(Module module) {
            super(null);
            this.module = module;
        }

        @Override
        public boolean canReset() {
            return true;
        }

        @Override
        public String tooltip() {
            return "Linksklick: Taste belegen · Rechtsklick: Belegung löschen";
        }

        @Override
        public boolean isChanged() {
            return module.keybind.isSet();
        }

        @Override
        public void resetValue() {
            module.keybind.reset();
        }

        @Override
        protected String defaultLabel() {
            return "keine Taste";
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            boolean binding = Binder.isBinding(module.keybind);
            String value = binding ? "Taste drücken…" : module.keybind.isSet() ? module.keybind.toString() : "Keine";

            drawName(ctx, "Taste", Theme.textWidth(value) + 16);
            drawPill(ctx, value, right(), y + Theme.SETTING_HEIGHT / 2,
                binding ? Theme.ACCENT : module.keybind.isSet() ? Theme.TEXT : Theme.TEXT_DIM,
                binding ? Theme.ACCENT_SOFT : Theme.CARD_HOVER);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (!hovered(mx, my)) return false;

            if (button == 0) Binder.start(module.keybind);
            else if (button == 1) module.keybind.reset();

            return true;
        }
    }

    /** Solange gedrückt statt umschalten - nur sinnvoll, wenn eine Taste belegt ist. */
    public static class Hold extends SettingWidget {
        private final Module module;

        public Hold(Module module) {
            super(null);
            this.module = module;
        }

        @Override
        public boolean canReset() {
            return true;
        }

        @Override
        public boolean isVisible() {
            return module.keybind.isSet();
        }

        @Override
        public String tooltip() {
            return "Modul läuft nur, solange die Taste gehalten wird";
        }

        @Override
        public boolean isChanged() {
            return module.toggleOnBindRelease;
        }

        @Override
        public void resetValue() {
            module.toggleOnBindRelease = false;
        }

        @Override
        protected String defaultLabel() {
            return "aus";
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY) {
            drawName(ctx, "Nur halten", 32);
            drawSwitch(ctx, module.toggleOnBindRelease, right());
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (button != 0 || !hovered(mx, my)) return false;

            module.toggleOnBindRelease = !module.toggleOnBindRelease;
            return true;
        }
    }
}
