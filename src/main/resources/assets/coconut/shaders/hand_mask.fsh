#version 330 core

// Maske von Hand und Item: 1, wo die Hand gerade steht (Tiefe < 1 - vor der Hand wurde die Tiefe
// geloescht), sonst das verschobene, verblassende Bild vom letzten Frame - so zieht der Glow nach.

in vec2 uv;
out vec4 color;

uniform sampler2D u_Depth;
uniform sampler2D u_Prev;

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
    float now = texture(u_Depth, uv).r < 0.99999 ? 1.0 : 0.0;
    vec2 back = uv + u_Shift;
    float prev = 0.0;
    if (back.x >= 0.0 && back.x <= 1.0 && back.y >= 0.0 && back.y <= 1.0) prev = texture(u_Prev, back).g * u_Decay;
    // r: Hand jetzt, g: Hand jetzt oder nachleuchtend
    color = vec4(now, max(now, prev), 0.0, 1.0);
}
