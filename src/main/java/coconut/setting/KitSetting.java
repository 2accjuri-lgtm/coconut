package coconut.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;

/**
 * Ein Kit: jede Zeile ein {@code KitEntry} (Platz, Menge, Hoechstpreis, Ware).
 *
 * <p>Jeder Eintrag ist Text in der Form {@code platz|menge|hoechstpreis|ware}, z. B.
 * {@code 38|1|50000|minecraft:diamond_chestplate @ench minecraft:protection 4}. Bearbeitet wird es
 * im {@code KitEditScreen}.
 */
public class KitSetting extends Setting<List<String>> {
    public KitSetting(String name, String description, List<String> defaultValue, Consumer<List<String>> onChanged,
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

    public static class Builder extends Setting.SettingBuilder<KitSetting.Builder, List<String>, KitSetting> {
        public Builder() {
            super(new ArrayList<>(0));
        }

        @Override
        public KitSetting build() {
            return new KitSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}
