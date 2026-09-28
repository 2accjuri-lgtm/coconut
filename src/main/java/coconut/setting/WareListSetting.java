package coconut.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;

/**
 * Eine Liste von Waren - Items, auf Wunsch mit Eigenschaften (Trank-Variante, Verzauberungen).
 *
 * <p>Jeder Eintrag ist Text: eine Item-ID ({@code minecraft:end_crystal}) oder die feste Form mit
 * Eigenschaften ({@code minecraft:splash_potion @potion minecraft:strong_strength}). Damit laedt sie
 * auch eine alte Item-Liste unter demselben Namen. Bearbeitet wird sie im {@code WareEditScreen}.
 */
public class WareListSetting extends Setting<List<String>> {
    public WareListSetting(String name, String description, List<String> defaultValue, Consumer<List<String>> onChanged,
                           Consumer<Setting<List<String>>> onModuleActivated, IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    /** Eintraege mit ; getrennt - die feste Form enthaelt Leerzeichen, aber nie ein Semikolon. */
    @Override
    protected List<String> parseImpl(String str) {
        List<String> out = new ArrayList<>();
        for (String part : str.split(";")) if (!part.isBlank()) out.add(part.trim());
        return out;
    }

    @Override
    public void resetImpl() {
        this.value = new ArrayList<>(this.defaultValue);
    }

    @Override
    protected boolean isValueValid(List<String> value) {
        return true;
    }

    @Override
    public NbtCompound save(NbtCompound tag) {
        NbtList list = new NbtList();
        for (String s : get()) list.add(NbtString.of(s));
        tag.put("value", list);
        return tag;
    }

    @Override
    public List<String> load(NbtCompound tag) {
        get().clear();
        for (NbtElement e : tag.getListOrEmpty("value")) e.asString().ifPresent(s -> {
            if (!s.isBlank()) get().add(s);
        });
        return get();
    }

    public static class Builder extends Setting.SettingBuilder<WareListSetting.Builder, List<String>, WareListSetting> {
        public Builder() {
            super(new ArrayList<>(0));
        }

        @Override
        public WareListSetting build() {
            return new WareListSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}
