package coconut.modules.macros;

import coconut.modules.macros.SimWorld.Kind;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Der Simulator selbst: Physik, Sicht, Abbau - damit die Szenarien etwas Echtes messen. */
class SimEnvTest {
    /** Flacher Gang auf Hoehe 10, 1x2, laengs x. */
    private static SimWorld corridor() {
        SimWorld w = new SimWorld(-32, -32, 64, 32, 64, 1);
        for (int x = -32; x < 32; x++) for (int z = -32; z < 32; z++) for (int y = 0; y < 32; y++) w.put(x, y, z, Kind.NETHERRACK);
        for (int x = -20; x <= 20; x++) for (int y = 10; y <= 11; y++) w.put(x, y, 0, Kind.AIR);
        w.initialReveal();
        return w;
    }

    @Test
    void lavaFlowsIntoOpenedCellsLikeInTheNether() {
        SimWorld w = corridor();
        // Lavaquelle hinter der Gangwand bei x = 21 (der Gang endet bei x = 20)
        w.put(22, 10, 0, Kind.LAVA);
        w.put(21, 10, 0, Kind.NETHERRACK);
        assertEquals(0, w.flowStep());
        w.set(new BlockPos(21, 10, 0), Kind.AIR); // Wand abgebaut
        assertEquals(1, w.flowStep());
        assertEquals(Kind.LAVA, w.truth(new BlockPos(21, 10, 0)));
        for (int i = 0; i < 20; i++) w.flowStep();
        // seitlich hoechstens 7 weit, nicht nach oben
        assertEquals(Kind.LAVA, w.truth(new BlockPos(15, 10, 0)));
        assertEquals(Kind.AIR, w.truth(new BlockPos(14, 10, 0)));
        assertEquals(Kind.AIR, w.truth(new BlockPos(20, 11, 0))); // nicht nach oben
        // ein gesetzter Block haelt sie auf
        w.set(new BlockPos(13, 10, 0), Kind.COBBLE);
        w.set(new BlockPos(13, 10, 0), Kind.AIR);
        w.set(new BlockPos(13, 10, 0), Kind.COBBLE);
        w.flowStep();
        assertEquals(Kind.AIR, w.truth(new BlockPos(14, 10, 0)));
    }

    @Test
    void walksAtMinecraftSpeed() {
        SimEnv e = new SimEnv(corridor(), 1);
        e.teleport(new BlockPos(-10, 10, 0));
        e.look(-90, 0); // nach +x
        for (int i = 0; i < 40; i++) e.physics();
        e.press(TunnelEnv.Key.FORWARD, true);
        double x0 = e.x;
        for (int i = 0; i < 40; i++) e.physics();
        double perTick = (e.x - x0) / 40;
        assertTrue(perTick > 0.19 && perTick < 0.23, "Gehen " + perTick);
        assertTrue(e.onGround);
        assertEquals(10.0, e.y, 1e-6);
    }

    @Test
    void jumpsOneBlockUpButNotTwo() {
        SimWorld w = corridor();
        for (int y = 10; y <= 12; y++) w.put(-5, y, 0, Kind.AIR);
        w.put(-5, 10, 0, Kind.NETHERRACK); // Stufe 1 hoch, Kopffeld darueber frei
        for (int x = -8; x <= -5; x++) w.put(x, 12, 0, Kind.AIR); // Kopffreiheit zum Springen
        SimEnv e = new SimEnv(w, 1);
        e.teleport(new BlockPos(-8, 10, 0));
        e.look(-90, 0);
        for (int i = 0; i < 40; i++) e.physics();
        e.press(TunnelEnv.Key.FORWARD, true);
        for (int i = 0; i < 20; i++) e.physics();
        assertTrue(e.x < -5.2, "ohne Sprung bleibt er an der Stufe: " + e.x);
        assertTrue(e.horizontalCollision);
        e.press(TunnelEnv.Key.JUMP, true);
        for (int i = 0; i < 20; i++) e.physics();
        e.press(TunnelEnv.Key.JUMP, false);
        e.press(TunnelEnv.Key.FORWARD, false);
        for (int i = 0; i < 20; i++) e.physics();
        assertTrue(e.x > -5, "mit Sprung oben: " + e.x);
    }

