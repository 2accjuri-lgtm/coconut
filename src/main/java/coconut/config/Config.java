package coconut.config;

import coconut.Coconut;
import coconut.render.Fonts;
import coconut.render.text.FontFace;
import coconut.setting.BlockListSetting;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnumSetting;
import coconut.setting.FontFaceSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.Settings;
import coconut.setting.StringSetting;
import coconut.stats.Statistics;
import coconut.util.misc.ISerializable;
import coconut.util.render.color.SettingColor;
import net.minecraft.block.Block;
import net.minecraft.nbt.NbtCompound;

import java.util.List;

/**
 * Globale Einstellungen des Clients - alles, was kein einzelnes Modul betrifft.
 * Wird wie ein Modul in der GUI dargestellt und mit derselben Mechanik gespeichert.
 */
public class Config implements ISerializable<Config> {
    private static final Config INSTANCE = new Config();

    public static Config get() {
        return INSTANCE;
    }

    public final Settings settings = new Settings();

    public enum GuiFont { Clean, Minecraft }

    /**
     * Das Gesamtbild der GUI. Modern: weiche Karten mit feinem Rand. Kantig: klare Kanten,
     * fast deckend, aktive Module voll in der Akzentfarbe. Glas: sehr durchsichtig, grosse
     * Rundungen, ohne Raender.
     */
    public enum GuiDesign { Modern, Kantig, Glas }

    private final SettingGroup sgGui = settings.createGroup("Aussehen");

    // --- Aussehen der ClickGUI - wird in der GUI auf einer eigenen Seite gezeigt

    public final Setting<GuiDesign> guiDesign = sgGui.add(new EnumSetting.Builder<GuiDesign>()
        .name("design")
        .description("Modern: weiche Karten. Kantig: klare Kanten, aktive Module voll gefaerbt. Glas: durchsichtig, rund, ohne Raender.")
        .defaultValue(GuiDesign.Modern)
        .build());

    public final Setting<Double> guiScale = sgGui.add(new DoubleSetting.Builder()
        .name("größe")
        .description("Größe der ClickGUI. 1 = Standard.")
        .defaultValue(1.0)
        .range(0.5, 2.0)
        .sliderRange(0.5, 2.0)
        .build());

    public final Setting<SettingColor> guiAccent = sgGui.add(new ColorSetting.Builder()
        .name("akzentfarbe")
        .description("Farbe für aktive Module, Regler und Auswahl.")
        .defaultValue(new SettingColor(226, 228, 233, 255))
        .build());

    public final Setting<SettingColor> guiBackground = sgGui.add(new ColorSetting.Builder()
        .name("hintergrundfarbe")
        .description("Grundfarbe des Fensters. Bei hellen Farben wird der Text dunkel.")
        .defaultValue(new SettingColor(30, 32, 40, 255))
        .build());

    public final Setting<Integer> guiTransparency = sgGui.add(new IntSetting.Builder()
        .name("transparenz")
        .description("Wie durchsichtig das Fenster ist, in Prozent. 0 = deckend.")
        .defaultValue(30)
        .range(0, 92)
        .sliderRange(0, 92)
        .build());

    public final Setting<Boolean> guiBlur = sgGui.add(new BoolSetting.Builder()
        .name("unschärfe")
        .description("Die Welt hinter der GUI weichzeichnen.")
        .defaultValue(true)
        .build());

    public final Setting<GuiFont> guiFont = sgGui.add(new EnumSetting.Builder<GuiFont>()
        .name("schrift")
        .description("Minecraft: die normale Spielschrift. Clean: glatte eigene Schrift.")
        .defaultValue(GuiFont.Minecraft)
        .build());

    private final SettingGroup sgVisual = settings.createGroup("Visual");
    private final SettingGroup sgChat = settings.createGroup("Chat");
    private final SettingGroup sgMisc = settings.createGroup("Misc");

    public final Setting<Boolean> customFont = sgVisual.add(new BoolSetting.Builder()
        .name("custom-font")
        .description("Eigene Schriftart statt der Minecraft-Schrift benutzen.")
        .defaultValue(true)
        .build());

    public final Setting<FontFace> font = sgVisual.add(new FontFaceSetting.Builder()
        .name("font")
        .description("Welche Schriftart.")
        .visible(customFont::get)
        .onChanged(Fonts::load)
        .build());

    public final Setting<Double> rainbowSpeed = sgVisual.add(new DoubleSetting.Builder()
        .name("rainbow-speed")
        .description("Geschwindigkeit aller Regenbogenfarben.")
        .defaultValue(0.5)
        .range(0.0, 10.0)
        .sliderMax(5.0)
        .build());

    public final Setting<Boolean> customWindowTitle = sgVisual.add(new BoolSetting.Builder()
        .name("custom-window-title")
        .description("Eigener Fenstertitel.")
        .defaultValue(false)
        .onChanged(value -> Coconut.mc.updateWindowTitle())
        .build());

