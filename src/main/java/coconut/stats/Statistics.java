package coconut.stats;

import coconut.Coconut;
import coconut.config.Config;
import coconut.event.EventHandler;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.BlockUpdateEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Modules;
import coconut.modules.render.FakeScoreboard;
import coconut.util.player.AreaPickaxe;
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.FluidBlock;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.Registries;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardObjective;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Statistics {
    public enum Period {
        MINUTES_15("15 Min", 900), MINUTES_60("60 Min", 3600), SESSION("Sitzung", 0);

        private final String label;
        private final int seconds;

        Period(String label, int seconds) {
            this.label = label;
            this.seconds = seconds;
        }

        @Override
        public String toString() { return label; }
    }

    public enum AreaMining {
        AUTO("Automatisch"), ALWAYS("Immer"), OFF("Aus");

        private final String label;

        AreaMining(String label) {
            this.label = label;
        }

        @Override
        public String toString() { return label; }
    }

    public record Point(long second, double balance, long blocks) {}
    public record Snapshot(double balance, double earned, double spent, long blocks, long deaths,
                           long elapsed, long span, long bucketSeconds, List<Point> points, Map<String, Long> byBlock) {}
    private record Mined(long time, Block block, String id, long clientTime) {}

    private static final long UNDO_SECONDS = 12;
    private static final long LOCAL_PACKET_NANOS = 150_000_000L;
    private static final AreaMiningTracker areaMining = new AreaMiningTracker();
    private static BlockPos lastMinedPos;
    private static final Map<BlockPos, Mined> recentlyMined = new HashMap<>();
    private static StatisticsHistory history = new StatisticsHistory();
    private static ClientPlayNetworkHandler connection;
    private static ClientWorld world;
    private static ClientPlayerEntity player;
    private static boolean playerWasAlive;
    private static long startedAt;
    private static long seconds;
    private static long lastSample = -1;
    private static String balanceLabels = "";
    private static ScoreboardBalance balanceParser = new ScoreboardBalance("");
    private static boolean balanceAvailable;

    private Statistics() {}

    public static void init() {
        Coconut.EVENTS.subscribe(Statistics.class);
        ClientPlayerBlockBreakEvents.AFTER.register((clientWorld, clientPlayer, pos, state) -> {
            Config config = Config.get();
            if (clientWorld != world || clientPlayer == null || !config.statsBlocks.get()
                || (!config.statsCreative.get() && clientPlayer.isCreative())) return;

            Block block = state.getBlock();
            String id = Registries.BLOCK.getId(block).toString();
            history.addBlock(seconds, id, 1);
            lastMinedPos = pos.toImmutable();
            recentlyMined.put(lastMinedPos, new Mined(seconds, block, id, System.nanoTime()));
        });
    }

    public static void reset() {
        history = new StatisticsHistory();
        clearMiningContext();
        startedAt = System.nanoTime();
        seconds = 0;
        lastSample = -1;
        balanceAvailable = false;
    }

    public static Snapshot snapshot() {
        Config config = Config.get();
        Set<String> filter = new HashSet<>();
        for (Block block : config.statsBlockFilter.get()) filter.add(Registries.BLOCK.getId(block).toString());
        return history.snapshot(seconds, config.statsPeriod.get().seconds, filter);
    }

    public static boolean balanceAvailable() { return balanceAvailable; }
    public static boolean inWorld() { return world != null; }

    @EventHandler
    private static void onTick(TickEvent.Post event) {
        ClientPlayNetworkHandler handler = Coconut.mc.getNetworkHandler();
        ClientPlayerEntity current = Coconut.mc.player;
        ClientWorld currentWorld = Coconut.mc.world;
        if (handler == null || current == null || currentWorld == null) {
            if (world != null) {
                connection = null;
                world = null;
                player = null;
                clearMiningContext();
                balanceAvailable = false;
            }
            return;
        }

        if (handler != connection) {
            reset();
            connection = handler;
        }
        if (world != currentWorld) {
            clearMiningContext();
            world = currentWorld;
        }
        boolean alive = current.isAlive();
        Config config = Config.get();
        if (!config.statsBlocks.get() || config.statsAreaMining.get() == AreaMining.OFF) {
            areaMining.clear();
        } else if (areaMining.hasPending()) {
            areaMining.finish(System.nanoTime(), (block, time) -> history.addBlock(time, block, 1));
        }
        if (current == player && playerWasAlive && !alive && config.statsDeaths.get()) history.death(seconds);
        player = current;
        playerWasAlive = alive;

        seconds = (System.nanoTime() - startedAt) / 1_000_000_000L;
        String labels = config.statsMoneyLabels.get();
        if (!labels.equals(balanceLabels)) {
            balanceLabels = labels;
            balanceParser = new ScoreboardBalance(labels);
            history.clearMoney();
            lastSample = -1;
        }
        if (!config.statsMoney.get()) {
            history.pauseBalance();
            balanceAvailable = false;
            lastSample = -1;
        }
        if (seconds == lastSample) return;

        if (!recentlyMined.isEmpty()) recentlyMined.values().removeIf(mined -> seconds - mined.time() > UNDO_SECONDS);
        if (config.statsMoney.get()) {
            double balance = readBalance(world.getScoreboard());
            balanceAvailable = Double.isFinite(balance);
            if (balanceAvailable) history.observeBalance(seconds, balance);
        }
        lastSample = seconds;
    }

    @EventHandler
    private static void onBlockCorrection(BlockUpdateEvent event) {
        if (!event.correction || Coconut.mc.world != world) return;
        Mined mined = recentlyMined.get(event.pos);
        if (mined == null || event.newState.getBlock() != mined.block()) return;

        recentlyMined.remove(event.pos);
        areaMining.cancel(event.pos);
        history.addBlock(mined.time(), mined.id(), -1);
    }

    private static void clearMiningContext() {
        recentlyMined.clear();
        lastMinedPos = null;
        areaMining.clear();
    }

    @EventHandler(priority = Integer.MIN_VALUE)
    private static void onSentBlockAction(PacketEvent.Send event) {
        if (event.isCancelled() || !(event.packet instanceof PlayerActionC2SPacket packet)
            || !Coconut.mc.isOnThread() || world == null || Coconut.mc.world != world
            || Coconut.mc.player == null || !packet.getPos().equals(lastMinedPos)) return;

        if (packet.getAction() != PlayerActionC2SPacket.Action.START_DESTROY_BLOCK
            && packet.getAction() != PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK) return;

        Mined local = recentlyMined.get(lastMinedPos);
        lastMinedPos = null;
        long now = System.nanoTime();
        if (local == null || now - local.clientTime() > LOCAL_PACKET_NANOS) return;

        Config config = Config.get();
        AreaMining mode = config.statsAreaMining.get();
        if (!config.statsBlocks.get() || mode == AreaMining.OFF) return;

        ItemStack stack = Coconut.mc.player.getMainHandStack();
        boolean recognized = mode == AreaMining.ALWAYS || AreaPickaxe.matches(stack, "");
        if (!recognized && !stack.isIn(ItemTags.PICKAXES)) return;

        areaMining.begin(packet.getPos(), packet.getDirection().getAxis(), now, local.time(), recognized);
    }

    public static void onServerBlockUpdate(ClientWorld clientWorld, BlockPos pos, BlockState next) {
        if (clientWorld != world || !areaMining.hasPending() || !isMinedOut(next)) return;
        BlockState before = clientWorld.getBlockState(pos);
        if (isMinedOut(before)) return;
        long now = System.nanoTime();
        Mined own = recentlyMined.get(pos);
        if (own != null && now - own.clientTime() < AreaMiningTracker.RESPONSE_NANOS) return;

        areaMining.observe(pos, Registries.BLOCK.getId(before.getBlock()).toString(), now);
    }

    private static boolean isMinedOut(BlockState state) {
        return state.isAir() || state.getBlock() instanceof FluidBlock;
    }

    private static double readBalance(Scoreboard scoreboard) {
        FakeScoreboard fake = Modules.get(FakeScoreboard.class);
        if (fake == null) return Double.NaN;
        ScoreboardObjective objective = fake.serverObjective(scoreboard);
        if (objective == null) return Double.NaN;

        for (var entry : scoreboard.getScoreboardEntries(objective)) {
            if (entry.hidden()) continue;
            Team team = scoreboard.getScoreHolderTeam(entry.owner());
            String left = Team.decorateName(team, entry.name()).getString();
            var format = objective.getNumberFormat();
            if (entry.numberFormatOverride() != null) format = entry.numberFormatOverride();
            String right = format == null ? "" : format.format(entry.value()).getString();
            double balance = balanceParser.read(left, right);
            if (Double.isFinite(balance)) return balance;
        }
        return Double.NaN;
    }
}
