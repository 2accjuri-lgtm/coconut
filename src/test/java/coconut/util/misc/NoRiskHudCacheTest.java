package coconut.util.misc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class NoRiskHudCacheTest {
    public static boolean switchable = true;
    public static final boolean FIXED = true;
    public boolean notStatic = true;
    public static int notBoolean = 1;

    @Test
    void missingNoRiskIsIgnored() {
        assertNull(NoRiskHudCache.find("gg.norisk.does.not.Exist", "hudCache"));
        assertNull(NoRiskHudCache.find(NoRiskHudCacheTest.class.getName(), "missing"));
    }

    @Test
    void onlyAcceptsAStaticChangeableBoolean() {
        String self = NoRiskHudCacheTest.class.getName();
        assertNotNull(NoRiskHudCache.find(self, "switchable"));
        assertNull(NoRiskHudCache.find(self, "FIXED"));
        assertNull(NoRiskHudCache.find(self, "notStatic"));
        assertNull(NoRiskHudCache.find(self, "notBoolean"));
    }
}
