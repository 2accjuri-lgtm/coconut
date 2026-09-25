# Coconut Clean

Abgespeckter Coconut-Build für Minecraft 1.21.11 (Fabric, Yarn-Mappings, Java 21).

Gleicher Kern wie der große Client – **Module**, **Settings**, **Event-Bus**, **ClickGUI** –,
aber nur die Module, die wirklich gebraucht werden. Alles, was daran hing (Baritone-Anbindung,
Chat-System, Inventar-Automatik, Bewegungsmodule, Donut-Kram), ist raus: weniger Mixins,
weniger Events pro Tick, kleinerer Jar.

```
./gradlew build       # baut build/libs/coconut-clean-1.0.0.jar
./gradlew runClient   # startet Minecraft mit dem Client
```

GUI öffnen: **Rechte Umschalttaste** (in den Minecraft-Steuerungsoptionen änderbar).

> Der Mod behält die ID `coconut` und kann deshalb **nicht zusammen** mit dem großen
> Coconut in derselben Instanz laufen – entweder das eine Jar oder das andere.

---

## Module

| Kategorie | Modul | Was es tut |
|---|---|---|
| **Render** | Block ESP | Markiert gesuchte Blöcke durch Wände, gruppiert nach Ader |
| | Player ESP | Malt Spieler durch Wände an (Box, Wireframe, 2D, Glow) – mit Tracern |
| | Entity ESP | Dasselbe für alles, was kein Spieler ist – welche Typen, steht in `entities` |
| | Nametags | Namensschilder für Spieler, Items und andere Entities |
| | Freecam | Kamera frei bewegen, Abbauen läuft weiter von der echten Position |
| | Freelook | Nur die Kamera drehen, der Spieler bleibt stehen wie er steht (optional durch Wände) |
| | Item Size | Eigene Größe für Items auf dem Boden, pro Item einstellbar |
| | Fake Scoreboard | Eigenes Scoreboard-Overlay |
| | Hide Scoreboard | Blendet das Server-Scoreboard aus |
| | Spotify HUD | Zeigt den laufenden Titel – gelesen aus dem Fenstertitel, ohne Konto oder Schlüssel |
| **Combat** | Shield Breaker | Bricht Schilde mit der Axt – nur wenn das Schild den Schlag auch abfangen würde |
| | Fast XP | Wirft Erfahrungsflaschen mit fester Rate, solange Benutzen gehalten wird |
| | Lever Protect | Nimmt Hebeln (auf Wunsch auch Knöpfen) die Hitbox – man klickt durch sie hindurch |
| | Ely Protect | Fängt Klicks auf Armor Stands ab, solange Rüstung in der Hand liegt |
| | Auto Totem | Totem in die Nebenhand – sofort oder erst beim Öffnen des Inventars; fester Hotbarplatz; Slotwechsel nach einem Pop |
| | Auto Drain | Setzt fremde 1x1-Wasserquellen mit Hebeln zu, eigenes Wasser bleibt stehen |
| | Anti Invis | Zeigt unsichtbare Spieler wieder an |
| | Auto Invsee | `/invsee` per Hotkey, nach einer rtpqueue-Meldung oder für alle in Reichweite |
| | Auto Mace | Wechselt im Fallen auf die Mace; blockt das Ziel, geht erst ein Axthieb aufs Schild |
| | Auto Obsidian | Setzt Obsidian in das Loch, das ein eingewebter Gegner gräbt |
| | Cobweb Crit | Schleicht einen Tick nach dem Absprung, damit der Sprung im Netzloch flach bleibt |
| **Macros** | Hugo AH Seller | Verkauft per `/ah sell <preis> [<menge>]` |
| | Donut AH Seller | Legt erst die exakte Menge in die Hand, dann `/ah sell <preis>` |
| | Auto Text | Fünf Textbausteine auf frei wählbaren Tasten |
| | Sell Macro | Schickt `/sell`, räumt das Inventar ins Menü und schließt es wieder |

**Player ESP und Entity ESP** teilen sich den Unterbau `EspBase` – gleiche Modi, Farben und
Tracer, getrennt einstellbar. Modi sind **Box** (Standard), Wireframe, 2D und Glow; den
Post-Process-Shader gibt es nicht mehr, er war der teuerste Teil des Renderers. Jedes ESP
bringt eigene Tracer mit (Ziel Kopf/Koerper/Fuesse, senkrechter Strich, Deckkraft).

---

## Aufbau

Die Schichten zeigen nur nach unten. Nichts unterhalb kennt die GUI, kein Modul kennt das Register.

