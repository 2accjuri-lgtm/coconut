package coconut.license;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.cryptolens.models.LicenseKey;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Prueft die Beurteilung einer Lizenz - ohne Netz, ohne Dateien, ohne echte Schluessel.
 *
 * <p>Hier steht bewusst kein Zugangstoken und keine echte Lizenz. Geprueft wird nur, was
 * der Client aus einer bereits vorliegenden Antwort schliesst; das Holen der Antwort ist
 * Sache der Bibliothek.
 */
class LicenseManagerTest {
    private static final long NOW = Instant.now().getEpochSecond();

    private static LicenseKey license(int productId, long expires, boolean blocked) {
        LicenseKey key = new LicenseKey();
        key.ProductId = productId;
        key.Expires = expires;
        key.Block = blocked;
        return key;
    }

    private static LicenseKey good() {
        return license(LicenseConfig.PRODUCT_ID, NOW + 60 * 60 * 24, false);
    }

    @Test
    void gueltigeLizenzSchaltetFrei() {
        LicenseResult result = LicenseManager.verify(good(), true, LicenseState.VALID);

        assertEquals(LicenseState.VALID, result.state());
        assertTrue(result.unlocked());
    }

    @Test
    void gueltigeLizenzOhneNetzGiltAlsOffline() {
        LicenseResult result = LicenseManager.verify(good(), true, LicenseState.OFFLINE_VALID);

        assertEquals(LicenseState.OFFLINE_VALID, result.state());
        assertTrue(result.unlocked());
    }

    @Test
    void fremdesProduktSchaltetNichtFrei() {
        LicenseResult result = LicenseManager.verify(
            license(LicenseConfig.PRODUCT_ID + 1, NOW + 1000, false), true, LicenseState.VALID);

        assertEquals(LicenseState.INVALID, result.state());
        assertFalse(result.unlocked());
    }

    @Test
    void abgelaufeneLizenzSchaltetNichtFrei() {
        LicenseResult result = LicenseManager.verify(
            license(LicenseConfig.PRODUCT_ID, NOW - 1, false), true, LicenseState.VALID);

        assertEquals(LicenseState.EXPIRED, result.state());
        assertFalse(result.unlocked());
    }

    @Test
    void gesperrteLizenzSchaltetNichtFrei() {
        LicenseResult result = LicenseManager.verify(
            license(LicenseConfig.PRODUCT_ID, NOW + 1000, true), true, LicenseState.VALID);

        assertEquals(LicenseState.INVALID, result.state());
    }

    @Test
    void fremderRechnerSchaltetNichtFrei() {
        LicenseResult result = LicenseManager.verify(good(), false, LicenseState.VALID);

        assertEquals(LicenseState.INVALID, result.state());
        assertFalse(result.unlocked());
    }

    @Test
    void fehlendeLizenzSchaltetNichtFrei() {
        LicenseResult result = LicenseManager.verify(null, true, LicenseState.VALID);

        assertEquals(LicenseState.INVALID, result.state());
    }

    @Test
    void laufzeitNullHeisstUnbegrenzt() {
        assertFalse(LicenseManager.expired(license(LicenseConfig.PRODUCT_ID, 0, false), NOW));
        assertTrue(LicenseManager.expired(license(LicenseConfig.PRODUCT_ID, NOW - 1, false), NOW));
        assertFalse(LicenseManager.expired(license(LicenseConfig.PRODUCT_ID, NOW + 1, false), NOW));
    }

    @Test
    void ohneMaschinenlimitKeineBindung() {
        LicenseKey unlimited = good();
        unlimited.MaxNoOfMachines = 0;
        assertFalse(LicenseManager.machineBindingRequired(unlimited));

        LicenseKey limited = good();
        limited.MaxNoOfMachines = 2;
        assertTrue(LicenseManager.machineBindingRequired(limited));

        assertFalse(LicenseManager.machineBindingRequired(null));
    }

    @Test
    void nurZweiZustaendeSchaltenFrei() {
        for (LicenseState state : LicenseState.values()) {
            boolean expected = state == LicenseState.VALID || state == LicenseState.OFFLINE_VALID;
            assertEquals(expected, state.unlocked(), "Zustand " + state);
        }
    }
}
