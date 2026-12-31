#version 150

uniform vec4 RicochetParams; // x=timeSec, y=intensity, z=passMode (0=flash, 1=tracerRibbon, 2=spark, 3=vapor), w=extra

in vec2 texCoord;
in vec4 vertexColor;
in float viewDist;

out vec4 fragColor;

float hash21(vec2 p) {
    p = fract(p * vec2(234.34, 435.345));
    p += dot(p, p + 34.23);
    return fract(p.x * p.y);
}

float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash21(i), hash21(i + vec2(1.0, 0.0)), u.x),
        mix(hash21(i + vec2(0.0, 1.0)), hash21(i + vec2(1.0, 1.0)), u.x),
        u.y
    );
}

float fbm(vec2 p) {
    float v = 0.0;
    float a = 0.5;
    mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    for (int i = 0; i < 3; i++) {
        v += a * noise2(p);
        p = rot * p * 2.05 + vec2(11.3, 7.9);
        a *= 0.5;
    }
    return v;
}

void main() {
    float t = RicochetParams.x;
    float intensity = clamp(RicochetParams.y, 0.1, 2.5);
    float mode = RicochetParams.z;
    float alphaIn = vertexColor.a;
    if (alphaIn <= 0.002) discard;

    float distFade = clamp(1.0 - max(0.0, viewDist - 128.0) / 64.0, 0.0, 1.0);

    if (mode < 0.5) {
        // MODE 0: Carapace impact flash & metallic graze burst (radial starburst + incandescent core).
        vec2 c = texCoord * 2.0 - 1.0;
        float r = length(c);
        if (r > 1.0) discard;
        float ang = atan(c.y, c.x);
        float rays = 0.55 + 0.45 * pow(abs(sin(ang * 4.0 + t * 5.0)), 3.0)
                   + 0.35 * pow(abs(cos(ang * 7.0 - t * 3.0)), 5.0);
        float n = fbm(c * 4.5 + vec2(t * 2.0, -t * 1.5));
        float core = exp(-r * r * 10.5);
        float halo = exp(-r * 3.8) * rays * (0.65 + 0.55 * n);
        float energy = clamp(core * 1.45 + halo * 0.85, 0.0, 1.8);

        vec3 hotWhite = vec3(1.00, 0.99, 0.92);
        vec3 moltenGold = vec3(1.00, 0.72, 0.24);
        vec3 col = mix(moltenGold, hotWhite, clamp(core * 1.25, 0.0, 1.0)) * vertexColor.rgb * intensity;
        float alpha = alphaIn * energy * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.0), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 1.5) {
        // MODE 1: High-velocity ricochet tracer ribbon (u across width [0,1], v tail->head [0,1]).
        float u = texCoord.x;
        float v = texCoord.y;
        float cross = abs(u - 0.5) * 2.0; // 0 at spine, 1 at edge
        float coreSpine = exp(-cross * cross * 9.5);
        float outerGlow = exp(-cross * cross * 2.6);

        float streakNoise = fbm(vec2(u * 4.5, v * 12.0 - t * 24.0));
        // Sharp head flare tapering smoothly into a cooling ionized tail.
        float headBoost = smoothstep(0.65, 1.0, v) * 0.75;
        float tailFade = smoothstep(0.0, 0.22, v) * (0.55 + 0.45 * v);
        float tipCap = 1.0 - smoothstep(0.95, 1.0, v) * 0.4;

        float profile = (coreSpine * (0.95 + headBoost) + outerGlow * (0.35 + 0.45 * streakNoise))
                      * tailFade * tipCap;

        vec3 tailAmber = vec3(1.00, 0.48, 0.12);
        vec3 midGold   = vec3(1.00, 0.84, 0.42);
        vec3 headWhite = vec3(1.00, 0.99, 0.93);
        vec3 col = mix(tailAmber, midGold, smoothstep(0.15, 0.70, v));
        col = mix(col, headWhite, clamp(coreSpine * 0.85 + headBoost * 0.65, 0.0, 1.0));
        col *= vertexColor.rgb * intensity;

        float alpha = alphaIn * profile * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.0), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 2.5) {
        // MODE 2: 3D stretched incandescent metal/chitin sparks (u around circumference, v front->back).
        float v = texCoord.y;
        float heat = clamp(1.0 - v * 0.82, 0.0, 1.0);
        float flicker = 0.84 + 0.16 * sin(t * 42.0 + texCoord.x * 19.0);
        vec3 tipWhite = vec3(1.00, 0.99, 0.90);
        vec3 midGold  = vec3(1.00, 0.68, 0.18);
        vec3 tailRed  = vec3(0.92, 0.28, 0.04);
        vec3 col = heat > 0.55
                ? mix(midGold, tipWhite, (heat - 0.55) / 0.45)
                : mix(tailRed, midGold, heat / 0.55);
        col *= vertexColor.rgb * flicker * intensity;
        float alpha = alphaIn * (0.35 + 0.65 * heat) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.0), clamp(alpha, 0.0, 1.0));
        return;
    }

    // MODE 3: Subtle cooling graze vapor wisp (zero hard edges).
    vec2 sc = texCoord * 2.0 - 1.0;
    float sr = length(sc);
    if (sr > 1.0) discard;
    float w = fbm(sc * 3.0 + vec2(t * 0.6, -t * 0.9));
    float mask = (1.0 - smoothstep(0.22, 1.0, sr)) * smoothstep(0.20, 0.80, w);
    vec3 vaporCol = mix(vec3(0.55, 0.52, 0.48), vec3(0.92, 0.86, 0.78), w) * vertexColor.rgb;
    float vaporA = alphaIn * mask * 0.55 * distFade;
    if (vaporA < 0.015) discard;
    fragColor = vec4(vaporCol, clamp(vaporA, 0.0, 0.65));
}
