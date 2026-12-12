package coconut.util.misc;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * Schaltet den HUD-Zwischenspeicher des NoRisk Clients ab.
 *
 * <p>NoRisk zeichnet Bossbar und Chat nicht jedes Bild neu, sondern in einen eigenen
 * Zwischenspeicher, den es etwa 20-mal pro Sekunde in Teilschritten auffrischt. Laeuft das
 * Fenster im Hintergrund, flackern Bossbar und Chat davon. Ein Schalter dafuer fehlt in
 * NoRisk; nur deren Fern-Einstellungen koennen ihn umlegen und tun es auch spaeter wieder.
 * Darum wird er hier jeden Tick geprueft und, wenn noetig, wieder ausgeschaltet.
 *
 * <p>Ohne NoRisk passiert nichts.
 */
public final class NoRiskHudCache {
    private static final String FLAGS_CLASS = "gg.norisk.abstraction.perf.FramePerf";
    private static final String FLAG = "hudCache";

    /** Das Feld, oder null, wenn es NoRisk (in dieser Form) nicht gibt. */
    private static Field flag;

    private NoRiskHudCache() {}

    public static void init() {
        flag = find(FLAGS_CLASS, FLAG);
        if (flag == null) return;

        turnOff();
        Coconut.EVENTS.subscribe(NoRiskHudCache.class);
        Coconut.LOG.info("NoRisk HUD-Zwischenspeicher aus (Bossbar und Chat flackerten im Hintergrund)");
    }

    @EventHandler
    private static void onTick(TickEvent.Post event) {
        turnOff();
    }

    private static void turnOff() {
        Field f = flag;
        if (f == null) return;
        try {
            if (f.getBoolean(null)) f.setBoolean(null, false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            flag = null;
            Coconut.LOG.warn("NoRisk HUD-Zwischenspeicher nicht abschaltbar: {}", e.toString());
        }
    }

    /** Ein oeffentliches, statisches, aenderbares boolean-Feld - sonst null. */
    static Field find(String className, String fieldName) {
        try {
            Class<?> type = Class.forName(className, false, NoRiskHudCache.class.getClassLoader());
            Field f = type.getField(fieldName);
            int mod = f.getModifiers();
            if (f.getType() != boolean.class || !Modifier.isStatic(mod) || Modifier.isFinal(mod)) return null;
            return f;
        } catch (ClassNotFoundException | NoSuchFieldException | LinkageError | SecurityException e) {
            return null;
        }
    }
}
