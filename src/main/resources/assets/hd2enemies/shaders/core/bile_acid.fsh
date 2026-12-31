#version 150

uniform vec4 AcidParams; // x = timeSec, y = intensity, z = passMode (0=shell, 1=core/bloom, 2=splash, 3=vapor), w = extra

in vec2 texCoord;
in vec4 vertexColor;
in float viewDist;

out vec4 fragColor;

const float TAU = 6.2831853;

float hash21(vec2 p) {
    p = fract(p * vec2(234.34, 435.345));
    p += dot(p, p + 34.23);
    return fract(p.x * p.y);
}

float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(vec2 p) {
    float v = 0.0;
    float amp = 0.5;
    mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    for (int i = 0; i < 4; i++) {
        v += amp * noise2(p);
        p = rot * p * 2.04 + vec2(13.7, 9.2);
        amp *= 0.5;
    }
    return v;
}

// Seamless cylindrical noise along tube circumference (u in [0,1] wraps cleanly with zero seam).
float cylFbm(float u, float v, float scaleU, float scaleV) {
    float ang = u * TAU;
    vec2 seamFree = vec2(cos(ang), sin(ang)) * scaleU;
    vec2 p1 = vec2(seamFree.x + v * 0.25, v * scaleV + seamFree.y);
    vec2 p2 = vec2(seamFree.y - v * 0.18, v * scaleV * 1.35 - seamFree.x);
    return 0.55 * fbm(p1) + 0.45 * fbm(p2);
}

