#version 150

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
// Non-zero when far haze/scattering is enabled; carries 2.5 / edge as a fallback density scale.
uniform float EarthHaze;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;
in float height;
in vec3 earthFrom;
in vec3 earthNormal;
#ifdef EARTH_PATCH_MASK
in vec3 earthPosition;
uniform ivec4 EarthPatchInfo;
uniform isampler2D EarthPatchMask;
#endif

out vec4 fragColor;

// How far up and down the game's blocks reach (Cubic.VERTICAL_RADIUS).
#ifndef EARTH_NEAR_HEIGHT
#define EARTH_NEAR_HEIGHT 96.0
#endif
// The blocks come and go by cubes: a cube that is still there reaches up to this much further across and up or down.
#define EARTH_NEAR_CORNER 48.0
#define EARTH_NEAR_OVER 34.0

// How much of the far look comes in per radian between the edge of the game's blocks and the horizon.
#define EARTH_LOW_LOOK 6.0
// The angle over which the haze evens out under the horizon, in radians: some rows of pixels.
#define EARTH_AIR_ROWS 0.006

float earth_waterHash(vec2 p) {
    vec2 q = fract(p * vec2(0.1031, 0.1030));
    q += dot(q, q.yx + 33.33);
    return fract((q.x + q.y) * q.x);
}

