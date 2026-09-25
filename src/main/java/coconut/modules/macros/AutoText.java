package coconut.modules.macros;

import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.misc.Keybind;

/**
 * Fuenf freie Textmakros: Taste druecken, Text geht in den Chat.
 *
 * <p>Faengt der Text mit einem Schraegstrich an, wird er als Befehl geschickt. Die Tasten
 * loesen nur aus, solange kein Bildschirm offen ist - sonst wuerde jeder Tastendruck beim
 * Tippen im Chat mitfeuern.
 */
public class AutoText extends Module {
    private static final int SLOTS = 5;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind>[] keys = new Setting[SLOTS];
    private final Setting<String>[] texts = new Setting[SLOTS];

    @SuppressWarnings("unchecked")
    public AutoText() {
        super(Categories.Macros, "auto-text", "Textbausteine auf Tasten legen.");

        for (int i = 0; i < SLOTS; i++) {
            int slot = i;

            texts[i] = sgGeneral.add(new StringSetting.Builder()
                .name("text-" + (i + 1))
                .description("Was Taste " + (i + 1) + " in den Chat schreibt.")
                .defaultValue("")
                .build());

            keys[i] = sgGeneral.add(new KeybindSetting.Builder()
                .name("key-" + (i + 1))
                .description("Taste fuer Text " + (i + 1) + ".")
                .defaultValue(Keybind.none())
                .action(() -> send(slot))
                .build());
        }
    }

    private void send(int slot) {
        if (mc.player == null || mc.currentScreen != null) return;

        String text = texts[slot].get().trim();
        if (text.isEmpty()) return;

        if (text.startsWith("/")) mc.player.networkHandler.sendChatCommand(text.substring(1));
        else mc.player.networkHandler.sendChatMessage(text);
    }
}
