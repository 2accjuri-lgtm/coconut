package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Kapselt die tatsaechliche Minecraft-Platzierung. Der Planner sagt nur "setze
 * Block X"; hier passiert das Wie: Item in die Hand, klicken, und bei Bedarf die
 * Folgeaktion (Hacke/Schaufel/Eimer).
 *
 * <p>Bewusst legit: der Aufrufer hat vorher genau auf den Klickpunkt geschaut
 * ({@link Aim#settled()}), geklickt wird wie ein Spieler ueber
 * {@code interactBlock} bzw. {@code interactItem} (Eimer) - kein Packet-Place.
 * Muss ein Item erst aus dem Inventar geholt werden, passiert das einen Tick
 * vorher ({@link #prepareHeld}), damit der Server den Tausch schon kennt.
 */
public final class PlacementEngine {
    private PlacementEngine() {}

    private static MinecraftClient mc() { return MinecraftClient.getInstance(); }

    /** Wie der Abbau gerade laeuft - siehe {@link #breakTick}. */
    public enum BreakMode {
        /** Angriffstaste gehalten, Minecraft baut selbst ab (wie ein Spieler). */
        VANILLA,
        /** Ein Menue ist offen - dann treibt der Builder den Fortschritt selbst. */
        OWN,
        /**
         * Kein Menue, aber die Maus ist nicht im Spiel gefangen: Minecraft meldet dem Server
         * gleich nach dem Start "abgebrochen". Ein Vanilla-Server nimmt den Abbau trotzdem an,
         * ein Anti-Cheat eher nicht (dann bleibt der Block stehen).
         */
        BLOCKED
    }

    /**
     * Ein Abbau-Tick auf {@code pos}; jeden Tick aufrufen, bis der Block weg ist.
     *
     * <p>Wichtig: Minecraft prueft in jedem Tick ohne offenes Menue die Angriffstaste. Ist
     * sie nicht gedrueckt, schickt es fuer einen laufenden Abbau "abgebrochen" an den Server.
     * Ein nur per Code angestossener Abbau sieht fuer den Server dann so aus: Start,
     * Abbruch, trotzdem "fertig" - Anti-Cheats (z.B. Grim) verwerfen das, der Block bleibt
     * stehen. Deshalb wird wie bei einem Spieler die Angriffstaste gehalten, und Minecraft
     * baut selbst ab, was das Fadenkreuz trifft (Start ... fertig, ohne Abbruch). Nur solange
     * ein Menue offen ist (dann prueft Minecraft die Tasten nicht), wird der Fortschritt hier
     * selbst getrieben.
     *
     * @param aimed der Blick steht schon (einen Tick) genau auf der sichtbaren Flaeche
     */
    public static BreakMode breakTick(BlockPos pos, Direction face, boolean aimed) {
        return breakTick(pos, face, aimed, false);
    }

    /**
     * @param exactFace das Fadenkreuz muss genau auf {@code face} stehen (3x3-Spitzhacke: der Server
     *                  baut in der Ebene der angeschlagenen Flaeche ab)
     */
    public static BreakMode breakTick(BlockPos pos, Direction face, boolean aimed, boolean exactFace) {
        MinecraftClient mc = mc();
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.interactionManager == null) return BreakMode.OWN;
        boolean menu = mc.currentScreen != null || mc.getOverlay() != null;
        if (!menu && mc.mouse.isCursorLocked()) {
            // Nur halten, wenn das Fadenkreuz wirklich diesen Block trifft - sonst baute
            // Minecraft den falschen ab.
            mc.options.attackKey.setPressed(aimed && crosshairOn(player, pos, exactFace ? face : null));
            return BreakMode.VANILLA;
        }
        mc.options.attackKey.setPressed(false);
        if (aimed) {
            mc.interactionManager.updateBlockBreakingProgress(pos, face); // startet bei Bedarf selbst
            player.swingHand(Hand.MAIN_HAND);
        }
        return menu ? BreakMode.OWN : BreakMode.BLOCKED;
    }

    /** Rechtsklick auf einen Block (Einstellen, Tuer oeffnen). Blick muss schon auf {@code hit} stehen. */
    public static void useBlock(BlockHitResult hit) {
        interact(hit);
    }

    /**
     * Fuer einen Rechtsklick eine Hand ohne Block waehlen (leerer Hotbar-Platz oder Werkzeug) -
     * dann wird beim Klick sicher nichts gesetzt. false, wenn es keinen solchen Platz gibt.
     */
    public static boolean selectNonBlockHand() {
        ClientPlayerEntity player = mc().player;
        if (player == null) return false;
        PlayerInventory inv = player.getInventory();
        if (!(inv.getStack(inv.getSelectedSlot()).getItem() instanceof BlockItem)) return true;
        for (int i = 0; i < 9; i++) {
            if (!(inv.getStack(i).getItem() instanceof BlockItem)) { inv.setSelectedSlot(i); return true; }
        }
        return false;
    }

    /** Angriffstaste loslassen (Abbau fertig oder abgebrochen). */
    public static void releaseAttack() {
        if (mc().options != null) mc().options.attackKey.setPressed(false);
    }

    /** Trifft der Blick (so, wie er im naechsten Tick fuers Fadenkreuz gilt) den Block {@code pos}? */
    public static boolean crosshairOn(ClientPlayerEntity player, BlockPos pos, Direction face) {
        net.minecraft.util.hit.HitResult h = player.raycast(player.getBlockInteractionRange(), 1f, false);
        return h instanceof BlockHitResult b && h.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK
            && b.getBlockPos().equals(pos) && (face == null || b.getSide() == face);
    }

    /**
     * Basisblock des Plans setzen. Voraussetzung: Item liegt in der Hand
     * ({@link #prepareHeld}) und der Blick steht genau auf dem Plan.
     */
    public static void interactBase(PlacePlan plan) {
        ClientPlayerEntity player = mc().player;
        if (player == null || !player.getMainHandStack().isOf(plan.placeItem())) return;
        look(plan.yaw(), plan.pitch());
        if (plan.placeItem() instanceof BlockItem) {
            interact(new BlockHitResult(plan.hit(), plan.face(), plan.neighbor(), false));
        } else {
            useItem(); // Eimer: der Server zielt selbst mit der Blickrichtung
        }
    }

    /** Welches Item bzw. Werkzeug die Folgeaktion braucht - fuer {@link #preparePost}. */
    public static boolean preparePost(SpecialBlocks.Post post) {
        return preparePost(new SpecialBlocks.Recipe(null, post));
    }

    /** Wie oben; fuer FILL/POT kommt das Item ({@code postItem}) aus dem Rezept. */
    public static boolean preparePost(SpecialBlocks.Recipe r) {
        return switch (r.post()) {
            case NONE -> true;
            case HOE -> prepareTool(ItemTags.HOES);
            case SHOVEL -> prepareTool(ItemTags.SHOVELS);
            case WATERLOG -> prepareHeld(Items.WATER_BUCKET);
            case FILL, POT -> prepareHeld(r.postItem());
        };
    }

    /**
     * Folgeaktion (Farmland/Path/Waterlog) auf den bereits gesetzten Block, geklickt
     * auf den sichtbaren Treffer {@code hit}. Werkzeug/Eimer muss schon in der Hand sein.
     */
    public static void doPost(SpecialBlocks.Post post, BlockHitResult hit) {
        switch (post) {
            case HOE, SHOVEL, FILL, POT -> interact(hit);
            case WATERLOG -> useItem();
            case NONE -> {}
        }
    }

    private static void useItem() {
        ClientPlayerEntity player = mc().player;
        if (player == null || mc().interactionManager == null) return;
        ActionResult result = mc().interactionManager.interactItem(player, Hand.MAIN_HAND);
        if (result.isAccepted()) player.swingHand(Hand.MAIN_HAND);
    }

    private static void interact(BlockHitResult bhr) {
        ClientPlayerEntity player = mc().player;
        if (player == null || mc().interactionManager == null) return;
        lastInteract = bhr.getBlockPos().toShortString() + " " + bhr.getSide() + " mit " + player.getMainHandStack().getItem()
            + (player.isSneaking() ? " geduckt" : " aufrecht") + " (" + player.getEntityWorld().getBlockState(bhr.getBlockPos()).getBlock() + ")";
        ActionResult result = mc().interactionManager.interactBlock(player, Hand.MAIN_HAND, bhr);
        if (result.isAccepted()) player.swingHand(Hand.MAIN_HAND);
    }

    /** Der letzte Rechtsklick auf einen Block (fuer die Fehlersuche). */
    public static String lastInteract = "-";

    private static void look(float yaw, float pitch) {
        ClientPlayerEntity player = mc().player;
        if (player == null) return;
        // Relativ zum jetzigen Yaw setzen: derselbe Winkel, aber ohne 360-Grad-Sprung (der
        // Yaw laeuft beim Drehen ueber +-180 hinaus; ein Sprung um 360 faellt Anti-Cheats auf).
        player.setYaw(player.getYaw() + net.minecraft.util.math.MathHelper.wrapDegrees(yaw - player.getYaw()));
        player.setPitch(pitch);
    }

    // ------------------------------------------------------------------ Inventar

    /**
     * Legt {@code item} in die Hand. true = liegt schon da (jetzt klicken). Aus der
     * Hotbar geht das sofort; kommt es aus dem Inventar, wird getauscht und false
     * geliefert - geklickt wird erst im naechsten Tick, wenn der Server den Tausch kennt.
     * Vor dem Ducken aufrufen: ein Tausch wartet auf aufrechte, ruhige Eingaben (siehe {@link #swapToHand}).
     */
    public static boolean prepareHeld(Item item) {
        ClientPlayerEntity player = mc().player;
        if (player == null || item == null || item == Items.AIR) return false;
        if (player.getMainHandStack().isOf(item)) return true;
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isOf(item)) { inv.setSelectedSlot(i); return true; }
        }
        for (int i = 9; i < inv.getMainStacks().size(); i++) {
            if (inv.getStack(i).isOf(item)) { swapToHand(i); return false; }
        }
        return false;
    }

    /** Wie {@link #prepareHeld} fuer ein beliebiges Werkzeug aus einem Tag (z.B. Hacken). */
    public static boolean prepareTool(TagKey<Item> tag) {
        ClientPlayerEntity player = mc().player;
        if (player == null) return false;
        if (player.getMainHandStack().isIn(tag)) return true;
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isIn(tag)) { inv.setSelectedSlot(i); return true; }
        }
        for (int i = 9; i < inv.getMainStacks().size(); i++) {
            if (inv.getStack(i).isIn(tag)) { swapToHand(i); return false; }
        }
        return false;
    }

    /** Sorgt dafuer, dass {@code item} in der aktiven Hand liegt (Hotbar-Swap falls noetig). */
    public static boolean ensureHeld(Item item) {
        ClientPlayerEntity player = mc().player;
        if (player == null || item == null || item == Items.AIR) return false;
        PlayerInventory inv = player.getInventory();

        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isOf(item)) { inv.setSelectedSlot(i); return true; }
        }
        for (int i = 9; i < inv.getMainStacks().size(); i++) {
            if (inv.getStack(i).isOf(item)) return swapToHand(i);
        }
        return false;
    }

    /** Wie {@link #ensureHeld} aber ueber einen Item-Tag (z.B. alle Hacken). */
    public static boolean ensureTool(TagKey<Item> tag) {
        ClientPlayerEntity player = mc().player;
        if (player == null) return false;
        PlayerInventory inv = player.getInventory();

        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isIn(tag)) { inv.setSelectedSlot(i); return true; }
        }
        for (int i = 9; i < inv.getMainStacks().size(); i++) {
            if (inv.getStack(i).isIn(tag)) return swapToHand(i);
        }
        return false;
    }

    /**
     * Das schnellste Werkzeug fuer {@code state} in die Hand nehmen. Werkzeuge mit
     * weniger als 3 % Haltbarkeit bleiben liegen ({@link coconut.builder.mine.MineTools#usable}). Bringt kein
     * Werkzeug etwas (Abbaufaktor 1), bleibt die Hand wie sie ist.
     */
    public static boolean prepareBestTool(BlockState state) {
        ClientPlayerEntity player = mc().player;
        if (player == null) return false;
        PlayerInventory inv = player.getInventory();
        int best = -1;
        float bestSpeed = 1f;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            if (!coconut.builder.mine.MineTools.usable(stack)) continue; // nie bis zum Zerbrechen
            float speed = stack.getMiningSpeedMultiplier(state);
            // Bei Gleichstand die Hotbar bevorzugen (kein Inventar-Tausch noetig).
            if (speed > bestSpeed || (speed == bestSpeed && best >= 9 && i < 9)) {
                best = i;
                bestSpeed = speed;
            }
        }
        if (best < 0 || best == inv.getSelectedSlot()) return true;
        if (best < 9) {
            inv.setSelectedSlot(best);
            return true;
        }
        swapToHand(best);
        return false; // aus dem Inventar geholt -> erst im naechsten Tick anschlagen
    }

    /**
     * Legt den Inhalt von Inventarslot {@code invSlot} in die Hand (-1: Hand bleibt, wie sie ist).
     * true = liegt schon da; kam es aus dem Inventar, erst im naechsten Tick benutzen.
     */
    public static boolean prepareSlot(int invSlot) {
        ClientPlayerEntity player = mc().player;
        if (player == null || invSlot < 0) return true;
        PlayerInventory inv = player.getInventory();
        if (invSlot == inv.getSelectedSlot()) return true;
        if (invSlot < 9) {
            inv.setSelectedSlot(invSlot);
            return true;
        }
        swapToHand(invSlot);
        return false;
    }

    /** Takt fuer "zuletzt benutzt" je Hotbar-Platz (siehe {@link #noteInput}). */
    private static long useClock;
    private static final long[] slotUsed = new long[9];
    /**
     * Gingen in diesem Tick ruhige Eingaben an den Server (keine Lauf-, Sprung-, Duck- oder Sprinttaste, nicht geduckt,
     * nicht sprintend)? Nur dann tauscht er im Inventar: Grim (MultiActionsC/D) verwirft Inventar-Klicks und das Schliessen
     * waehrend Bewegung, Sprint oder Ducken.
     */
    private static boolean inputQuiet = true;
    /** So viele Ticks wartet ein Tausch hoechstens auf ruhige Eingaben (z.B. haelt die Kanten-Sicherung das Ducken). */
    private static final int SWAP_QUIET_MAX = 6;
    private static int swapWait;
    private static long swapAskedAt = -10;

    /**
     * Zu Beginn jedes Builder-Ticks aufrufen, bevor Tasten geaendert werden: haelt fest, welche Eingaben in diesem Tick an
     * den Server gingen, und zaehlt den gehaltenen Hotbar-Platz als benutzt.
     */
    public static void noteInput() {
        MinecraftClient mc = mc();
        ClientPlayerEntity p = mc.player;
        useClock++;
        if (useClock - swapAskedAt > 1) swapWait = 0;
        if (p == null || mc.options == null) { inputQuiet = true; return; }
        net.minecraft.client.option.GameOptions o = mc.options;
        inputQuiet = !o.forwardKey.isPressed() && !o.backKey.isPressed() && !o.leftKey.isPressed() && !o.rightKey.isPressed()
            && !o.jumpKey.isPressed() && !o.sneakKey.isPressed() && !o.sprintKey.isPressed() && !p.isSneaking() && !p.isSprinting();
        slotUsed[p.getInventory().getSelectedSlot()] = useClock;
    }

    /** Hotbar-Platz fuer ein Item aus dem Inventar: ein leerer, sonst der am laengsten nicht gehaltene. */
    private static int freeHotbarSlot(PlayerInventory inv) {
        int best = inv.getSelectedSlot();
        for (int i = 0; i < 9; i++) {
            boolean empty = inv.getStack(i).isEmpty(), bestEmpty = inv.getStack(best).isEmpty();
            if (empty != bestEmpty) { if (empty) best = i; continue; }
            if (slotUsed[i] < slotUsed[best]) best = i;
        }
        return best;
    }

    /**
     * Item aus Inventarslot {@code invSlot} in die Hotbar holen (in den am laengsten nicht benutzten Platz - frueher immer in
     * den gehaltenen, dann kam dasselbe Item wieder und wieder aus dem Inventar: 1001 Tausche, wo ~250 reichen) und diesen
     * Platz waehlen. false = noch nicht getauscht (wartet auf ruhige Eingaben; die Ducktaste wird dafuer losgelassen).
     */
    private static boolean swapToHand(int invSlot) {
        ClientPlayerEntity player = mc().player;
        if (player == null || mc().interactionManager == null) return false;
        swapAskedAt = useClock;
        if (!inputQuiet && swapWait++ < SWAP_QUIET_MAX) {
            mc().options.sneakKey.setPressed(false);
            return false;
        }
        swapWait = 0;
        int hotbar = freeHotbarSlot(player.getInventory());
        mc().interactionManager.clickSlot(player.playerScreenHandler.syncId, invSlot, hotbar, SlotActionType.SWAP, player);
        player.getInventory().setSelectedSlot(hotbar);
        slotUsed[hotbar] = useClock;
        // Wie ein Spieler, der kurz das Inventar offen hatte - sonst verwerfen manche
        // Anti-Cheats Inventar-Klicks ohne offenes Inventar.
        player.networkHandler.sendPacket(new CloseHandledScreenC2SPacket(player.playerScreenHandler.syncId));
        return true;
    }
}
