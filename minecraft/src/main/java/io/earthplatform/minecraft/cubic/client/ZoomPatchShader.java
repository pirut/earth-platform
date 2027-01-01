package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.SurfaceFlight;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.Locale;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;

/**
 * The zoom patch's own block shader (without a shader pack): the game's block vertices (position, colour with the
 * model's shading baked in, texture, light, normal) drawn as rendertype_solid, cutout and translucent draw them, with:
 * <ul>
 *   <li>Per-vertex {@code earth_Curvature} drop ({@link EarthView} math), eliminating flat tile-step seams.</li>
 *   <li>Texel-centered lightmap lookup matching Minecraft's 16x16 lightmap texture.</li>
 *   <li>Matching analytical Rayleigh + Mie aerial perspective ({@code earth_Haze}, {@code earth_Sun},
 *       {@code earth_FogColor}, pre-curvature {@code earth_worldY}, smooth horizon blend) and grazing-angle Schlick
 *       Fresnel sky reflection on translucent water/ice tops so zoomed real blocks blend invisibly into surrounding
 *       far terrain.</li>
 *   <li>Optional {@link FarShaders#BEHIND_BLOCKS} test ({@code earth_UseBehindBlocks}) when drawn in
 *       {@link FarPlainDepth}.</li>
 * </ul>
 * Render thread only.
 */
final class ZoomPatchShader {
    /** The block vertex format's elements, at the attribute locations {@code VertexFormat#setupBufferState} gives them. */
    private static final String[] ATTRIBUTES = {"Position", "Color", "UV0", "UV2", "Normal"};
    /** Matches {@code FarShaders.HAZE_HEIGHT} (1000.0 blocks) so aerial fog attenuation aligns with far terrain. */
    static final float HAZE_HEIGHT = 1000.0F;

    static String vertex(String version) {
        return version + String.format(Locale.ROOT,
                "const float earth_HazeHeight = %.1f;\nconst float earth_Flat = %.1f;\n",
                HAZE_HEIGHT, EarthView.FLAT) + """
                in vec3 Position;
                in vec4 Color;
                in vec2 UV0;
                in ivec2 UV2;
                in vec3 Normal;

                uniform mat4 earth_ModelView;
                uniform mat4 earth_Projection;
                uniform vec3 earth_Origin;
                uniform int earth_FogShape;
                uniform float earth_Edge;
                uniform float earth_Curvature;
                uniform sampler2D earth_Lightmap;

                out vec4 earth_colour;
                out vec2 earth_uv;
                out float earth_distance;
                out float earth_edge;
                out vec3 earth_position;
                out float earth_worldY;
                out float earth_normalY;

                void main() {
                    vec3 position = Position + earth_Origin;
                    earth_worldY = position.y;
                    float flatDist = max(0.0, length(position.xz) - earth_Flat);
                    position.y -= earth_Curvature * flatDist * flatDist;
                    gl_Position = earth_Projection * earth_ModelView * vec4(position, 1.0);
                    earth_distance = earth_FogShape == 0 ? length(position) : max(length(position.xz), abs(position.y));
                    float rise = earth_worldY / earth_HazeHeight;
                    if (rise > 0.01) earth_distance *= (1.0 - exp(-rise)) / rise;
                    earth_edge = smoothstep(0.8 * earth_Edge, earth_Edge, length(position.xz));
                    earth_colour = Color * texture(earth_Lightmap, clamp((vec2(UV2) / 16.0 + 0.5) / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0)));
                    earth_uv = UV0;
                    earth_position = position;
                    earth_normalY = Normal.y;
                }
                """;
    }

