# Coconut – Lizenz-Härtung

Überarbeitung des bestehenden Cryptolens-Lizenzsystems. **Cryptolens bleibt das Backend, der
Key bleibt die Lizenz, das Key-Format bleibt gleich.** Ziel war nur: die Hürde dagegen, die
Lizenzprüfung aus der Release-JAR herauszupatchen, deutlich anheben – ohne neue Account-Pflicht
und ohne die bestehende, funktionierende Logik zu ersetzen.

> **Ehrliche Grenze vorweg:** Client-Code läuft auf fremder Maschine und lässt sich prinzipiell
> immer patchen. Wir machen das Cracken teuer und pro Update brüchig, nicht unmöglich. Siehe
> [Verbleibende Angriffsfläche](#9-verbleibende-angriffsfläche).

---

## 1. Was sich geändert hat (Überblick)

| Bereich | Vorher | Nachher |
|---|---|---|
| Aktivierung | Client ruft Cryptolens **direkt** auf, **Access-Token liegt in der JAR** | **`license-server/`** (Proxy) hält den Token, aktiviert bei Cryptolens; Client kennt nur öffentliche Werte |
| Freischalt-Zustand | loses `boolean unlocked()` | zentraler **`LicenseContext`**, leitet die Antwort live aus signierten Daten ab, kein setzbares Flag |
| Freischalt-Grenze | **ein** `if (unlocked()) startFeatures()` | **vier** unabhängige Guards in verschiedenen Subsystemen |
| Zusatz-Nachweis | nur Cryptolens-RSA-Signatur | zusätzlich kurzlebige **Ed25519-Sitzung**, server-signiert |
| Release-JAR | unobfuskiert | optionaler **yGuard + String-Verschlüsselung** per `-Pobfuscate=true` |
| Secrets in JAR | Cryptolens-Token | **keine** (nur öffentliche Schlüssel + Proxy-URL) |

---

## 2. Geänderte / neue Dateien

**Client (`src/main/java/coconut/license/`)**
- `LicenseConfig.java` – **umgebaut.** Kein Token mehr. Neu: `ED25519_PUBLIC_KEY`, `PROXY_URL`,
  `SESSION_GRACE_SECONDS`. `configured()` verlangt RSA-Key + Ed25519-Key + echte Proxy-URL.
- `Session.java` – **neu.** Liest/prüft die Ed25519-Sitzung (Signatur, Produkt, Rechnerbindung,
  Ablauf + Gnadenfrist). Eine manipulierte Sitzung wird nie zur `Session`.
- `LicenseContext.java` – **neu.** Der zentrale Zustand. Entsteht nur über die paketinterne
  Fabrik `from(...)` aus geprüften Teilen; `unlocked()` rechnet jedes Mal neu (Zustand +
  lebende Sitzungsprüfung). Kein öffentlicher „auf gültig setzen"-Weg.
- `LicenseClient.java` – **neu.** HTTP zum Proxy (`/v1/activate`, `/v1/session`).
- `LicenseManager.java` – **umgebaut.** Aktiviert über den Proxy statt direkt; prüft RSA-Lizenz
  **und** Ed25519-Sitzung; hält den `LicenseContext`; frischt die Sitzung still im Hintergrund
  auf. `verify()`/`expired()`/`machineBindingRequired()`/`machineCode()` **unverändert** (deshalb
  laufen die alten Tests weiter).
- `LicenseStorage.java` – **erweitert** um `session.txt` (lesen/schreiben/löschen).

**Client – Guards (Schritt 4)**
- `coconut/Coconut.java` – `startFeatures()` prüft weiter (jetzt über `LicenseContext`).
- `coconut/module/Modules.java` – `init()` lädt ohne Lizenz **kein** Modul.
- `coconut/module/Module.java` – `toggle()` schaltet ohne Lizenz **nichts** ein (Ausschalten bleibt erlaubt).
- `coconut/config/ConfigManager.java` – `load()` holt ohne Lizenz **nichts** aus der Config.

**Client – Build / Obfuskation**
- `coconut/rt/S.java` – **neu.** Laufzeit-Entschlüsselung für die String-Verschlüsselung.
- `build.gradle` – Token-Injektion **entfernt**; `coconut-license.properties`-Resource **gelöscht**;
  yGuard + String-Pass hinter `-Pobfuscate=true` (Standard **aus**), Enum-Keep-Liste **dynamisch**
  per ASM (veraltet nie).
- `gradle.properties` – Kommentar zum Token berichtigt.

**Server – neu (`license-server/`)**
- `src/main/java/coconut/licenseserver/CoconutLicenseServer.java` – der Proxy (JDK-`HttpServer`,
  Cryptolens-SDK, Ed25519-Signatur, Rate-Limit, `--genkey`).
- `build.gradle`, `settings.gradle`, Gradle-Wrapper.

**Tests**
- `SessionTest.java` (**neu**, echte Ed25519-Schlüssel), `LicenseContextTest.java` (**neu**),
  `LicenseManagerTest.java` / `LicenseStorageTest.java` (**laufen unverändert weiter**).

---

## 3. Ablauf (unverändert aus Nutzersicht)

```
Key eingeben
  → Proxy aktiviert bei Cryptolens   (Token nur auf dem Server)
  → Client prüft die RSA-Signatur     (Produkt, Sperre, Laufzeit, Rechner)
  → Client prüft die Ed25519-Sitzung   (kurzlebig, server-signiert)
  → beides lokal speichern (license.txt, session.txt)
  → Coconut startet
```

**Offline** bleibt bedienbar: liegt eine gültige, signierte Cryptolens-Lizenz vor, startet der
Client auch ohne Netz (`OFFLINE_VALID`). Die Sitzung ist zusätzliche Härte für den Online-Normalfall,
**keine** neue Hürde für Offline-Nutzer. Ein Serverausfall schaltet nichts frei, was vorher nicht galt;
die Gnadenfrist (`SESSION_GRACE_SECONDS`, Standard 3 Tage) fängt kurze Ausfälle ab.

---

## 4. Was DU noch einstellen musst (Pflicht, sonst bleibt der Client zu)

### 4a. Ed25519-Schlüsselpaar erzeugen
```bash
cd license-server
./gradlew run --args="--genkey"
```
Gibt zwei Werte aus:
- **Public Key (X.509, Base64)** → in `LicenseConfig.ED25519_PUBLIC_KEY` eintragen (Client).
- **Private Key (PKCS8, Base64)** → als Server-Env `COCONUT_ED25519_PRIVATE_KEY` (**geheim**, nie in den Client / nie committen).

### 4b. `LicenseConfig` füllen (Client)
- `ED25519_PUBLIC_KEY` = der öffentliche Schlüssel von oben.
- `PROXY_URL` = die öffentliche Adresse deines Servers (z. B. `https://license.deinedomain.tld`),
  ohne Schluss-`/`. Der Platzhalter `REPLACE-ME…` **muss** weg, sonst meldet der Client
  „Lizenzserver-Adresse fehlt" und bleibt zu (gewolltes Fail-Closed).

### 4c. Cryptolens-Dashboard
1. **Neuen Access-Token anlegen**, beschränkt auf **genau die Methode `Key → Activate`** und auf
   **dieses Produkt (ID 33349)** („Restrict token to product"). Keine weiteren Methoden
   (kein GetKey/CreateKey/…). Diesen Wert als Server-Env `CRYPTOLENS_TOKEN` setzen.
2. **Alten Token revoken/löschen** – siehe [Abschnitt 10](#10-token-rotation-wichtig).
3. Sicherstellen, dass das Produkt **signierte Aktivierungen** liefert und sein **RSA-Public-Key**
   der in `LicenseConfig.RSA_PUBLIC_KEY` ist (unverändert übernommen – nur prüfen).
4. Rechnerbindung steuerst du wie gehabt über **`MaxNoOfMachines`** pro Key (>0 = gebunden).

### 4d. Server-Env (alle an einer Stelle)
| Variable | Pflicht | Standard | Zweck |
|---|---|---|---|
| `CRYPTOLENS_TOKEN` | ja | – | Activate-only, produktgebunden |
| `COCONUT_ED25519_PRIVATE_KEY` | ja | – | PKCS8 Base64 aus `--genkey` |
| `CRYPTOLENS_PRODUCT_ID` | – | `33349` | Produkt |
| `RSA_PUBLIC_KEY` | – | der kompilierte | Cryptolens-Signaturprüfung |
| `SESSION_TTL_SECONDS` | – | `86400` | Sitzungslaufzeit (1 Tag) |
| `RATE_LIMIT_PER_MIN` | – | `20` | Aktivierungen/IP/Minute |
| `PORT` | – | `8080` | Server-Port |

---

## 5. Release-Build erstellen

```bash
# Dev (normal, debuggbar, nicht obfuskiert):
./gradlew build
./gradlew runClient

# Release (geschützt – yGuard + String-Verschlüsselung):
./gradlew build -Pobfuscate=true
#   -> build/libs/coconut-clean-1.0.0.jar
#   (abschaltbar einzeln: -PstringEnc=false)
```

Server starten/hosten:
```bash
cd license-server
# Env setzen (siehe 4d), dann:
./gradlew run
# oder für den Dauerbetrieb ein Startskript erzeugen:
./gradlew installDist     # -> license-server/build/install/coconut-license-server/bin/
```
Der Server braucht nur eine JRE 21 und ausgehendes HTTPS zu `api.cryptolens.io`. Stell ihm einen
HTTPS-Reverse-Proxy (nginx/Caddy) davor; er leitet `X-Forwarded-For` korrekt aus.

---

## 6. Lizenzprüfung testen

**Unit-Tests (ohne Netz/Server):**
```bash
./gradlew test
# LicenseManagerTest, SessionTest, LicenseContextTest, LicenseStorageTest – alle grün
```

**End-to-End gegen den laufenden Server** (echter Key + echter Token nötig):
```bash
# gültig:
curl -sX POST $PROXY/v1/activate -H 'Content-Type: application/json' \
  -d '{"key":"XXXX-XXXX-XXXX-XXXX","machineCode":"<mc>"}'
#   -> {"ok":true,"license":"...","session":"..."}

# ungültig / abgelaufen / gesperrt / deaktiviert:
#   -> {"ok":false,"code":"NOT_FOUND|EXPIRED|BLOCKED|MACHINE_LIMIT|...","error":"..."}
```
Den Maschinencode zeigt der Client im Log beim Start; zum Testen genügt irgendein fester String –
der Server bindet die Sitzung an dessen SHA-256.

**Im Spiel (manuell, von mir NICHT automatisiert prüfbar):** Release-JAR in eine 1.21.11-Fabric-Instanz
legen und abhaken: Fabric lädt ✓, Aktivierungsfenster erscheint ✓, gültiger Key schaltet frei ✓,
GUI öffnet ✓, Module funktionieren ✓, ungültiger/abgelaufener/gesperrter Key wird abgelehnt ✓,
Neustart ohne Netz nach einmaliger Aktivierung klappt ✓.

---

## 7. Was ich tatsächlich geprüft habe

- `./gradlew build` (obf **aus**) – **grün**, remapJar erzeugt gültige JAR, **ohne** `coconut-license.properties`.
- `./gradlew clean build -Pobfuscate=true` – **grün**: 2184 Strings in 139 Klassen verschlüsselt,
  48 Enums automatisch erkannt & (Konstanten) behalten, remapJar erfolgreich.
- Obf-JAR geprüft: Entrypoint + Mixins + `@EventHandler` behalten; Enum-Konstanten laut yGuard-Log
  erhalten (Klassen umbenannt, Feldnamen ohne `map=` = behalten); Lizenz-Interna umbenannt; **kein**
  Token; Jar-in-Jar-Libs (cryptolens, oshi) vorhanden; Zip intakt.
- `license-server` gegen das echte Cryptolens-SDK **kompiliert** (API passt).
- Unit-Tests inkl. echter Ed25519-Signaturen – **alle grün**.
- **Nicht** geprüft (nicht headless möglich): voller In-Game-Start und die Live-Cryptolens-HTTP-Antwort
  (braucht deinen echten Token + Key) – dafür die Checklisten in [6](#6-lizenzprüfung-testen).

---

## 8. Warum das die Hürde hebt (kurz)

- **Token weg aus der JAR:** der einzige extrahierbare Geheimwert ist verschwunden.
- **Kein Flag mehr:** `unlocked()` verifiziert bei jedem Aufruf eine Signatur – ein „Byte auf true
  kippen" gibt es nicht mehr; nötig ist ein Code-Patch.
- **Vier Guards in vier Subsystemen:** eine Stelle zu entfernen reicht nicht; Mixins sind ohne das
  Modul-Register ohnehin tot.
- **Server-Signatur:** der Normalfall hängt an einer Ed25519-Signatur, die nur dein Server erzeugt.
- **Obfuskation:** Namen weg, Strings verschlüsselt – die zu patchende Stelle ist nicht mehr
  offensichtlich und bricht bei jedem Release neu.

---

## 9. Verbleibende Angriffsfläche (ehrlich)

1. **Zentrale Prüfung patchbar.** Alle Guards münden in `LicenseContext.unlockedAt()`. Wer *dessen*
   Rumpf auf „immer wahr" patcht, öffnet alles – das ist die unvermeidbare Wurzel jeder
   Client-DRM. Abgemildert durch Krypto statt Boolean + Obfuskation. Weitere Härtung (mehrere,
   verschieden geformte Prüfpfade) ist möglich, aber mit sinkendem Nutzen und auf Kosten der
   Wartbarkeit – bewusst nicht ins Extrem getrieben.
2. **Rein lokale Features.** Fast alles läuft offline; ein Angreifer kann Code herausreißen. Nur
   Features, die echte Serverdaten bräuchten, wären fälschungssicher – die gibt es hier kaum.
3. **Offline-/RSA-Pfad.** Wer die `session.txt` löscht, landet auf dem Offline-Pfad – braucht aber
   weiterhin eine echte, maschinengebundene, RSA-signierte Lizenz. Kein Freifahrtschein.
4. **Proxy ist offen.** Jeder kann `/v1/activate` mit einem Key aufrufen (das ist sein Job).
   Gedeckelt per IP-Rate-Limit + Cryptolens-Maschinenlimit. Optionaler nächster Schritt: ein
   geteiltes Client↔Server-HMAC, damit nur die echte Mod den Proxy nutzen kann.
5. **In-Game-Lauf noch offen:** bitte die Checkliste in [6](#6-lizenzprüfung-testen) einmal durchgehen.

---

## 10. Token-Rotation (WICHTIG)

Der **alte Cryptolens-Access-Token war in jeder bisher ausgelieferten Release-JAR enthalten** und
ist damit als kompromittiert zu behandeln.

1. Im Cryptolens-Dashboard den **alten Token revoken/löschen**.
2. **Neuen** Token anlegen – nur `Activate`, nur Produkt 33349.
3. Neuen Token **nur** als Server-Env `CRYPTOLENS_TOKEN` setzen – nie in Client/Repo/JAR.
4. Prüfen, ob der alte Token in deiner globalen `~/.gradle/gradle.properties` (`cryptolens_token`)
   steht – dort löschen; die Build-Logik liest ihn nicht mehr.

Erst danach echte Release-JARs mit der neuen Architektur verteilen.
