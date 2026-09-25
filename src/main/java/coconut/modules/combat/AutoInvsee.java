package coconut.modules.combat;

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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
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
 * verwirft.
 *
 * <p>Kam der Name aus der Warteschlange, gilt das Menue, das danach aufgeht, als
 * Queue-Menue: schliesst man es mit ESC, geht {@code /rtpqueue} raus - man steht sofort
 * wieder in der Schlange ({@code requeue-on-esc}).
 */
public class AutoInvsee extends Module {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    /** Befehl, mit dem man sich wieder in die Warteschlange stellt. */
    private static final String REQUEUE_COMMAND = "rtpqueue";

    /** So lange nach dem /invsee aus der Queue wird auf das Menue gewartet (Ticks). */
    private static final int MENU_WAIT = 60;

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
        .defaultValue("(?i)gegner gefunden:?\\s+(\\w{3,16})")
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

    private final Queue<String> pending = new ArrayDeque<>();
    private final Set<String> seen = new HashSet<>();
    private int ticks;

    /** Namen aus der Warteschlange - nur deren Menue schickt beim Schliessen /rtpqueue. */
    private final Set<String> fromQueue = new HashSet<>();

    /** Restzeit, in der das naechste Menue als Queue-Menue gilt. */
    private int menuWait;

    /** Das offene Menue aus der Queue, sonst {@code null}. */
    private Screen queueMenu;

    public AutoInvsee() {
        super(Categories.Macros, "auto-invsee", "Schickt /invsee auf Tastendruck, nach Queue oder Duell.");

        // Laeuft im Hintergrund und wartet auf Meldungen - ESC fuers Pausemenue soll es nicht ausschalten
        stopsOnEscape = false;
    }

    @Override
    public void onActivate() {
        pending.clear();
        seen.clear();
        fromQueue.clear();
        ticks = 0;
        menuWait = 0;
        queueMenu = null;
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
            queue(name(player), true);
        } else if (chatInfo.get()) {
            warning("Kein Spieler im Blick.");
        }
    }

    /** Auf Tastendruck einmal die ganze Umgebung abklappern. */
    private void invseeNearby() {
        if (mc.player == null || mc.world == null) return;

        int before = pending.size();
        collectNearby(true);

        if (chatInfo.get()) info("%d Spieler in der Naehe vorgemerkt.", pending.size() - before);
    }

    // ------------------------------------------------------------------ Server-Meldungen

    @EventHandler
    private void onPacket(PacketEvent.Receive event) {
        String text = chatText(event.packet);
        if (text == null) return;

        if (queueEnabled.get()) {
            Matcher matcher = matcher(text);
            if (matcher != null && matcher.find() && queue(matcher.group(1), false)) fromQueue.add(matcher.group(1));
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

        for (String side : text.substring(at + duelMarker.get().length()).split("\\|")) {
            List<String> names = namesIn(side);
            if (names.isEmpty()) continue;

            // Die Seite mit dem eigenen Namen ist das eigene Team
            if (skipTeam.get() && names.stream().anyMatch(n -> n.equalsIgnoreCase(self))) continue;

            for (String name : names) {
                if (!name.equalsIgnoreCase(self)) queue(name, false);
            }
        }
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

    /** Geht kurz nach einem /invsee aus der Queue ein Menue auf, ist es das Queue-Menue. */
    @EventHandler
    private void onOpenScreen(OpenScreenEvent event) {
        if (menuWait > 0 && event.screen instanceof HandledScreen<?>) {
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

        if (nearbyEnabled.get()) collectNearby(false);

        if (menuWait > 0) menuWait--;
        // Anders geschlossen (E-Taste, Server) - dann ist es auch kein Queue-Menue mehr
        if (queueMenu != null && mc.currentScreen != queueMenu) queueMenu = null;

        if (++ticks < delay.get() || pending.isEmpty()) return;

        // Waehrend du tippst, wartet die Liste - das Menue von /invsee wuerde den Chat schliessen
        if (Utils.typing()) return;
        ticks = 0;

        String name = pending.poll();
        if (fromQueue.remove(name)) menuWait = MENU_WAIT;
        mc.getNetworkHandler().sendChatCommand(String.format(command.get(), name));
        if (chatInfo.get()) info("/%s", String.format(command.get(), name));
    }

    private void collectNearby(boolean force) {
        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player) continue;
            if (mc.player.distanceTo(player) > nearbyRange.get()) continue;

            queue(name(player), force);
        }
    }

    /** Doppelte Namen werden nur auf Tastendruck erneut geschickt. @return ob er neu vorgemerkt wurde */
    private boolean queue(String name, boolean force) {
        if (name == null || name.isBlank()) return false;
        if (!force && !seen.add(name)) return false;
        if (pending.contains(name)) return false;

        pending.add(name);
        return true;
    }

    private static String name(Entity entity) {
        return entity instanceof PlayerEntity player ? player.getGameProfile().name() : "";
    }

    private Matcher matcher(String text) {
        try {
            return Pattern.compile(queuePattern.get()).matcher(text);
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    @Override
    public String getInfoString() {
        return pending.isEmpty() ? null : pending.size() + " offen";
    }
}