    public final Setting<String> customWindowTitleText = sgVisual.add(new StringSetting.Builder()
        .name("window-title-text")
        .description("Text im Fenstertitel.")
        .visible(customWindowTitle::get)
        .defaultValue("Minecraft {mc_version} - Coconut")
        .onChanged(value -> Coconut.mc.updateWindowTitle())
        .build());

    public final Setting<Boolean> chatFeedback = sgChat.add(new BoolSetting.Builder()
        .name("chat-feedback")
        .description("Chat-Meldungen der Module: beim Umschalten und alle Hinweise und Warnungen. Aus = der Chat bleibt still.")
        .defaultValue(true)
        .build());

    public final Setting<Integer> rotationHoldTicks = sgMisc.add(new IntSetting.Builder()
        .name("rotation-hold")
        .description("Wie lange serverseitige Rotationen gehalten werden.")
        .defaultValue(4)
        .build());

    public final Setting<Boolean> useTeamColor = sgMisc.add(new BoolSetting.Builder()
        .name("use-team-color")
        .description("Teamfarbe der Spieler fuer ESP und Tracer benutzen.")
        .defaultValue(true)
        .build());

    public final SettingGroup statisticsSettings = settings.createGroup("Statistik");

    public final Setting<Statistics.Period> statsPeriod = statisticsSettings.add(new EnumSetting.Builder<Statistics.Period>()
        .name("zeitspanne").description("Zeitraum für den Verlauf und die Summen.")
        .defaultValue(Statistics.Period.SESSION).build());

    public final Setting<Boolean> statsMoney = statisticsSettings.add(new BoolSetting.Builder()
        .name("geld-tracken").description("Kontostand und Veränderungen aus der Server-Sidebar erfassen.")
        .defaultValue(true).build());

    public final Setting<String> statsMoneyLabels = statisticsSettings.add(new StringSetting.Builder()
        .name("geld-zeile").description("Beschriftungen in der Sidebar, durch Kommas getrennt. Änderungen starten den Geldverlauf neu.")
        .defaultValue("Geld, Money, Balance, Kontostand, Cash, Saldo, Coins, Münzen")
        .visible(statsMoney::get).build());

    public final Setting<Boolean> statsBlocks = statisticsSettings.add(new BoolSetting.Builder()
        .name("blöcke-tracken").description("Deine abgebauten Blöcke nach Blocktyp zählen.")
        .defaultValue(true).build());

    public final Setting<List<Block>> statsBlockFilter = statisticsSettings.add(new BlockListSetting.Builder()
        .name("blockfilter").description("Nur diese Blöcke anzeigen. Eine leere Auswahl zeigt alle an.")
        .visible(statsBlocks::get).build());

    public final Setting<Boolean> statsCreative = statisticsSettings.add(new BoolSetting.Builder()
        .name("kreativmodus-zählen").description("Auch im Kreativmodus abgebaute Blöcke zählen.")
        .defaultValue(false).visible(statsBlocks::get).build());

    public final Setting<Statistics.AreaMining> statsAreaMining = statisticsSettings.add(new EnumSetting.Builder<Statistics.AreaMining>()
        .name("flächenabbau-3x3")
        .description("Automatisch erkennt 3×3-Werkzeuge und Gruppen von Nachbarblöcken. Immer zählt auch einzelne Nachbarn mit Werkzeugen ohne 3×3-Kennung.")
        .defaultValue(Statistics.AreaMining.AUTO).visible(statsBlocks::get).build());

    public final Setting<Boolean> statsDeaths = statisticsSettings.add(new BoolSetting.Builder()
        .name("tode-tracken").description("Eigene Tode zählen.")
        .defaultValue(true).build());

    public final Setting<Boolean> statsRanking = statisticsSettings.add(new BoolSetting.Builder()
        .name("block-rangliste").description("Zeigt die drei häufigsten Blocktypen im gewählten Zeitraum.")
        .defaultValue(true).visible(statsBlocks::get).build());

    public final Setting<SettingColor> statsMoneyColor = statisticsSettings.add(new ColorSetting.Builder()
        .name("geld-farbe").description("Farbe der Linie für den Kontostand.")
        .defaultValue(new SettingColor(62, 186, 128, 255)).visible(statsMoney::get).build());

    public final Setting<SettingColor> statsBlockColor = statisticsSettings.add(new ColorSetting.Builder()
        .name("block-farbe").description("Farbe der Balken für den Abbau und die Rangliste.")
        .defaultValue(new SettingColor(74, 155, 237, 255)).visible(statsBlocks::get).build());

    private Config() {}

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = new NbtCompound();
        tag.put("settings", settings.toTag());
        return tag;
    }

    @Override
    public Config fromTag(NbtCompound tag) {
        settings.fromTag(tag.getCompoundOrEmpty("settings"));
        return this;
    }
}