void main() {
    float t = AcidParams.x;
    float intensity = clamp(AcidParams.y, 0.15, 2.0);
    float mode = AcidParams.z;
    float alphaIn = vertexColor.a;
    if (alphaIn <= 0.002) {
        discard;
    }

    // Distance fog attenuation so far streams never clip harshly.
    float distFade = clamp(1.0 - max(0.0, viewDist - 96.0) / 48.0, 0.0, 1.0);

    if (mode < 0.5) {
        // MODE 0: Outer translucent turbulent corrosive liquid shell & droplets.
        float u = texCoord.x;
        float vScroll = texCoord.y - t * 4.6;
        float warp = cylFbm(u, texCoord.y * 0.7 - t * 2.9, 1.25, 1.4);
        float n = cylFbm(u + warp * 0.18, vScroll + warp * 0.85, 1.65, 2.15);
        float froth = cylFbm(u - warp * 0.12, texCoord.y * 1.9 - t * 7.2, 2.4, 3.6);

        // Break solid cylinder edges into swirling liquid globs & frothy striations.
        float bodyMask = smoothstep(0.16, 0.72, n * 0.78 + froth * 0.36);
        float bubbleHighlight = smoothstep(0.62, 0.90, froth * n * 1.55);

        vec3 deepAcid = vec3(0.09, 0.30, 0.02);
        vec3 midAcid = vec3(0.46, 0.92, 0.08);
        vec3 hotAcid = vec3(0.88, 1.00, 0.34);

        vec3 col = mix(deepAcid, midAcid, smoothstep(0.22, 0.68, n));
        col = mix(col, hotAcid, bubbleHighlight * 0.85);
        col *= vertexColor.rgb * (0.78 + 0.38 * intensity);

        float alpha = alphaIn * (0.28 + 0.72 * bodyMask) * distFade;
        if (alpha < 0.02) discard;
        fragColor = vec4(clamp(col, 0.0, 1.4), clamp(alpha, 0.0, 0.92));
        return;
    }

    if (mode < 1.5) {
        // MODE 1: Incandescent pressurized acid core / mouth glow / selective bloom emitter.
        float u = texCoord.x;
        float vScroll = texCoord.y - t * 6.8;
        float streak = cylFbm(u, vScroll, 1.4, 2.8);
        float pulse = 0.85 + 0.15 * sin(t * 14.0 - texCoord.y * 4.0);
        float hot = smoothstep(0.22, 0.85, streak);

        vec3 coreLime = vec3(0.66, 1.00, 0.14);
        vec3 coreWhite = vec3(0.98, 1.00, 0.76);
        vec3 col = mix(coreLime, coreWhite, hot) * vertexColor.rgb * pulse * intensity;

        float alpha = alphaIn * (0.45 + 0.55 * hot) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 1.8), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 2.5) {
        // MODE 2: Surface-aligned sizzling corrosive impact puddle / splash ring.
        vec2 centered = texCoord * 2.0 - 1.0;
        float r = length(centered);
        if (r > 1.0) discard;
        float ang = atan(centered.y, centered.x);
        float radialNoise = fbm(vec2(cos(ang) * 2.1 + t * 0.7, sin(ang) * 2.1 - t * 0.7) + centered * 2.6);
        float boil = fbm(centered * 5.2 + vec2(t * 1.4, -t * 1.8));

        float warpedR = r + (radialNoise - 0.5) * 0.34;
        float puddle = 1.0 - smoothstep(0.52, 0.96, warpedR);
        float hotRing = smoothstep(0.32, 0.66, warpedR) * (1.0 - smoothstep(0.66, 0.94, warpedR));
        float fizz = smoothstep(0.58, 0.86, boil);

        vec3 darkPool = vec3(0.16, 0.46, 0.03);
        vec3 brightAcid = vec3(0.66, 0.98, 0.12);
        vec3 sizzle = vec3(0.95, 1.00, 0.56);

        vec3 col = mix(darkPool, brightAcid, clamp(boil * 1.2 + hotRing * 0.6, 0.0, 1.0));
        col = mix(col, sizzle, clamp(fizz * 0.7 + hotRing * 0.55, 0.0, 1.0));
        col *= vertexColor.rgb * intensity;

        float alpha = alphaIn * puddle * (0.65 + 0.35 * boil) * distFade;
        if (alpha < 0.02) discard;
        fragColor = vec4(clamp(col, 0.0, 1.4), clamp(alpha, 0.0, 0.92));
        return;
    }

    if (mode < 3.5) {
        // MODE 3: Billowing rising corrosive fumes / acid smoke.
        vec2 c = texCoord * 2.0 - 1.0;
        float rad = length(c);
        if (rad > 1.0) discard;
        vec2 drift = vec2(t * 0.32, -t * 0.68);
        float w = fbm(c * 2.2 + drift);
        float cloud = fbm(c * 3.1 - drift * 0.7 + vec2(w * 1.15));
        float mask = (1.0 - smoothstep(0.28, 0.98, rad)) * smoothstep(0.22, 0.78, cloud);

        vec3 fumeShadow = vec3(0.18, 0.38, 0.06);
        vec3 fumeGlow = vec3(0.56, 0.88, 0.16);
        vec3 col = mix(fumeShadow, fumeGlow, smoothstep(0.30, 0.80, cloud)) * vertexColor.rgb;
        float alpha = alphaIn * mask * 0.72 * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(col, clamp(alpha, 0.0, 0.78));
        return;
    }

    // MODE 4: Radial boiling oral-cavity buildup glow / nozzle flare (zero square edges, selective bloom emitter).
    vec2 mc = texCoord * 2.0 - 1.0;
    float mr = length(mc);
    if (mr > 1.0) discard;
    float swirl = fbm(mc * 3.4 + vec2(t * 2.4, -t * 3.1));
    float radialCore = exp(-mr * mr * 3.6);
    float corona = (1.0 - smoothstep(0.25, 1.0, mr)) * (0.45 + 0.75 * swirl);
    float energy = clamp(radialCore * 1.15 + corona * 0.65, 0.0, 1.4);

    vec3 glowEdge = vec3(0.42, 0.95, 0.08);
    vec3 glowCore = vec3(0.98, 1.00, 0.78);
    vec3 glowCol = mix(glowEdge, glowCore, clamp(radialCore * 1.1, 0.0, 1.0)) * vertexColor.rgb * intensity;
    float glowAlpha = alphaIn * energy * distFade;
    if (glowAlpha < 0.015) discard;
    fragColor = vec4(clamp(glowCol, 0.0, 1.8), clamp(glowAlpha, 0.0, 1.0));
}