```
coconut/
├─ Coconut.java        Einstiegspunkt: Bus, Verzeichnis, Startreihenfolge
│
├─ module/             Module · Category · Categories · Modules (das Register)
├─ setting/            Setting<T> + die konkreten Typen (Bool, Int, Double, Enum, Color, Listen …)
├─ event/              EventBus · @EventHandler · Cancellable
│  └─ events/          die Event-Klassen, nach Thema sortiert
├─ config/             Config (globale Optionen) · ConfigManager (NBT speichern/laden)
│
├─ gui/                ClickGuiScreen · SettingsView · SettingWidget(s) · Theme · Editoren
│
├─ modules/            die eigentlichen Features
│  └─ render/ combat/ macros/
│
├─ util/               Helfer: player, world, entity, render, misc
├─ render/             eigener Renderer (Mesh, Shader-Pipelines, Schriften)
├─ mixin/              die Haken in Minecraft – die meisten feuern nur Events
└─ iface/              „Duck Interfaces", die Mixins in Vanilla-Klassen einbauen
```

**Faustregeln, die den Aufbau zusammenhalten:**

| Regel | Warum |
|---|---|
| `Module` kennt weder `Modules` noch die GUI | ein Modul ist für sich allein lesbar und testbar |
| `Setting` kennt die GUI nicht | die GUI sucht sich das Widget zum Setting, nicht umgekehrt |
| Mixins enthalten möglichst wenig Logik | Spielverhalten steht in Modulen, nicht in Injections |
| Alles wird explizit registriert (kein Classpath-Scan) | Start ist schnell, jede Registrierung findet man mit einer Suche |
| Ein Event, das niemand liest, gibt es nicht | jeder Mixin-Hook kostet jeden Tick Zeit |

Die letzte Regel ist der Unterschied zum großen Client: dort feuern rund 50 Events, hier
sind es 16 – genau die, auf die ein verbliebenes Modul hört.

---

## Neues Modul hinzufügen

**1. Datei anlegen** unter `coconut/modules/<kategorie>/`:

```java
package coconut.modules.render;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;

public class Beispiel extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> intervall = sgGeneral.add(new IntSetting.Builder()
        .name("intervall")
        .description("Alle wie viele Ticks.")
        .defaultValue(20)
        .min(1)
        .sliderRange(1, 100)
        .build());

    private int ticks;

    public Beispiel() {
        super(Categories.Render, "beispiel", "Zählt Ticks und sagt Bescheid.");
    }

    @Override
    public void onActivate() {
        ticks = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (++ticks < intervall.get()) return;

        ticks = 0;
        info("Tick!");
    }
}
```

**2. Eine Zeile in [`Modules.init()`](src/main/java/coconut/module/Modules.java):**

```java
register(new coconut.modules.render.Beispiel());
```

GUI-Eintrag, Settings-Anzeige, Keybind, Speichern in `config.nbt` und An-/Abmelden am
Event-Bus passieren automatisch.

**Was ein Modul bekommt:** `onActivate()` / `onDeactivate()`, `@EventHandler`-Methoden
(laufen nur, solange das Modul an ist), `info/warning/error(...)` für den Chat, `mc`,
dazu `keybind`, `toggleOnBindRelease`, `chatFeedback`, `runInMainMenu`, `autoSubscribe`, `serialize`.

---

## Settings

| Typ | Widget in der GUI |
|---|---|
| `BoolSetting` | Kippschalter |
| `IntSetting`, `DoubleSetting` | Regler mit Wert-Pille (Pille anklicken = Zahl tippen) |
| `RangeSetting` | Regler mit zwei Griffen |
| `EnumSetting<T>` | Klick wechselt durch die Werte (Rechtsklick = rückwärts) |
| `StringSetting` | Textfeld |
| `ColorSetting` | Farbfläche (Sättigung/Helligkeit), Farbton, Alpha, Hex-Feld, Regenbogen |
| `KeybindSetting` | Klick, dann Taste drücken |
| `ItemListSetting`, `BlockListSetting`, `EntityTypeListSetting`, … | Listeneditor mit Vorschlägen |
| `ItemScaleSetting` | Editor mit einem Regler pro Item |

Jede Zeile hat rechts einen **Reset-Knopf** (Kreispfeil): blass, solange der Wert auf dem
Standard steht, hell und klickbar, sobald er abweicht. Der Knopf oben rechts in den
Modul-Settings setzt alle Werte des Moduls zurück.

**Abschnitte lassen sich zuklappen.** Ein Klick auf die Überschrift klappt eine Gruppe auf
oder zu, der Zustand liegt in `SettingGroup.sectionExpanded` und wird mitgespeichert. Module
mit vielen Reglern haben deshalb eine Gruppe **Erweitert**, die zugeklappt startet – dort
stehen Verzögerungen, Chat-Meldungen und Feinheiten, die man einmal einstellt und dann in
Ruhe lässt. Eine neue solche Gruppe ist eine Zeile:

```java
private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);
```

