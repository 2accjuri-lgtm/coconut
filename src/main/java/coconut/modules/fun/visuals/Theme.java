package coconut.modules.fun.visuals;

/**
 * Die sechs Themes von Fun Visuals, je nach einer Vorlage des Nutzers. Jedes legt fest, wie die
 * Umgebung aussieht (Nebel, Einfaerbung, Himmel, Luft, Boden), wie Spieler dargestellt werden,
 * wie das Ziel markiert wird und welches Cosmetic von selbst getragen wird. Die Farben lassen sich
 * ersetzen; alles andere wird aus der Hauptfarbe abgeleitet.
 */
public enum Theme {
    /** Weisser Glitzer, dunkle Welt, Schneesterne in der Luft. */
    Glitzer(0xFFFFFF, 0xC8D2FF, 0.9, 0.5, Sky.STARS, Air.SNOW, Ground.NONE, Chams.GLITTER, Target.GHOSTS, Look.NONE),
    /** Gold-Skelett, warme dunkle Welt, feine Faeden, Kreiswellen am Boden, Riesen-Geist am Ziel. */
    Gold(0xFFC23A, 0xFFF0B0, 0.86, 0.45, Sky.WARM, Air.THREADS, Ground.RIPPLES, Chams.SKELETON, Target.GIANT, Look.NONE),
    /** Tuerkise Welt, Gitterhimmel, Draht-Wuerfel, Kuppelkreis, schwebende Ringscheiben am Ziel. */
    Cyber(0x2FE6D0, 0xFF5FD2, 0.72, 0.55, Sky.GRID, Air.WIRE_CUBES, Ground.DOME, Chams.HOLOGRAM, Target.SPRING_RINGS, Look.NONE),
    /** Gelbe Welt, schwebende Glasplatten, leuchtender Boden, Karten ums Ziel, China-Hut. */
    Sonne(0xFFE14A, 0xFFA000, 0.55, 0.5, Sky.SUNSET, Air.PANELS, Ground.TILES, Chams.GOLDEN, Target.CARDS, Look.HAT),
    /** Schwarzer Sternenhimmel, weisser Umriss, Engelsfluegel und Hut. */
    Engel(0xFFFFFF, 0xE8F0FF, 0.97, 0.25, Sky.STARS_BRIGHT, Air.SNOW, Ground.NONE, Chams.OUTLINE, Target.GHOSTS, Look.WINGS_HAT),
    /** Violette Welt, leuchtende Glaswuerfel, eisblaue Spieler, Fadenkreuz am Ziel. */
    Amethyst(0xB070FF, 0x8FE8FF, 0.68, 0.5, Sky.NEBULA, Air.GLASS_CUBES, Ground.NONE, Chams.ICE, Target.CROSSHAIR, Look.NONE);

    public enum Sky { STARS, STARS_BRIGHT, WARM, GRID, SUNSET, NEBULA }

    public enum Air { SNOW, THREADS, WIRE_CUBES, PANELS, GLASS_CUBES }

    public enum Ground { NONE, RIPPLES, DOME, TILES }

    public enum Chams { GLITTER, SKELETON, HOLOGRAM, GOLDEN, OUTLINE, ICE }

    public enum Target { GHOSTS, GIANT, SPRING_RINGS, CARDS, CROSSHAIR }

    public enum Look { NONE, HAT, WINGS_HAT }

    public final int primary;
    public final int secondary;
    /** Wie dunkel Nebel und Einfaerbung gegenueber der Hauptfarbe sind (0..1). */
    public final double fogDark;
    /** Wie stark die Welt eingefaerbt wird (bei voller Umgebungsstaerke). */
    public final double tint;
    public final Sky sky;
    public final Air air;
    public final Ground ground;
    public final Chams chams;
    public final Target target;
    public final Look look;

    Theme(int primary, int secondary, double fogDark, double tint, Sky sky, Air air, Ground ground, Chams chams, Target target, Look look) {
        this.primary = primary;
        this.secondary = secondary;
        this.fogDark = fogDark;
        this.tint = tint;
        this.sky = sky;
        this.air = air;
        this.ground = ground;
        this.chams = chams;
        this.target = target;
        this.look = look;
    }
}
