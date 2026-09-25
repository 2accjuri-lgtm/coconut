# Archiv

Module, die aus dem Client genommen wurden, aber nicht verloren gehen sollen. Sie werden
nicht mitgebaut. Zurueckholen: Datei wieder nach `src/main/java/<gleicher Pfad>` legen und
in `Modules.init()` registrieren.

| Modul | Datei | Hinweis |
|---|---|---|
| Auto Triple Tap | `coconut/modules/combat/AutoTripleTap.java` | braucht zusaetzlich den Klick-Abfang in `MinecraftClientMixin.onAttack` (`handlesAttack()`) |
| Fake Scoreboard | `coconut/modules/render/FakeScoreboard.java` | |
| Bridge | `coconut/modules/fun/Bridge.java` | |
| Wireframe-Renderer (ESP-Modus) | `coconut/util/render/WireframeEntityRenderer.java` | ESP hat nur noch Box und Glow; fuer Wireframe den Modus in `EspBase` wieder anlegen |
