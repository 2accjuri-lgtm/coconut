package coconut.modules.fun.visuals;

/**
 * Die fuenf Stile von Fun Visuals. Jeder zeichnet Himmel, Aura, Spur, Ringe, Treffer, Gegner und
 * Ziel auf seine eigene Art; die Farben kommen aus den Einstellungen (oder den Vorgaben hier).
 */
public enum Design {
    /** Hologramme, Hex-Gitter, Datenstroeme, Leuchtwuerfel - Ring-Planet am Himmel. */
    Cyber(0x00F0FF, 0xFF2BD6),
    /** Feuertornado, Glut, Flammen - Strahlensonne. */
    Inferno(0xFF4A00, 0xFFC400),
    /** Schwarze Materie, Wirbel, Umlaufbahnen, Splitter - schwarzes Loch. */
    Void(0xA020FF, 0xFF3DDB),
    /** Licht, Helix-Baender, Federn, Mandala - Nordlicht. */
    Aurora(0x00FF9C, 0x7A5CFF),
    /** Retro: Equalizer, Pixel, Rechtecke, Gitter - Streifensonne. */
    Synthwave(0xFF4FD8, 0x00D5FF);

    public final int primary;
    public final int secondary;

    Design(int primary, int secondary) {
        this.primary = primary;
        this.secondary = secondary;
    }
}
