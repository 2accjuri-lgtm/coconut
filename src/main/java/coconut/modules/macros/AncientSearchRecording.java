package coconut.modules.macros;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.world.BlockUpdateEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.util.player.AreaPickaxe;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Local, opt-in telemetry for a player-controlled Nether run. */
public final class AncientSearchRecording extends Module {
    private static final long BREAK_SETTLE_NANOS = 500_000_000L;
    private static final long AREA_WINDOW_NANOS = 1_500_000_000L;

    private record Candidate(Block block, LongOpenHashSet hiddenBefore) {}
    private record Shot(BlockPos center, Candidate direct, Map<BlockPos, Candidate> neighbors, boolean area) {}
    private record Area(Map<BlockPos, Candidate> neighbors, long until) {}
    private record Break(Candidate candidate, boolean direct, boolean area, long confirmAfter) {}

    private final Setting<Boolean> coordinates = settings.getDefaultGroup().add(new BoolSetting.Builder()
        .name("koordinaten").description("Speichert Blockpositionen lokal für eine genauere Routenanalyse.")
        .defaultValue(false).build());

    private final AncientFarmerTrace trace = new AncientFarmerTrace();
    private final AncientFarmerMotion motion = new AncientFarmerMotion();
    private final LongOpenHashSet revealed = new LongOpenHashSet();
    private final Map<BlockPos, Break> pending = new LinkedHashMap<>();
    private final List<Area> areas = new ArrayList<>();
    private final BlockPos.Mutable probe = new BlockPos.Mutable();
    private final BlockPos.Mutable openingProbe = new BlockPos.Mutable();
    private ClientWorld world;
    private Shot prepared;
    private String heldTool = "";
    private boolean areaTool;
    private int lastInventory;
    private int harvested;

    public AncientSearchRecording() {
        super(Categories.Macros, "ancient-search-recording",
            "Zeichnet deine eigene Nether-Suche für den Vergleich mit Ancient Farmer lokal auf.",
            "manuelle suche", "manuelle aufnahme", "vergleich");
        runInMainMenu = true;
        stopsOnEscape = false;
    }

    public static void init() {
        ClientPlayerBlockBreakEvents.AFTER.register((world, player, pos, state) -> {
            var recording = Modules.get(AncientSearchRecording.class);
            if (recording != null && recording.world == world && player == Coconut.mc.player) {
                recording.afterLocalBreak(pos, state);
            }
        });
    }

    public static void beforeLocalBreak(BlockPos pos) {
        var recording = Modules.get(AncientSearchRecording.class);
        if (recording != null && recording.canObserve()) recording.prepareBreak(pos);
    }