    static String fragment(String version, boolean atmosphere) {
        return version + (atmosphere ? "#define EARTH_ATMOSPHERE\n" : "")
                + "#define EARTH_NEAR_HEIGHT " + FarWaterShader.nearHeight(SurfaceFlight.ENABLED) + ".0\n"
                + FarShaders.BEHIND_BLOCKS + """
                uniform sampler2D earth_Atlas;
                uniform vec4 earth_ColorModulator;
                uniform float earth_FogStart;
                uniform float earth_FogEnd;
                uniform vec4 earth_FogColor;
                uniform float earth_AlphaCut;
                uniform float earth_Opaque;
                uniform float earth_Atmosphere;
                uniform float earth_Haze;
                uniform float earth_Edge;
                uniform float earth_CameraAlt;
                uniform float earth_NearReach;
                uniform vec4 earth_Sun;
                uniform int earth_UseBehindBlocks;

                in vec4 earth_colour;
                in vec2 earth_uv;
                in float earth_distance;
                in float earth_edge;
                in vec3 earth_position;
                in float earth_worldY;
                in float earth_normalY;

                out vec4 earth_fragColor;

                // Analytical Rayleigh + Mie atmospheric scattering using pre-curvature world Y, matching FarShaders.earth_scatter.
                vec3 earth_scatter(vec3 col, vec3 fogCol, float fogAlpha, float baseFog, float air) {
                    vec3 ray = vec3(earth_position.x, earth_worldY, earth_position.z);
                    float dist = length(ray);
                    if (dist <= 1.0) return baseFog > 0.0 ? mix(col, fogCol, clamp(baseFog, 0.0, 1.0) * fogAlpha) : col;
                    vec3 viewDir = ray / dist;
                    float startMask = smoothstep(earth_NearReach * 0.85, earth_NearReach + 320.0, dist);
                    float camH = max(earth_CameraAlt - 62.0, 0.0);
                    float fragH = max(earth_CameraAlt + earth_worldY - 62.0, 0.0);
                    float avgH = 0.5 * (camH + fragH);
                    float dH = abs(fragH - camH);
                    float rayleighPath = dist * exp(-avgH / 8000.0) * (dH > 80.0 ? (1.0 - exp(-dH / 8000.0)) / (dH / 8000.0) : 1.0);
                    float miePath = dist * exp(-min(camH, fragH) / 1200.0) * (dH > 40.0 ? (1.0 - exp(-dH / 1200.0)) / (dH / 1200.0) : 1.0);
                    float edgeScale = clamp(12000.0 / max(earth_Edge, 1024.0), 0.35, 2.2);
                    vec3 betaR = vec3(0.000038, 0.000080, 0.000168) * edgeScale;
                    float betaM = 0.000052 * edgeScale;
                    vec3 tau = (betaR * rayleighPath + vec3(betaM * miePath)) * startMask * air;
                    vec3 transmittance = exp(-tau);
                    float cosTheta = dot(viewDir, earth_Sun.xyz);
                    float g = 0.72;
                    float g2 = g * g;
                    float hg = (1.0 - g2) / pow(max(1.0 + g2 - 2.0 * g * cosTheta, 0.08), 1.5);
                    float dayFactor = smoothstep(-0.16, 0.16, earth_Sun.w);
                    float tw = (earth_Sun.w - 0.06) * 4.2;
                    float twilight = exp(-tw * tw);
                    float skyLight = smoothstep(0.03, 0.25, dot(fogCol, vec3(0.299, 0.587, 0.114)));
                    float dayScatter = clamp(dayFactor + twilight * 0.70, 0.0, 1.0) * skyLight;
                    float rayleighPhase = mix(0.95, 0.85 + 0.30 * cosTheta * cosTheta, dayScatter);
                    float miePhase = mix(0.85, 0.55 + min(hg * 0.08, 0.95), dayScatter);
                    vec3 rayleighCol = mix(fogCol * 0.92,
                            mix(fogCol * 0.75 + vec3(0.06, 0.16, 0.30), vec3(0.40, 0.38, 0.64), twilight * 0.65), dayScatter);
                    vec3 mieCol = mix(fogCol * 0.85,
                            mix(fogCol * 0.92 + vec3(0.10, 0.08, 0.04), vec3(1.25, 0.72, 0.40), twilight), dayScatter);
                    vec3 scatterTint = (betaR * rayleighPhase * rayleighCol + vec3(betaM * miePhase) * mieCol)
                            / max(betaR + vec3(betaM), vec3(1e-7));
                    vec3 scattered = col * transmittance + scatterTint * (vec3(1.0) - transmittance);
                    float safeEdge = max(earth_Edge, 1.0);
                    float horizon = max(baseFog, smoothstep(0.82 * safeEdge, safeEdge, length(earth_position.xz)));
                    return mix(scattered, fogCol, clamp(horizon, 0.0, 1.0) * fogAlpha);
                }

                // How much of the far look water has, and how much of the haze: as in earthplatform_water.fsh, whose lines these are.
                #define EARTH_NEAR_CORNER 48.0
                #define EARTH_NEAR_OVER 34.0
                #define EARTH_LOW_LOOK 6.0
                #define EARTH_AIR_ROWS 0.006
                float earth_farWater(vec3 earthFrom, float nearReach, out float lowAir) {
                    float run = length(earthFrom.xz), rise = abs(earthFrom.y), nearEdge = nearReach + EARTH_NEAR_CORNER;
                    float overBlocks = smoothstep(EARTH_NEAR_HEIGHT + EARTH_NEAR_OVER, EARTH_NEAR_HEIGHT * 1.5, rise);
                    float byAngle = (1.0 - nearEdge / max(run, nearEdge)) * 1.1;
                    float byBlocks = min(byAngle, max(run - nearEdge, 0.0) / max(384.0 - nearEdge, nearReach));
                    float ramp = clamp(mix(byAngle, byBlocks, smoothstep(0.2, 0.5, rise / nearReach)), 0.0, 1.0);
                    float hold = mix(min(rise / length(vec2(nearEdge, rise)) * EARTH_LOW_LOOK, 1.0), 1.0, overBlocks);
                    lowAir = hold * hold * mix(rise / (rise + run * EARTH_AIR_ROWS), 1.0, overBlocks);
                    return mix(ramp * ramp * (3.0 - 2.0 * ramp) * hold, 1.0, overBlocks);
                }

                void main() {
                    if (earth_UseBehindBlocks != 0) earth_behindBlocks();
                    vec4 colour = texture(earth_Atlas, earth_uv) * earth_colour * earth_ColorModulator;
                    if (colour.a < earth_AlphaCut) discard;
                    float fog = earth_distance <= earth_FogStart ? 0.0
                            : earth_distance < earth_FogEnd ? smoothstep(earth_FogStart, earth_FogEnd, earth_distance) : 1.0;
                    fog = max(fog, earth_edge);
                    bool water = earth_Opaque < 0.5 && earth_normalY > 0.5;
                    float air = 1.0, farWater = water ? earth_farWater(earth_position, earth_NearReach, air) : 1.0;
                #ifdef EARTH_ATMOSPHERE
                    fog = max(fog, earth_Atmosphere * (1.0 - exp(-length(earth_position) / 18000.0)) * 0.65 * air);
                #endif
                    if (earth_Haze > 0.0) {
                        // Match FarWaterShader grazing-angle Fresnel sky reflection on distant translucent water/ice tops.
                        if (water) {
                            float dist = length(earth_position);
                            if (dist > 1.0) {
                                float ndv = clamp(-earth_position.y / dist, 0.0, 1.0);
                                float fresnel = 0.03 + 0.97 * pow(1.0 - ndv, 4.5);
                                float dayFactor = smoothstep(-0.16, 0.16, earth_Sun.w);
                                float tw = (earth_Sun.w - 0.06) * 4.2;
                                float twilight = exp(-tw * tw);
                                float skyLight = smoothstep(0.03, 0.25, dot(earth_FogColor.rgb, vec3(0.299, 0.587, 0.114)));
                                float dayRefl = clamp(dayFactor + twilight * 0.70, 0.0, 1.0) * skyLight;
                                vec3 zenithSky = mix(earth_FogColor.rgb * 0.88,
                                        mix(earth_FogColor.rgb * 0.60 + vec3(0.14, 0.30, 0.56), vec3(0.52, 0.36, 0.38), twilight * 0.55), dayRefl);
                                vec3 horizonSky = mix(earth_FogColor.rgb * 0.96,
                                        mix(earth_FogColor.rgb * 1.02, vec3(1.12, 0.66, 0.38), twilight * 0.65), dayRefl);
                                vec3 skyReflect = mix(zenithSky, horizonSky, pow(1.0 - ndv, 1.6));
                                colour.rgb = mix(colour.rgb, skyReflect, fresnel * 0.78 * farWater);
                                colour.a = clamp(mix(colour.a, 0.985, fresnel * 0.85 * farWater), 0.55, 0.99);
                            }
                        }
                        colour.rgb = earth_scatter(colour.rgb, earth_FogColor.rgb, earth_FogColor.a, fog, air);
                    } else if (fog > 0.0) {
                        colour.rgb = mix(colour.rgb, earth_FogColor.rgb, clamp(fog, 0.0, 1.0) * earth_FogColor.a);
                    }
                    earth_fragColor = vec4(colour.rgb, earth_Opaque > 0.5 ? 1.0 : colour.a);
                }
                """;
    }

