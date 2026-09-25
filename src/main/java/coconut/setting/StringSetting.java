package coconut.setting;

import java.util.function.Consumer;
import net.minecraft.nbt.NbtCompound;

public class StringSetting extends Setting<String> {
    public final String placeholder;
    public final CharFilter filter;
    public final boolean wide;

    public StringSetting(
        String name,
        String description,
        String defaultValue,
        Consumer<String> onChanged,
        Consumer<Setting<String>> onModuleActivated,
        IVisible visible,
        String placeholder,
        CharFilter filter,
        boolean wide
    ) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
        this.placeholder = placeholder;
        this.filter = filter;
        this.wide = wide;
    }

    protected String parseImpl(String str) {
        return str;
    }

    protected boolean isValueValid(String value) {
        return true;
    }

    @Override
    public NbtCompound save(NbtCompound tag) {
        tag.putString("value", this.get());
        return tag;
    }

    public String load(NbtCompound tag) {
        this.set(tag.getString("value", ""));
        return this.get();
    }

    public static class Builder extends Setting.SettingBuilder<StringSetting.Builder, String, StringSetting> {
        private String placeholder;
        private CharFilter filter;
        private boolean wide;

        public Builder() {
            super("");
        }

        public StringSetting.Builder placeholder(String placeholder) {
            this.placeholder = placeholder;
            return this;
        }

        public StringSetting.Builder filter(CharFilter filter) {
            this.filter = filter;
            return this;
        }

        public StringSetting.Builder wide() {
            this.wide = true;
            return this;
        }

        public StringSetting build() {
            return new StringSetting(
                this.name,
                this.description,
                this.defaultValue,
                this.onChanged,
                this.onModuleActivated,
                this.visible,
                this.placeholder,
                this.filter,
                this.wide
            );
        }
    }
}