    public static void flushAtShutdown() {
        var recording = Modules.get(AncientSearchRecording.class);
        if (recording != null) recording.trace.shutdown();
    }

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = super.toTag();
        tag.putBoolean("active", false);
        return tag;
    }

    @Override
    public void onActivate() {
        if (mc.world == null || mc.player == null || !mc.world.getRegistryKey().equals(World.NETHER)
            || Modules.isActive(AncientFarmer.class)) {
            error("Starte die Aufnahme im Nether, während Ancient Farmer ausgeschaltet ist.");
            disable();
            return;
        }
        world = mc.world;
        harvested = 0;
        lastInventory = debrisInInventory();
        ItemStack hand = mc.player.getMainHandStack();
        heldTool = Registries.ITEM.getId(hand.getItem()).toString();
        areaTool = AreaPickaxe.matches(hand, "");
        var path = trace.start(Coconut.FOLDER.resolve("diagnostics"), coordinates.get(), Map.of(
            "source", "manual", "client_version", Coconut.VERSION, "movement_enabled", true,
            "held_item", heldTool, "held_area_pickaxe", areaTool, "harvested_at_start", 0),
            error -> Coconut.LOG.warn("Manuelle Ancient-Aufnahme fehlgeschlagen ({})", error.getClass().getSimpleName()));
        trace.event("coverage_baseline", Map.of("coverage_metric", AncientCoverage.METRIC, "revealed_rock", 0));
        info("Manuelle Aufnahme läuft: coconut/diagnostics/%s", path.getFileName());
    }

    @Override
    public void onDeactivate() {
        finish("module_disabled");
    }

    @Override
    public String getInfoString() {
        return trace.recording() ? "Aufnahme" : null;
    }

    private boolean canObserve() {
        return world != null && mc.world == world && mc.player != null && mc.player.isAlive()
            && trace.recording() && !Modules.isActive(AncientFarmer.class);
    }

    @EventHandler
    private void onWorldLeft(GameLeftEvent event) {
        finish("world_left");
        disable();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (!canObserve()) {
            finish(Modules.isActive(AncientFarmer.class) ? "farmer_enabled" : "manual_session_ended");
            disable();
            return;
        }
        trace.coordinates(coordinates.get());
        long startedAt = trace.beginTick();
        long now = System.nanoTime();
        settleBreaks(now);
        areas.removeIf(area -> now >= area.until());
        int inventory = debrisInInventory();
        if (mc.currentScreen == null) {
            if (inventory > lastInventory) {
                harvested += inventory - lastInventory;
                trace.event("inventory_gain", Map.of("items", inventory - lastInventory, "harvested", harvested));
            }
            observeHand();
            boolean mining = mc.options.attackKey.isPressed() && mc.crosshairTarget instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK;
            trace.work(mining ? "manual_mining" : mc.player.input.getMovementInput().lengthSquared() > 0.0001
                ? "manual_moving" : "manual_observing");
            motion.capture(mc, null, trace, "MANUAL", fields -> {});
        } else {
            trace.work("waiting_screen");
            motion.reset();
        }
        lastInventory = inventory;
        trace.finishTick(startedAt, "MANUAL", this::snapshot);
    }

    private void observeHand() {
        ItemStack stack = mc.player.getMainHandStack();
        String item = Registries.ITEM.getId(stack.getItem()).toString();
        boolean area = AreaPickaxe.matches(stack, "");
        if (!item.equals(heldTool) || area != areaTool) {
            heldTool = item;
            areaTool = area;
            trace.event("tool_changed", Map.of("item", item, "area", area));
        }
    }

    private void prepareBreak(BlockPos pos) {
        prepared = null;
        if (mc.currentScreen != null || !mc.options.attackKey.isPressed()
            || !(mc.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
            || !hit.getBlockPos().equals(pos)) return;
        BlockState state = world.getBlockState(pos);
        if (state.isAir()) return;
        boolean area = AreaPickaxe.matches(mc.player.getMainHandStack(), "");
        Map<BlockPos, Candidate> neighbors = new LinkedHashMap<>();
        if (area) AncientMiningPlan.safeArea(pos, hit.getSide().getAxis(), neighbor -> {
            BlockState before = world.getBlockState(neighbor);
            if (!neighbor.equals(pos) && !before.isAir() && before.getFluidState().isEmpty()) {
                neighbors.put(neighbor, candidate(neighbor, before));
            }
            return true;
        });
        prepared = new Shot(pos.toImmutable(), candidate(pos, state), neighbors, area);
    }

    private Candidate candidate(BlockPos pos, BlockState before) {
        var hidden = AncientCoverage.hiddenBefore(pos, this::openAt, key -> {
            unpack(probe, key);
            return !revealed.contains(key) && loaded(probe) && AncientCoverage.useful(world, probe)
                && !AncientCoverage.visibleFrom(probe, this::openAt);
        });
        return new Candidate(before.getBlock(), hidden);
    }

    private void afterLocalBreak(BlockPos pos, BlockState before) {
        Shot shot = prepared;
        prepared = null;
        if (shot == null || !shot.center().equals(pos) || shot.direct().block() != before.getBlock()) return;
        long now = System.nanoTime();
        if (!shot.area()) shot.direct().hiddenBefore().removeIf(key -> !usefulAt(key));
        pending.put(shot.center(), new Break(shot.direct(), true, shot.area(), now + BREAK_SETTLE_NANOS));
        if (!shot.neighbors().isEmpty()) areas.add(new Area(shot.neighbors(), now + AREA_WINDOW_NANOS));
    }

    @EventHandler
    private void onBlockUpdate(BlockUpdateEvent event) {
        if (!canObserve() || event.oldState == null) return;
        if (event.correction) {
            Break change = pending.get(event.pos);
            if (change != null && event.newState.getBlock() == change.candidate().block()) pending.remove(event.pos);
            return;
        }
        if (areas.isEmpty() || event.oldState.isAir() || !open(event.pos)) return;
        long now = System.nanoTime();
        for (int i = areas.size() - 1; i >= 0; i--) {
            var area = areas.get(i);
            Candidate candidate = area.neighbors().get(event.pos);
            if (candidate == null || now >= area.until() || event.oldState.getBlock() != candidate.block()) continue;
            pending.putIfAbsent(event.pos.toImmutable(), new Break(candidate, false, true, now + BREAK_SETTLE_NANOS));
            break;
        }
    }

    private void settleBreaks(long now) {
        Iterator<Map.Entry<BlockPos, Break>> iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Break change = entry.getValue();
            if (now < change.confirmAfter()) continue;
            iterator.remove();
            BlockPos pos = entry.getKey();
            if (!loaded(pos) || !open(pos)) continue;
            AncientCoverage.confirmExposure(pos, change.candidate().hiddenBefore(), this::openAt,
                key -> !change.area() || usefulAt(key), revealed::add);
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("block", Registries.BLOCK.getId(change.candidate().block()).toString());
            fields.put("debris", change.candidate().block() == Blocks.ANCIENT_DEBRIS);
            fields.put("area", change.area());
            trace.position(fields, "position", pos);
            trace.event(change.direct() ? "block_finished" : "area_block_finished", fields);
        }
    }

    private boolean usefulAt(long key) {
        unpack(probe, key);
        return loaded(probe) && AncientCoverage.useful(world, probe);
    }

    private static void unpack(BlockPos.Mutable pos, long key) {
        pos.set(BlockPos.unpackLongX(key), BlockPos.unpackLongY(key), BlockPos.unpackLongZ(key));
    }

    private boolean openAt(long key) {
        unpack(openingProbe, key);
        return loaded(openingProbe) && open(openingProbe);
    }

    private boolean open(BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.getCollisionShape(world, pos).isEmpty();
    }

    private boolean loaded(BlockPos pos) {
        return world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private int debrisInInventory() {
        int total = 0;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = mc.player.getInventory().getStack(slot);
            if (stack.isOf(Items.ANCIENT_DEBRIS)) total += stack.getCount();
        }
        return total;
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("harvested", harvested);
        fields.put("revealed_rock", revealed.size());
        fields.put("held_item", heldTool);
        fields.put("held_area_pickaxe", areaTool);
        fields.put("in_world", world != null && world == mc.world);
        if (mc.player != null && world == mc.world) trace.position(fields, "feet", mc.player.getBlockPos());
        return fields;
    }

    private void finish(String reason) {
        if (!trace.started()) return;
        if (world == mc.world && world != null) settleBreaks(System.nanoTime());
        trace.stop(reason, snapshot());
        world = null;
        prepared = null;
        pending.clear();
        areas.clear();
        revealed.clear();
        motion.reset();
        info("Manuelle Aufnahme beendet.");
    }
}