Der **Listeneditor** (Item-, Block-, Entity-Listen) zeigt zu jedem Eintrag das Item-Symbol und
den lesbaren Namen, gespeichert wird weiterhin die ID. Gesucht wird über einen
zusammengeschriebenen Schlüssel: `diamond sword`, `diamond_sword` und `diamondsword` finden
dasselbe, und ab vier Zeichen findet auch eine Eingabe mit Lücken – `nethstar` → Nether Star.

Gemeinsame Builder-Methoden: `.name()`, `.description()`, `.defaultValue()`,
`.visible(() -> …)`, `.onChanged(v -> …)`, `.onModuleActivated(s -> …)`.

**Neuen Setting-Typ anbinden:** Klasse in `coconut/setting/` anlegen (von `Setting<T>` erben,
`parseImpl`, `isValueValid`, `save`, `load`), dann in
[`SettingWidgets.create(...)`](src/main/java/coconut/gui/SettingWidgets.java) eine Zeile
ergänzen und ein Widget dazuschreiben. Die Settings selbst importieren nie etwas aus `gui`.

---

**ESC ist die Notbremse.** Läuft ein Makro aus der Kategorie Macros, schaltet der erste
ESC-Druck es aus, statt das Pausemenü zu öffnen. Läuft keines, tut ESC wie immer.

---

## Events

Ein Event ist eine simple Klasse; die meisten haben eine `get(...)`-Methode, die eine
wiederverwendete Instanz zurückgibt (spart Allokationen pro Frame).

```java
@EventHandler(priority = 100)              // größer = früher
private void onPacket(PacketEvent.Receive event) {
    if (event.packet instanceof PlaySoundS2CPacket) event.cancel();   // bei Cancellable
}
```

**Neues Event:** Klasse unter `coconut/event/events/…` anlegen und im passenden Mixin
`Coconut.EVENTS.post(MeinEvent.get(...))` aufrufen. Der Bus findet die Handler über den
Parametertyp – zu registrieren ist nichts. Beim Anlegen eines Events gehört der Mixin-Hook
dazu; beim Entfernen eines Moduls gehören beide wieder raus.

---

## GUI-Bedienung

| Aktion | Wirkung |
|---|---|
| Linksklick auf ein Modul | ein/aus |
| Rechtsklick auf ein Modul (oder „…") | Settings öffnen |
| Mittelklick auf ein Modul | Tastenbelegung setzen |
| Tippen | sucht sofort über alle Kategorien |
| ESC | leert die Suche, geht zurück, schließt erst dann |

Oben rechts: **Allgemeine Einstellungen** (Farben, Größe, Transparenz, Schrift),
**Configs** (Profile speichern/laden) und **Keybinds** (alle Belegungen auf einen Blick).

Alle Settings und die aktiven Module liegen in `.minecraft/coconut/config.nbt` und werden
beim Verlassen der Welt und beim Beenden gespeichert.

---

## Fallstricke, die schon einmal Zeit gekostet haben

- **`ShaderLoaderMixin` ist Pflicht, kein Extra.** Minecraft indiziert Shader unter
  `shaders/` *ohne* das Präfix (`coconut:pos_color.vsh`), unsere Pipelines fragen aber nach
  `coconut:shaders/pos_color.vsh`. Vanilla findet die Quelle deshalb nie
  („Couldn't find source for VERTEX shader"), die Pipelines bleiben unkompiliert und
  **alles Gezeichnete verschwindet lautlos** – die Module laufen weiter, man sieht nur nichts.
  `Pipelines.precompile()` lädt die Shader selbst über den ResourceManager und wird vom
  `ShaderLoaderMixin` nach jedem Resource-Reload aufgerufen.
- **Duck-Interfaces gehören nicht ins Mixin-Package** (`coconut.iface`, nicht
  `coconut.mixin.iface`), sonst `IllegalClassLoadError` beim Start.
- **Zweistufiger Start:** `onInitializeClient()` läuft, bevor es einen `MinecraftClient` gibt.
  Die echte Initialisierung ist `Coconut.lateInit()`, aufgerufen vom `MinecraftClientMixin`
  am Ende des Konstruktors. Wer dort einen `init()`-Aufruf vergisst, merkt es erst zur Laufzeit.
- **`coconut.mixins.json` muss zu den Dateien im Mixin-Ordner passen.** Ein Eintrag ohne
  Klasse lässt das Spiel schon beim Start abbrechen.

---

## Herkunft

Ausgedünnt aus dem großen Coconut (`Desktop/coconut-full`). Entfernt wurden 64 Module,
die Baritone-Anbindung, das Chat-/Prefix-System, der Inventar-Sortierer, der Ender-Chest-Speicher
und alles, was nur daran hing:

| | vorher | jetzt |
|---|---|---|
| Module | 74 | 25 |
| Java-Dateien | 361 | 191 |
| Codezeilen | 43 971 | 20 288 |
| Mixins | 67 | 30 |
| Events | 49 | 18 |
| Jar | 3,3 MB | 0,76 MB |
