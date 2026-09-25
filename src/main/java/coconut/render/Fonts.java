package coconut.render;

import coconut.Coconut;
import coconut.event.events.client.CustomFontChangedEvent;
import coconut.render.text.CustomTextRenderer;
import coconut.render.text.FontFace;
import coconut.render.text.FontFamily;
import coconut.render.text.FontInfo;
import coconut.config.Config;
import coconut.util.render.FontUtils;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class Fonts {
    public static final String[] BUILTIN_FONTS = new String[]{"JetBrains Mono", "Comfortaa", "Tw Cen MT", "Pixelation"};
    public static String DEFAULT_FONT_FAMILY;
    public static FontFace DEFAULT_FONT;
    public static final List<FontFamily> FONT_FAMILIES = new ArrayList<>();
    public static CustomTextRenderer RENDERER;

    private Fonts() {
    }

    public static void refresh() {
        FONT_FAMILIES.clear();

        for (String builtinFont : BUILTIN_FONTS) {
            FontUtils.loadBuiltin(FONT_FAMILIES, builtinFont);
        }

        for (String fontPath : FontUtils.getSearchPaths()) {
            FontUtils.loadSystem(FONT_FAMILIES, new File(fontPath));
        }

        FONT_FAMILIES.sort(Comparator.comparing(FontFamily::getName));
        Coconut.LOG.info("Found {} font families.", FONT_FAMILIES.size());
        DEFAULT_FONT_FAMILY = FontUtils.getBuiltinFontInfo(BUILTIN_FONTS[1]).family();
        DEFAULT_FONT = getFamily(DEFAULT_FONT_FAMILY).get(FontInfo.Type.Regular);
        FontFace configured = Config.get().font.get();
        load(configured != null ? configured : DEFAULT_FONT);
    }

    public static void load(FontFace fontFace) {
        if (fontFace == null) fontFace = DEFAULT_FONT;

        if (RENDERER != null) {
            if (RENDERER.fontFace.equals(fontFace)) {
                return;
            }

            RENDERER.destroy();
        }

        try {
            RENDERER = new CustomTextRenderer(fontFace);
            Coconut.EVENTS.post(CustomFontChangedEvent.get());
        } catch (Exception e) {
            if (fontFace.equals(DEFAULT_FONT)) {
                throw new RuntimeException("Failed to load default font: " + fontFace, e);
            }

            Coconut.LOG.error("Failed to load font: {}", fontFace, e);
            load(DEFAULT_FONT);
        }
    }

    public static FontFamily getFamily(String name) {
        for (FontFamily fontFamily : FONT_FAMILIES) {
            if (fontFamily.getName().equalsIgnoreCase(name)) {
                return fontFamily;
            }
        }

        return null;
    }
}
