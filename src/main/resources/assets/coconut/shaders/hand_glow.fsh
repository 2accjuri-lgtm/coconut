#version 330 core

// Wie auf den Vorlagen: ein scharfer weisser Rand direkt am Item und ein weicher Schein darum,
// der aus der nachgezogenen Maske kommt und deshalb beim Bewegen leicht hinterherschwingt.

in vec2 uv;
out vec4 color;

uniform sampler2D u_Depth;
uniform sampler2D u_Mask;

layout (std140) uniform HandGlowData {
    vec4 u_GlowColor;
    vec4 u_EdgeColor;
    vec2 u_Texel;
    vec2 u_Shift;
    float u_Radius;
    float u_Time;
    float u_Follow;
    float u_Edge;
};

void main() {
    if (texture(u_Depth, uv).r < 0.99999) discard;

    // Rand: gibt es Hand in u_Edge Pixeln Naehe?
    float edge = 0.0;
    for (int d = 0; d < 12; d++) {
        float a = 6.2831853 * float(d) / 12.0;
        vec2 dir = vec2(cos(a), sin(a)) * u_Texel;
        edge = max(edge, texture(u_Mask, uv + dir * u_Edge).r);
        edge = max(edge, texture(u_Mask, uv + dir * u_Edge * 0.5).r);
    }

    // Schein: gewichteter Durchschnitt der nachgezogenen Maske im Umkreis
    float sum = 0.0, weight = 0.0;
    for (int d = 0; d < 16; d++) {
        float a = 6.2831853 * float(d) / 16.0 + 0.2;
        vec2 dir = vec2(cos(a), sin(a)) * u_Texel;
        for (int s = 1; s <= 5; s++) {
            float f = float(s) / 5.0;
            float w = exp(-f * f * 3.0);
            sum += texture(u_Mask, uv + dir * u_Radius * f).g * w;
            weight += w;
        }
    }
    float glow = clamp(sum / weight * 3.0, 0.0, 1.0);
    glow = glow * glow * (3.0 - 2.0 * glow);
    glow = max(glow, texture(u_Mask, uv).g * 0.8);

    float a = max(edge, glow * u_GlowColor.a);
    if (a <= 0.004) discard;
    vec3 c = mix(u_GlowColor.rgb, u_EdgeColor.rgb, edge);
    color = vec4(c, a);
}