// Smooth 2D value noise for scrolling procedural ocean/lake wave ripples.
float earth_waveNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = earth_waterHash(i);
    float b = earth_waterHash(i + vec2(1.0, 0.0));
    float c = earth_waterHash(i + vec2(0.0, 1.0));
    float d = earth_waterHash(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float earth_waveHeight(vec2 xz, float t) {
    vec2 p1 = xz * 0.28 + vec2(t * 0.45, t * 0.28);
    vec2 p2 = xz * 0.075 - vec2(t * 0.22, -t * 0.34);
    return earth_waveNoise(p1) * 0.55 + earth_waveNoise(p2) * 0.45;
}

void main() {
#ifdef EARTH_PATCH_MASK
    if (EarthPatchInfo.z > 0) {
        vec3 p = earthPosition - vec3(0.0, 0.05, 0.0);
        ivec2 cell = ivec2(floor(p.x * 0.0625), floor(p.z * 0.0625));
        if (cell.x >= 0 && cell.y >= 0 && cell.x < EarthPatchInfo.z && cell.y < EarthPatchInfo.z) {
            ivec2 rg = texelFetch(EarthPatchMask, cell, 0).rg;
            if (rg.x != 0 || rg.y != 0) {
                float minY = float(rg.x - 16384) * 16.0;
                float maxY = float(rg.y - 16384) * 16.0;
                if (p.y >= minY && p.y <= maxY) discard;
            }
        }
    }
#endif
#ifdef EARTH_WATER_RUNTIME
    float nearReach = EarthNearReach > 0.0 ? EarthNearReach : 128.0;
    if (EarthPrecise != 0 && EarthDepthLinear.y < 0.0 && EarthDepthLinear.w < 0.0) {
        float blocks = texelFetch(EarthBlocks, ivec2(gl_FragCoord.xy), 0).r;
        if (blocks < 1.0) {
            float nearCap = max(nearReach + 96.0, 384.0);
            float blockW = EarthDepthLinear.y / min((blocks - 1.0) * 2.0 + EarthDepthLinear.x, -1e-9);
            float waterW = EarthDepthLinear.w / min((gl_FragCoord.z - 1.0) * 2.0 + EarthDepthLinear.z, -1e-9);
            if (blockW < nearCap && blockW + 0.5 < waterW) discard;
        }
    }
    vec4 sun = EarthSun;
    float waveTime = EarthTime;
    vec2 worldXZ = EarthCamera.xz + earthFrom.xz;
    float camAlt = EarthCamera.y;
    float farEdge = EarthEdge;
    float atmo = EarthAtmosphere;
    vec4 spriteBounds = EarthWaterSprite;
    vec4 spriteMean = EarthWaterMean;
#else
    vec4 sun = vec4(0.35, 0.88, 0.32, 0.85);
    float waveTime = 0.0;
    vec2 worldXZ = earthFrom.xz;
    float camAlt = 64.0;
    float farEdge = EarthHaze > 0.0 ? 2.5 / EarthHaze : 8192.0;
    float nearReach = 128.0;
    float atmo = 0.0;
    vec4 spriteBounds = vec4(0.0);
    vec4 spriteMean = vec4(vec3(177.0 / 255.0), 180.0 / 255.0);
#endif

    float dist = length(earthFrom);
    vec3 viewDir = dist > 0.001 ? (-earthFrom / dist) : vec3(0.0, 1.0, 0.0);

    // World-space tiled water sprite near the player, divided by the sprite's mean so that vertexColor (already
    // multiplied by that mean) comes to vanilla near water's colour, with no step as texture detail fades out.
    vec4 baseSample;
    if (spriteBounds.z > spriteBounds.x) {
        float texWeight = 1.0 - smoothstep(72.0, 220.0, dist);
        if (texWeight > 0.01) {
            vec2 tileUv = fract(worldXZ + vec2(waveTime * 0.06, waveTime * 0.04));
            vec2 uv = mix(spriteBounds.xy, spriteBounds.zw, tileUv);
            vec4 tiled = texture(Sampler0, uv);
            vec3 detailMod = clamp(tiled.rgb / max(spriteMean.rgb, vec3(0.05)), vec3(0.72), vec3(1.28));
            baseSample = vec4(mix(vec3(1.0), detailMod, texWeight), 1.0);
        } else {
            baseSample = vec4(1.0);
        }
    } else {
        baseSample = texture(Sampler0, texCoord0);
    }

    vec3 baseWater = baseSample.rgb * vertexColor.rgb * ColorModulator.rgb;

    // Far water is vanilla water where the game's blocks end, and only takes on depth, sky reflection and glint further
    // out. They fill the cubes round the player, so far up and down and no further: from higher up no blocks' water lies
    // under the player, and all of it has the far look.
    float run = length(earthFrom.xz), rise = abs(earthFrom.y), nearEdge = nearReach + EARTH_NEAR_CORNER;
    float overBlocks = smoothstep(EARTH_NEAR_HEIGHT + EARTH_NEAR_OVER, EARTH_NEAR_HEIGHT * 1.5, rise);
    // From low over the water everything past the blocks lies in a few rows of pixels under the horizon, and near water
    // reflects nothing: the whole far look would be a pale band there. So it comes in evenly by the angle under the
    // horizon (the blocks' edge at 0, the horizon at 1), and the fewer rows there are for it, the less comes in. From
    // higher up no faster than by blocks either, or it began at the edge too soon where few are loaded.
    float byAngle = (1.0 - nearEdge / max(run, nearEdge)) * 1.1;
    float byBlocks = min(byAngle, max(run - nearEdge, 0.0) / max(384.0 - nearEdge, nearReach));
    float ramp = clamp(mix(byAngle, byBlocks, smoothstep(0.2, 0.5, rise / nearReach)), 0.0, 1.0);
    float hold = mix(min(rise / length(vec2(nearEdge, rise)) * EARTH_LOW_LOOK, 1.0), 1.0, overBlocks);
    float farWater = mix(ramp * ramp * (3.0 - 2.0 * ramp) * hold, 1.0, overBlocks);
    // The haze lies in even fewer rows, kilometres of sea to each: it thickens by rows there, and no longer by kilometres.
    float lowAir = hold * hold * mix(rise / (rise + run * EARTH_AIR_ROWS), 1.0, overBlocks);

    // Beer-Lambert depth absorption decoded from the quantized vertex alpha (0..32 m water column depth).
    // Far out, shallow warm sandbars keep crisp turquoise contrast and >=0.72 opacity so 1-2 block shallows read as water.
    float depthNorm = clamp((vertexColor.a - 0.69) / 0.30, 0.0, 1.0);
    float waterDepth = depthNorm * depthNorm * 32.0;
    vec3 transmittance = exp(-waterDepth * vec3(0.28, 0.10, 0.052));
    vec3 shallowTint = baseWater * vec3(0.98, 1.24, 1.24);
    vec3 deepTint = baseWater * vec3(0.40, 0.62, 0.90);
    vec3 depthBody = mix(deepTint, shallowTint, clamp(transmittance.g * 0.82 + 0.18, 0.0, 1.0));
    float vanillaAlpha = spriteMean.a * ColorModulator.a;
    // The bed shows through near water. Seen from low down it lies many times further off than the water over it, and
    // would fade into the haze and end in the sky within a few rows: toward the horizon the water closes, and takes on
    // itself about what such a bed gave it, sand under shallow water and dark under deep.
    float closed = ramp * ramp * (3.0 - 2.0 * ramp);
    vec3 bed = vec3(max(baseWater.r, max(baseWater.g, baseWater.b)) * mix(0.18, 1.45, exp(-waterDepth * 0.12)));
    float nearAlpha = mix(vanillaAlpha, 1.0, closed);
    vec3 nearBody = (baseWater * vanillaAlpha + bed * (1.0 - vanillaAlpha) * closed) / max(nearAlpha, 0.001);
    vec3 waterBody = mix(nearBody, depthBody, farWater);
    float depthAlpha = clamp(1.0 - transmittance.r * 0.28, 0.72, 0.985) * ColorModulator.a;

    // Distance-attenuated 2-octave procedural wave normals on horizontal water surfaces.
    vec3 N = normalize(length(earthNormal) > 0.1 ? earthNormal : vec3(0.0, 1.0, 0.0));
    float dayFactor = smoothstep(-0.16, 0.16, sun.w);
    float tw = (sun.w - 0.06) * 4.2;
    float twilight = exp(-tw * tw);
    float skyLight = smoothstep(0.03, 0.25, dot(FogColor.rgb, vec3(0.299, 0.587, 0.114)));
    float dayReflect = clamp(dayFactor + twilight * 0.65, 0.0, 1.0) * skyLight;
    if (N.y > 0.5) {
        float eps = mix(0.16, 1.5, smoothstep(60.0, 1800.0, dist));
        float h0 = earth_waveHeight(worldXZ, waveTime);
        float hx = earth_waveHeight(worldXZ + vec2(eps, 0.0), waveTime);
        float hz = earth_waveHeight(worldXZ + vec2(0.0, eps), waveTime);
        float waveAmp = (1.0 - smoothstep(140.0, 2800.0, dist)) * 0.22
                + (1.0 - smoothstep(1600.0, 10000.0, dist)) * 0.055;
        N = normalize(vec3((h0 - hx) / eps * waveAmp, 1.0, (h0 - hz) / eps * waveAmp));
    }

    // Schlick Fresnel sky reflection (strictly scaled from FogColor at night — zero night glow floor).
    float ndv = clamp(dot(N, viewDir), 0.0, 1.0);
    float fresnel = 0.03 + 0.97 * pow(1.0 - ndv, 4.5);
    vec3 nightZenith = FogColor.rgb * 0.72;
    vec3 dayZenith = mix(FogColor.rgb * 0.58 + vec3(0.14, 0.32, 0.58), vec3(0.46, 0.38, 0.56), twilight * 0.60);
    vec3 zenithSky = mix(nightZenith, dayZenith, dayReflect);
    vec3 nightHorizon = FogColor.rgb * 0.96;
    vec3 dayHorizon = mix(FogColor.rgb * 1.02, vec3(1.12, 0.66, 0.38), twilight * 0.70);
    vec3 horizonSky = mix(nightHorizon, dayHorizon, dayReflect);
    vec3 skyReflect = mix(zenithSky, horizonSky, pow(1.0 - ndv, 1.6));
    vec3 waterRgb = mix(waterBody, skyReflect, fresnel * 0.78 * farWater);
    // The limits are the far look's: near water's opacity is left as it is, however clear a resource pack makes it.
    float waterAlpha = mix(nearAlpha, clamp(mix(depthAlpha, 0.985, fresnel * 0.85), 0.55, 0.99), farWater);

    // GGX sun / moon specular glint.
    vec3 L = sun.xyz;
    float ndl = max(dot(N, L), 0.0);
    if (ndl > 0.001 && L.y > 0.01) {
        vec3 H = normalize(L + viewDir);
        float ndh = max(dot(N, H), 0.0);
        float rough = mix(0.08, 0.21, smoothstep(120.0, 3000.0, dist));
        float a = rough * rough;
        float a2 = a * a;
        float denom = ndh * ndh * (a2 - 1.0) + 1.0;
        float ggx = a2 / max(3.14159265 * denom * denom, 0.0001);
        float specVis = smoothstep(0.01, 0.16, L.y) * ndl;
        vec3 glintCol = mix(vec3(0.42, 0.52, 0.72),
                mix(vec3(1.15, 1.08, 0.95), vec3(1.55, 0.78, 0.34), twilight), clamp(dayFactor + twilight * 0.75, 0.0, 1.0));
        waterRgb += glintCol * min(ggx * 0.068 * specVis * mix(0.18, 1.0, dayFactor) * farWater, 1.35);
    }

    // Matching analytical Rayleigh + Mie aerial perspective synchronized with FarShaders.earth_scatter.
    float fog = vertexDistance <= FogStart ? 0.0
            : vertexDistance < FogEnd ? smoothstep(FogStart, FogEnd, vertexDistance) : 1.0;
    if (atmo > 0.0) {
        fog = max(fog, atmo * (1.0 - exp(-dist / 18000.0)) * 0.65 * lowAir);
    }
    if (EarthHaze > 0.0 && dist > 1.0) {
        vec3 rayDir = earthFrom / dist;
        float startMask = smoothstep(nearReach * 0.85, nearReach + 320.0, dist);
        float camH = max(camAlt - 62.0, 0.0);
        float fragH = max(camAlt + height - 62.0, 0.0);
        float avgH = 0.5 * (camH + fragH);
        float dH = abs(fragH - camH);
        float rayleighPath = dist * exp(-avgH / 8000.0) * (dH > 80.0 ? (1.0 - exp(-dH / 8000.0)) / (dH / 8000.0) : 1.0);
        float miePath = dist * exp(-min(camH, fragH) / 1200.0) * (dH > 40.0 ? (1.0 - exp(-dH / 1200.0)) / (dH / 1200.0) : 1.0);
        float edgeScale = clamp(12000.0 / max(farEdge, 1024.0), 0.35, 2.2);
        vec3 betaR = vec3(0.000038, 0.000080, 0.000168) * edgeScale;
        float betaM = 0.000052 * edgeScale;
        vec3 tau = (betaR * rayleighPath + vec3(betaM * miePath)) * startMask * lowAir;
        vec3 airTrans = exp(-tau);
        float cosTheta = dot(rayDir, sun.xyz);
        float g = 0.72;
        float g2 = g * g;
        float hg = (1.0 - g2) / pow(max(1.0 + g2 - 2.0 * g * cosTheta, 0.08), 1.5);
        float dayScatter = clamp(dayFactor + twilight * 0.70, 0.0, 1.0) * skyLight;
        float rayleighPhase = mix(0.95, 0.85 + 0.30 * cosTheta * cosTheta, dayScatter);
        float miePhase = mix(0.85, 0.55 + min(hg * 0.08, 0.95), dayScatter);
        vec3 rayleighCol = mix(FogColor.rgb * 0.92,
                mix(FogColor.rgb * 0.75 + vec3(0.06, 0.16, 0.30), vec3(0.40, 0.38, 0.64), twilight * 0.65), dayScatter);
        vec3 mieCol = mix(FogColor.rgb * 0.85,
                mix(FogColor.rgb * 0.92 + vec3(0.10, 0.08, 0.04), vec3(1.25, 0.72, 0.40), twilight), dayScatter);
        vec3 scatterTint = (betaR * rayleighPhase * rayleighCol + vec3(betaM * miePhase) * mieCol)
                / max(betaR + vec3(betaM), vec3(1e-7));
        vec3 scattered = waterRgb * airTrans + scatterTint * (vec3(1.0) - airTrans);
        float horizon = max(fog, smoothstep(0.82 * farEdge, farEdge, length(earthFrom.xz)));
        waterRgb = mix(scattered, FogColor.rgb, horizon * FogColor.a);
    } else if (fog > 0.0) {
        waterRgb = mix(waterRgb, FogColor.rgb, fog * FogColor.a);
    }

    fragColor = vec4(waterRgb, waterAlpha);
}
