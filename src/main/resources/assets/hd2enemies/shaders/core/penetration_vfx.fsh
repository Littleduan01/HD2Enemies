#version 150

uniform vec4 PenParams; // x=timeSec, y=intensity, z=mode (0=flash, 1=punchRing, 2=apSpall, 3=ichorStreak, 4=chitinShard, 5=bioMist), w=extra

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
        p = rot * p * 2.05 + vec2(13.7, 9.1);
        a *= 0.5;
    }
    return v;
}

void main() {
    float t = PenParams.x;
    float intensity = clamp(PenParams.y, 0.1, 2.5);
    float mode = PenParams.z;
    float extra = PenParams.w;
    float alphaIn = vertexColor.a;
    if (alphaIn <= 0.002) discard;

    float distFade = clamp(1.0 - max(0.0, viewDist - 128.0) / 64.0, 0.0, 1.0);

    if (mode < 0.5) {
        // MODE 0: Impact entry flash.
        // extra <= 0.5: heavy armor-piercing starburst flash (AV >= 3).
        // extra >  0.5: soft organic bio-ichor wet splatter flash (AV <= 2, zero steel-spark look).
        vec2 c = texCoord * 2.0 - 1.0;
        float r = length(c);
        if (r > 1.0) discard;
        float ang = atan(c.y, c.x);
        if (extra > 0.5) {
            // Soft organic dark viscous Terminid blood/hemolymph splatter (zero neon glow).
            float n = fbm(c * 4.8 + vec2(t * 1.4, -t * 1.7));
            float lobes = 0.78 + 0.22 * sin(ang * 5.0 + n * 4.2) * cos(ang * 3.0 - n * 3.1);
            float splash = (1.0 - smoothstep(0.16, 0.94, r / max(0.55, lobes) + (n - 0.5) * 0.26))
                         * (0.72 + 0.42 * n);
            if (splash < 0.04) discard;
            vec3 edgeDark = vertexColor.rgb * vec3(0.45, 0.50, 0.40);
            vec3 thickBody = vertexColor.rgb * vec3(1.05, 1.08, 0.92);
            vec3 col = mix(edgeDark, thickBody, clamp(exp(-r * 2.1) * 0.85 + n * 0.28, 0.0, 1.0));
            // Subtle glossy wet liquid specular highlight (reads as thick sticky fluid, never glowing neon).
            float specSpot = pow(max(0.0, 1.0 - length(c - vec2(-0.18, 0.22)) * 2.0), 3.0)
                           * smoothstep(0.32, 0.76, n);
            col += vec3(0.36, 0.40, 0.26) * specSpot * 0.55;
            float alpha = alphaIn * splash * 0.92 * distFade;
            if (alpha < 0.02) discard;
            fragColor = vec4(clamp(col * intensity, 0.0, 0.78), clamp(alpha, 0.0, 0.94));
            return;
        }
        float spikes = 0.50 + 0.50 * pow(abs(cos(ang * 3.0 + t * 4.0)), 4.0)
                     + 0.40 * pow(abs(sin(ang * 6.0 - t * 6.0)), 6.0);
        float n = fbm(c * 5.0 + vec2(t * 2.4, -t * 1.9));
        float core = exp(-r * r * 12.5);
        float flare = exp(-r * 4.2) * spikes * (0.60 + 0.55 * n);
        float energy = clamp(core * 1.55 + flare * 0.88, 0.0, 1.9);

        vec3 hotCore = vec3(1.00, 0.99, 0.95);
        vec3 col = mix(vertexColor.rgb, hotCore, clamp(core * 1.25, 0.0, 1.0)) * intensity;
        float alpha = alphaIn * energy * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.2), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 1.5) {
        // MODE 1: Surface-aligned armor penetration shock-ring (fractured luminous annulus).
        vec2 c = texCoord * 2.0 - 1.0;
        float r = length(c);
        if (r > 1.0) discard;
        float ang = atan(c.y, c.x);
        float warp = (fbm(vec2(cos(ang) * 2.4 + t * 1.2, sin(ang) * 2.4 - t * 1.2)) - 0.5) * 0.14;
        float rr = r + warp;
        float ringPos = 0.72 + extra * 0.06;
        float ring = exp(-pow((rr - ringPos) * 10.5, 2.0));
        float innerGlow = exp(-pow((rr - ringPos * 0.78) * 5.2, 2.0)) * 0.42;
        float radialSparks = 0.72 + 0.28 * pow(abs(sin(ang * 8.0 + t * 3.0)), 3.0);
        float band = (ring + innerGlow) * radialSparks * smoothstep(1.0, 0.82, r);

        vec3 hotWhite = vec3(1.00, 0.98, 0.92);
        vec3 col = mix(vertexColor.rgb, hotWhite, clamp(ring * 0.85, 0.0, 1.0)) * intensity;
        float alpha = alphaIn * band * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.0), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 2.5) {
        // MODE 2: 3D stretched high-velocity AP spall sparks & punch streaks (v: 0=tip -> 1=tail).
        float v = texCoord.y;
        float heat = clamp(1.0 - v * 0.84, 0.0, 1.0);
        float flicker = 0.85 + 0.15 * sin(t * 48.0 + texCoord.x * 23.0);
        vec3 tipWhite = vec3(1.00, 0.99, 0.94);
        vec3 midTint  = vertexColor.rgb;
        vec3 tailDeep = vertexColor.rgb * vec3(0.85, 0.42, 0.24);
        vec3 col = heat > 0.55
                ? mix(midTint, tipWhite, (heat - 0.55) / 0.45)
                : mix(tailDeep, midTint, heat / 0.55);
        col *= flicker * intensity;
        float alpha = alphaIn * (0.32 + 0.68 * heat) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.2), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 3.5) {
        // MODE 3: 3D dark viscous Terminid blood/hemolymph globs & sticky droplets (NON-FLUORESCENT, alpha-blended).
        float u = texCoord.x;
        float v = texCoord.y;
        float ripple = fbm(vec2(u * 5.2, v * 6.8 - t * 5.5));
        // Thick bulbous front droplet tapering into a sticky trailing fluid strand.
        float body = clamp(1.0 - abs(v - 0.30) * 1.12 + (ripple - 0.5) * 0.16, 0.0, 1.0);
        float wetSpec = pow(clamp(exp(-pow(v - 0.22, 2.0) * 16.0) * (0.65 + 0.45 * ripple), 0.0, 1.0), 2.0);

        vec3 bloodShadow = vec3(0.035, 0.052, 0.016);
        vec3 bloodMid    = vec3(0.095, 0.135, 0.032);
        vec3 bloodThick  = vec3(0.165, 0.215, 0.048);
        vec3 wetGlint    = vec3(0.42, 0.47, 0.30);

        vec3 col = mix(bloodShadow, bloodMid, clamp(body * 1.10, 0.0, 1.0));
        col = mix(col, bloodThick, clamp(ripple * 0.65 * body, 0.0, 1.0));
        col = col * vertexColor.rgb + wetGlint * wetSpec * 0.42;
        float alpha = alphaIn * clamp(0.55 + 0.45 * body, 0.0, 1.0) * distFade;
        if (alpha < 0.02) discard;
        fragColor = vec4(clamp(col * intensity, 0.0, 0.72), clamp(alpha, 0.0, 0.94));
        return;
    }

    if (mode < 4.5) {
        // MODE 4: Tumbling dark angular chitin armor shards with hot fractured rim.
        vec2 c = texCoord * 2.0 - 1.0;
        float r = max(abs(c.x), abs(c.y));
        float n = fbm(texCoord * 6.5 + vec2(extra * 3.1, 1.7));
        float edgeMask = 1.0 - smoothstep(0.68, 0.98, r + (n - 0.5) * 0.32);
        if (edgeMask < 0.05) discard;
        float rim = smoothstep(0.42, 0.86, r) * clamp(extra, 0.0, 1.0);
        vec3 chitinDark = vec3(0.14, 0.13, 0.09) * (0.75 + 0.45 * n);
        vec3 scorchEdge = vec3(1.00, 0.56, 0.18);
        vec3 col = mix(chitinDark * vertexColor.rgb, scorchEdge, rim * 0.72);
        float alpha = alphaIn * edgeMask * distFade;
        if (alpha < 0.02) discard;
        fragColor = vec4(col, clamp(alpha, 0.0, 0.95));
        return;
    }

    // MODE 5: Dark viscous Terminid blood aerosol mist (non-glowing, zero hard edges).
    vec2 sc = texCoord * 2.0 - 1.0;
    float sr = length(sc);
    if (sr > 1.0) discard;
    float w = fbm(sc * 3.4 + vec2(t * 0.6, -t * 0.9));
    float mask = (1.0 - smoothstep(0.16, 0.98, sr)) * smoothstep(0.20, 0.82, w);
    vec3 mistDark = vertexColor.rgb * 0.52;
    vec3 mistMid  = vertexColor.rgb * 0.95;
    vec3 mistCol = mix(mistDark, mistMid, w);
    float mistA = alphaIn * mask * 0.68 * distFade;
    if (mistA < 0.015) discard;
    fragColor = vec4(clamp(mistCol, 0.0, 0.55), clamp(mistA, 0.0, 0.78));
}
