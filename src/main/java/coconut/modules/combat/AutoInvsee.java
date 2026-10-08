package coconut.modules.combat;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.game.OpenScreenEvent;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.Utils;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileUtil;
import net.minecraft.network.packet.s2c.play.ChatMessageS2CPacket;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/**
 * Schickt {@code /invsee} - auf Tastendruck, nach einer Server-Meldung oder fuer die Umgebung.
 *
 * <p>Zwei Arten von Meldungen werden gelesen. Die Warteschlange nennt einen einzelnen
 * Namen ("Gegner gefunden: ..."), das Duell dagegen nennt alle Beteiligten in einer
 * Winrate-Zeile, Seite gegen Seite durch einen senkrechten Strich getrennt. Im Duo stehen
 * zwei Namen pro Seite, verbunden mit einem Kaufmanns-Und.
 *
 * <p>Daraus ergibt sich von selbst, wen man in Ruhe laesst: die Seite, auf der der eigene
 * Name steht. Der Partner dort ist der eigene Mate, und den braucht man nicht abzuklopfen.
 *
 * <p>Die Befehle laufen einzeln und mit Abstand raus, damit der Server sie nicht als Spam
 * verwirft. Geht nach einem Befehl kein Menue auf, hat der Server ihn verschluckt - dann
 * wird derselbe Name noch einmal geschickt.
 *
 * <p>Kam der Name aus der Warteschlange, gilt das Menue, das danach aufgeht, als
 * Queue-Menue: schliesst man es mit ESC, geht {@code /rtpqueue} raus - man steht sofort
 * wieder in der Schlange ({@code requeue-on-esc}).
 */
public class AutoInvsee extends Module {
    /** Spielername - Bedrock-Spieler (Geyser/Floodgate) haben einen Punkt davor, der gehoert dazu. */
    private static final Pattern NAME = Pattern.compile("\\.?[A-Za-z0-9_]{3,16}");

    /** Standardmuster der Queue-Meldung; das alte ohne Punkt vor dem Namen wird automatisch ersetzt. */
    private static final String QUEUE_PATTERN = "(?i)gegner gefunden:?\\s+(\\.?\\w{3,16})";
    private static final String OLD_QUEUE_PATTERN = "(?i)gegner gefunden:?\\s+(\\w{3,16})";

    /** Alte Farbcodes, die manche Plugins noch in den Text schreiben. */
    private static final Pattern LEGACY_CODES = Pattern.compile("\u00a7.");

    /** Befehl, mit dem man sich wieder in die Warteschlange stellt. */
    private static final String REQUEUE_COMMAND = "rtpqueue";

    /** So lange nach dem /invsee aus der Queue wird auf das Menue gewartet (Ticks). */
    private static final int MENU_WAIT = 60;

    /** So lange wartet ein /invsee auf sein Menue, bevor er als verschluckt gilt (Ticks). */
    private static final int OPEN_WAIT = 40;

    /** Wie oft ein Name hoechstens geschickt wird, wenn kein Menue aufgeht. */
    private static final int MAX_TRIES = 3;

    /** Die Duell-Zeile nennt den Gegner aus der Queue oft noch einmal - so lange gilt er als erledigt. */
    private static final long DUEL_REPEAT_MS = 30_000;

    /** Dieselbe Queue-Meldung kurz hintereinander ist derselbe Gegner. */
    private static final long QUEUE_REPEAT_MS = 5_000;

    /**
     * Ein Serverwechsel (Queue -> Arena) laesst das Modul kurz aus- und wieder angehen. Liegt
     * dazwischen weniger als das, bleibt die Liste stehen.
     */
    private static final long SWITCH_MS = 15_000;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgQueue = settings.createGroup("Queue");
    private final SettingGroup sgNearby = settings.createGroup("Umgebung");
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<String> command = sgAdvanced.add(new StringSetting.Builder()
        .name("command")
        .description("Befehl ohne Schraegstrich; %s wird durch den Namen ersetzt.")
        .defaultValue("invsee %s")
        .build());

