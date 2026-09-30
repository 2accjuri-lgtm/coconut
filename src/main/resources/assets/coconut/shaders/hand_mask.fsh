#version 330 core

// r: Hand und Item jetzt (Tiefe < 1 - vor der Hand wird die Tiefe geloescht)
// g: dieselbe Maske, aber federnd nachgezogen - der Schein folgt der Hand mit Verzoegerung

in vec2 uv;
out vec4 color;

uniform sampler2D u_Depth;
uniform sampler2D u_Prev;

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
    float now = texture(u_Depth, uv).r < 0.99999 ? 1.0 : 0.0;
    vec2 back = uv + u_Shift;
    float prev = now;
    if (back.x >= 0.0 && back.x <= 1.0 && back.y >= 0.0 && back.y <= 1.0) prev = texture(u_Prev, back).g;
    float g = mix(prev, now, u_Follow);
    // Reste unter ein paar Prozent weg - sonst bleibt ein Nebel stehen, wo die Hand mal war
    if (g < 0.06) g = 0.0;
    color = vec4(now, g, 0.0, 1.0);
}
