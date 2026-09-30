#version 330 core

// Leuchtender Umriss um die Maske: ausserhalb der Hand die naechste Maskenstelle suchen, je naeher,
// desto heller. Zwei Farben laufen um das Item herum.

in vec2 uv;
out vec4 color;

uniform sampler2D u_Depth;
uniform sampler2D u_Mask;

layout (std140) uniform HandGlowData {
    vec4 u_Color1;
    vec4 u_Color2;
    vec2 u_Texel;
    vec2 u_Shift;
    float u_Radius;
    float u_Time;
    float u_Decay;
    float u_Intensity;
};

void main() {
    if (texture(u_Depth, uv).r < 0.99999) discard;

    // Umriss der Hand jetzt (r) und schwaecher die Spur (g)
    float ghostHere = texture(u_Mask, uv).g;
    float best = 0.0, ghost = ghostHere * 0.15, soft = 0.0;
    const int DIRS = 16;
    const int STEPS = 6;
    for (int d = 0; d < DIRS; d++) {
        float a = 6.2831853 * float(d) / float(DIRS);
        vec2 dir = vec2(cos(a), sin(a)) * u_Texel;
        for (int s = 1; s <= STEPS; s++) {
            float f = float(s) / float(STEPS);
            vec2 m = texture(u_Mask, uv + dir * u_Radius * f).rg;
            float w = 1.0 - f;
            float fall = 0.3 + 0.7 * w * w * w;
            best = max(best, m.r * fall);
            ghost = max(ghost, m.g * fall * 0.4);
            soft += m.r * w;
        }
    }
    soft /= float(DIRS * STEPS) * 0.35;
    float g = clamp(max(max(best, soft * 0.6), ghost), 0.0, 1.0);
    if (g <= 0.003) discard;

    // Harte helle Kante direkt am Item, weicher Schein darum
    float edge = smoothstep(0.62, 0.9, best);
    float t = 0.5 + 0.5 * sin(u_Time * 2.0 + (uv.x + uv.y) * 9.0);
    vec3 c = mix(u_Color1.rgb, u_Color2.rgb, t);
    c = mix(c, vec3(1.0), edge * 0.85);
    color = vec4(c, clamp(g * u_Intensity, 0.0, 1.0));
}
