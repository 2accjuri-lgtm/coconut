package coconut.setting;

import coconut.render.Fonts;
import coconut.render.text.FontFace;
import coconut.render.text.FontFamily;
import coconut.render.text.FontInfo;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.nbt.NbtCompound;

public class FontFaceSetting extends Setting<FontFace> {
    public FontFaceSetting(
        String name, String description, FontFace defaultValue, Consumer<FontFace> onChanged, Consumer<Setting<FontFace>> onModuleActivated, IVisible visible
    ) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    protected FontFace parseImpl(String str) {
        String[] split = str.replace(" ", "").split("-");
        if (split.length != 2) {
            return null;
        }

        for (FontFamily family : Fonts.FONT_FAMILIES) {
            if (family.getName().replace(" ", "").equals(split[0])) {
                try {
                    return family.get(FontInfo.Type.valueOf(split[1]));
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        }

        return null;
    }

    @Override
    public List<String> getSuggestions() {
        return List.of("JetBrainsMono-Regular", "Arial-Bold");
    }

    protected boolean isValueValid(FontFace value) {
        if (value == null) {
            return false;
        }

        for (FontFamily fontFamily : Fonts.FONT_FAMILIES) {
            if (fontFamily.hasType(value.info.type())) {
                return true;
            }
        }

        return false;
    }

    @Override
    protected NbtCompound save(NbtCompound tag) {
        // Solange keine Schrift geladen ist, gibt es nichts zu speichern
        if (this.get() == null) return tag;

        tag.putString("family", this.get().info.family());
        tag.putString("type", this.get().info.type().toString());
        return tag;
    }

    protected FontFace load(NbtCompound tag) {
        String family = tag.getString("family", "");

        FontInfo.Type type;
        try {
            type = FontInfo.Type.valueOf(tag.getString("type", ""));
        } catch (IllegalArgumentException ignored) {
            this.set(Fonts.DEFAULT_FONT);
            return this.get();
        }

        boolean changed = false;

        for (FontFamily fontFamily : Fonts.FONT_FAMILIES) {
            if (fontFamily.getName().equals(family)) {
                this.set(fontFamily.get(type));
                changed = true;
            }
        }

        if (!changed) {
            this.set(Fonts.DEFAULT_FONT);
        }

        return this.get();
    }

    public static class Builder extends Setting.SettingBuilder<FontFaceSetting.Builder, FontFace, FontFaceSetting> {
        public Builder() {
            super(Fonts.DEFAULT_FONT);
        }

        public FontFaceSetting build() {
            return new FontFaceSetting(this.name, this.description, this.defaultValue, this.onChanged, this.onModuleActivated, this.visible);
        }
    }
}
