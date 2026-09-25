package coconut.iface;

/**
 * Traegt die Groesse, die {@code ItemSize} fuer das gerade gezeichnete Item
 * ausgerechnet hat, vom Update des Render-States bis zum Zeichnen.
 *
 * <p>Noetig, weil der Render-State in 1.21.11 das Item selbst nicht mehr kennt -
 * nur noch sein fertiges Modell.
 */
public interface IItemEntityRenderState {
    float coconut$getItemScale();

    void coconut$setItemScale(float scale);
}
