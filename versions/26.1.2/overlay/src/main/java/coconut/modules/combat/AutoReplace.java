package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.entity.SendMovementPacketsEvent;
import coconut.event.events.entity.StartBreakingBlockEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.BlockUpdateEvent;
import coconut.event.events.world.TickEvent;
import coconut.iface.IClientPlayerInteractionManager;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import coconut.util.world.BlockUtils;
import coconut.util.world.OwnWater;
import coconut.util.world.PlacePlan;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Setzt wieder hin, was ein Gegner gerade abbaut (frueher "Auto Obsidian").
 *
 * <ul>
 *   <li>Netze und Hebel kommen immer zurueck - der Hebel an dieselbe Seite und in dieselbe
 *       Richtung. Ausnahme: steckt seine ganze Hitbox in dem einen Netz, das er abbaut, bleibt
 *       es weg.</li>
 *   <li>Obsidian, das er abbaut, kommt immer zurueck.</li>
 *   <li>Baut er den Block ab, an dem ein Hebel hing, kommt erst Obsidian hinein und dann der
 *       Hebel wieder daran - gleiche Seite, gleiche Richtung.</li>
 *   <li>Bist du unter der Erde (ueber dir ist Block), kommt in jedes Loch, das er graebt,
 *       Obsidian - egal, was dort war.</li>
 *   <li>Sonst kommt Obsidian in ein anderes Loch nur, wenn er unter der Erde steckt und
 *       mindestens drei Seiten um ihn zu sind.</li>
 *   <li>Was du selbst abbaust, wird nie ersetzt - auch nicht die Hebel, die daran hingen.
 *       Erkannt wird das am Klick, an jedem eigenen Abbau-Paket (auch von anderen Modulen)
 *       und an jedem Tick, in dem du daran baust. Baut der Gegner im selben Moment denselben
 *       Block ab, bleibt es trotzdem deiner. Was Wasser wegspuelt (auch dein eigenes), gilt
 *       nie als abgebaut.</li>
 *   <li>Wo dein eigenes Wasser steht oder hinfliesst ({@link OwnWater}), wird nie etwas
 *       gesetzt.</li>
 *   <li>Ein Netz, in dem du selbst steckst, kommt nicht zurueck, wenn er es abbaut.</li>
 *   <li>Den Hebel in die eigene Luecke, wenn du im Netz selbst abbaust, setzt das eigene
 *       Modul {@link WebLever}. Steht er, gilt er als gewoehnlicher Hebel und kommt zurueck,
 *       wenn der Gegner ihn abbaut.</li>
 * </ul>
 *
 * <p>Erkannt wird ein Abbau an der Fortschrittsmeldung des Servers (Spieler und Position).
 * Geht ein Block so schnell kaputt, dass keine Meldung kommt, zaehlt auch: der Block ist weg,
 * ein Gegner in Reichweite hat eben zugeschlagen und dabei auf ihn geschaut.
 *
 * <p><b>Jede Stelle bekommt genau einen Klick.</b> Dafuer wird er erst abgeschickt, wenn er
 * auch durchgeht: Block wirklich weg, Item in der Hotbar, eine feste Nachbarflaeche in
 * Reichweite, dir zugewandt und frei sichtbar, keine Hitbox im Weg - geprueft nach der
 * eigenen Bewegung, direkt vor dem Bewegungspaket, und im Moment des Klicks noch einmal.
 * Warten zaehlt nicht als Versuch. Nimmt der Server den Block trotzdem zurueck, gilt das
 * nie als neuer Abbau: weder die Ruecknahme selbst ({@link BlockUpdateEvent#correction})
 * noch ein Schlag oder eine Meldung von vor dem Klick. Erst ein neuer Abbau des Gegners
 * bringt eine neue Stelle.
 */
public class AutoReplace extends Module {
    /** Wie lange eine angefangene Stelle beobachtet wird (Ticks) - jede neue Meldung verlaengert. */
    private static final int MEMORY = 60;

    /**
     * So lange nach dem Klick zaehlt an dieser Stelle nur ein Abbau, der danach gemeldet
     * wurde (ms) - so wird eine Ruecknahme des Servers nie zu einem zweiten Versuch.
     */
    private static final long PLACED_MS = 3_000;

    /** So lange gilt eine Stelle, die du selbst angeschlagen hast, als deine (ms). */
    private static final long OWN_MS = 10_000;

    /** Eine Fortschrittsmeldung zaehlt so lange als Ursache eines verschwundenen Blocks (ms). */
    private static final long REPORT_MS = 1_500;

    /** Ein Schlag des Gegners zaehlt so lange als Ursache eines verschwundenen Blocks (ms). */
    private static final long SWING_MS = 400;

    /**
     * Der Blick des Gegners muss den Block treffen - mit so viel Spielraum (Bloecke), weil
     * sein Blick bei uns ein, zwei Ticks hinterherlaeuft.
     */
    private static final double LOOK_MARGIN = 0.35;

    private enum Kind { LEVER, WEB, OBSIDIAN }

    /** Eine Stelle, die du selbst angeschlagen hast: wann, und auf welche Seite du geklickt hast. */
    private record Own(long at, Direction face) {}

    /** Wer zuletzt als Abbauer einer Stelle gemeldet wurde, und wann (ms). */
    private record Report(int entityId, long at) {}

    /** Eine beobachtete Stelle. */
    private static final class Watch {
        final Kind kind;
        final BlockState original;
        int ttl = MEMORY;

        /** Vor diesem Tick nicht klicken (nach dem sichtbaren Umgreifen). */
        int waitUntil;

        /** Die Drehung fuer den einen Klick ist eingereiht. */
        boolean queued;

        Watch(Kind kind, BlockState original) {
            this.kind = kind;
            this.original = original;
        }
    }

    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Double> range = sgAdvanced.add(new DoubleSetting.Builder()
        .name("range")
        .description("Wie weit die Stelle von dir weg sein darf. Standard: so weit, wie ein Spieler Bloecke setzen kann.")
        .defaultValue(4.5)
        .min(1.0)
        .max(6.0)
        .sliderRange(2.0, 6.0)
        .build());

    private final Setting<Integer> delay = sgAdvanced.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei gesetzten Bloecken.")
        .defaultValue(1)
        .min(0)
        .max(20)
        .sliderRange(0, 10)
        .build());

    private final Setting<Boolean> replaceWeb = sgAdvanced.add(new BoolSetting.Builder()
        .name("replace-web")
        .description("Baut er das Netz ab, ein neues Netz hineinsetzen. Braucht Spinnennetze in der Hotbar.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> replaceLever = sgAdvanced.add(new BoolSetting.Builder()
        .name("replace-lever")
        .description("Baut ein Gegner einen Hebel ab, einen neuen an dieselbe Stelle setzen. Braucht Hebel in der Hotbar.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> replaceObsidian = sgAdvanced.add(new BoolSetting.Builder()
        .name("replace-obsidian")
        .description("Abgebautes Obsidian immer ersetzen. Bist du unter der Erde, jeden Block, den er abbaut; sonst andere Loecher nur, wenn er unter der Erde von mindestens 3 Seiten eingeschlossen ist. Braucht Obsidian in der Hotbar.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> switchToSlot = sgAdvanced.add(new BoolSetting.Builder()
        .name("switch-to-slot")
        .description("Wirklich auf den Platz des Items wechseln und dort bleiben, statt unsichtbar hin und zurueck. Sieht legitimer aus, gesetzt wird dann erst einen Tick spaeter.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> throughWalls = sgAdvanced.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Auch durch Waende setzen. Vanilla erlaubt das, viele Server mit Anti-Cheat nicht.")
        .defaultValue(false)
        .build());

    /** Fortschrittsmeldungen vom Netzwerk-Thread: Spieler-ID, Position und Stufe. */
    private final Queue<int[]> incoming = new ConcurrentLinkedQueue<>();

    /**
     * Letzte Fortschrittsmeldung je Stelle - auch die, die nichts ausgeloest hat. Bricht ein
     * Block weg, steht hier, welcher Gegner eben noch daran war.
     */
    private final Map<BlockPos, Report> reports = new HashMap<>();

    /** Letzter Schlag je Spieler-ID (ms) - vom Netzwerk-Thread geschrieben. */
    private final Map<Integer, Long> swings = new ConcurrentHashMap<>();

    /** Stellen, die du selbst angeschlagen hast. */
    private final Map<BlockPos, Own> own = new ConcurrentHashMap<>();

    /**
     * Eben verschwundene Hebel. Ausgewertet wird im naechsten Tick: erst dann sind alle
     * Aenderungen desselben Pakets da, und es zeigt sich, ob der Hebel selbst abgebaut wurde
     * oder der Block, an dem er hing.
     */
    private final Map<BlockPos, BlockState> leversGone = new HashMap<>();

    private final Map<BlockPos, Watch> watched = new HashMap<>();

    /** Stellen, an denen der eine Klick rausging, mit Zeitpunkt (ms). */
    private final Map<BlockPos, Long> placed = new HashMap<>();

    /** Fehlende Items: nur einmal melden, bis sie wieder da sind. */
    private final Set<Item> warnedMissing = new HashSet<>();

    private int ticks;
    private int tickCount;

    public AutoReplace() {
        // "auto-obsidian" als Alias: so findet die alte Konfiguration ihr Modul wieder
        super(Categories.Combat, "auto-replace", "Setzt wieder hin, was ein Gegner abbaut: Obsidian, Netze und Hebel.",
            "auto-obsidian", "obsidian", "hebel", "lever");
    }

    @Override
    public void onActivate() {
        incoming.clear();
        reports.clear();
        swings.clear();
        own.clear();
        leversGone.clear();
        watched.clear();
        placed.clear();
        warnedMissing.clear();
        ticks = 0;
    }

    // ------------------------------------------------------------------ Beobachten

    @EventHandler
    private void onPacket(PacketEvent.Receive event) {
        if (event.packet instanceof ClientboundBlockDestructionPacket packet) {
            BlockPos pos = packet.getPos();
            incoming.add(new int[] {packet.getId(), pos.getX(), pos.getY(), pos.getZ(), packet.getProgress()});
        } else if (event.packet instanceof ClientboundAnimatePacket packet
            && packet.getAction() == ClientboundAnimatePacket.SWING_MAIN_HAND) {
            swings.put(packet.getId(), System.currentTimeMillis());
        }
    }

    /** Was du selbst anschlaegst, gehoert dir - das wird nie ersetzt. */
    @EventHandler
    private void onStartBreaking(StartBreakingBlockEvent event) {
        markOwn(event.blockPos, event.direction);
    }

    /** Auch Abbau-Pakete, die ein anderes Modul direkt schickt, sind deine. */
    @EventHandler
    private void onSend(PacketEvent.Send event) {
        if (!(event.packet instanceof ServerboundPlayerActionPacket packet)) return;

        switch (packet.getAction()) {
            case START_DESTROY_BLOCK -> markOwn(packet.getPos(), packet.getDirection());
            // Hier steht nicht verlaesslich die angeklickte Seite - die vom Anfang bleibt
            case STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> markOwn(packet.getPos(), null);
            default -> {
            }
        }
    }

    private void markOwn(BlockPos blockPos, Direction face) {
        BlockPos pos = blockPos.immutable();
        Own before = own.get(pos);
        own.put(pos, new Own(System.currentTimeMillis(), face != null || before == null ? face : before.face()));

        // Was dort fuer den Gegner vorgemerkt war, entfaellt
        watched.remove(pos);
    }

    private boolean breakingNow(BlockPos pos) {
        return mc.gameMode != null && mc.gameMode.isDestroying()
            && pos.equals(((IClientPlayerInteractionManager) mc.gameMode).coconut$breakingPos());
    }

    /**
     * Ein Block ist weg, ohne dass eine Fortschrittsmeldung kam (zu schnell abgebaut). Dann
     * zaehlt, wer eben zugeschlagen und dabei auf ihn geschaut hat.
     */
    @EventHandler
    private void onBlockUpdate(BlockUpdateEvent event) {
        if (mc.player == null || mc.level == null || event.oldState == null) return;

        // Der Server nimmt eine Vorhersage zurueck (etwa einen abgelehnten Klick) - das hat
        // kein Gegner abgebaut, und ein zweiter Versuch waere genau das, was nicht sein soll
        if (event.correction) return;

        BlockPos pos = event.pos.immutable();

        // In deiner Luecke steht wieder etwas - etwa der Hebel von Web Lever. Baut der Gegner
        // DAS ab, ist es seine Sache, und es wird ersetzt wie jeder andere Block
        if (event.oldState.canBeReplaced() && !event.newState.canBeReplaced() && own.containsKey(pos) && !breakingNow(pos)) {
            own.remove(pos);
            return;
        }

        if (!event.newState.canBeReplaced() || event.oldState.canBeReplaced() && !event.oldState.is(Blocks.COBWEB)) return;

        // Weggespuelt - auch von deinem eigenen Wasser - ist nicht abgebaut
        if (!event.newState.getFluidState().isEmpty()) return;

        // Was du selbst abbaust, wird nie ersetzt
        if (isOwn(pos) || watched.containsKey(pos)) return;

        if (event.oldState.is(Blocks.LEVER)) {
            leversGone.put(pos, event.oldState);
            return;
        }

        Player breaker = breakerOf(pos);
        if (breaker != null) consider(breaker, pos, event.oldState);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;
        tickCount++;

        // Solange du an einem Block baust, ist er deiner - auch wenn das laenger dauert als
        // die Merkzeit, und egal, wer sonst noch daran baut
        if (mc.gameMode != null && mc.gameMode.isDestroying()) {
            BlockPos breaking = ((IClientPlayerInteractionManager) mc.gameMode).coconut$breakingPos();
            if (breaking != null) markOwn(breaking, null);
        }

        collect();
        levers();
        age();
        // Gesetzt wird erst nach der Bewegung - siehe onSendMovementPre
    }

    /** Fortschrittsmeldungen auswerten. */
    private void collect() {
        int[] raw;
        while ((raw = incoming.poll()) != null) {
            Entity entity = mc.level.getEntity(raw[0]);
            if (!(entity instanceof Player player) || player == mc.player || !player.isAlive()) continue;

            BlockPos pos = new BlockPos(raw[1], raw[2], raw[3]);
            reports.put(pos, new Report(player.getId(), System.currentTimeMillis()));
            if (isOwn(pos)) continue;

            Watch existing = watched.get(pos);
            if (existing != null) {
                existing.ttl = Math.max(existing.ttl, MEMORY);
                continue;
            }

            // Nur ein laufender Abbau an einem stehenden Block zaehlt. Die Abschlussmeldung
            // (Stufe ausserhalb 0-9) kommt auch, wenn DU den Block abgebaut hast, an dem er
            // mitgebaut hat - und ein schon verschwundener Block wird in onBlockUpdate mit
            // seinem alten Zustand beurteilt, nicht hier als Luft
            BlockState state = mc.level.getBlockState(pos);
            if (raw[4] < 0 || raw[4] > 9 || state.canBeReplaced()) continue;

            consider(player, pos, state);
        }
    }

    /** Verschwundene Hebel auswerten (siehe {@link #leversGone}). */
    private void levers() {
        if (leversGone.isEmpty()) return;

        leversGone.forEach(this::leverGone);
        leversGone.clear();
    }

    private void leverGone(BlockPos pos, BlockState old) {
        BlockPos support = supportOf(pos, old);

        // Hing er an einem Block, den du selbst abbaust, ist das deine Sache
        if (watched.containsKey(pos) || isOwn(pos) || isOwn(support)) return;

        if (!mc.level.getBlockState(support).canBeReplaced()) {
            // Der Block steht noch - also wurde der Hebel selbst abgebaut
            Player breaker = breakerOf(pos);
            if (breaker != null) consider(breaker, pos, old);
            return;
        }

        // Der Block ist weg und hat den Hebel mitgenommen: erst Obsidian hinein, dann der Hebel daran
        if (!watched.containsKey(support)) {
            Player breaker = breakerOf(support);
            if (breaker == null) breaker = breakerOf(pos);
            if (breaker == null) return;

            consider(breaker, support, mc.level.getBlockState(support));
        }

        // Ohne den Block haelt kein Hebel - kommt er nicht zurueck, bleibt auch der Hebel weg
        if (watched.containsKey(support)) consider(null, pos, old);
    }

    /**
     * Steckst du selbst in diesem Block? Ein Netz, in dem du haengst, bleibt weg, wenn der
     * Gegner es abbaut - sonst saesst du gleich wieder fest.
     */
    private boolean meInside(BlockPos pos) {
        return mc.player.getBoundingBox().intersects(new AABB(pos));
    }

    /** Soll diese Stelle ersetzt werden? Dann merken. */
    private void consider(Player breaker, BlockPos pos, BlockState state) {
        if (mc.player == null) return;

        // Was du selbst anschlaegst, ist nie Sache des Gegners - auch wenn er mitbaut
        if (isOwn(pos)) return;

        // Nur, was man von hier aus auch setzen kann
        if (mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) > range.get()) return;

        Kind kind;
        if (state.is(Blocks.LEVER)) {
            if (!replaceLever.get()) return;
            kind = Kind.LEVER;
        } else if (state.is(Blocks.COBWEB)) {
            if (!replaceWeb.get() || breaker != null && insideOnly(breaker, pos) || meInside(pos)) return;
            kind = Kind.WEB;
        } else {
            if (!replaceObsidian.get()) return;
            // Obsidian immer, und jeder Block, an dem ein Hebel hing - der Hebel kommt danach
            // wieder dran. Jedes andere Loch nur, wenn er sich unter Tage herausgraben will
            boolean carriedLever = replaceLever.get() && carriesLever(pos);
            // Bist du selbst unter der Erde, kommt jedes Loch wieder zu
            if (!state.is(Blocks.OBSIDIAN) && !carriedLever && !underground(mc.player)
                && (breaker == null || !trapped(breaker))) return;
            kind = Kind.OBSIDIAN;
        }

        watched.put(pos, new Watch(kind, state));
    }

    private void age() {
        long now = System.currentTimeMillis();
        own.values().removeIf(mark -> now - mark.at() > OWN_MS);
        reports.values().removeIf(report -> now - report.at() > REPORT_MS);
        placed.values().removeIf(at -> now - at > PLACED_MS);
        watched.values().removeIf(w -> --w.ttl <= 0);
    }

    // ------------------------------------------------------------------ Setzen

    /**
     * Nach der Bewegung, direkt vor dem Bewegungspaket: jetzt stimmt die Position, von der
     * aus der Server Blick und Reichweite nachrechnet, und die Drehung geht noch mit genau
     * diesem Paket raus.
     */
    @EventHandler(priority = 200)
    private void onSendMovementPre(SendMovementPacketsEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;

        if (++ticks < delay.get()) return;
        ticks = 0;

        fill();
    }

    /**
     * Freie Stellen fuellen - eine pro Durchgang, und jede genau einmal. Geklickt wird nur,
     * wenn der Klick so auch durchgeht: Block wirklich weg, Item da, Nachbarflaeche in
     * Reichweite, sichtbar und dir zugewandt, keine Hitbox im Weg. Stimmt etwas davon noch
     * nicht, wird gewartet - das zaehlt nicht als Versuch.
     */
    private void fill() {
        // Im Inventar oder einer Kiste stimmen Slotwechsel und Blick nicht
        if (mc.screen instanceof AbstractContainerScreen<?>) return;

        for (Iterator<Map.Entry<BlockPos, Watch>> it = watched.entrySet().iterator(); it.hasNext();) {
            Map.Entry<BlockPos, Watch> entry = it.next();
            BlockPos pos = entry.getKey();
            Watch watch = entry.getValue();

            // Der eine Klick ist schon unterwegs
            if (watch.queued) continue;

            BlockState now = mc.level.getBlockState(pos);

            // Hast du inzwischen selbst dort angeschlagen, ist es deine Stelle
            if (isOwn(pos)) {
                it.remove();
                continue;
            }

            // Eigenes Wasser wird auf keinen Fall zugesetzt
            if (!now.getFluidState().isEmpty() && OwnWater.belongsToOwn(pos)) {
                it.remove();
                continue;
            }

            // Ein Netz, in dem du inzwischen selbst steckst, bleibt weg
            if (watch.kind == Kind.WEB && meInside(pos)) {
                it.remove();
                continue;
            }

            // Der Block steht noch (der Gegner baut noch) - warten
            if (!now.canBeReplaced()) continue;

            if (watch.kind == Kind.LEVER && mc.level.getBlockState(supportOf(pos, watch.original)).canBeReplaced()) {
                // Erst muss der Block wieder stehen, an dem er hing; kommt er nicht, bleibt der Hebel weg
                if (!watched.containsKey(supportOf(pos, watch.original))) it.remove();
                continue;
            }

            if (tickCount < watch.waitUntil) continue;
            if (!placeable(pos, watch.kind)) continue;

            PlacePlan plan = plan(pos, watch);
            if (plan == null) continue;

            if (queue(pos, watch, plan)) return;   // einer pro Durchgang, der Rest wartet
        }
    }

    /** Liegt an der Stelle nichts im Weg? Obsidian braucht freien Platz, Netz und Hebel nicht. */
    private boolean placeable(BlockPos pos, Kind kind) {
        if (!mc.level.getBlockState(pos).canBeReplaced()) return false;
        return kind != Kind.OBSIDIAN || BlockUtils.canPlaceBlock(pos, true, Blocks.OBSIDIAN);
    }

    /**
     * Wohin geklickt wird. Ein Hebel muss an genau die Flaeche, an der der alte hing; alles
     * andere nimmt die naechste passende Nachbarflaeche. {@code null}, wenn es gerade keine
     * gibt, die der Server annimmt (siehe {@link PlacePlan}).
     */
    private PlacePlan plan(BlockPos pos, Watch watch) {
        if (watch.kind == Kind.LEVER) return PlacePlan.of(pos, toSupport(watch.original), range.get(), throughWalls.get());
        return PlacePlan.nearest(pos, range.get(), throughWalls.get());
    }

    /** @return ob ein Klick eingereiht wurde (bzw. umgegriffen wurde) */
    private boolean queue(BlockPos pos, Watch watch, PlacePlan plan) {
        Item item = itemFor(watch.kind);

        FindItemResult found = InvUtils.findInHotbar(item);
        if (!found.found()) {
            if (warnedMissing.add(item)) warning("Kein %s in der Hotbar.", item.getName(item.getDefaultInstance()).getString());
            return false;
        }
        warnedMissing.remove(item);

        // Mit switch-to-slot erst umgreifen - geklickt wird im naechsten Durchgang
        if (switchToSlot.get() && !InvUtils.holdVisibly(found.slot())) {
            watch.waitUntil = tickCount + 1;
            return true;
        }

        int slot = found.slot();
        boolean silent = !switchToSlot.get();
        watch.queued = true;

        Rotations.rotate(Rotations.getYaw(plan.hit()), Rotations.getPitch(plan.hit()), 50, () -> click(pos, watch, plan, slot, silent));
        return true;
    }

    /**
     * Der eine Klick - direkt nach dem Bewegungspaket mit der Drehung. Alles wird noch einmal
     * geprueft; stimmt etwas nicht mehr, faellt der Klick aus und die Stelle wartet weiter
     * (ohne dass es als Versuch zaehlt). Geht er raus, ist die Stelle erledigt - ob der Server
     * ihn annimmt oder nicht, ein zweites Mal wird es nicht versucht.
     */
    private void click(BlockPos pos, Watch watch, PlacePlan plan, int slot, boolean silent) {
        watch.queued = false;
        if (mc.player == null || mc.level == null || watched.get(pos) != watch) return;

        boolean valid = !isOwn(pos)
            && !(watch.kind == Kind.WEB && meInside(pos))
            && !(mc.level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER) && OwnWater.belongsToOwn(pos))
            && placeable(pos, watch.kind)
            && plan.stillValid(pos, range.get(), throughWalls.get())
            && mc.player.getInventory().getItem(slot).is(itemFor(watch.kind));
        if (!valid) return;

        plan.click(slot, silent);

        watched.remove(pos);
        placed.put(pos, System.currentTimeMillis());
    }

    private static Item itemFor(Kind kind) {
        return switch (kind) {
            case LEVER -> Items.LEVER;
            case WEB -> Items.COBWEB;
            case OBSIDIAN -> Items.OBSIDIAN;
        };
    }

    // ------------------------------------------------------------------ Regeln

    private boolean isOwn(BlockPos pos) {
        Own mark = own.get(pos);
        return mark != null && System.currentTimeMillis() - mark.at() <= OWN_MS;
    }

    /** In welcher Richtung der Block liegt, an dem ein Hebel haengt. */
    private static Direction toSupport(BlockState lever) {
        return switch (lever.getValue(LeverBlock.FACE)) {
            case FLOOR -> Direction.DOWN;
            case CEILING -> Direction.UP;
            case WALL -> lever.getValue(LeverBlock.FACING).getOpposite();
        };
    }

    private static BlockPos supportOf(BlockPos lever, BlockState state) {
        return lever.relative(toSupport(state));
    }

    /** Haengt (oder hing eben) ein Hebel an diesem Block? */
    private boolean carriesLever(BlockPos pos) {
        for (Direction side : Direction.values()) {
            BlockPos next = pos.relative(side);

            BlockState state = mc.level.getBlockState(next);
            if (state.is(Blocks.LEVER) && supportOf(next, state).equals(pos)) return true;

            BlockState gone = leversGone.get(next);
            if (gone != null && supportOf(next, gone).equals(pos)) return true;

            Watch watch = watched.get(next);
            if (watch != null && watch.kind == Kind.LEVER && supportOf(next, watch.original).equals(pos)) return true;
        }
        return false;
    }

    /**
     * Wer hat diesen Block eben abgebaut? Zuerst zaehlt die Fortschrittsmeldung des Servers
     * - auch eine, die noch unausgewertet in der Warteschlange liegt, denn die Abschluss-
     * meldung kommt vor dem Block-Update. Sonst, wer eben zugeschlagen und hingeschaut hat.
     *
     * <p>Haben wir hier eben selbst gesetzt, zaehlt nur, was nach unserem Klick kam. Was
     * davor lag, gehoert zum alten Abbau - verschwindet der neue Block, ohne dass danach
     * jemand daran war, hat ihn der Server abgelehnt, und dann bleibt es bei dem einen Versuch.
     */
    private Player breakerOf(BlockPos pos) {
        Long placedAt = placed.get(pos);
        long since = placedAt == null ? 0 : placedAt;
        int id = -1;

        // Was noch in der Warteschlange liegt, kam nach dem letzten Tick - also nach jedem Klick
        for (int[] raw : incoming) {
            if (raw[1] == pos.getX() && raw[2] == pos.getY() && raw[3] == pos.getZ()) id = raw[0];
        }

        if (id == -1) {
            Report report = reports.get(pos);
            if (report != null && report.at() > since && System.currentTimeMillis() - report.at() <= REPORT_MS) id = report.entityId();
        }

        if (id != -1 && mc.level.getEntity(id) instanceof Player player && player != mc.player && player.isAlive()) {
            return player;
        }

        return recentBreaker(pos, since);
    }

    /** Wer hat eben (und nach {@code since}) zugeschlagen und dabei auf diesen Block geschaut? */
    private Player recentBreaker(BlockPos pos, long since) {
        long now = System.currentTimeMillis();
        Vec3 center = Vec3.atCenterOf(pos);

        for (Player player : mc.level.players()) {
            if (player == mc.player || !player.isAlive()) continue;

            Long swing = swings.get(player.getId());
            if (swing == null || swing <= since || now - swing > SWING_MS) continue;

            Vec3 eyes = player.getEyePosition();
            if (eyes.distanceTo(center) > player.blockInteractionRange() + 1) continue;
            if (!looksAt(player, pos)) continue;

            return player;
        }
        return null;
    }

    /**
     * Trifft sein Blick den Block? Vorher zaehlte der Winkel zur Blockmitte (35 Grad) - bei
     * nahen Bloecken, etwa unter seinen Fuessen, schaut man auf die Kante und liegt weit
     * darueber. Dann wurde der Abbau nicht erkannt und nichts ersetzt. Geprueft wird Kopf-
     * und Koerperrichtung, weil beide bei uns verzoegert ankommen.
     */
    private static boolean looksAt(Player player, BlockPos pos) {
        Vec3 eyes = player.getEyePosition();
        AABB box = new AABB(pos).inflate(LOOK_MARGIN);
        if (box.contains(eyes)) return true;

        double reach = player.blockInteractionRange() + 1;
        for (float yaw : new float[] {player.getYRot(), player.getYHeadRot()}) {
            Vec3 end = eyes.add(player.calculateViewVector(player.getXRot(), yaw).scale(reach));
            if (box.clip(eyes, end).isPresent()) return true;
        }
        return false;
    }

    /** Ueber dem Kopf steht irgendwo ein Block (auch im Nether unter der Decke). */
    private boolean underground(Entity entity) {
        BlockPos feet = entity.blockPosition();
        return mc.level.getHeight(Heightmap.Types.MOTION_BLOCKING, feet.getX(), feet.getZ()) > feet.getY() + 2;
    }

    /** Steckt seine ganze Hitbox in diesem einen Block? */
    private static boolean insideOnly(Player player, BlockPos pos) {
        AABB box = player.getBoundingBox();
        double e = 1e-4;
        return box.minX >= pos.getX() - e && box.maxX <= pos.getX() + 1 + e
            && box.minY >= pos.getY() - e && box.maxY <= pos.getY() + 1 + e
            && box.minZ >= pos.getZ() - e && box.maxZ <= pos.getZ() + 1 + e;
    }

    /** Unter der Erde und von mindestens drei Seiten eingeschlossen? */
    private boolean trapped(Entity entity) {
        BlockPos feet = entity.blockPosition();

        if (!underground(entity)) return false;

        // Eine Seite gilt als zu, wenn auf Fuss- oder Kopfhoehe ein fester Block steht
        int closed = 0;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (solid(feet.relative(side)) || solid(feet.above().relative(side))) closed++;
        }
        return closed >= 3;
    }

    private boolean solid(BlockPos pos) {
        return !mc.level.getBlockState(pos).getCollisionShape(mc.level, pos).isEmpty();
    }

    @Override
    public String getInfoString() {
        return watched.isEmpty() ? null : watched.size() + " offen";
    }
}