    private final Setting<Keybind> lookKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("look-key")
        .description("Taste fuer den Spieler, den du gerade ansiehst.")
        .defaultValue(Keybind.none())
        .action(this::invseeLookedAt)
        .build());

    private final Setting<Double> lookRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("look-range")
        .description("Wie weit der Blick dabei reicht.")
        .defaultValue(24.0)
        .min(3.0)
        .max(128.0)
        .sliderRange(5.0, 64.0)
        .build());

    private final Setting<Integer> delay = sgAdvanced.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei Befehlen.")
        .defaultValue(20)
        .min(1)
        .max(200)
        .sliderRange(5, 60)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Melden, wen es gerade anschaut.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> queueEnabled = sgQueue.add(new BoolSetting.Builder()
        .name("from-queue")
        .description("Namen aus der rtpqueue-Meldung automatisch abklappern.")
        .defaultValue(true)
        .build());

    private final Setting<String> queuePattern = sgAdvanced.add(new StringSetting.Builder()
        .name("queue-pattern")
        .description("Muster der Server-Meldung; die Klammer ist der Spielername. Standard passt auf \"Gegner gefunden: Name.\"")
        .defaultValue(QUEUE_PATTERN)
        .visible(queueEnabled::get)
        .build());

    private final Setting<Boolean> requeueOnEsc = sgQueue.add(new BoolSetting.Builder()
        .name("requeue-on-esc")
        .description("Das Menue aus der Queue mit ESC schliessen schickt /rtpqueue - man steht gleich wieder an.")
        .defaultValue(true)
        .visible(queueEnabled::get)
        .build());

    private final Setting<Boolean> duelEnabled = sgQueue.add(new BoolSetting.Builder()
        .name("from-duel")
        .description("Auch die Gegner aus der Duell-Meldung nehmen - im Duo beide.")
        .defaultValue(true)
        .build());

    private final Setting<String> duelMarker = sgAdvanced.add(new StringSetting.Builder()
        .name("duel-marker")
        .description("Woran die Duell-Zeile erkannt wird. Danach stehen die Seiten.")
        .defaultValue("Winrate:")
        .visible(duelEnabled::get)
        .build());

    private final Setting<Boolean> skipTeam = sgQueue.add(new BoolSetting.Builder()
        .name("skip-team")
        .description("Die eigene Seite auslassen - den eigenen Mate muss man nicht anschauen.")
        .defaultValue(true)
        .visible(duelEnabled::get)
        .build());

    private final Setting<Keybind> nearbyKey = sgNearby.add(new KeybindSetting.Builder()
        .name("nearby-key")
        .description("Taste: jeden Spieler in Reichweite einmal abklappern.")
        .defaultValue(Keybind.none())
        .action(this::invseeNearby)
        .build());

    private final Setting<Boolean> nearbyEnabled = sgNearby.add(new BoolSetting.Builder()
        .name("nearby-always")
        .description("Dauerhaft jeden Spieler in Reichweite anschauen. Meist reicht die Taste.")
        .defaultValue(false)
        .build());

    private final Setting<Double> nearbyRange = sgNearby.add(new DoubleSetting.Builder()
        .name("range")
        .description("Reichweite fuer die Umgebungssuche.")
        .defaultValue(32.0)
        .min(4.0)
        .max(256.0)
        .sliderRange(8.0, 128.0)
        .build());

    private final Deque<String> pending = new ArrayDeque<>();
    private int ticks;

    /** Wer von "nearby-always" schon vorgemerkt wurde - gilt pro Welt. */
    private final Set<String> seen = new HashSet<>();

    /** Wann ein Name zuletzt aus einer Meldung kam (klein geschrieben), damit das Duell ihn nicht doppelt schickt. */
    private final Map<String, Long> fromMessage = new HashMap<>();

    /** Namen aus der Warteschlange - nur deren Menue schickt beim Schliessen /rtpqueue. */
    private final Set<String> fromQueue = new HashSet<>();

    /** Der zuletzt geschickte Name, dessen Menue noch nicht aufging. */
    private String current;
    private int currentWait;

    /** Der Name, fuer den gerade Versuche laufen, und wie viele es schon waren. */
    private String retrying;
    private int tries;

    /** Restzeit, in der das naechste Menue als Queue-Menue gilt. */
    private int menuWait;

    /** Das offene Menue aus der Queue, sonst {@code null}. */
    private Screen queueMenu;

    /** Das zuletzt per /invsee geoeffnete Menue und fuer wen. */
    private Screen openMenu;
    private String menuFor;

    /** Namen, deren Menue schon offen war und wieder zu ist - kommt derselbe Gegner erneut, ist das ein neues Match. */
    private final Set<String> handled = new HashSet<>();

    /** Wann das Modul zuletzt (auch durch einen Weltwechsel) aus ging. */
    private long deactivatedAt;

    public AutoInvsee() {
        super(Categories.Macros, "auto-invsee", "Schickt /invsee auf Tastendruck, nach Queue oder Duell.");

        // Laeuft im Hintergrund und wartet auf Meldungen - ESC fuers Pausemenue soll es nicht ausschalten
        stopsOnEscape = false;

        // Der Chat wird dauerhaft mitgelesen. Beim Serverwechsel meldet sich das Modul kurz ab -
        // genau dann kommt oft die "Gegner gefunden"-Zeile, und die ginge sonst verloren.
        Coconut.EVENTS.subscribe(new ChatListener());
    }

    @Override
    public void onActivate() {
        seen.clear();
        queueMenu = null;
        menuWait = 0;

        // Nur ein Serverwechsel - was noch offen ist, wird auf dem neuen Server weiter abgearbeitet
        if (System.currentTimeMillis() - deactivatedAt < SWITCH_MS) return;

        pending.clear();
        fromMessage.clear();
        handled.clear();
        fromQueue.clear();
        current = null;
        retrying = null;
        ticks = 0;
    }

    @Override
    public void onDeactivate() {
        deactivatedAt = System.currentTimeMillis();
    }

    // ------------------------------------------------------------------ Tasten

    /** Den Spieler nehmen, auf den geschaut wird - mit eigener Reichweite, nicht nur auf Armlaenge. */
    private void invseeLookedAt() {
        if (mc.player == null || mc.world == null) return;

        double reach = lookRange.get();
        Vec3d eyes = mc.player.getEyePos();
        Vec3d end = eyes.add(mc.player.getRotationVec(1.0F).multiply(reach));

        EntityHitResult hit = ProjectileUtil.raycast(mc.player, eyes, end,
            mc.player.getBoundingBox().stretch(mc.player.getRotationVec(1.0F).multiply(reach)).expand(1.0),
            entity -> entity instanceof PlayerEntity && entity != mc.player && !entity.isSpectator(),
            reach * reach);

        if (hit != null && hit.getEntity() instanceof PlayerEntity player) {
            queue(name(player));
        } else if (chatInfo.get()) {
            warning("Kein Spieler im Blick.");
        }
    }

    /** Auf Tastendruck einmal die ganze Umgebung abklappern. */
    private void invseeNearby() {
        if (mc.player == null || mc.world == null) return;

        int added = 0;
        for (PlayerEntity player : nearby()) {
            if (queue(name(player))) added++;
        }

        if (chatInfo.get()) info("%d Spieler in der Naehe vorgemerkt.", added);
    }

    // ------------------------------------------------------------------ Server-Meldungen

    /**
     * Liest den Chat unabhaengig davon, ob das Modul gerade angemeldet ist.
     *
     * <p>Pakete kommen auf dem Netzwerk-Thread an. Ausgewertet wird erst im Spiel-Thread -
     * in der Reihenfolge, in der der Server die Pakete geschickt hat, und ohne dass zwei
     * Threads gleichzeitig an der Liste schreiben.
     */
    private final class ChatListener {
        @EventHandler
        private void onPacket(PacketEvent.Receive event) {
            if (!isActive()) return;

            String text = chatText(event.packet);
            if (text != null) mc.execute(() -> onChat(text));
        }
    }

    private void onChat(String raw) {
        if (!isActive()) return;

        String text = LEGACY_CODES.matcher(raw).replaceAll("");

        if (queueEnabled.get()) {
            Matcher matcher = matcher(text);
            if (matcher != null && matcher.find()) {
                String name = withDot(text, matcher);
                long now = System.currentTimeMillis();

                // Jede Queue-Meldung ist ein neuer Gegner, auch wenn man ihn schon mal hatte -
                // nur dieselbe Zeile mehrfach hintereinander (Actionbar, Countdown) zaehlt einmal.
                // War sein Menue schon offen und ist wieder zu, ist es ein neues Match (gleicher Gegner nochmal).
                Long last = fromMessage.put(key(name), now);
                if (last == null || now - last >= QUEUE_REPEAT_MS || handled.remove(key(name))) {
                    fromQueue.add(name);
                    queue(name);
                }
            }
        }

        if (duelEnabled.get()) readDuel(text);
    }

    /**
     * Der Text einer Chatzeile, oder {@code null}, wenn das Paket keine ist.
     *
     * <p>Es gibt zwei Sorten: Systemmeldungen und Spielernachrichten. Welche davon ein
     * Server fuer seine Ansagen nimmt, ist ihm ueberlassen - manche Plugins schreiben als
     * System, andere als Spieler. Wer nur eine davon liest, verpasst die Haelfte.
     */
    private static String chatText(net.minecraft.network.packet.Packet<?> packet) {
        if (packet instanceof GameMessageS2CPacket system) return system.content().getString();

        if (packet instanceof ChatMessageS2CPacket chat) {
            return chat.unsignedContent() != null ? chat.unsignedContent().getString() : chat.body().content();
        }

        return null;
    }

    /**
     * Die Duell-Zeile auswerten.
     *
     * <p>Hinter der Marke stehen die Seiten, getrennt durch einen senkrechten Strich. Eine
     * Seite sieht aus wie "Name: 60.0%" oder im Duo "Name &amp; Name: 60.0%" - die Namen
     * stehen also vor dem letzten Doppelpunkt.
     */
    private void readDuel(String text) {
        int at = text.toLowerCase(Locale.ROOT).indexOf(duelMarker.get().toLowerCase(Locale.ROOT));
        if (at == -1) return;

        String self = mc.player == null ? "" : name(mc.player);
        long now = System.currentTimeMillis();

        for (String side : text.substring(at + duelMarker.get().length()).split("\\|")) {
            List<String> names = namesIn(side);
            if (names.isEmpty()) continue;

            // Die Seite mit dem eigenen Namen ist das eigene Team
            if (skipTeam.get() && names.stream().anyMatch(n -> n.equalsIgnoreCase(self))) continue;

            for (String name : names) {
                if (name.equalsIgnoreCase(self)) continue;

                // Gerade schon aus der Queue-Meldung gekommen - nicht zweimal anschauen
                Long last = fromMessage.put(key(name), now);
                if (last != null && now - last < DUEL_REPEAT_MS) continue;

                queue(name);
            }
        }
    }

    /**
     * Der Name aus der Queue-Meldung - mit dem Punkt der Bedrock-Spieler, auch wenn ein eigenes
     * (altes) Muster ihn nicht mitfaengt.
     */
    private static String withDot(String text, Matcher matcher) {
        String name = matcher.group(1);
        int start = matcher.start(1);
        if (!name.startsWith(".") && start > 0 && text.charAt(start - 1) == '.') name = "." + name;
        return name;
    }

    /** Die Namen einer Seite: alles vor dem letzten Doppelpunkt, am Kaufmanns-Und geteilt. */
    private static List<String> namesIn(String side) {
        int colon = side.lastIndexOf(':');
        String part = colon == -1 ? side : side.substring(0, colon);

        List<String> names = new ArrayList<>(2);
        for (String piece : part.split("&")) {
            String name = piece.trim();
            if (NAME.matcher(name).matches()) names.add(name);
        }

        return names;
    }

    // ------------------------------------------------------------------ Zurueck in die Queue

    /** Ein Menue nach dem /invsee bestaetigt ihn - und ist es einer aus der Queue, ist es das Queue-Menue. */
    @EventHandler
    private void onOpenScreen(OpenScreenEvent event) {
        if (!(event.screen instanceof HandledScreen<?>)) return;
        if (event.screen instanceof InventoryScreen || event.screen instanceof CreativeInventoryScreen) return;

        menuFor = current;
        openMenu = event.screen;
        finish();

        if (menuWait > 0) {
            queueMenu = event.screen;
            menuWait = 0;
        }
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.isCancelled() || event.action != KeyAction.Press || event.key() != GLFW.GLFW_KEY_ESCAPE) return;
        if (queueMenu == null || mc.currentScreen != queueMenu || mc.getNetworkHandler() == null) return;

        queueMenu = null;
        if (!requeueOnEsc.get()) return;

        mc.getNetworkHandler().sendChatCommand(REQUEUE_COMMAND);
        if (chatInfo.get()) info("/%s", REQUEUE_COMMAND);
    }

    // ------------------------------------------------------------------ Abarbeiten

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        if (nearbyEnabled.get()) {
            for (PlayerEntity player : nearby()) {
                String name = name(player);
                if (seen.add(name)) queue(name);
            }
        }

        if (menuWait > 0) menuWait--;
        // Menue wieder zu: kommt derselbe Gegner gleich nochmal aus der Queue, wird er neu angeschaut
        if (openMenu != null && mc.currentScreen != openMenu) {
            if (menuFor != null) handled.add(key(menuFor));
            openMenu = null;
            menuFor = null;
        }
        // Anders geschlossen (E-Taste, Server) - dann ist es auch kein Queue-Menue mehr
        if (queueMenu != null && mc.currentScreen != queueMenu) queueMenu = null;

        ticks++;

        // Kein Menue auf den letzten Befehl - der Server hat ihn verschluckt (Spam-Schutz, Teleport)
        if (current != null && --currentWait <= 0) {
            if (tries < MAX_TRIES) {
                pending.remove(current);
                pending.addFirst(current);
                current = null;
            } else {
                if (chatInfo.get()) warning("Kein Menue fuer %s.", current);
                finish();
            }
        }

        if (current != null || ticks < delay.get() || pending.isEmpty()) return;

        // Waehrend du tippst, wartet die Liste - das Menue von /invsee wuerde den Chat schliessen
        if (Utils.typing()) return;

        String name = pending.poll();
        send(name);
    }

    private void send(String name) {
        // Derselbe Name direkt nochmal heisst: der letzte Versuch kam nicht an
        tries = name.equals(retrying) ? tries + 1 : 1;
        retrying = name;
        current = name;
        currentWait = OPEN_WAIT;
        ticks = 0;

        if (fromQueue.contains(name)) menuWait = MENU_WAIT;

        String line = String.format(command.get(), name);
        mc.getNetworkHandler().sendChatCommand(line);
        if (chatInfo.get()) info(tries > 1 ? "/%s (Versuch %d)" : "/%s", line, tries);
    }

    /** Der Befehl ist durch (Menue ging auf) oder aufgegeben. */
    private void finish() {
        if (current != null) fromQueue.remove(current);
        current = null;
        retrying = null;
    }

    private List<PlayerEntity> nearby() {
        List<PlayerEntity> players = new ArrayList<>();
        if (mc.world == null || mc.player == null) return players;

        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player || player.isRemoved()) continue;
            if (mc.player.distanceTo(player) > nearbyRange.get()) continue;

            players.add(player);
        }

        return players;
    }

    /** Merkt einen Namen vor, falls er nicht schon wartet. @return ob er neu dazukam */
    private boolean queue(String name) {
        if (name == null || name.isBlank()) return false;
        if (name.equals(current) || pending.contains(name)) return false;

        pending.add(name);
        return true;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static String name(Entity entity) {
        return entity instanceof PlayerEntity player ? player.getGameProfile().name() : "";
    }

    private Matcher matcher(String text) {
        String pattern = queuePattern.get();
        // Altes Standardmuster (gespeichert) kennt den Punkt der Bedrock-Spieler nicht - durch das neue ersetzen
        if (pattern.equals(OLD_QUEUE_PATTERN)) pattern = QUEUE_PATTERN;
        try {
            return Pattern.compile(pattern).matcher(text);
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    @Override
    public String getInfoString() {
        int open = pending.size() + (current != null ? 1 : 0);
        return open == 0 ? null : open + " offen";
    }
}