    private int program;
    private boolean failed;
    private final Object2IntOpenHashMap<String> locations = new Object2IntOpenHashMap<>();

    /** The program, built the first time; 0 when it does not build (the patch is then off, and says so). */
    int program() {
        if (program == 0 && !failed) {
            try {
                String version = FarGpu.glslVersion();
                program = link(vertex(version), fragment(version, FarAtmosphere.ENABLED));
            } catch (IllegalStateException failure) {
                failed = true;
                EarthPlatformMod.LOGGER.warn("The zoom patch's shader failed to build; zoomed views stay far terrain", failure);
            }
        }
        return program;
    }

    boolean failed() { return failed; }

    int location(String name) {
        int at = locations.getOrDefault(name, Integer.MIN_VALUE);
        if (at == Integer.MIN_VALUE) {
            at = GL20C.glGetUniformLocation(program, name);
            locations.put(name, at);
        }
        return at;
    }

    /** Links with the block format's attributes at the places the vertex arrays put them. */
    private static int link(String vertexSource, String fragmentSource) {
        int vertex = compile(GL20C.GL_VERTEX_SHADER, vertexSource);
        int fragment;
        try { fragment = compile(GL20C.GL_FRAGMENT_SHADER, fragmentSource); }
        catch (IllegalStateException failure) { GL20C.glDeleteShader(vertex); throw failure; }
        int program = GL20C.glCreateProgram();
        GL20C.glAttachShader(program, vertex);
        GL20C.glAttachShader(program, fragment);
        for (int i = 0; i < ATTRIBUTES.length; i++) GL20C.glBindAttribLocation(program, i, ATTRIBUTES[i]);
        GL20C.glLinkProgram(program);
        GL20C.glDetachShader(program, vertex);
        GL20C.glDetachShader(program, fragment);
        GL20C.glDeleteShader(vertex);
        GL20C.glDeleteShader(fragment);
        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == GL11C.GL_FALSE) {
            String log = GL20C.glGetProgramInfoLog(program);
            GL20C.glDeleteProgram(program);
            throw new IllegalStateException("Could not link the zoom patch shader: " + log);
        }
        return program;
    }

    private static int compile(int type, String source) {
        int shader = GL20C.glCreateShader(type);
        GL20C.glShaderSource(shader, source);
        GL20C.glCompileShader(shader);
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == GL11C.GL_FALSE) {
            String log = GL20C.glGetShaderInfoLog(shader);
            GL20C.glDeleteShader(shader);
            throw new IllegalStateException("Could not compile the zoom patch shader: " + log);
        }
        return shader;
    }

    void close() {
        if (program != 0) GL20C.glDeleteProgram(program);
        program = 0;
        locations.clear();
    }
}
