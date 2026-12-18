package coconut.modules.combat;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.render.Render2DEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.render.ShapeMode;
import coconut.render.text.TextRenderer;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.setting.StringSetting;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.player.Rotations;
import coconut.util.render.NametagUtils;
import coconut.util.render.color.Color;
import coconut.util.world.BlockUtils;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/**
 * Zwei Accounts, eine Taste: du drueckst, der zweite Account schliesst eine Falltuer.
 *
 * <p>Beide Minecraft-Instanzen laufen auf diesem PC und reden ueber eine kleine Leitung auf
 * {@code localhost} miteinander ("Bridge"). Die Instanz mit der Rolle <b>Ziehen</b> hoert
 * zu, die mit der Rolle <b>Ausloesen</b> schickt beim Tastendruck die Position der Falltuer.
 * Nach aussen ist nichts offen - die Leitung nimmt nur Verbindungen vom eigenen Rechner an.
 *
 * <p>Die Falltueren waehlt der ausloesende Account aus: "Trapdoors auswaehlen" schliesst
 * die GUI, dann markiert jeder Linksklick auf eine Falltuer sie mit der naechsten Nummer
 * (noch einmal klicken entfernt sie wieder); Schalter aus oder Rechtsklick beendet die Auswahl.
 * "Trapdoors zuruecksetzen" vergisst alle auf einmal. Jeder Tastendruck zieht die naechste
 * Nummer, nach der letzten geht es wieder bei 1 los. Der ziehende Account braucht nur die
 * Rolle - er bekommt die Position mitgeschickt.
 */
public class AutoPull extends Module {
    public enum Role { Ausloesen, Ziehen }

    /** Fester Port der Leitung - beide Instanzen treffen sich dort. */
    private static final int PORT = 25599;

    /** So weit reicht das Markieren - weiter als ein Klick in der Welt, damit man die Falle von aussen einrichten kann. */
    private static final double MARK_RANGE = 64.0;

    private static final Color NUMBER_COLOR = new Color(255, 255, 255);
    private static final Color NEXT_COLOR = new Color(255, 210, 90);
    private static final Color BOX_SIDES = new Color(255, 255, 255, 30);
    private static final Color BOX_LINES = new Color(255, 255, 255, 170);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Role> role = sgGeneral.add(new EnumSetting.Builder<Role>()
        .name("role")
        .description("Ausloesen: dein Account, du drueckst die Taste. Ziehen: der zweite Account, er schliesst die Falltuer.")
        .defaultValue(Role.Ausloesen)
        .build());