    @Test
    void soulSandStandsLowerAndSlows() {
        SimWorld w = corridor();
        for (int x = -20; x <= 20; x++) w.put(x, 9, 0, Kind.SOUL_SAND);
        SimEnv e = new SimEnv(w, 1);
        e.teleport(new BlockPos(-10, 10, 0));
        for (int i = 0; i < 20; i++) e.physics();
        assertEquals(9.875, e.y, 1e-6);
        e.look(-90, 0);
        for (int i = 0; i < 40; i++) e.physics();
        e.press(TunnelEnv.Key.FORWARD, true);
        double x0 = e.x;
        for (int i = 0; i < 40; i++) e.physics();
        assertTrue((e.x - x0) / 40 < 0.15, "Seelensand bremst: " + (e.x - x0) / 40);
    }

    @Test
    void sneakingStopsAtTheEdge() {
        SimWorld w = corridor();
        for (int x = -2; x <= 20; x++) w.put(x, 9, 0, Kind.AIR); // Loch im Boden ab x=-2
        SimEnv e = new SimEnv(w, 1);
        e.teleport(new BlockPos(-6, 10, 0));
        e.look(-90, 0);
        for (int i = 0; i < 40; i++) e.physics();
        e.press(TunnelEnv.Key.SNEAK, true);
        e.press(TunnelEnv.Key.FORWARD, true);
        for (int i = 0; i < 120; i++) e.physics();
        assertTrue(e.onGround);
        assertEquals(10.0, e.y, 1e-6);
        assertTrue(e.x < -1.6, "steht an der Kante: " + e.x);
    }

    @Test
    void rayHitsTheFacingSide() {
        SimEnv e = new SimEnv(corridor(), 1);
        e.teleport(new BlockPos(0, 10, 0));
        BlockHitResult h = e.raycast(e.eyePos(), e.eyePos().add(3, 0, 0));
        assertEquals(BlockHitResult.Type.MISS, h.getType());
        h = e.raycast(e.eyePos(), e.eyePos().add(0, 0, 3));
        assertEquals(new BlockPos(0, 11, 1), h.getBlockPos());
        assertEquals(Direction.NORTH, h.getSide());
        h = e.raycast(e.eyePos(), e.eyePos().add(0, -3, 0));
        assertEquals(new BlockPos(0, 9, 0), h.getBlockPos());
        assertEquals(Direction.UP, h.getSide());
    }

    @Test
    void antiXrayHidesUntilMinedNearby() {
        SimWorld w = corridor();
        w.put(0, 10, 3, Kind.DEBRIS); // 3 tief in der Wand
        w.initialReveal();
        w.fakeRate = 0;
        assertEquals(Kind.NETHERRACK, w.view(0, 10, 3));
        w.set(new BlockPos(0, 10, 1), Kind.AIR);
        assertEquals(Kind.DEBRIS, w.view(0, 10, 3), "2 Schritte hinter dem neuen Loch: echt");
    }

    @Test
    void miningNeedsTheServerToSeeTheBlock() {
        SimWorld w = corridor();
        w.put(1, 10, 0, Kind.DEBRIS);
        w.put(-1, 10, 0, Kind.NETHERRACK);
        w.initialReveal();
        SimEnv e = new SimEnv(w, 1);
        e.teleport(new BlockPos(0, 10, 0));
        BlockPos debris = new BlockPos(1, 10, 0);
        // Blick noch nicht beim Server: Abbau wird zurueckgesetzt
        e.look(90, 0); // nach -x, weg vom Debris
        for (int i = 0; i < 30; i++) e.physics();
        e.lookAt(Vec3d.ofCenter(debris));
        int ticks = 0;
        while (e.debrisMined == 0 && ticks < 200) {
            if (e.aligned(2)) e.breakStep(debris, Direction.WEST);
            e.physics();
            ticks++;
        }
        assertEquals(1, e.debrisMined, "yaw " + e.yaw + " pitch " + e.pitch + " resets " + e.serverResets + " aligned " + e.aligned(2) + " ticks " + ticks);
        assertTrue(ticks >= 26 && ticks < 60, "Debris mit Netherit/Eff V ~26 Ticks: " + ticks);
        assertEquals(Kind.AIR, w.truth(debris));
        for (int i = 0; i < 30; i++) e.physics();
        assertEquals(1, e.debrisCollected, "Drop aufgehoben");

        BlockPos rack = new BlockPos(-1, 10, 0);
        // Erst laeuft die Abklingzeit nach dem Debris ab (5 Aufrufe), dann bricht er sofort - der Server-Blick liegt aber auf +x
        for (int i = 0; i < 6; i++) e.breakStep(rack, Direction.EAST);
        assertEquals(1, e.serverResets);
        assertEquals(Kind.AIR, e.kind(rack), "Client sieht kurz Luft");
        for (int i = 0; i < 3; i++) e.physics();
        assertFalse(e.kind(rack) == Kind.AIR, "dann ist er wieder da");
        assertNotNull(e.crosshair());
    }
}