    private final Setting<Keybind> pullKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("pull-key")
        .description("Taste: der zweite Account schliesst die naechste Falltuer.")
        .defaultValue(Keybind.none())
        .visible(() -> role.get() == Role.Ausloesen)
        .build());

    private final Setting<Integer> next = sgGeneral.add(new IntSetting.Builder()
        .name("next-trapdoor")
        .description("Welche Nummer als naechstes gezogen wird. Zaehlt nach jedem Ziehen weiter.")
        .defaultValue(1)
        .range(1, 20)
        .sliderRange(1, 9)
        .visible(() -> role.get() == Role.Ausloesen)
        .build());

    private final Setting<Boolean> select = sgGeneral.add(new BoolSetting.Builder()
        .name("select-trapdoors")
        .description("An: GUI schliesst, Falltueren per Linksklick nummerieren, nochmal klicken entfernt. Aus (oder Rechtsklick): Auswahl beenden.")
        .defaultValue(false)
        .visible(() -> role.get() == Role.Ausloesen)
        .onChanged(on -> {
            if (on) startSelecting();
            else finishSelecting();
        })
        .build());

    private final Setting<Boolean> reset = sgGeneral.add(new BoolSetting.Builder()
        .name("reset-trapdoors")
        .description("Alle markierten Falltueren vergessen und wieder bei Nummer 1 anfangen.")
        .defaultValue(false)
        .visible(() -> role.get() == Role.Ausloesen)
        .onChanged(on -> {
            if (on) resetTrapdoors();
        })
        .build());

    /** Die markierten Falltueren, Nummer 1, 2, ... - als "x y z; x y z". Nur fuers Speichern. */
    private final Setting<String> trapdoors = sgGeneral.add(new StringSetting.Builder()
        .name("trapdoors")
        .description("Die markierten Falltueren.")
        .defaultValue("")
        .visible(() -> false)
        .build());

    /** Auftraege vom Netzwerk-Thread: Position der Falltuer. */
    private final Queue<BlockPos> requests = new ConcurrentLinkedQueue<>();

    /** Meldungen von Hintergrund-Threads - in den Chat duerfen sie erst im Tick. */
    private final Queue<String> messages = new ConcurrentLinkedQueue<>();

    private ServerSocket server;
    private boolean portFailed;
    private boolean selecting;
    private final Vector3d labelPos = new Vector3d();

    public AutoPull() {
        super(Categories.Combat, "auto-pull", "Zwei Accounts: Taste bei dir, der zweite schliesst die Falltuer.", "pull", "trapdoor", "falltuer");
    }

    @Override
    public void onDeactivate() {
        stopServer();
        requests.clear();
        select.set(false);
        selecting = false;
        portFailed = false;
    }

    // ------------------------------------------------------------------ Auswaehlen

    /** Auswahl starten und die GUI schliessen - der Schalter bleibt an, bis die Auswahl endet. */
    private void startSelecting() {
        // Beim Laden der Config oder im Hauptmenue gibt es nichts auszuwaehlen
        if (mc.player == null || role.get() != Role.Ausloesen) {
            this.select.set(false);
            return;
        }

        selecting = true;
        mc.execute(() -> mc.gui.setScreen(null));
        info("Falltueren per Linksklick nummerieren, nochmal klicken entfernt. Beenden: Rechtsklick oder Schalter aus.");
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press || mc.gui.screen() != null || mc.player == null) return;

        if (selecting) {
            if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) toggleLookedAt();
            else if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) select.set(false);
            else return;
            event.cancel();
            return;
        }

        if (pullKey.get().matches(event.input)) trigger();
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press || mc.gui.screen() != null) return;
        if (!selecting && pullKey.get().matches(event.input)) trigger();
    }

    private void toggleLookedAt() {
        HitResult hit = mc.player.pick(MARK_RANGE, 0.0F, false);
        if (!(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK
            || !(mc.level.getBlockState(block.getBlockPos()).getBlock() instanceof TrapDoorBlock)) {
            warning("Dafuer eine Falltuer ansehen.");
            return;
        }

        BlockPos pos = block.getBlockPos();
        List<BlockPos> saved = savedTrapdoors();
        if (saved.remove(pos)) info("Falltuer entfernt - jetzt %d markiert.", saved.size());
        else {
            saved.add(pos);
            info("Falltuer Nummer %d markiert.", saved.size());
        }
        save(saved);
    }

    /** Wie "Trapdoors auswaehlen" ein Knopf: alles vergessen, Schalter wieder aus. */
    private void resetTrapdoors() {
        this.reset.set(false);

        int count = savedTrapdoors().size();
        trapdoors.set("");
        next.set(1);
        if (mc.player != null) info("%d Falltueren vergessen.", count);
    }

    /** Auswahl beenden - ueber den Schalter in der GUI oder per Rechtsklick. */
    private void finishSelecting() {
        if (!selecting) return;
        selecting = false;
        next.set(1);
        info("Auswahl fertig: %d Falltueren.", savedTrapdoors().size());
    }

    // ------------------------------------------------------------------ Ausloesen

    /** Die naechste Falltuer an den zweiten Account schicken - im Hintergrund, damit nichts haengt. */
    private void trigger() {
        if (role.get() != Role.Ausloesen) return;

        List<BlockPos> saved = savedTrapdoors();
        if (saved.isEmpty()) {
            warning("Noch keine Falltueren ausgewaehlt.");
            return;
        }

        int number = Math.min(next.get(), saved.size());
        BlockPos pos = saved.get(number - 1);
        next.set(number % saved.size() + 1);

        Thread.ofVirtual().name("coconut-auto-pull").start(() -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 250);
                OutputStream out = socket.getOutputStream();
                out.write(("PULL " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + "\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
            } catch (IOException e) {
                messages.add("Kein Account mit Rolle \"Ziehen\" gefunden - laeuft Auto Pull dort?");
            }
        });
    }

    // ------------------------------------------------------------------ Ziehen

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        String message;
        while ((message = messages.poll()) != null) warning(message);

        // Die Leitung laeuft nur bei der Rolle "Ziehen"
        if (role.get() == Role.Ziehen) {
            if (server == null && !portFailed) startServer();
        } else {
            if (server != null) stopServer();
            portFailed = false;
        }
        if (role.get() != Role.Ausloesen && selecting) select.set(false);

        if (mc.player == null || mc.level == null) {
            requests.clear();
            return;
        }

        BlockPos pos;
        while ((pos = requests.poll()) != null) pull(pos);
    }

    /** Die Falltuer schliessen - ist sie schon zu, passiert nichts. */
    private void pull(BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        if (!(state.getBlock() instanceof TrapDoorBlock)) {
            warning("Bei %d %d %d ist keine Falltuer.", pos.getX(), pos.getY(), pos.getZ());
            return;
        }
        if (state.is(Blocks.IRON_TRAPDOOR)) {
            warning("Eisen-Falltueren gehen nur mit Redstone.");
            return;
        }
        if (!state.getValue(TrapDoorBlock.OPEN)) return;

        Vec3 center = Vec3.atCenterOf(pos);
        if (mc.player.getEyePosition().distanceTo(center) > mc.player.blockInteractionRange()) {
            warning("Falltuer bei %d %d %d ist zu weit weg.", pos.getX(), pos.getY(), pos.getZ());
            return;
        }

        Direction side = BlockUtils.getDirection(pos);
        BlockHitResult hit = new BlockHitResult(center, side, pos, false);
        Rotations.rotate(Rotations.getYaw(center), Rotations.getPitch(center), 90, () -> BlockUtils.interact(hit, InteractionHand.MAIN_HAND, true));
    }

    // ------------------------------------------------------------------ Anzeige

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (role.get() != Role.Ausloesen) return;

        for (BlockPos pos : savedTrapdoors()) {
            event.renderer.box(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1,
                BOX_SIDES, BOX_LINES, ShapeMode.Both, 0);
        }
    }

    /** Ueber jeder markierten Falltuer ihre Nummer - die naechste in Gold. */
    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (role.get() != Role.Ausloesen) return;

        List<BlockPos> saved = savedTrapdoors();
        TextRenderer text = TextRenderer.get();
        int upcoming = Math.min(next.get(), saved.size());

        for (int i = 0; i < saved.size(); i++) {
            BlockPos pos = saved.get(i);
            labelPos.set(pos.getX() + 0.5, pos.getY() + 1.3, pos.getZ() + 0.5);
            if (!NametagUtils.to2D(labelPos, 1.5)) continue;

            String label = String.valueOf(i + 1);
            NametagUtils.begin(labelPos, event.drawContext);
            text.beginBig(event.drawContext);
            text.render(label, -text.getWidth(label, true) / 2.0, -text.getHeight(true), i + 1 == upcoming ? NEXT_COLOR : NUMBER_COLOR, true);
            text.end();
            NametagUtils.end(event.drawContext);
        }
    }

    // ------------------------------------------------------------------ Speichern

    private List<BlockPos> savedTrapdoors() {
        List<BlockPos> list = new ArrayList<>();
        for (String part : trapdoors.get().split(";")) {
            String[] xyz = part.trim().split("\\s+");
            if (xyz.length != 3) continue;
            try {
                list.add(new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])));
            } catch (NumberFormatException ignored) {
                // kaputter Eintrag - ueberspringen
            }
        }
        return list;
    }

    private void save(List<BlockPos> list) {
        List<String> parts = new ArrayList<>();
        for (BlockPos p : list) parts.add(p.getX() + " " + p.getY() + " " + p.getZ());
        trapdoors.set(String.join("; ", parts));
    }

    // ------------------------------------------------------------------ Leitung

    private void startServer() {
        try {
            ServerSocket socket = new ServerSocket(PORT, 4, InetAddress.getLoopbackAddress());
            server = socket;
            Thread.ofPlatform().daemon().name("coconut-auto-pull-server").start(() -> listen(socket));
        } catch (IOException e) {
            portFailed = true;
            warning("Die Leitung ist schon belegt - laeuft hier schon ein Account mit Rolle \"Ziehen\"?");
        }
    }

    private void listen(ServerSocket socket) {
        while (!socket.isClosed()) {
            try (Socket client = socket.accept()) {
                client.setSoTimeout(500);
                BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                String line = in.readLine();
                if (line == null || !line.startsWith("PULL ")) continue;

                String[] xyz = line.substring(5).trim().split("\\s+");
                if (xyz.length == 3) {
                    requests.add(new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])));
                }
            } catch (NumberFormatException ignored) {
                // Unsinn auf der Leitung - verwerfen
            } catch (IOException e) {
                if (socket.isClosed()) return;
                Coconut.LOG.debug("Auto Pull: Verbindung abgebrochen", e);
            }
        }
    }

    private void stopServer() {
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
                // schon zu
            }
        }
        server = null;
    }

    @Override
    public String getInfoString() {
        if (selecting) return "Auswahl";
        return role.get() == Role.Ziehen ? (server != null ? "hoert zu" : "aus") : null;
    }
}
