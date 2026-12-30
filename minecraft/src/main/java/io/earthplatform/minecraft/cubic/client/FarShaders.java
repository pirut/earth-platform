package io.earthplatform.minecraft.cubic.client;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * GLSL for far terrain. The vertex shader unpacks {@link FarGpu} faces straight from a buffer
 * texture by vertex number, six vertices a face, so faces cost 16 bytes rather than four full
 * vertices. Without a shader pack the fragment shader textures, shades, lights and fogs them like
 * vanilla terrain; with one, it hands each fragment to the pack's own Voxy fragment code
 * ({@code voxy_opaque.glsl}), so the pack shades far terrain as it shades Voxy's.
 */
final class FarShaders {
    private FarShaders() {}

    /**
     * A shader pack's Voxy code for one dimension: its fragment code, the body of the GLSL
     * function giving its temporal anti-aliasing jitter, or null when it asks for none, the
     * fragment output location far terrain's faces' own depth takes beside the pack's outputs
     * (see {@link #faceDepthLocation}), and the uniforms and samplers (name to GLSL type) its
     * {@code voxy.json} asks for, which Voxy declares for the code (see {@link #voxyDeclarations}).
     * For a pack with Distant Horizons programs and no Voxy code, see {@link PackPatch#dh}.
     */
    record PackPatch(String fragment, @Nullable String taaOffset, int faceDepthLocation, java.util.List<String> uniforms,
            java.util.Map<String, String> samplers, @Nullable String vertex, int outputs, boolean terrain, List<Integer> opaqueDrawBuffers) {
        PackPatch(String fragment, @Nullable String taaOffset) { this(fragment, taaOffset, List.of(), java.util.Map.of(), List.of()); }

        PackPatch(String fragment, @Nullable String taaOffset, java.util.List<String> uniforms, java.util.Map<String, String> samplers, List<Integer> opaqueDrawBuffers) {
            this(fragment, taaOffset, FarShaders.faceDepthLocation(fragment), uniforms, samplers, null, 0, false, opaqueDrawBuffers);
        }

        /**
         * A pack's Distant Horizons terrain program (see {@link #dhPatch}) rather than Voxy code:
         * {@code vertex} is its vertex shader and {@code fragment} its fragment shader, both as Iris
         * patched them, and {@code outputs} how many of the pack's targets the fragment shader writes.
         */
        boolean dh() { return vertex != null && !terrain; }

        /**
         * Whether far terrain draws into its own depth buffer ({@link FarLod}): true for Voxy and
         * Distant Horizons patches, false for a pack's own solid terrain program ({@link #terrain}),
         * which draws into the game's depth and already-bound terrain G-buffer.
         */
        boolean ownDepth() { return !terrain; }
    }

    private static final Pattern UNIFORM_LIST = Pattern.compile("\"uniforms\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final Pattern SAMPLER_LIST = Pattern.compile("\"samplers\"\\s*:\\s*(\\[[^\\]]*\\]|\\{[^}]*\\})");
    private static final Pattern QUOTED = Pattern.compile("\"([A-Za-z_][A-Za-z0-9_]*)\"");
    private static final Pattern SAMPLER_ENTRY = Pattern.compile("\"([A-Za-z_][A-Za-z0-9_]*)\"\\s*:\\s*(?:\"([A-Za-z_][A-Za-z0-9_]*)\"|null)");

    private static final Pattern OPAQUE_DRAW_BUFFERS = Pattern.compile("\"opaqueDrawBuffers\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final Pattern DRAW_BUFFER_LIST = Pattern.compile("\\s*\\d+(?:\\s*,\\s*\\d+)*\\s*");

    /** Maps successive Voxy fragment outputs to the pack's colortex indices. */
    static List<Integer> voxyDrawBuffers(@Nullable String settings) {
        if (settings == null) return List.of();
        Matcher list = OPAQUE_DRAW_BUFFERS.matcher(COMMENTS.matcher(settings).replaceAll(" "));
        if (!list.find() || !DRAW_BUFFER_LIST.matcher(list.group(1)).matches()) return List.of();
        List<Integer> buffers = new java.util.ArrayList<>();
        for (String entry : list.group(1).split(",")) {
            try {
                int target = Integer.parseInt(entry.trim());
                if (buffers.contains(target)) return List.of();
                buffers.add(target);
            } catch (NumberFormatException invalid) {
                return List.of();
            }
        }
        return List.copyOf(buffers);
    }

    /** The uniform names a Voxy {@code voxy.json} lists, in order; empty when it lists none. */
    static java.util.List<String> voxyUniforms(@Nullable String settings) {
        if (settings == null) return java.util.List.of();
        Matcher list = UNIFORM_LIST.matcher(settings);
        if (!list.find()) return java.util.List.of();
        java.util.List<String> names = new java.util.ArrayList<>();
        Matcher name = QUOTED.matcher(list.group(1));
        while (name.find()) if (!names.contains(name.group(1))) names.add(name.group(1));
        return java.util.List.copyOf(names);
    }

    /**
     * The samplers a Voxy {@code voxy.json} lists, by name, with their GLSL types: a list of names
     * (each a {@code sampler2D}), or an object of names to types (null for the default), read as
     * Voxy reads them, where only a sampler named exactly {@code shadowtex} defaults to a shadow sampler.
     */
    static java.util.Map<String, String> voxySamplers(@Nullable String settings) {
        if (settings == null) return java.util.Map.of();
        Matcher list = SAMPLER_LIST.matcher(settings);
        if (!list.find()) return java.util.Map.of();
        java.util.Map<String, String> samplers = new java.util.LinkedHashMap<>();
        String body = list.group(1);
        if (body.startsWith("[")) {
            Matcher name = QUOTED.matcher(body);
            while (name.find()) samplers.putIfAbsent(name.group(1), defaultSampler(name.group(1)));
        } else {
            Matcher entry = SAMPLER_ENTRY.matcher(body);
            while (entry.find()) samplers.putIfAbsent(entry.group(1), entry.group(2) != null ? entry.group(2) : defaultSampler(entry.group(1)));
        }
        return java.util.Collections.unmodifiableMap(samplers);
    }

    private static String defaultSampler(String name) { return name.equals("shadowtex") ? "sampler2DShadow" : "sampler2D"; }

    /**
     * Declarations for the uniforms and samplers a pack's {@code voxy.json} lists, which Voxy
     * declares ahead of the pack's Voxy code and the code itself doesn't: only those the code
     * reads and doesn't declare itself, so code that declares its own (or reads none, as Photon's)
     * is left exactly as it was. A uniform whose type isn't in {@code types} is left out; if the
     * code needs it, it then fails to build and far terrain falls back to plain colours.
     */
    static String voxyDeclarations(String patch, java.util.List<String> uniforms, java.util.Map<String, String> types,
            java.util.Map<String, String> samplers) {
        String code = COMMENTS.matcher(patch).replaceAll(" ");
        StringBuilder out = new StringBuilder();
        for (String name : uniforms) {
            String type = types.get(name);
            if (type != null && reads(code, name) && !declares(code, name)) out.append("uniform ").append(type).append(' ').append(name).append(";\n");
        }
        for (java.util.Map.Entry<String, String> sampler : samplers.entrySet()) {
            String name = sampler.getKey();
            if (reads(code, name) && !declares(code, name)) out.append("uniform ").append(sampler.getValue()).append(' ').append(name).append(";\n");
        }
        return out.toString();
    }

    /** The sampler names {@link #voxyDeclarations} declares for a patch. */
    static java.util.Set<String> declaredSamplers(String patch, java.util.Map<String, String> samplers) {
        String code = COMMENTS.matcher(patch).replaceAll(" ");
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (String name : samplers.keySet()) if (reads(code, name) && !declares(code, name)) names.add(name);
        return names;
    }

    private static boolean reads(String code, String name) {
        return Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(code).find();
    }

    private static boolean declares(String code, String name) {
        return Pattern.compile("\\buniform\\s+[^;{}]*\\b" + Pattern.quote(name) + "\\b").matcher(code).find();
    }

    /** Where {@link #PACK_MAIN} puts the faces' own depth, for a pack that leaves location 1 free. */
    private static final String FACE_DEPTH_OUTPUT = "layout(location = 1) out float earth_faceDepth;";
    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|//[^\n]*", Pattern.DOTALL);
    /** A fragment output declared at global scope: its layout qualifier's contents, and its array size. */
    private static final Pattern OUTPUT = Pattern.compile(
            "(?m)^\\s*(?:layout\\s*\\(([^)]*)\\)\\s*)?(?:(?:flat|smooth|noperspective|centroid|sample|invariant|precise|highp|mediump|lowp)\\s+)*"
            + "out\\s+\\w+\\s+\\w+\\s*(?:\\[\\s*(\\d+)\\s*\\])?\\s*;");
    private static final Pattern LOCATION = Pattern.compile("\\blocation\\s*=\\s*(\\d+)");

    /**
     * The fragment output location for far terrain's faces' own depth with a pack's Voxy code: the
     * first from 1 up that none of the pack's outputs takes. Outputs with a location take theirs
     * (and an array's the ones after); those without one are counted as taking the lowest free
     * locations, as drivers hand them out. Photon's single output at 0 leaves 1, as before;
     * Complementary's and others' second output at 1 put it further up instead of clashing there,
     * which failed to build and left far terrain in plain colours.
     */
    static int faceDepthLocation(@Nullable String patch) {
        if (patch == null) return 1;
        java.util.BitSet used = new java.util.BitSet();
        int unlocated = 0;
        Matcher output = OUTPUT.matcher(COMMENTS.matcher(patch).replaceAll(" "));
        while (output.find()) {
            int size = output.group(2) == null ? 1 : Math.max(1, Integer.parseInt(output.group(2)));
            Matcher location = output.group(1) == null ? null : LOCATION.matcher(output.group(1));
            if (location != null && location.find()) used.set(Integer.parseInt(location.group(1)), Integer.parseInt(location.group(1)) + size);
            else unlocated += size;
        }
        for (int at = 0; unlocated > 0; at++) {
            if (!used.get(at)) {
                used.set(at);
                unlocated--;
            }
        }
        return used.nextClearBit(1);
    }

    /** A far terrain fragment shader with the faces' own depth at {@code location} rather than 1. */
    private static String faceDepthAt(String source, int location) {
        return location == 1 ? source : source.replace(FACE_DEPTH_OUTPUT, "layout(location = " + location + ") out float earth_faceDepth;");
    }

    private static final Pattern TAA_OFFSET = Pattern.compile("\"taaOffset\"\\s*:\\s*\"([^\"]*)\"");

    /**
     * The body of a Voxy {@code voxy.json}'s {@code taaOffset}, a GLSL function returning this
     * frame's jitter in clip space, or null when the pack asks for none. The file is loose JSON with
     * the pack's settings pasted into it by the preprocessor, so only this one string is picked out.
     */
    @Nullable static String taaOffset(@Nullable String settings) {
        if (settings == null) return null;
        Matcher matcher = TAA_OFFSET.matcher(settings);
        if (!matcher.find()) return null;
        String body = matcher.group(1).trim();
        return body.startsWith("{") && body.endsWith("}") ? body : null;
    }

    /**
     * Defines for a far terrain program by fade ({@link FarGpu#NO_FADE}, {@link FarGpu#FADE_OUT},
     * {@link FarGpu#FADE_IN}). Where a level gives way to the next coarser one, both are drawn over
     * the coarser level's ring of columns at the edge, and a dither hands each pixel to one of them:
     * the finer level thins out across the ring as the coarser one fills in, so the step in voxel
     * size, height and texture between them blends over a column's width instead of showing as a
     * seam. Only those few columns are drawn twice, and only their programs discard fragments.
     */
    static String fade(int fade) {
        return fade == 0 ? "" : "#define EARTH_FADE " + fade + "\n";
    }

    /**
     * How long a finer level takes to fade in over the coarser one when its columns arrive, in
     * hundredths of a second, when the camera is slow; faster, {@link FarFade} draws it out.
     */
    static final int FADE_TICKS = 60;

    /**
     * The define for a program that draws far terrain only where the game drew none of its own
     * blocks, from a copy of the game's depth before any far terrain ({@link FarBlockDepth}). While
     * the ground near the player settles, far columns inside the blocks' reach are drawn with it:
     * coarse voxels standing in under the player for finer columns still on their way, and voxels
     * not cut away yet where cubes have come since their mesh, otherwise covered the blocks there.
     */
    static final String GROUND = "#define EARTH_GROUND\n";

    /** Blocks of height over which the haze thins to about a third (1/e): roughly how deep the hazy lower air is. */
    static final float HAZE_HEIGHT = 1000.0F;

    /**
     * Defined unless {@code -Dearthplatform.far.blockTextures=false}: far textures keep true 1-block
     * world-space tiling at every level (hardware trilinear + anisotropic mipmaps in {@link FarTextureArray}
     * eliminate shimmer and giant stretched sprites).
     */
    static final boolean BLOCK_TEXTURES_ON = !"false".equals(System.getProperty("earthplatform.far.blockTextures"));
    private static final String BLOCK_TEXTURES = BLOCK_TEXTURES_ON ? "#ifndef EARTH_BLOCK_TEXTURES\n#define EARTH_BLOCK_TEXTURES\n#endif\n" : "";

    /** Defined when {@link FarTextureArray} has sprites uploaded on unit 0 (replacing {@code earth_Atlas}). */
    static final String TEX_ARRAY = "#define EARTH_TEX_ARRAY\n";

    /**
     * Defined with {@code far.curvature}: far terrain drops away with the Earth's curve (see {@link EarthView}).
     * Only without a pack, whose shaders are built with neither this nor {@link #ATMOSPHERE}.
     */
    private static final String CURVATURE = EarthView.ENABLED
            ? String.format(java.util.Locale.ROOT, "#define EARTH_CURVATURE\nconst float earth_Flat = %.1f;\n", EarthView.FLAT) : "";

    /** Defined with {@code far.atmosphere}: haze and fading textures seen from high up (see {@link FarAtmosphere}). */
    private static final String ATMOSPHERE = FarAtmosphere.ENABLED ? "#define EARTH_ATMOSPHERE\n" : "";

    /**
     * Defined for far terrain drawn in its own finer depth without a pack (see {@link FarPlainDepth}):
     * it tests itself against the game's blocks by hand, as the game's depth is not there to.
     */
    static final String PRECISE_DEPTH = "#define EARTH_PRECISE_DEPTH\n";

    static final String VERTEX = vertex(CURVATURE + (gradient() ? "#define EARTH_GRADIENT\n" : ""));

    /** The vertex shader under a pack: never curved (see {@link EarthView}). */
    private static final String PACK_VERTEX = vertex("");

    private static String vertex(String curvature) {
        return String.format(java.util.Locale.ROOT,
            "const float earth_HazeHeight = %.1f;\n", HAZE_HEIGHT) + BLOCK_TEXTURES + curvature + """
            // Where far terrain ends, in blocks: a uniform, since the far distance changes while playing.
            uniform float earth_Edge;
            #ifdef EARTH_CURVATURE
            uniform float earth_Curvature;
            #endif
            uniform usamplerBuffer earth_Quads;
            uniform isamplerBuffer earth_Columns;
            #ifdef EARTH_GRADIENT
            // Where each column slot's grid of top colours starts among its faces, or 0 (see FarGpu#colours).
            uniform isamplerBuffer earth_Grids;
            #endif
            uniform mat4 earth_ModelView;
            uniform mat4 earth_Projection;
            uniform ivec3 earth_CameraBlock;
            uniform vec3 earth_CameraFraction;
            uniform int earth_FogShape;

            out vec2 earth_tile;
            out float earth_distance;
            out float earth_edge;
            flat out uint earth_face;
            flat out uint earth_light;
            flat out uint earth_look;
            flat out uint earth_normal;
            out vec3 earth_position;
            flat out vec3 earth_anchor;
            flat out float earth_reach;
            flat out float earth_tileScale;
            out float earth_worldY;
            out float earth_ao;
            out vec3 earth_worldMod;
            out float earth_fromTop;
            #ifdef EARTH_PATCH_MASK
            uniform ivec4 earth_PatchInfo;
            out vec3 earth_patchPos;
            #endif
            #ifdef EARTH_FADE
            uniform uint earth_Now;
            // Each level's fade length in hundredths of a second, by the coarser level's number (see FarFade).
            uniform float earth_FadeTicks[10];
            out vec2 earth_band;
            flat out float earth_arrived;
            flat out float earth_merging;
            #endif
            out vec3 earth_vcolour;
            out vec3 earth_vnormal;
            flat out float earth_smooth;
            out vec3 earth_where;
            out vec2 earth_cellAt;
            flat out int earth_grid;

            // How far a face reaches past its edges, per block of distance: just under half a pixel (see FarGpu#grow).
            uniform float earth_Grow;
            // How far a side face reaches up past its top, per block of distance (see FarGpu#growUp).
            uniform float earth_GrowUp;

            // Corners (along the face's width, along its height) per direction, counter-clockwise from outside.
            const ivec2 CORNERS[24] = ivec2[](
                ivec2(0, 0), ivec2(1, 0), ivec2(1, 1), ivec2(0, 1),
                ivec2(0, 0), ivec2(0, 1), ivec2(1, 1), ivec2(1, 0),
                ivec2(0, 0), ivec2(0, 1), ivec2(1, 1), ivec2(1, 0),
                ivec2(0, 0), ivec2(1, 0), ivec2(1, 1), ivec2(0, 1),
                ivec2(0, 0), ivec2(1, 0), ivec2(1, 1), ivec2(0, 1),
                ivec2(0, 0), ivec2(0, 1), ivec2(1, 1), ivec2(1, 0));
            const int TRIANGLES[6] = int[](0, 1, 2, 0, 2, 3);

            // A point on a face, given as fractions along its width and its height.
            vec3 earth_local(uint face, vec2 ab, float x, float y, float z, float width, uint extent, float v) {
                if (face < 2u) return vec3((x + ab.x * width) * v, y, (z + ab.y * float(extent + 1u)) * v);
                if (face < 4u) return vec3((x + ab.x * width) * v, y + ab.y * float(extent) / 16.0, z * v);
                return vec3(x * v, y + ab.y * float(extent) / 16.0, (z + ab.x * width) * v);
            }

            // Where smooth ground's grid point g lies across its column, in voxels: the edges, then the middle of each voxel column.
            float earth_place(float g) {
                return clamp(g - 0.5, 0.0, 16.0);
            }

            vec3 earth_decodeNormal(uint code) {
                vec2 xz = (vec2(float(code & 63u), float(code >> 6)) - 32.0) / 31.0;
                return vec3(xz.x, sqrt(max(0.0, 1.0 - dot(xz, xz))), xz.y);
            }

            vec3 earth_rgb(uint colour) {
                return vec3(float((colour >> 16) & 255u), float((colour >> 8) & 255u), float(colour & 255u)) / 255.0;
            }

            float earth_vHash2(uvec2 p) {
                uint h = p.x * 374761393u + p.y * 668265263u;
                h = (h ^ (h >> 13)) * 1274126177u;
                return float((h ^ (h >> 16)) & 0xFFFFu) * (1.0 / 65535.0);
            }

            float earth_vNoise(vec2 p, uint mask) {
                ivec2 i = ivec2(floor(p));
                vec2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                uint x0 = uint(i.x) & mask, x1 = uint(i.x + 1) & mask;
                uint y0 = uint(i.y) & mask, y1 = uint(i.y + 1) & mask;
                float a = earth_vHash2(uvec2(x0, y0));
                float b = earth_vHash2(uvec2(x1, y0));
                float c = earth_vHash2(uvec2(x0, y1));
                float d = earth_vHash2(uvec2(x1, y1));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            vec3 earth_vMacroMod(vec3 worldMod, float dist, uint extraFlags) {
                if ((extraFlags & 16u) != 0u) return vec3(1.0);
                float weight = smoothstep(140.0, 420.0, dist);
                if (weight <= 0.0) return vec3(1.0);
                float n1 = earth_vNoise(worldMod.xz * 0.125, 511u);
                float n2 = earth_vNoise(worldMod.xz * 0.015625, 63u);
                float m = (n1 * 0.45 + n2 * 0.55) * 2.0 - 1.0;
                float amp = (extraFlags & 8u) != 0u ? 0.035 : 0.085;
                float luma = 1.0 + m * amp * weight;
                vec3 chroma = vec3(1.0 + 0.024 * m * weight, 1.0 + 0.008 * m * weight, 1.0 - 0.024 * m * weight);
                return chroma * luma;
            }

            void main() {
            #ifdef EARTH_INDEXED
                // Drawn by index: four corners a face, 0 1 2 0 2 3 picked by the indices.
                int quadIndex = gl_VertexID >> 2;
                int corner = gl_VertexID & 3;
            #else
                int quadIndex = gl_VertexID / 6;
                int corner = TRIANGLES[gl_VertexID - quadIndex * 6];
            #endif
                uvec4 q = texelFetch(earth_Quads, quadIndex);
                uint face = (q.x >> 10) & 7u;
                bool isSmooth = face >= 6u;
                float width = float(((q.x >> 13) & 15u) + 1u);
                int slotIdx = isSmooth
                        ? int((q.x >> 25) | ((q.z >> 20) << 7))
                        : int((q.x >> 25) | (((q.z >> 20) & 0x3FFu) << 7));
                ivec4 column = texelFetch(earth_Columns, slotIdx);
                // The slot's fourth int holds the level, and above it when the column last began to fade (see FarGpu#stamp).
                int level = column.w & 15;
                float v = float(1 << level);
                float x = float(q.x & 31u), z = float((q.x >> 5) & 31u), y = float(int(q.y)) / 16.0;
                uint extent = q.z & 0xFFFFFu;
                vec3 origin = vec3(column.xyz - earth_CameraBlock) - earth_CameraFraction;
                vec3 local;
                earth_smooth = 0.0;
                earth_vcolour = vec3(1.0);
                earth_vnormal = vec3(0.0, 1.0, 0.0);
                earth_cellAt = vec2(0.0);
                earth_grid = 0;
                earth_fromTop = 0.0;
                if (isSmooth) {
                    // Smooth ground: each corner is a grid point of the column, whose height, colour and slope follow the faces.
                    uint side = q.w >> 20;
                    uint shown = face == 6u ? 1u : 2u + side;
                    // The top uses the wall-side field for its diagonal. Rotate the four
                    // corners together so indexed and unindexed draws keep the same winding.
                    int smoothCorner = face == 6u ? (corner + int(side)) & 3 : corner;
                    vec2 ab = vec2(CORNERS[int(shown) * 4 + smoothCorner]);
                    float gx = x, gz = z;
                    if (face == 6u) { gx += ab.x * width; gz += ab.y * float(extent + 1u); }
                    else if (side < 2u) gx += ab.x * width;
                    else gz += ab.x * width;
                    uvec4 point = texelFetch(earth_Quads, int(q.y) + int(gz) * 18 + int(gx));
                    float height = float(int(point.x)) / 256.0;
                    if (face == 7u && ab.y < 0.5) height -= float(extent) / 16.0;
                    local = vec3(earth_place(gx) * v, height, earth_place(gz) * v);
                    earth_cellAt = vec2(earth_place(gx), earth_place(gz));
                    earth_grid = int(q.y);
                    earth_smooth = 1.0;
                    earth_vcolour = earth_rgb(point.y);
                    earth_vnormal = face == 6u ? earth_decodeNormal(point.z)
                            : vec3(side == 2u ? -1.0 : side == 3u ? 1.0 : 0.0, 0.0, side == 0u ? -1.0 : side == 1u ? 1.0 : 0.0);
                    face = shown;
                    earth_ao = 1.0;
                } else {
                    vec2 ab = vec2(CORNERS[int(face) * 4 + corner]);
                    local = earth_local(face, ab, x, y, z, width, extent, v);
                    if (face >= 2u) earth_fromTop = (1.0 - ab.y) * float(extent) / 16.0;
                    uint aoDarkBits = ((q.w >> 14) & 0x3Fu) | (((q.z >> 30) & 3u) << 6);
                    uint cornerDark = (aoDarkBits >> uint(corner * 2)) & 3u;
                    earth_ao = 1.0 - 0.10 * float(cornerDark);
            #ifdef EARTH_GRADIENT
                    // Coarse voxels: where the corner lies among the column's voxel columns, for blending their colours.
                    if (level >= 3) {
                        earth_grid = texelFetch(earth_Grids, slotIdx).x;
                        earth_cellAt = local.xz / v;
                    }
            #endif
                    // Faces merged to different lengths meet mid-edge, where rounding leaves pinholes
                    // that show the sky through the ground; each face reaches about half a pixel
                    // past its edges, which closes them. A side reaches up only some 1/70 of a
                    // pixel (earth_GrowUp): the ground there grows out over the seam, which shows nothing
                    // on screen seen level with it, so the wall has to cover what vertex snapping opens;
                    // more than that stood above flat ground where levels meet as a thin darker line.
                    vec2 grow = (ab * 2.0 - 1.0) * (earth_Grow * length(origin + local));
                    if (face >= 2u && grow.y > 0.0) grow.y = earth_GrowUp * length(origin + local);
                    if (face < 2u) local.xz += grow;
                    else if (face < 4u) local.xy += grow;
                    else local.zy += grow;
                }
                earth_worldMod = vec3(ivec3(uvec3(column.xyz) & uvec3(4095u))) + local;
            #ifdef EARTH_PATCH_MASK
                if (earth_PatchInfo.z > 0) {
                    int pDx = column.x - earth_PatchInfo.x * 16;
                    int pDz = column.z - earth_PatchInfo.y * 16;
                    earth_patchPos = vec3(float(pDx) + local.x, float(column.y) + local.y, float(pDz) + local.z);
                } else {
                    earth_patchPos = vec3(0.0);
                }
            #endif
                vec3 position = origin + local;
                earth_worldY = position.y;
            #ifdef EARTH_CURVATURE
                // Past the flat ground round the camera, the drop grows with the square of the distance (see EarthView).
                float curveRadius = max(0.0, length(position.xz) - earth_Flat);
                position.y -= earth_Curvature * curveRadius * curveRadius;
            #endif
                earth_position = position;
                earth_where = local;
                earth_anchor = earth_smooth > 0.5 ? position : origin + earth_local(face, vec2(0.5), x, y, z, width, extent, v);
                earth_reach = 16.0 * v;
            #ifdef EARTH_FADE
                // Where this point is among the coarser level's columns, from the middle of the one under the
                // camera, in column widths: that level's middle, which the finer level draws, ends at ±(hole + 1/2).
                int shift = level + (EARTH_FADE == 1 ? 5 : 4);
                ivec2 inColumn = earth_CameraBlock.xz - ((earth_CameraBlock.xz >> shift) << shift);
                earth_band = (position.xz + vec2(inColumn) + earth_CameraFraction.xz) / float(1 << shift) - 0.5;
                // How far a finer level that has just arrived is through taking over from the coarser one.
                // Where the camera has moved off, a merge runs it the other way, the coarser level taking back over.
                uint stamp = (uint(column.w) >> 4) & 0x7FFFFFFu;
                float since = clamp(float((earth_Now - stamp) & 0x7FFFFFFu) / earth_FadeTicks[shift - 4], 0.0, 1.0);
                earth_merging = stamp != 0u && (uint(column.w) & 0x80000000u) != 0u ? 1.0 : 0.0;
                earth_arrived = stamp == 0u ? 1.0 : earth_merging > 0.5 ? 1.0 - since : since;
            #endif
                gl_Position = earth_Projection * earth_ModelView * vec4(position, 1.0);
            #ifdef EARTH_JITTER
                // The pack's TAA moves every frame's geometry by a sub-pixel jitter; far terrain moves with it.
                gl_Position.xy += earth_taaOffset() * gl_Position.w;
            #endif
                earth_distance = earth_FogShape == 0 ? length(position) : max(length(position.xz), abs(position.y));
                // Haze thins with height, so a line of sight rising to a far summit crosses less of it
                // than one over the lowlands: distant ranges stand clear of the haze that hides the plains.
                float rise = earth_worldY / earth_HazeHeight;
                if (rise > 0.01) earth_distance *= (1.0 - exp(-rise)) / rise;
                // Whatever rises clear still fades out before the coarsest level's square ends.
                earth_edge = smoothstep(0.8 * earth_Edge, earth_Edge, length(position.xz));

                // Textures repeat once per block, laid on each face as the block renderer lays them.
                if (face < 2u) earth_tile = local.xz;
                else if (face == 2u) earth_tile = vec2(-local.x, -local.y);
                else if (face == 3u) earth_tile = vec2(local.x, -local.y);
                else if (face == 4u) earth_tile = vec2(local.z, -local.y);
                else earth_tile = vec2(-local.z, -local.y);
            #ifndef EARTH_BLOCK_TEXTURES
                // Further out a texture spans more blocks, two to a voxel side, so each voxel reads as a
                // block of its own at any distance instead of a blur of tiny repeats.
                earth_tileScale = max(1.0, v * 0.5);
                earth_tile /= earth_tileScale;
            #else
                earth_tileScale = 1.0;
            #endif

                uint look = isSmooth ? (q.w & 0xFFFFFu) : (q.w & 0x3FFFu);
                earth_normal = isSmooth ? 0u : q.w >> 20;
                earth_face = face;
                earth_light = (q.x >> 17) & 255u;
                earth_look = look;
            }
            """;
    }

    /** Smooth ground's blended colour and slope, declared once whichever part needs them first. */
    private static final String SMOOTH_IN = """
            #ifndef EARTH_SMOOTH_IN
            #define EARTH_SMOOTH_IN
            """ + BLOCK_TEXTURES + """
            in vec3 earth_vcolour;
            in vec3 earth_vnormal;
            flat in float earth_smooth;
            in vec3 earth_where;
            in vec2 earth_cellAt;
            flat in int earth_grid;
            #endif
            """;

    /**
     * Whether a coarse voxel seen close repeats its texture more often instead of showing giant pixels (see
     * {@code earth_here}); {@code -Dearthplatform.far.closeTextures=false} for comparing.
     */
    static final boolean CLOSE_TEXTURES = !"false".equals(System.getProperty("earthplatform.far.closeTextures"));

    /** Shared by both fragment shaders: the face's texel (or average colour), before tint. */
    private static final String SAMPLE = SMOOTH_IN + """
            #ifndef EARTH_TILE_IN
            #define EARTH_TILE_IN
            in vec2 earth_tile;
            #endif
            #ifndef EARTH_FACE_IN
            #define EARTH_FACE_IN
            flat in uint earth_face;
            #endif
            #ifndef EARTH_POSITION_IN
            #define EARTH_POSITION_IN
            in vec3 earth_position;
            #endif
            #ifndef EARTH_REACH_IN
            #define EARTH_REACH_IN
            flat in float earth_reach;
            #endif
            in float earth_distance;
            flat in uint earth_light;
            flat in uint earth_look;
            flat in float earth_tileScale;
            in float earth_ao;
            in vec3 earth_worldMod;
            in float earth_fromTop;

            #ifdef EARTH_TEX_ARRAY
            uniform sampler2DArray earth_Textures;
            #else
            uniform sampler2D earth_Atlas;
            #endif
            uniform usamplerBuffer earth_Quads;
            uniform usamplerBuffer earth_Looks;
            #ifdef EARTH_ATMOSPHERE
            // How high above the ground the camera is, from nothing to all (see FarAtmosphere#blend).
            uniform float earth_Atmosphere;
            #endif

            #ifdef EARTH_GROUND
            // The game's depth as its own blocks left it, before any far terrain (see FarBlockDepth).
            uniform sampler2D earth_Blocks;

            // Drops the fragment where the game drew one of its own blocks: far terrain inside their
            // reach only fills in for blocks still loading, never covers the ones already there.
            void earth_ground() {
                if (texelFetch(earth_Blocks, ivec2(gl_FragCoord.xy), 0).r < 1.0) discard;
            }
            #endif

            // The face's look (see FarLooks, 3 texels per look), read by each pixel shaded rather than by each
            // corner: the shading pass after the depth pre-pass shades only kept pixels.
            vec4 earth_sprite;
            vec3 earth_average;
            vec3 earth_tint;
            uint earth_blockId;
            uint earth_flags;
            uint earth_baseLayer;
            uint earth_overlayLayer;
            vec3 earth_overlayTint;
            vec4 earth_overlayAvg;
            uint earth_extra;

            vec3 earth_lookRgb(uint colour) {
                return vec3(float((colour >> 16) & 255u), float((colour >> 8) & 255u), float(colour & 255u)) / 255.0;
            }

            #if defined(EARTH_RELIEF) || defined(EARTH_CROWNS)
            float earth_hash2(uvec2 p) {
                uint h = p.x * 374761393u + p.y * 668265263u;
                h = (h ^ (h >> 13)) * 1274126177u;
                return float((h ^ (h >> 16)) & 0xFFFFu) * (1.0 / 65535.0);
            }
            #endif

            #ifdef EARTH_RELIEF
            float earth_vnoise(vec2 p, uint mask) {
                ivec2 i = ivec2(floor(p));
                vec2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                uint x0 = uint(i.x) & mask, x1 = uint(i.x + 1) & mask;
                uint y0 = uint(i.y) & mask, y1 = uint(i.y + 1) & mask;
                float a = earth_hash2(uvec2(x0, y0));
                float b = earth_hash2(uvec2(x1, y0));
                float c = earth_hash2(uvec2(x0, y1));
                float d = earth_hash2(uvec2(x1, y1));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            // 2-octave periodic world-space micro/macro terrain detail (8 m + 64 m) that emerges softly as textures mip out.
            vec3 earth_macroDetail(uint extraFlags) {
                if ((extraFlags & 16u) != 0u) return vec3(1.0);
                float dist = length(earth_position);
                float weight = smoothstep(140.0, 420.0, dist);
                if (weight <= 0.0) return vec3(1.0);
                float n1 = earth_vnoise(earth_worldMod.xz * 0.125, 511u);
                float n2 = earth_vnoise(earth_worldMod.xz * 0.015625, 63u);
                float m = (n1 * 0.45 + n2 * 0.55) * 2.0 - 1.0;
                float amp = (extraFlags & 8u) != 0u ? 0.035 : 0.085;
                float luma = 1.0 + m * amp * weight;
                vec3 chroma = vec3(1.0 + 0.024 * m * weight, 1.0 + 0.008 * m * weight, 1.0 - 0.024 * m * weight);
                return chroma * luma;
            }

            // Subtle sedimentary geological cliff strata on vertical rock faces at mid-to-far distance.
            vec3 earth_cliffStrata(uint extraFlags) {
                if (earth_face < 2u || (extraFlags & 4u) == 0u) return vec3(1.0);
                float weight = smoothstep(24.0, 140.0, length(earth_position));
                if (weight <= 0.0) return vec3(1.0);
                float warp = earth_vnoise(earth_worldMod.xz * 0.015625, 63u) * 7.0;
                float y = earth_worldMod.y + warp;
                float s = sin(y * 0.42) * 0.5 + sin(y * 1.08) * 0.3 + sin(y * 0.15) * 0.2;
                vec3 band = mix(vec3(0.92, 0.93, 0.97), vec3(1.08, 1.04, 0.98), s * 0.5 + 0.5);
                return mix(vec3(1.0), band, weight * 0.85);
            }
            #else
            vec3 earth_macroDetail(uint extraFlags) { return vec3(1.0); }
            vec3 earth_cliffStrata(uint extraFlags) { return vec3(1.0); }
            #endif

            // Reads the face's look; done first by every main that shades.
            void earth_readLook() {
                int base = int(earth_look) * 3;
                uvec4 a = texelFetch(earth_Looks, base);
                uvec4 b = texelFetch(earth_Looks, base + 1);
                uvec4 c = texelFetch(earth_Looks, base + 2);
                earth_sprite = uintBitsToFloat(a);
                earth_average = earth_lookRgb(b.x);
                // Smooth ground's colours come tinted.
                earth_tint = earth_smooth > 0.5 ? vec3(1.0) : earth_lookRgb(b.y);
                earth_blockId = b.z;
                earth_flags = b.w;
                earth_baseLayer = c.x & 0xFFFFu;
                earth_overlayLayer = c.x >> 16;
                earth_overlayTint = earth_lookRgb(c.y);
                earth_overlayAvg = vec4(earth_lookRgb(c.z), float((c.z >> 24) & 255u) / 255.0);
                earth_extra = c.w;
            }

            // The texture this pixel shows: the face's own, or on textured smooth ground the block of
            // the voxel column under the pixel, laid from above on gentle slopes and from the side on steep ones.
            bool earth_looked = false;
            vec4 earth_hereSprite;
            vec2 earth_hereTile;
            vec2 earth_hereDx;
            vec2 earth_hereDy;
            vec3 earth_hereAverage;
            uint earth_hereBaseLayer;
            uint earth_hereOverlayLayer;
            vec3 earth_hereOverlayTint;
            vec4 earth_hereOverlayAvg;
            uint earth_hereExtra;

            // The most pixels one repeat of a coarse voxel's texture may span before it repeats more often.
            const float earth_RepeatPixels = """ + (CLOSE_TEXTURES ? "40.0" : "1.0e9") + """
            ;

            void earth_here() {
                if (earth_looked) return;
                earth_looked = true;
                earth_hereSprite = earth_sprite;
                earth_hereTile = earth_tile;
                earth_hereAverage = earth_average;
                earth_hereBaseLayer = earth_baseLayer;
                earth_hereOverlayLayer = earth_overlayLayer;
                earth_hereOverlayTint = earth_overlayTint;
                earth_hereOverlayAvg = earth_overlayAvg;
                earth_hereExtra = earth_extra;
                earth_hereDx = dFdx(earth_tile);
                earth_hereDy = dFdy(earth_tile);
                if (earth_smooth < 0.5 && earth_tileScale > 1.0) {
                    // Legacy fallback when -Dearthplatform.far.blockTextures=false.
                    float pixels = 1.0 / max(max(length(earth_hereDx), length(earth_hereDy)), 1e-6);
                    float finer = min(exp2(ceil(log2(max(pixels / earth_RepeatPixels, 1.0)))), earth_tileScale);
                    earth_hereTile *= finer;
                    earth_hereDx *= finer;
                    earth_hereDy *= finer;
                }
                if (earth_smooth < 0.5 || (earth_flags & 1u) == 0u) return;
                ivec2 cell = clamp(ivec2(floor(earth_cellAt)), ivec2(0), ivec2(15));
                uint id = texelFetch(earth_Quads, earth_grid + (cell.y + 1) * 18 + cell.x + 1).w;
                if (id != 0u) {
                    int base = int(id - 1u) * 3;
                    earth_hereSprite = uintBitsToFloat(texelFetch(earth_Looks, base));
                    uint average = texelFetch(earth_Looks, base + 1).x;
                    earth_hereAverage = earth_lookRgb(average);
                    uvec4 c = texelFetch(earth_Looks, base + 2);
                    earth_hereBaseLayer = c.x & 0xFFFFu;
                    earth_hereOverlayLayer = c.x >> 16;
                    earth_hereOverlayTint = earth_lookRgb(c.y);
                    earth_hereOverlayAvg = vec4(earth_lookRgb(c.z), float((c.z >> 24) & 255u) / 255.0);
                    earth_hereExtra = c.w;
                }
                vec3 n = earth_vnormal;
                vec3 w = earth_where;
                if (n.y * n.y > 0.5 * dot(n, n)) earth_hereTile = w.xz;
                else if (abs(n.z) >= abs(n.x)) earth_hereTile = vec2(n.z > 0.0 ? w.x : -w.x, -w.y);
                else earth_hereTile = vec2(n.x > 0.0 ? -w.z : w.z, -w.y);
                earth_hereDx = dFdx(earth_hereTile);
                earth_hereDy = dFdy(earth_hereTile);
            }

            vec2 earth_atlasUv() {
                earth_here();
                return earth_hereSprite.xy + fract(earth_hereTile) * (earth_hereSprite.zw - earth_hereSprite.xy);
            }

            #ifdef EARTH_GRADIENT
            // A voxel column's top colour as its mesh keeps it: five bits each of red, green and blue, and whether it is leaves.
            uint earth_topColour(ivec2 cell) {
                int at = cell.y * 18 + cell.x;
                return (texelFetch(earth_Quads, earth_grid + (at >> 3))[(at >> 1) & 3] >> (uint(at & 1) * 16u)) & 0xFFFFu;
            }

            vec3 earth_topRgb(uint colour) {
                return vec3(float((colour >> 10) & 31u), float((colour >> 5) & 31u), float(colour & 31u)) / 31.0;
            }

            // What a coarse voxel's colour gains or loses towards the voxels around it: each top's colour holds at its
            // middle and runs evenly into its neighbours' across the edges, as a far texture's colours would. Leaves
            // and ground do not run into each other, so trees keep their outline.
            vec3 earth_gradient() {
                if (earth_grid == 0 || earth_smooth > 0.5) return vec3(0.0);
                vec2 inward = earth_face == 2u ? vec2(0.0, 1.0) : earth_face == 3u ? vec2(0.0, -1.0)
                        : earth_face == 4u ? vec2(1.0, 0.0) : earth_face == 5u ? vec2(-1.0, 0.0) : vec2(0.0);
                uint own = earth_topColour(clamp(ivec2(floor(earth_cellAt + inward * 0.5)), ivec2(0), ivec2(15)) + 1);
                uint kind = own >> 15;
                if (kind != (((earth_flags >> 4) & 15u) == 1u ? 1u : 0u)) return vec3(0.0);
                vec2 at = clamp(earth_cellAt + 0.5, vec2(0.0), vec2(17.0));
                ivec2 first = min(ivec2(floor(at)), ivec2(16));
                vec2 part = at - vec2(first);
                vec3 mine = earth_topRgb(own);
                uint a = earth_topColour(first), b = earth_topColour(first + ivec2(1, 0));
                uint c = earth_topColour(first + ivec2(0, 1)), d = earth_topColour(first + ivec2(1, 1));
                vec3 ca = a >> 15 == kind ? earth_topRgb(a) : mine, cb = b >> 15 == kind ? earth_topRgb(b) : mine;
                vec3 cc = c >> 15 == kind ? earth_topRgb(c) : mine, cd = d >> 15 == kind ? earth_topRgb(d) : mine;
                // The texture is tinted after this, so the change is given as the tint will scale it.
                return (mix(mix(ca, cb, part.x), mix(cc, cd, part.x), part.y) - mine) / max(earth_tint, vec3(1.0 / 255.0));
            }
            #define earth_blended(colour) max((colour) + earth_gradient(), vec3(0.0))
            #else
            #define earth_blended(colour) (colour)
            #endif

            #ifdef EARTH_CROWNS
            // Leaves on a voxel too wide to hold single trees, seen close enough to tell blocks apart, would be one
            // even sheet. Shade them in continuous world space (earth_worldMod) on an 8-block periodic cell grid
            // (512 cells per 4096-block wrap) with a deterministic integer hash and mean-1.0 balance so crowns never
            // jump across column seams or LOD transitions and never introduce an L2->L3 darkening cliff.
            float earth_crowns() {
                uint material = (earth_flags >> 4) & 15u;
                float voxel = earth_reach * 0.0625;
                // Water, lava and lights keep their look; only coarse voxels (>= 8 blocks) synthesize individual crowns.
                if (voxel < 8.0 || earth_smooth > 0.5 || material == 12u || material == 6u || material == 15u) return 1.0;
                vec2 at = earth_face < 2u ? earth_worldMod.xz
                        : earth_face < 4u ? earth_worldMod.xy : earth_worldMod.zy;
                // Seen at a low angle a block is wide but not deep: the two together say whether crowns still show.
                float pixels = 1.0 / max(sqrt(length(dFdx(at)) * length(dFdy(at))), 1e-6);
                if (material != 1u) {
                    // Subtle block-to-block variation on coarse non-foliage ground when seen closely.
                    float blocks = smoothstep(1.5, 3.0, pixels);
                    if (blocks <= 0.0) return 1.0;
                    ivec2 b = ivec2(floor(at));
                    float roll = earth_hash2(uvec2(uint(b.x) & 4095u, uint(b.y) & 4095u));
                    return mix(1.0, 0.94 + 0.12 * roll, blocks);
                }
                // Too small to tell blocks apart, keep unity gain matching finer levels with zero L2->L3 cliff.
                float shown = smoothstep(0.7, 1.8, pixels);
                if (shown <= 0.0) return 1.0;
                vec2 block = floor(at) + 0.5;
                ivec2 cell = ivec2(floor(block * 0.125));
                float shade = 0.78;
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    ivec2 c = cell + ivec2(i, j);
                    uvec2 w = uvec2(uint(c.x) & 511u, uint(c.y) & 511u);
                    float rx = earth_hash2(w);
                    float ry = earth_hash2(w ^ uvec2(0x1F3u, 0x2A7u));
                    float rz = earth_hash2(w ^ uvec2(0x3C5u, 0x159u));
                    vec2 centre = (vec2(c) + 0.18 + 0.64 * vec2(rx, ry)) * 8.0;
                    float radius = 2.8 + 2.2 * rz;
                    vec2 d = abs(block - centre);
                    // Crowns are squares with their corners cut, as a tree's leaves are.
                    float reach = max(max(d.x, d.y), (d.x + d.y) * 0.7);
                    if (reach <= radius - 1.0) shade = max(shade, 1.13 + 0.18 * (rz - 0.5));
                    else if (reach <= radius) shade = max(shade, 0.97);
                }
                return mix(1.0, shade, shown);
            }
            #endif

            vec3 earth_applyOverlayAverage(vec3 baseCol, vec4 ovAvg, vec3 ovTint) {
                if (ovAvg.a <= 0.005) return baseCol;
                vec3 ovCol = (ovAvg.rgb * ovTint) / max(earth_tint, vec3(1.0 / 255.0));
                return mix(baseCol, ovCol, ovAvg.a);
            }

            vec4 earth_sample() {
                if (earth_smooth > 0.5 && (earth_flags & 1u) == 0u) {
                    return vec4(earth_vcolour * earth_macroDetail(earth_extra), 1.0);
                }
                if ((earth_flags & 1u) == 0u) {
                    vec3 col = earth_applyOverlayAverage(earth_average, earth_overlayAvg, earth_overlayTint);
                    col *= earth_cliffStrata(earth_extra) * earth_macroDetail(earth_extra);
                    return vec4(earth_blended(col), 1.0);
                }
                earth_here();
                vec4 texel;
            #ifdef EARTH_TEX_ARRAY
                if (earth_hereBaseLayer > 0u) {
                    vec2 tileUv = earth_hereTile;
                    bool grassCliff = earth_smooth < 0.5 && earth_face >= 2u && (earth_hereExtra & 2u) != 0u && earth_reach > 24.0;
                    bool onGrassRim = !grassCliff || earth_fromTop < 1.0;
                    if (grassCliff) {
                        tileUv.y = onGrassRim ? clamp(earth_fromTop, 0.001, 0.999) : (0.52 + 0.46 * fract(tileUv.y));
                    }
                    vec2 gradY = grassCliff && !onGrassRim ? earth_hereDy * 0.46 : earth_hereDy;
                    texel = textureGrad(earth_Textures, vec3(tileUv, float(earth_hereBaseLayer)), earth_hereDx, gradY);
                    if ((earth_hereExtra & 32u) != 0u) {
                        // Cutout holes (leaves) fill with shaded inner-canopy colour rather than black.
                        texel.rgb = mix(earth_hereAverage * 0.58, texel.rgb, texel.a);
                    }
                    if (earth_hereOverlayLayer > 0u && onGrassRim) {
                        vec4 ov = textureGrad(earth_Textures, vec3(tileUv, float(earth_hereOverlayLayer)), earth_hereDx, earth_hereDy);
                        vec3 ovCol = (ov.rgb * earth_hereOverlayTint) / max(earth_tint, vec3(1.0 / 255.0));
                        texel.rgb = mix(texel.rgb, ovCol, ov.a);
                    }
                } else {
                    texel = vec4(earth_applyOverlayAverage(earth_hereAverage, earth_hereOverlayAvg, earth_hereOverlayTint), 1.0);
                }
            #ifdef EARTH_ATMOSPHERE
                float atmoFade = earth_Atmosphere * smoothstep(1024.0, 6144.0, earth_distance);
                texel.rgb = mix(texel.rgb, earth_applyOverlayAverage(earth_hereAverage, earth_hereOverlayAvg, earth_hereOverlayTint), atmoFade);
            #endif
            #else
            #if defined(EARTH_BLOCK_TEXTURES) || defined(EARTH_ATMOSPHERE) || defined(EARTH_RELIEF)
                float detail = 1.0;
            #if defined(EARTH_RELIEF) && !defined(EARTH_BLOCK_TEXTURES)
                detail = 1.0 - smoothstep(0.35, 1.0, max(length(earth_hereDx), length(earth_hereDy)));
            #endif
            #ifdef EARTH_BLOCK_TEXTURES
                float footprint = max(length(earth_hereDx), length(earth_hereDy));
                detail = 1.0 - smoothstep(0.125, 0.5, footprint);
            #endif
            #ifdef EARTH_ATMOSPHERE
                detail *= 1.0 - earth_Atmosphere * smoothstep(512.0, 4096.0, earth_distance);
            #endif
                if (detail <= 0.0) {
                    vec3 fallbackCol = earth_applyOverlayAverage(earth_hereAverage, earth_hereOverlayAvg, earth_hereOverlayTint)
                            * earth_cliffStrata(earth_hereExtra) * earth_macroDetail(earth_hereExtra);
                    return vec4(earth_smooth > 0.5 ? earth_vcolour * earth_macroDetail(earth_hereExtra) : earth_blended(fallbackCol), 1.0);
                }
            #endif
                vec2 size = earth_hereSprite.zw - earth_hereSprite.xy;
                texel = textureGrad(earth_Atlas, earth_atlasUv(), earth_hereDx * size, earth_hereDy * size);
            #if defined(EARTH_BLOCK_TEXTURES) || defined(EARTH_ATMOSPHERE) || defined(EARTH_RELIEF)
                texel.rgb = mix(earth_hereAverage, texel.rgb, detail);
            #endif
                texel.rgb = mix(earth_hereAverage * 0.6, texel.rgb, texel.a);
                texel.rgb = earth_applyOverlayAverage(texel.rgb, earth_hereOverlayAvg, earth_hereOverlayTint);
            #endif
            #ifdef EARTH_CROWNS
                // Coarse canopy voxels synthesize world-space tree crowns on top of the mipmapped leaf texture.
                texel.rgb *= earth_crowns();
            #endif
                texel.rgb *= earth_cliffStrata(earth_hereExtra) * earth_macroDetail(earth_hereExtra);
                // Smooth ground's colour blends from voxel column to voxel column; the texture keeps its pattern on top.
                if (earth_smooth > 0.5) return vec4(earth_vcolour * min(texel.rgb / max(earth_hereAverage, vec3(1.0 / 255.0)), vec3(3.0)), 1.0);
                return vec4(earth_blended(texel.rgb), 1.0);
            }

            vec2 earth_levels() {
                return vec2(float(earth_light >> 4), float(earth_light & 15u));
            }

            #ifdef EARTH_FADE
            in vec2 earth_band;
            flat in float earth_arrived;
            flat in float earth_merging;
            uniform float earth_FadeHole;
            uniform float earth_DitherFrame;

            // Drops the fragment where the other level has this pixel: across the coarser level's outer
            // ring of middle columns the finer level's share falls from all to none, by a dither both share.
            // Where a finer level has only just arrived, its share also grows from none to all over a moment,
            // and where the camera has moved off, it shrinks back to none.
            void earth_fade() {
                float coarse = smoothstep(earth_FadeHole - 0.5, earth_FadeHole + 0.5, max(abs(earth_band.x), abs(earth_band.y)));
                // A merge happens just outside the ring, where the coarser level has it all: there only the time counts.
                coarse = earth_merging > 0.5 ? 1.0 - earth_arrived : max(coarse, 1.0 - earth_arrived);
                vec2 pixel = gl_FragCoord.xy + 5.588238 * earth_DitherFrame;
                float dither = fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
                if (EARTH_FADE == 1 ? dither < coarse : dither >= coarse) discard;
            }
            #endif
            """;

    /**
     * The ground slope a far face stands for, from {@link FarMesher#normalCode}; a zero vector for
     * faces that keep their own normal (foliage and undersides).
     */
    private static final String SLOPE = SMOOTH_IN + """
            flat in uint earth_normal;
            #ifndef EARTH_TILE_IN
            #define EARTH_TILE_IN
            in vec2 earth_tile;
            #endif
            #ifndef EARTH_REACH_IN
            #define EARTH_REACH_IN
            flat in float earth_reach;
            #endif

            // How far a face is lit as its ground's slope rather than as its own face. Where a voxel
            // spans plenty of pixels it is lit face by face, as a block is, with a lit top and shaded
            // sides. Smaller, a stepped hillside lit that way breaks into stripes of lit treads and
            // dark risers, so there the slope takes most of it over and the steps keep only a
            // light relief. With EARTH_BLOCK_TEXTURES one tile spans one block, so multiplying by the
            // voxel width (at least two blocks) measures pixels per voxel consistently across levels.
            float earth_faceShare() {
            #ifdef EARTH_BLOCK_TEXTURES
                float pixels = max(2.0, earth_reach * 0.0625) / max(length(fwidth(earth_tile)), 1e-5);
            #else
                float pixels = 2.0 / max(length(fwidth(earth_tile)), 1e-5);
            #endif
            #ifdef EARTH_FACE_LIGHT
                // Without a pack nothing resolves the steps' own shadows, so the faces keep their light until a
                // voxel is about a pixel: far hills read as stacked blocks, not as one smooth lit slope.
                return smoothstep(0.75, 2.25, pixels);
            #else
                return smoothstep(2.0, 10.0, pixels);
            #endif
            }

            float earth_slopeShare() {
                return 0.85 * (1.0 - earth_faceShare());
            }

            vec3 earth_slope() {
                if (earth_smooth > 0.5) return normalize(earth_vnormal);
                if (earth_normal == 0u) return vec3(0.0);
                vec2 xz = (vec2(float(earth_normal & 63u), float(earth_normal >> 6)) - 32.0) / 31.0;
                return vec3(xz.x, sqrt(max(0.0, 1.0 - dot(xz, xz))), xz.y);
            }
            """;

    /**
     * Vanilla's side shading (up, north and south, east and west), weighted by how far the face's
     * ground slope leans each way, so a stepped hillside shades as one slope instead of stripes.
     */
    private static final String SHADE = SLOPE + """
            uniform float earth_Shade[6];

            float earth_shade() {
                vec3 slope = earth_slope();
                if (slope == vec3(0.0)) return earth_Shade[earth_face];
                vec3 weight = slope * slope;
                // Near by, smooth lighting darkens every stair corner of a stepped slope; flat ground
                // and sheer walls have none, so the far slope darkens most at 45 degrees to match.
                float corners = 1.0 - 0.9 * slope.y * (1.0 - slope.y);
                float even = (weight.x * earth_Shade[4] + weight.y * earth_Shade[1] + weight.z * earth_Shade[2]) * corners;
                return mix(earth_Shade[earth_face], even, earth_slopeShare());
            }
            """;

    /**
     * Under {@link #PRECISE_DEPTH}: drops a far fragment unless it wins its pixel against the game's blocks by the
     * test the merge makes with it (see {@link FarLodShaders#FAR_AS_GAME}), so a fragment keeps its colour only where
     * the merged depth is then its own, never over a block whose depth the merge keeps. The game's blocks' depth is
     * the copy {@link FarBlockDepth} made, and the game's own depth test is not there to do it.
     */
    static final String BEHIND_BLOCKS = FarLodShaders.FAR_AS_GAME + """
            uniform sampler2D earth_Blocks;

            void earth_behindBlocks() {
                float blocks = texelFetch(earth_Blocks, ivec2(gl_FragCoord.xy), 0).r;
                if (!earth_farWins(gl_FragCoord.z, gl_FragCoord.xy, vec2(textureSize(earth_Blocks, 0)), blocks)) discard;
            }
            """;

    /**
     * Under {@code -Dearthplatform.zoom.cubes=true}, in far terrain's own depth only: the tiles of a zoom patch drawing real
     * cubes in their place (see {@link ZoomPatch}) hide far terrain inside them, between each tile's lowest and highest
     * cube. A face goes with the voxel behind it, half a block back from its normal, so a far wall standing outside a
     * tile and facing into it stays. With no tiles it drops nothing.
     */
    static final String PATCH_MASK = "#define EARTH_PATCH_MASK\n";

    /** The most tiles the legacy array mask holds (see {@link ZoomMask}). */
    static final int PATCH_TILES = 64;

    /**
     * O(1) 2D {@code GL_RG16I} zoom-patch mask shared by plain, Voxy, Distant Horizons, and Tier-3 terrain shaders.
     * Each texel stores {@code (minCubeY + 16384, maxCubeYExclusive + 16384)}, or {@code (0, 0)} when unmasked.
     */
    static final String PATCH_MASK_CODE = """
            #ifndef EARTH_PATCH_MASK_DECL
            #define EARTH_PATCH_MASK_DECL
            #ifndef EARTH_FACE_IN
            #define EARTH_FACE_IN
            flat in uint earth_face;
            #endif
            in vec3 earth_patchPos;
            uniform ivec4 earth_PatchInfo;
            uniform isampler2D earth_PatchMask;

            vec3 earth_patchBehind() {
                if (earth_face == 0u) return vec3(0.0, 0.5, 0.0);
                if (earth_face == 2u) return vec3(0.0, 0.0, 0.5);
                if (earth_face == 3u) return vec3(0.0, 0.0, -0.5);
                if (earth_face == 4u) return vec3(0.5, 0.0, 0.0);
                if (earth_face == 5u) return vec3(-0.5, 0.0, 0.0);
                return vec3(0.0, -0.5, 0.0);
            }

            void earth_patchMask() {
                if (earth_PatchInfo.z <= 0) return;
                vec3 p = earth_patchPos + earth_patchBehind();
                ivec2 cell = ivec2(floor(p.x * 0.0625), floor(p.z * 0.0625));
                if (cell.x < 0 || cell.y < 0 || cell.x >= earth_PatchInfo.z || cell.y >= earth_PatchInfo.z) return;
                ivec2 rg = texelFetch(earth_PatchMask, cell, 0).rg;
                if (rg.x == 0 && rg.y == 0) return;
                float minY = float(rg.x - 16384) * 16.0;
                float maxY = float(rg.y - 16384) * 16.0;
                if (p.y >= minY && p.y <= maxY) discard;
            }
            #endif
            """;

    /**
     * Defined unless {@code -Dearthplatform.far.relief=false}: without a pack, far ground too small on screen to show its
     * blocks' own faces is lit by the sun (or the moon) across its slope, so hills and ranges show their shape, and
     * air between the camera and the ground hazes it toward the horizon's colour, so ridge stands behind ridge.
     */
    static final boolean RELIEF_ON = !"false".equals(System.getProperty("earthplatform.far.relief"));
    private static final String RELIEF = RELIEF_ON ? "#define EARTH_RELIEF\n" : "";

    /**
     * Defined unless {@code -Dearthplatform.far.faceLight=false}: without a pack, far blocks keep their own faces' light
     * (lit tops, shaded sides) down to about a pixel a voxel, instead of handing it to their ground's slope from ten
     * pixels down, which made far hills look like one smooth surface.
     */
    static final boolean FACE_LIGHT_ON = !"false".equals(System.getProperty("earthplatform.far.faceLight"));
    private static final String FACE_LIGHT = FACE_LIGHT_ON ? "#define EARTH_FACE_LIGHT\n" : "";

    /**
     * Defined unless {@code -Dearthplatform.far.crowns=false}: without a pack, leaves on far voxels too wide for single trees are
     * shaded block by block as tree crowns with gaps between (see {@code earth_crowns}), instead of as one even sheet.
     */
    static final boolean CROWNS_ON = !"false".equals(System.getProperty("earthplatform.far.crowns"));
    private static final String CROWNS = CROWNS_ON ? "#define EARTH_CROWNS\n" : "";

    /**
     * On unless {@code -Dearthplatform.far.gradient=false}: without a pack, the colours of far voxels of 8 blocks and wider
     * run into each other across their edges instead of ending square (see {@code earth_gradient} and
     * {@link FarColumnMesh#colours}). Blocks keep their shape; only colour blends.
     */
    static final boolean GRADIENT_ON = gradient();
    /** The first level whose voxels' colours blend: 8-block voxels, the first too coarse to show single blocks. */
    static final int GRADIENT_FROM = 3;
    /** Read on its own: the vertex shader's text is put together before {@link #GRADIENT_ON} is set. */
    private static boolean gradient() { return !"false".equals(System.getProperty("earthplatform.far.gradient")); }
    private static final String GRADIENT = GRADIENT_ON ? "#define EARTH_GRADIENT\n" : "";

    /**
     * Plain-mode fragment shader: physically-based directional sun/moon lighting, sky/ground hemisphere
     * bounce, foliage subsurface wrap, baked 4-corner AO, emissive block light, and analytical
     * Rayleigh/Mie aerial perspective smoothly transitioning from vanilla near-chunk shading.
     */
    static final String FRAGMENT = ATMOSPHERE + RELIEF + FACE_LIGHT + CROWNS + GRADIENT + SAMPLE + SHADE + """
            // Active directional sun/moon unit vector (xyz, y >= 0) and signed sun elevation cos(sunAngle) in w (-1..+1).
            uniform vec4 earth_Sun;
            uniform float earth_Edge;
            uniform float earth_NearReach;
            uniform ivec3 earth_CameraBlock;
            uniform vec3 earth_CameraFraction;
            in float earth_worldY;
            #ifdef EARTH_RELIEF
            uniform float earth_Haze;

            vec3 earth_faceNormal(uint f) {
                if (f == 0u) return vec3(0.0, -1.0, 0.0);
                if (f == 2u) return vec3(0.0, 0.0, -1.0);
                if (f == 3u) return vec3(0.0, 0.0, 1.0);
                if (f == 4u) return vec3(-1.0, 0.0, 0.0);
                if (f == 5u) return vec3(1.0, 0.0, 0.0);
                return vec3(0.0, 1.0, 0.0);
            }

            // Physically-based distant shading smoothly blended from vanilla face shading over [nearReach, nearReach + 192].
            vec3 earth_pbrShade(vec2 levels) {
                float vanillaShade = earth_shade();
                vec3 nearShade = vec3(vanillaShade * mix(1.0, earth_ao, 0.85));
                float pbrMix = smoothstep(earth_NearReach, earth_NearReach + 192.0, length(earth_position.xz));
                vec3 fNorm = earth_faceNormal(earth_face);
                vec3 slope = earth_slope();
                vec3 N = slope == vec3(0.0) ? fNorm : normalize(mix(fNorm, slope, earth_slopeShare()));
                float dayFactor = smoothstep(-0.16, 0.16, earth_Sun.w);
                float tw = (earth_Sun.w - 0.06) * 4.2;
                float twilight = exp(-tw * tw);
                float warmWeight = clamp(dayFactor + twilight * 0.75, 0.0, 1.0);
                vec3 daySun = mix(vec3(1.08, 1.03, 0.95), vec3(1.32, 0.76, 0.42), twilight);
                vec3 sunCol = mix(vec3(0.56, 0.58, 0.61), daySun, warmWeight);
                float ndl = dot(N, earth_Sun.xyz);
                // Soft subsurface wrap lighting on leaves/foliage canopies.
                float diffuse = (earth_extra & 1u) != 0u ? max(0.0, (ndl + 0.38) / 1.38) : max(0.0, ndl);
                vec3 daySkyAmb = mix(vec3(0.76, 0.82, 0.92), vec3(0.44, 0.45, 0.60), twilight * 0.70);
                vec3 skyAmb = mix(vec3(0.48, 0.49, 0.51), daySkyAmb, dayFactor);
                vec3 dayGround = mix(vec3(0.54, 0.52, 0.48), vec3(0.44, 0.32, 0.24), twilight * 0.60);
                vec3 groundBounce = mix(vec3(0.36, 0.37, 0.39), dayGround, dayFactor);
                vec3 hemi = mix(groundBounce, skyAmb, 0.5 + 0.5 * N.y);
                if ((earth_extra & 8u) != 0u) hemi *= mix(1.0, 1.05, dayFactor);
                float skyVis = smoothstep(0.15, 0.92, levels.y / 15.0);
                float directScale = mix(0.20, 0.52 + 0.14 * twilight, dayFactor);
                float directWeight = directScale * skyVis;
                vec3 lit = (hemi + sunCol * (diffuse * directWeight)) * mix(1.0, earth_ao, 0.85);
                // Normalize against flat sunlit ground so distant plains match vanilla brightness seamlessly.
                float refDirect = max(earth_Sun.y, 0.45) * directScale;
                vec3 refFlat = skyAmb + sunCol * refDirect;
                float refLuma = max(dot(refFlat, vec3(0.299, 0.587, 0.114)), 0.25);
                vec3 pbrGain = lit / refLuma;
                vec3 blended = mix(nearShade, pbrGain, pbrMix);
                if ((earth_extra & 16u) != 0u) {
                    blended = mix(blended, vec3(1.12, 1.06, 0.98), smoothstep(0.2, 0.9, levels.x / 15.0));
                }
                return blended;
            }

            // Analytical Rayleigh + Mie atmospheric scattering using pre-curvature world Y.
            vec3 earth_scatter(vec3 col, vec3 fogCol, float fogAlpha, float baseFog) {
                vec3 ray = vec3(earth_position.x, earth_worldY, earth_position.z);
                float dist = length(ray);
                if (dist <= 1.0) return col;
                vec3 viewDir = ray / dist;
                float startMask = smoothstep(earth_NearReach * 0.85, earth_NearReach + 320.0, dist);
                float camAlt = float(earth_CameraBlock.y) + earth_CameraFraction.y;
                float camH = max(camAlt - 62.0, 0.0);
                float fragH = max(camAlt + earth_worldY - 62.0, 0.0);
                float avgH = 0.5 * (camH + fragH);
                float dH = abs(fragH - camH);
                float rayleighPath = dist * exp(-avgH / 8000.0) * (dH > 80.0 ? (1.0 - exp(-dH / 8000.0)) / (dH / 8000.0) : 1.0);
                float miePath = dist * exp(-min(camH, fragH) / 1200.0) * (dH > 40.0 ? (1.0 - exp(-dH / 1200.0)) / (dH / 1200.0) : 1.0);
                float edgeScale = clamp(12000.0 / max(earth_Edge, 1024.0), 0.35, 2.2);
                vec3 betaR = vec3(0.000038, 0.000080, 0.000168) * edgeScale;
                float betaM = 0.000052 * edgeScale;
                vec3 tau = (betaR * rayleighPath + vec3(betaM * miePath)) * startMask;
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
                float horizon = max(baseFog, smoothstep(0.82 * earth_Edge, earth_Edge, length(earth_position.xz)));
                return mix(scattered, fogCol, horizon * fogAlpha);
            }
            #endif
            uniform sampler2D earth_Lightmap;
            uniform vec4 earth_ColorModulator;
            uniform float earth_FogStart;
            uniform float earth_FogEnd;
            uniform vec4 earth_FogColor;
            in float earth_edge;
            #ifdef EARTH_PATCH_MASK
            """ + PATCH_MASK_CODE + """
            #endif

            out vec4 earth_fragColor;

            #ifdef EARTH_PRECISE_DEPTH
            """ + BEHIND_BLOCKS + """
            #endif

            void main() {
            #ifdef EARTH_FADE
                earth_fade();
            #endif
            #ifdef EARTH_GROUND
                earth_ground();
            #endif
            #ifdef EARTH_PRECISE_DEPTH
                earth_behindBlocks();
            #endif
            #ifdef EARTH_PATCH_MASK
                earth_patchMask();
            #endif
                earth_readLook();
                vec4 colour = earth_sample();
                vec2 levels = earth_levels();
            #ifdef EARTH_RELIEF
                colour.rgb *= earth_tint * earth_pbrShade(levels);
            #else
                colour.rgb *= earth_tint * earth_shade() * mix(1.0, earth_ao, 0.85);
            #endif
                vec2 light = clamp((levels + 0.5) / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
                colour *= texture(earth_Lightmap, light) * earth_ColorModulator;
                float fog = earth_distance <= earth_FogStart ? 0.0
                        : earth_distance < earth_FogEnd ? smoothstep(earth_FogStart, earth_FogEnd, earth_distance) : 1.0;
                fog = max(fog, earth_edge);
            #ifdef EARTH_ATMOSPHERE
                // From high up, the air between the camera and the ground far below hazes it.
                fog = max(fog, earth_Atmosphere * (1.0 - exp(-length(earth_position) / 18000.0)) * 0.65);
            #endif
            #ifdef EARTH_RELIEF
                if (earth_Haze > 0.0) {
                    colour.rgb = earth_scatter(colour.rgb, earth_FogColor.rgb, earth_FogColor.a, fog);
                } else if (fog > 0.0) {
                    colour.rgb = mix(colour.rgb, earth_FogColor.rgb, fog * earth_FogColor.a);
                }
            #else
                if (fog > 0.0) colour.rgb = mix(colour.rgb, earth_FogColor.rgb, fog * earth_FogColor.a);
            #endif
                earth_fragColor = vec4(colour.rgb, 1.0);
            }
            """;

    /**
     * Declarations a Voxy fragment patch is written against, as Voxy declares them, and the ground
     * slope's normal that {@link #packFragment} has the patch use in place of its face's.
     */
    static final String VOXY_PARAMETERS = """
            struct VoxyFragmentParameters {
                vec4 sampledColour;
                vec2 tile;
                vec2 uv;
                uint face;
                uint modelId;
                vec2 lightMap;
                vec4 tinting;
                uint customId;
            };

            """ + SLOPE + """

            // A far voxel's face lit as its own face, as a block is, until it shrinks so small that
            // the slope its stack of voxels stands for takes over (see earth_slopeShare); foliage
            // keeps its face's normal.
            vec3 earth_packNormal(vec3 face) {
                vec3 slope = earth_slope();
                return slope == vec3(0.0) ? face : normalize(mix(face, slope, earth_slopeShare()));
            }
            """;

    /** Where a Voxy patch works out its normal from the face, as Voxy's own example does. */
    private static final Pattern FACE_NORMAL =
            Pattern.compile("(vec3\\s+(\\w+)\\s*=\\s*vec3\\(\\s*uint\\(\\(\\s*parameters\\.face[^;]*;)");

    /**
     * Gives a ground face the depth of the slope it stands for: where the view ray through the
     * pixel meets the plane through the face's middle along the ground slope, within sixteen voxels
     * of the face. On an even staircase those planes are one plane, through every tread's and
     * riser's middle, so a shader pack's screen-space shadows see a smooth hillside instead of
     * stairs whose every step shades the next. Needs {@link #SLOPE} first.
     */
    private static final String SLOPE_DEPTH = """
            #ifndef EARTH_POSITION_IN
            #define EARTH_POSITION_IN
            in vec3 earth_position;
            #endif
            flat in vec3 earth_anchor;
            #ifndef EARTH_REACH_IN
            #define EARTH_REACH_IN
            flat in float earth_reach;
            #endif
            uniform mat4 earth_ModelView;
            uniform mat4 earth_Projection;
            uniform float earth_NearReach;

            void earth_slopeDepth() {
                vec3 slope = earth_slope();
                float along = dot(slope, earth_position);
                float t = along == 0.0 ? 1.0 : dot(slope, earth_anchor) / along;
                // Smooth ground already has its slope's depth.
                if (earth_smooth > 0.5 || slope == vec3(0.0) || t <= 0.0 || abs(t - 1.0) * length(earth_position) > earth_reach) {
                    gl_FragDepth = gl_FragCoord.z;
                    return;
                }
                // Smooth transition over [nearReach, nearReach + 192] so there is no radial cylinder seam.
                float beyond = smoothstep(earth_NearReach, earth_NearReach + 192.0, length(earth_position.xz));
                t = mix(1.0, mix(t, 1.0, earth_faceShare()), beyond);
                vec4 clip = earth_Projection * earth_ModelView * vec4(earth_position * t, 1.0);
                gl_FragDepth = clamp((clip.z / clip.w) * 0.5 + 0.5, 0.0, 1.0);
            }
            """;

    /**
     * Calls the pack's Voxy fragment code, which is placed before this, after
     * {@link #VOXY_PARAMETERS} and so the slope. When far terrain has its own depth
     * ({@link FarLod}), pixels the game's terrain already covers are left to it, and ground faces
     * take their slope's depth.
     */
    static final String PACK_MAIN = SAMPLE + SLOPE_DEPTH + """
            #ifdef EARTH_PATCH_MASK
            """ + PATCH_MASK_CODE + """
            #endif
            #ifdef EARTH_OWN_DEPTH
            uniform sampler2D earth_GameDepth;
            // The face's own depth, before it takes its slope's, for telling what hides far water.
            layout(location = 1) out float earth_faceDepth;
            // Last frame's shadows of far hills (see FarLod), and how much they darken.
            uniform sampler2D earth_SunShadows;
            uniform mat4 earth_ShadowFrame;
            uniform float earth_ShadowShade;
            uniform float earth_Occlusion;
            uniform float earth_Detail;

            // What far terrain loses to its hills: x the share of its colour (their shadow), y the share
            // of the sky's light that their closeness keeps off it (which the pack takes from sky light).
            // Depth-disocclusion rejection prevents bright ghost rims when the camera moves across silhouettes.
            vec2 earth_sunShadow() {
                float detail = earth_Detail * smoothstep(256.0, 1536.0, length(earth_position));
                float fallbackOcc = clamp((1.0 - earth_ao) * 1.45, 0.0, 0.72);
                vec2 shade = vec2(0.0, fallbackOcc);
                vec4 clip = earth_ShadowFrame * vec4(earth_position, 1.0);
                vec2 uv = clip.xy / max(clip.w, 1e-6) * 0.5 + 0.5;
                if (clip.w > 0.0 && all(greaterThanEqual(uv, vec2(0.0))) && all(lessThanEqual(uv, vec2(1.0)))) {
                    vec4 prev = texture(earth_SunShadows, uv);
                    float reprojLogZ = log2(max(clip.w, 1.0));
                    float valid = prev.a * (1.0 - smoothstep(0.08, 0.22, abs(reprojLogZ - prev.b * 16.0)));
                    shade = mix(vec2(0.0, fallbackOcc), prev.rg, valid);
                }
                float colour = 1.0 - (1.0 - shade.r * earth_ShadowShade) * (1.0 - 0.2 * detail);
                return vec2(colour, 1.0 - (1.0 - shade.g * earth_Occlusion) * (1.0 - detail));
            }
            #endif

            void main() {
            #ifdef EARTH_FADE
                earth_fade();
            #endif
            #ifdef EARTH_GROUND
                earth_ground();
            #endif
            #ifdef EARTH_PATCH_MASK
                earth_patchMask();
            #endif
            #ifdef EARTH_NEAR
                if (length(earth_position.xz) >= earth_NearReach) discard;
            #endif
            #ifdef EARTH_OWN_DEPTH
                if (texelFetch(earth_GameDepth, ivec2(gl_FragCoord.xy), 0).r < 1.0) discard;
                // Inside the game's blocks' reach far terrain only fills in for blocks still loading,
                // and goes in the game's own depth (EARTH_NEAR).
                if (length(earth_position.xz) < earth_NearReach) discard;
                earth_faceDepth = gl_FragCoord.z;
                earth_slopeDepth();
            #endif
                earth_readLook();
                vec4 colour = earth_sample();
                vec2 levels = earth_levels();
                vec3 tint = earth_tint;
            #ifdef EARTH_OWN_DEPTH
                float farRamp = smoothstep(earth_NearReach, earth_NearReach + 192.0, length(earth_position.xz));
                vec2 lost = earth_sunShadow();
                tint *= (1.0 - lost.x * farRamp) * mix(1.0, earth_ao, 0.45);
                // Packs light by the square of sky light, so this keeps off the share of it asked for.
                levels.y *= sqrt(max(0.0, 1.0 - lost.y * farRamp)) * mix(1.0, earth_ao, 0.55);
            #else
                tint *= mix(1.0, earth_ao, 0.45);
                levels.y *= mix(1.0, earth_ao, 0.45);
            #endif
                vec2 light = clamp(levels / 15.0 * (15.0 / 16.0) + 0.5 / 16.0, vec2(8.0 / 256.0), vec2(248.0 / 256.0));
                voxy_emitFragment(VoxyFragmentParameters(colour, floor(earth_tile), earth_atlasUv(), earth_face, earth_look, light,
                        vec4(tint, 1.0), earth_blockId));
            }
            """;

    /** For packs without Voxy support: the far terrain's lit colour into the pack's first terrain target. */
    static final String PACK_FALLBACK = SAMPLE + SHADE + """
            uniform sampler2D earth_Lightmap;
            #ifdef EARTH_PATCH_MASK
            """ + PATCH_MASK_CODE + """
            #endif

            layout(location = 0) out vec4 earth_fragColor;

            void main() {
            #ifdef EARTH_FADE
                earth_fade();
            #endif
            #ifdef EARTH_GROUND
                earth_ground();
            #endif
            #ifdef EARTH_PATCH_MASK
                earth_patchMask();
            #endif
                earth_readLook();
                vec4 colour = earth_sample();
                colour.rgb *= earth_tint * earth_shade() * mix(1.0, earth_ao, 0.85);
                colour *= texture(earth_Lightmap, clamp((earth_levels() + 0.5) / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0)));
                earth_fragColor = vec4(colour.rgb, 1.0);
            }
            """;

    /**
     * The vertex shader for a pack's far terrain: with {@code jitter} (uniform declarations and an
     * {@code earth_taaOffset()} function built from the pack's {@code taaOffset}), far terrain
     * jitters as the pack's own terrain does, so its TAA anti-aliases it instead of smearing it.
     */
    static String packVertex(String version, @Nullable String jitter) {
        return jitter == null ? version + PACK_VERTEX : version + "#define EARTH_JITTER\n" + jitter + PACK_VERTEX;
    }

    /**
     * The pack's fragment shader: its Voxy patch, with any #extension lines moved up, between our
     * declarations and main. Where the patch works out its normal from the face, the ground slope's
     * normal takes over.
     */
    static String packFragment(String version, String patch, boolean ownDepth) { return packFragment(version, patch, ownDepth, 0); }

    /** The same for a fade (see {@link #fade}). */
    static String packFragment(String version, String patch, boolean ownDepth, int fade) { return packFragment(version, patch, ownDepth, fade, false); }

    private static final Pattern LEGACY_TEXTURE = Pattern.compile("\\btexture2D(?=\\s*\\()");
    private static final Pattern PACK_TEXTURE_2D = Pattern.compile(
            "(?m)^\\h*#\\h*define\\h+texture2D\\b|\\btexture2D\\s*\\([^()]*\\)\\s*\\{");
    private static final Pattern LIGHTMAP_SAMPLE = Pattern.compile(
            "\\b(?:texture(?:2D)?(?:Proj)?(?:Lod|Grad|Gather)?(?:Offset|Offsets)?|textureSize|texelFetch(?:Offset)?)\\s*\\(\\s*lightmap\\s*,");
    private static final Pattern PACK_LIGHTMAP = Pattern.compile(
            "(?m)^\\h*#\\h*define\\h+lightmap\\b|\\b(?:[biud]?vec[234]|[iu]?sampler\\w*|float|double|int|uint|bool)\\s+lightmap\\b");

    /** The same, drawing only where the game drew none of its blocks with {@code ground} (see {@link #GROUND}). */
    static String packFragment(String version, String patch, boolean ownDepth, int fade, boolean ground) {
        StringBuilder extensions = new StringBuilder(), body = new StringBuilder();
        // Packs compare unsigned fields with int constants (Bliss: customId), which GLSL before 4.00 only takes with this.
        Matcher glsl = VERSION.matcher(version);
        if (glsl.find() && Integer.parseInt(glsl.group(1)) < 400) extensions.append("#extension GL_ARB_gpu_shader5 : enable\n");
        for (String line : patch.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#extension")) extensions.append(trimmed).append('\n');
            else if (!trimmed.startsWith("#version")) body.append(line).append('\n');
        }
        String patched = FACE_NORMAL.matcher(body).replaceFirst("$1\n    $2 = earth_packNormal($2);");
        String code = COMMENTS.matcher(patched).replaceAll(" ");
        if (version.contains(" core") && !PACK_TEXTURE_2D.matcher(code).find()) {
            patched = LEGACY_TEXTURE.matcher(patched).replaceAll("texture");
        }
        // Some packs use the block lightmap without listing it in voxy.json. FarGpu supplies it
        // on its own lightmap unit. A sampler already declared by the pack keeps its Iris binding.
        String lightmap = LIGHTMAP_SAMPLE.matcher(code).find() && !PACK_LIGHTMAP.matcher(code).find() && !declares(code, "lightmap")
                ? "uniform sampler2D earth_Lightmap;\n#define lightmap earth_Lightmap\n" : "";
        return version + extensions + (ownDepth ? "#define EARTH_OWN_DEPTH\n" : "") + (ground ? GROUND : "") + fade(fade)
                + VOXY_PARAMETERS + lightmap + patched + (lightmap.isEmpty() ? "" : "#undef lightmap\n")
                + (ownDepth ? faceDepthAt(PACK_MAIN, faceDepthLocation(patch)) : PACK_MAIN);
    }

    /** The same for far terrain inside the game's blocks' reach, drawn into the game's depth while far terrain otherwise has its own. */
    static String packNearFragment(String version, String patch, int fade) { return packNearFragment(version, patch, fade, false); }

    /** The same, drawing only where the game drew none of its blocks with {@code ground} (see {@link #GROUND}). */
    static String packNearFragment(String version, String patch, int fade, boolean ground) {
        return packFragment(version, patch, false, fade, ground).replaceFirst("\n", "\n#define EARTH_NEAR\n");
    }

    // Distant Horizons packs (see FarDhPack) --------------------------------------------------------

    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#version[ \\t]+(\\d+)[^\n]*$");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
    private static final Pattern VERT_INIT = Pattern.compile("\\bvoid\\s+_vert_init\\s*\\(\\s*(?:void)?\\s*\\)\\s*\\{");

    /**
     * Far terrain's pack code from a pack's Distant Horizons terrain program, for a pack that has
     * one and no Voxy code: its vertex and fragment shaders as Iris patches them for Distant
     * Horizons, with their {@code main}s renamed so far terrain's own run first, and the vertex
     * shader's unpacking of Distant Horizons' vertices swapped for far terrain's faces (see
     * {@link #DH_VERTEX}). Null when the vertex shader isn't one Iris patched as expected, which
     * leaves far terrain in plain colours. {@code outputs} is how many targets the program draws to.
     */
    @Nullable static PackPatch dhPatch(String vertex, String fragment, int outputs) {
        Matcher init = VERT_INIT.matcher(vertex);
        if (!init.find() || !MAIN.matcher(vertex).find() || !MAIN.matcher(fragment).find()) return null;
        int end = closing(vertex, init.end() - 1);
        if (end < 0) return null;
        String unpacked = vertex.substring(0, init.end()) + " earth_dhInit(); _vert_position = earth_dhPosition; _vert_normal = earth_dhNormal;"
                + " dhMaterialId = earth_dhMaterial; _vert_tex_light_coord = earth_dhLight; _vert_color = earth_dhColour; " + vertex.substring(end);
        String vertexCode = MAIN.matcher(unpacked).replaceFirst("void earth_dhMain()");
        String fragmentCode = MAIN.matcher(fragment).replaceFirst("void earth_dhMain()");
        return new PackPatch(fragmentCode, null, faceDepthLocation(fragmentCode), java.util.List.of(), java.util.Map.of(), vertexCode, outputs, false, List.of());
    }

    /** The index of the brace closing the one at {@code open}, or -1. */
    private static int closing(String source, int open) {
        int depth = 0;
        for (int at = open; at < source.length(); at++) {
            char c = source.charAt(at);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return at;
        }
        return -1;
    }

    /** A shader's lines apart: its #extension lines, and the rest without its #version line. */
    private static String[] split(String source) {
        StringBuilder extensions = new StringBuilder(), body = new StringBuilder();
        for (String line : source.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#extension")) extensions.append(trimmed).append('\n');
            else if (!trimmed.startsWith("#version")) body.append(line).append('\n');
        }
        return new String[] {extensions.toString(), body.toString()};
    }

    /**
     * A program's header with the GLSL version the pack's shader asks for when that is newer than
     * far terrain's own: a pack written for 4.3 doesn't build as 3.3. Where the GPU hasn't got that
     * version the program fails to build, and far terrain falls back to plain colours.
     */
    static String dhHeader(String header, String packSource) {
        Matcher pack = VERSION.matcher(packSource), own = VERSION.matcher(header);
        if (!pack.find() || !own.find()) return header;
        return Integer.parseInt(pack.group(1)) <= Integer.parseInt(own.group(1)) ? header
                : header.substring(0, own.start(1)) + pack.group(1) + header.substring(own.end(1));
    }

    /**
     * What a far face is to a pack's Distant Horizons vertex shader, worked out by far terrain's own
     * vertex shader (which runs first) and handed to the pack's in place of a Distant Horizons
     * vertex: its place from the camera, its colour (the block texture's average, tinted, as
     * Distant Horizons colours its own), its light, its Distant Horizons material and its normal.
     * The normal leans to the ground's slope as voxels shrink on screen, as with Voxy code (see
     * {@link #SLOPE}), worked out here from the distance and the angle the face is seen at, since a
     * vertex shader has no pixel sizes.
     */
    private static final String DH_VERTEX = """
            uniform usamplerBuffer earth_Looks;
            vec3 earth_dhPosition;
            vec3 earth_dhNormal;
            vec4 earth_dhColour;
            vec2 earth_dhLight;
            int earth_dhMaterial;
            const vec3 earth_dhNormals[6] = vec3[](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0));

            const float earth_GrowPixels = 0.46;

            void earth_dhInit() {
                int base = int(earth_look) * 3;
                uvec4 look = texelFetch(earth_Looks, base + 1);
                uvec4 extra = texelFetch(earth_Looks, base + 2);
                vec3 face = earth_dhNormals[min(earth_face, 5u)];
                earth_dhPosition = earth_position;
                earth_dhMaterial = int((look.w >> 4) & 15u);
                earth_dhLight = (vec2(float(earth_light >> 4), float(earth_light & 15u)) + 0.5) / 16.0;
                vec3 macro = earth_vMacroMod(earth_worldMod, length(earth_position), extra.w);
                if (earth_smooth > 0.5) {
                    earth_dhColour = vec4(earth_vcolour * macro, 1.0);
                    earth_dhNormal = normalize(earth_vnormal);
                    return;
                }
                vec3 baseRgb = earth_rgb(look.x) * earth_rgb(look.y);
                float ovAlpha = float((extra.z >> 24) & 255u) / 255.0;
                if (ovAlpha > 0.005) {
                    baseRgb = mix(baseRgb, earth_rgb(extra.z) * earth_rgb(extra.y), ovAlpha);
                }
                earth_dhColour = vec4(baseRgb * macro * mix(1.0, earth_ao, 0.7), 1.0);
                earth_dhNormal = face;
                if (earth_normal == 0u) return;
                // Pixels a voxel spans: a face grows by earth_Grow blocks per block of distance to reach a set share of a pixel.
                float voxel = earth_reach / 16.0;
                float pixels = max(voxel, 2.0) * earth_GrowPixels / max(earth_Grow * length(earth_anchor), 1e-6);
                // Seen edge on, a face is as thin on screen as a far smaller one seen square on.
                pixels *= abs(dot(normalize(earth_anchor), face));
                float share = 0.85 * (1.0 - smoothstep(2.0, 10.0, pixels));
                earth_dhNormal = normalize(mix(face, earth_decodeNormal(earth_normal), share));
            }
            """;

    /**
     * The vertex shader for a pack's Distant Horizons program: far terrain's own, which places the
     * face, then the pack's, which takes the face as its vertex and sets the pack's own outputs for
     * its fragment shader. The position the pack's shader leaves is kept, with whatever the pack
     * does to it (its TAA jitter, say); it works it out from the same matrices as far terrain's.
     */
    static String dhVertex(String header, PackPatch patch) {
        String[] pack = split(patch.vertex());
        String own = MAIN.matcher(PACK_VERTEX).replaceFirst("void earth_main()").replace("CORNERS", "earth_Corners").replace("TRIANGLES", "earth_Triangles");
        return dhHeader(header, patch.vertex()) + pack[0] + own + DH_VERTEX + pack[1] + "\nvoid main() {\n    earth_main();\n    earth_dhMain();\n}\n";
    }

    /** What {@link #PACK_MAIN} does before it calls a pack's Voxy code, ahead of a pack's Distant Horizons fragment shader. */
    private static final String DH_BEFORE = """
            void earth_dhBefore() {
            #ifdef EARTH_FADE
                earth_fade();
            #endif
            #ifdef EARTH_GROUND
                earth_ground();
            #endif
            #ifdef EARTH_PATCH_MASK
                earth_patchMask();
            #endif
            #ifdef EARTH_OWN_DEPTH
                if (texelFetch(earth_GameDepth, ivec2(gl_FragCoord.xy), 0).r < 1.0) discard;
                if (length(earth_position.xz) < earth_NearReach) discard;
                earth_faceDepth = gl_FragCoord.z;
                earth_slopeDepth();
            #endif
            }
            """;

    /**
     * The fragment shader for a pack's Distant Horizons program: far terrain's own part first (what
     * it drops, its faces' depth and its slope's depth, as with Voxy code), then the pack's whole
     * fragment shader. Far terrain's code comes before the pack's so the pack's macros can't touch it.
     */
    static String dhFragment(String header, PackPatch patch, boolean ownDepth, int fade, boolean ground) {
        String[] pack = split(patch.fragment());
        String declarations = SLOPE + faceDepthAt(PACK_DECLARATIONS, patch.faceDepthLocation());
        return dhHeader(header, patch.fragment()) + pack[0] + (ownDepth ? "#define EARTH_OWN_DEPTH\n" : "") + (ground ? GROUND : "") + fade(fade)
                + declarations + DH_BEFORE + pack[1] + "\nvoid main() {\n    earth_dhBefore();\n    earth_dhMain();\n}\n";
    }

    /**
     * Far terrain inside the game's blocks' reach under a pack's Distant Horizons program, which is
     * drawn in plain lit colours into the game's own depth, as under a pack with no far terrain
     * support: a Distant Horizons program expects its own depth and projection.
     */
    static String dhNearFragment(String header) {
        String main = PACK_FALLBACK.substring(PACK_FALLBACK.lastIndexOf("void main() {"));
        return header + PACK_FALLBACK.substring(0, PACK_FALLBACK.length() - main.length()) + """
                uniform float earth_NearReach;
                """ + main.replaceFirst("\\{", "{\n    if (length(earth_position.xz) >= earth_NearReach) discard;");
    }

    // Solid terrain packs (see FarTerrainPack) ------------------------------------------------------

    /** A global-scope vertex shader input declaration: its GLSL type, and its comma-separated variable names. */
    private static final Pattern VERTEX_IN = Pattern.compile(
            "^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?"
            + "(?:(?:flat|smooth|noperspective|centroid|sample|invariant|precise|highp|mediump|lowp)\\s+)*"
            + "in\\s+"
            + "(?:(?:highp|mediump|lowp)\\s+)?"
            + "([A-Za-z_][A-Za-z0-9_]*)\\s+"
            + "([A-Za-z_][A-Za-z0-9_]*(?:\\s*,\\s*[A-Za-z_][A-Za-z0-9_]*)*)\\s*;$",
            Pattern.DOTALL);

    /**
     * Far terrain's pack code from a pack's own solid terrain program, for a pack with neither Voxy
     * nor Distant Horizons support: its vertex and fragment shaders as Iris's vanilla patcher leaves
     * them, with the vertex shader's global {@code in} attributes turned into plain globals fed by
     * far terrain's unpacked face ({@link #TERRAIN_VERTEX}), and both {@code main}s renamed so far
     * terrain's own code runs first. All fragment outputs ({@code DRAWBUFFERS} / {@code RENDERTARGETS})
     * stay intact so the pack's deferred and composite passes read complete G-buffers. Null when the
     * vertex shader does not look like an Iris-patched vanilla terrain shader.
     */
    @Nullable static PackPatch terrainPatch(@Nullable String vertex, @Nullable String fragment, int outputs) {
        if (vertex == null || fragment == null || outputs <= 0 || !MAIN.matcher(vertex).find() || !MAIN.matcher(fragment).find()) return null;
        java.util.Map<String, String> inputs = new java.util.LinkedHashMap<>();
        String rewritten = rewriteVertexInputs(vertex, inputs);
        if (!inputs.containsKey("iris_Position")) return null;
        StringBuilder assign = new StringBuilder("\nvoid earth_terrainAssign() {\n");
        for (java.util.Map.Entry<String, String> entry : inputs.entrySet()) {
            assign.append("    ").append(entry.getKey()).append(" = ").append(terrainInputValue(entry.getKey(), entry.getValue())).append(";\n");
        }
        assign.append("}\n");
        String vertexCode = MAIN.matcher(rewritten).replaceFirst("void earth_terrainMain()") + assign;
        String fragmentCode = MAIN.matcher(fragment).replaceFirst("void earth_terrainMain()");
        return new PackPatch(fragmentCode, null, 0, java.util.List.of(), java.util.Map.of(), vertexCode, outputs, true, List.of());
    }

    /**
     * Converts global-scope vertex {@code in} declarations into plain global variables and records
     * each variable's declared GLSL type in {@code inputs}. Comments, preprocessor directives,
     * function parameter lists, and braced blocks are skipped so only top-level vertex attributes change.
     */
    private static String rewriteVertexInputs(String source, java.util.Map<String, String> inputs) {
        StringBuilder out = new StringBuilder(source.length());
        int length = source.length(), copied = 0, brace = 0, paren = 0, stmtStart = -1;
        boolean lineStart = true;
        for (int i = 0; i < length; i++) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < length) {
                char next = source.charAt(i + 1);
                if (next == '/') {
                    int end = source.indexOf('\n', i + 2);
                    i = end < 0 ? length - 1 : end;
                    lineStart = true;
                    continue;
                }
                if (next == '*') {
                    int end = source.indexOf("*/", i + 2);
                    i = end < 0 ? length - 1 : end + 1;
                    continue;
                }
            }
            if (lineStart && c == '#' && brace == 0 && paren == 0 && stmtStart < 0) {
                while (i < length) {
                    if (source.charAt(i) == '\n' && (i == 0 || source.charAt(i - 1) != '\\')) break;
                    i++;
                }
                lineStart = true;
                continue;
            }
            if (c == '\n') { lineStart = true; continue; }
            if (c == ' ' || c == '\t' || c == '\r') continue;
            lineStart = false;
            if (c == '{') {
                if (brace == 0) stmtStart = -1;
                brace++;
            } else if (c == '}') {
                if (brace > 0) brace--;
                if (brace == 0) stmtStart = -1;
            } else if (c == '(') {
                if (brace == 0 && paren == 0 && stmtStart < 0) stmtStart = i;
                paren++;
            } else if (c == ')') {
                if (paren > 0) paren--;
            } else if (c == ';' && brace == 0 && paren == 0) {
                if (stmtStart >= 0) {
                    String stmt = source.substring(stmtStart, i + 1);
                    Matcher matched = VERTEX_IN.matcher(COMMENTS.matcher(stmt).replaceAll(" "));
                    if (matched.matches()) {
                        String type = matched.group(1), names = matched.group(2);
                        out.append(source, copied, stmtStart).append(type).append(' ').append(names).append(';');
                        copied = i + 1;
                        for (String name : names.split(",")) inputs.put(name.trim(), type);
                    }
                    stmtStart = -1;
                }
            } else if (brace == 0 && paren == 0 && stmtStart < 0) {
                stmtStart = i;
            }
        }
        out.append(source, copied, length);
        return out.toString();
    }

    /** The GLSL expression feeding one vertex attribute of a pack's solid terrain vertex shader. */
    private static String terrainInputValue(String name, String type) {
        return switch (name) {
            case "iris_Position" -> type.equals("vec4") ? "vec4(earth_terrainPosition, 1.0)" : "earth_terrainPosition";
            case "iris_Normal" -> type.equals("vec4") ? "vec4(earth_terrainNormal, 0.0)" : "earth_terrainNormal";
            case "iris_Color" -> type.equals("vec3") ? "earth_terrainColour.rgb" : "earth_terrainColour";
            case "iris_UV0", "mc_midTexCoord" -> switch (type) {
                case "vec4" -> "vec4(earth_terrainUv, 0.0, 1.0)";
                case "vec3" -> "vec3(earth_terrainUv, 0.0)";
                default -> "earth_terrainUv";
            };
            case "iris_UV2" -> type.equals("vec2") ? "vec2(earth_terrainLight)" : "earth_terrainLight";
            case "iris_UV1" -> type.equals("vec2") ? "vec2(0.0, 10.0)" : "ivec2(0, 10)";
            case "at_tangent" -> type.equals("vec3") ? "earth_terrainTangent.xyz" : "earth_terrainTangent";
            case "mc_Entity" -> switch (type) {
                case "vec4" -> "vec4(-1.0, 0.0, 0.0, 0.0)";
                case "vec3" -> "vec3(-1.0, 0.0, 0.0)";
                case "vec2" -> "vec2(-1.0, 0.0)";
                case "float" -> "-1.0";
                case "ivec4" -> "ivec4(-1, 0, 0, 0)";
                case "ivec3" -> "ivec3(-1, 0, 0)";
                case "ivec2" -> "ivec2(-1, 0)";
                case "int" -> "-1";
                default -> type + "(0)";
            };
            case "iris_Entity" -> type.equals("ivec3") ? "ivec3(-1, -1, -1)" : type + "(0)";
            default -> type + "(0)";
        };
    }

    /**
     * What a far face is to a pack's solid terrain vertex shader, worked out by far terrain's own
     * vertex shader and handed to the pack's in place of chunk vertex attributes: camera-relative
     * position, slope-blended world normal, average/smooth tinted colour, sprite centre UV,
     * Minecraft lightmap coordinates (0..240), and a unit tangent orthogonal to the normal.
     */
    private static final String TERRAIN_VERTEX = """
            uniform usamplerBuffer earth_Looks;
            vec3 earth_terrainPosition;
            vec3 earth_terrainNormal;
            vec4 earth_terrainColour;
            vec2 earth_terrainUv;
            ivec2 earth_terrainLight;
            vec4 earth_terrainTangent;
            const vec3 earth_terrainNormals[6] = vec3[](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0));

            const float earth_GrowPixels = 0.46;

            void earth_terrainInit() {
                int base = int(earth_look) * 3;
                uvec4 spriteBits = texelFetch(earth_Looks, base);
                uvec4 look = texelFetch(earth_Looks, base + 1);
                uvec4 extra = texelFetch(earth_Looks, base + 2);
                vec4 sprite = uintBitsToFloat(spriteBits);
                vec3 face = earth_terrainNormals[min(earth_face, 5u)];
                earth_terrainPosition = earth_position;
                earth_terrainUv = (sprite.xy + sprite.zw) * 0.5;
                earth_terrainLight = ivec2(int(earth_light >> 4) * 16, int(earth_light & 15u) * 16);
                vec3 macro = earth_vMacroMod(earth_worldMod, length(earth_position), extra.w);
                if (earth_smooth > 0.5) {
                    earth_terrainColour = vec4(earth_vcolour * macro, 1.0);
                    earth_terrainNormal = dot(earth_vnormal, earth_vnormal) > 1e-12 ? normalize(earth_vnormal) : face;
                } else {
                    vec3 baseRgb = earth_rgb(look.x) * earth_rgb(look.y);
                    float ovAlpha = float((extra.z >> 24) & 255u) / 255.0;
                    if (ovAlpha > 0.005) {
                        baseRgb = mix(baseRgb, earth_rgb(extra.z) * earth_rgb(extra.y), ovAlpha);
                    }
                    earth_terrainColour = vec4(baseRgb * macro * mix(1.0, earth_ao, 0.7), 1.0);
                    earth_terrainNormal = face;
                    if (earth_normal != 0u) {
                        float voxel = earth_reach / 16.0;
                        float pixels = max(voxel, 2.0) * earth_GrowPixels / max(earth_Grow * length(earth_anchor), 1e-6);
                        pixels *= abs(dot(normalize(earth_anchor), face));
                        float share = 0.85 * (1.0 - smoothstep(2.0, 10.0, pixels));
                        vec3 mixed = mix(face, earth_decodeNormal(earth_normal), share);
                        earth_terrainNormal = dot(mixed, mixed) > 1e-12 ? normalize(mixed) : face;
                    }
                }
                vec3 up = abs(earth_terrainNormal.y) < 0.99 ? vec3(0.0, 1.0, 0.0) : vec3(0.0, 0.0, 1.0);
                earth_terrainTangent = vec4(normalize(cross(up, earth_terrainNormal)), 1.0);
            }
            """;

    /** The vertex shader for a pack's solid terrain program: far terrain unpacks the face, then the pack's own vertex shader runs. */
    static String terrainVertex(String header, PackPatch patch) {
        String[] pack = split(patch.vertex());
        String own = MAIN.matcher(PACK_VERTEX).replaceFirst("void earth_main()").replace("CORNERS", "earth_Corners").replace("TRIANGLES", "earth_Triangles");
        return dhHeader(header, patch.vertex()) + pack[0] + own + TERRAIN_VERTEX + pack[1]
                + "\nvoid main() {\n    earth_main();\n    earth_terrainInit();\n    earth_terrainAssign();\n    earth_terrainMain();\n}\n";
    }

    /** Far terrain's fade and stand-in ground discard ahead of a pack's solid terrain fragment shader. */
    private static final String TERRAIN_BEFORE = """
            #ifdef EARTH_GROUND
            uniform sampler2D earth_Blocks;
            void earth_ground() {
                if (texelFetch(earth_Blocks, ivec2(gl_FragCoord.xy), 0).r < 1.0) discard;
            }
            #endif
            #ifdef EARTH_FADE
            in vec2 earth_band;
            flat in float earth_arrived;
            flat in float earth_merging;
            uniform float earth_FadeHole;
            uniform float earth_DitherFrame;
            void earth_fade() {
                float coarse = smoothstep(earth_FadeHole - 0.5, earth_FadeHole + 0.5, max(abs(earth_band.x), abs(earth_band.y)));
                coarse = earth_merging > 0.5 ? 1.0 - earth_arrived : max(coarse, 1.0 - earth_arrived);
                vec2 pixel = gl_FragCoord.xy + 5.588238 * earth_DitherFrame;
                float dither = fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
                if (EARTH_FADE == 1 ? dither < coarse : dither >= coarse) discard;
            }
            #endif
            #ifdef EARTH_NEAR_ONLY
            #ifndef EARTH_POSITION_IN
            #define EARTH_POSITION_IN
            in vec3 earth_position;
            #endif
            uniform float earth_NearReach;
            #endif
            #ifdef EARTH_PATCH_MASK
            """ + PATCH_MASK_CODE + """
            #endif
            void earth_terrainBefore() {
            #ifdef EARTH_NEAR_ONLY
                if (length(earth_position.xz) >= earth_NearReach) discard;
            #endif
            #ifdef EARTH_FADE
                earth_fade();
            #endif
            #ifdef EARTH_GROUND
                earth_ground();
            #endif
            #ifdef EARTH_PATCH_MASK
                earth_patchMask();
            #endif
            }
            """;

    /** The fragment shader for a pack's solid terrain program: far terrain's discard checks first, then the pack's full fragment shader. */
    static String terrainFragment(String header, PackPatch patch, int fade, boolean ground) { return terrainFragment(header, patch, fade, ground, false); }

    /** The same; with {@code nearOnly}, only inside the game's blocks' reach (far terrain near by under a pack's Distant Horizons program). */
    static String terrainFragment(String header, PackPatch patch, int fade, boolean ground, boolean nearOnly) {
        String[] pack = split(patch.fragment());
        return dhHeader(header, patch.fragment()) + pack[0] + (nearOnly ? "#define EARTH_NEAR_ONLY\n" : "") + (ground ? GROUND : "") + fade(fade)
                + TERRAIN_BEFORE + pack[1] + "\nvoid main() {\n    earth_terrainBefore();\n    earth_terrainMain();\n}\n";
    }

    // Depth pre-pass (-Dearthplatform.far.depthPrepass=true; see FarGpu#DEPTH_PREPASS) ---------------

    /**
     * Put after the version and defines of both pre-pass vertex shaders, so the pre-pass and the
     * shading pass place every corner, and so every fragment's window depth, bit for bit alike.
     */
    static final String INVARIANT = "invariant gl_Position;\n";

    /** Everything of {@link #PACK_MAIN} before its main: the sample, the slope depth and the own-depth declarations. */
    private static final String PACK_DECLARATIONS = PACK_MAIN.substring(0, PACK_MAIN.lastIndexOf("void main() {"));

    /**
     * The pre-pass: exactly the own-depth program's fragment-dropping and depth (the game's terrain,
     * the game's blocks' reach, a fade's dither, the slope depth), and its faces' own depth into the
     * second target, with no colour. Depth and that target then hold what the one-pass draw leaves.
     */
    private static final String PREPASS_MAIN = """
            void main() {
            #ifdef EARTH_FADE
                earth_fade();
            #endif
            #ifdef EARTH_PATCH_MASK
                earth_patchMask();
            #endif
                if (texelFetch(earth_GameDepth, ivec2(gl_FragCoord.xy), 0).r < 1.0) discard;
                if (length(earth_position.xz) < earth_NearReach) discard;
                earth_faceDepth = gl_FragCoord.z;
                earth_slopeDepth();
            }
            """;

    /**
     * The shading pass after the pre-pass: the own-depth program's colour, with nothing that drops
     * fragments (but a fade's dither) or writes depth, so the GPU tests depth before shading. It is
     * drawn with depth test EQUAL against the pre-pass's faces' own depth, so only the face each
     * pixel kept in the pre-pass is shaded.
     */
    private static final String SHADE_MAIN = """
            void main() {
            #ifdef EARTH_FADE
                earth_fade();
            #endif
                earth_readLook();
                vec4 colour = earth_sample();
                vec2 levels = earth_levels();
                vec3 tint = earth_tint;
                float farRamp = smoothstep(earth_NearReach, earth_NearReach + 192.0, length(earth_position.xz));
                vec2 lost = earth_sunShadow();
                tint *= (1.0 - lost.x * farRamp) * mix(1.0, earth_ao, 0.45);
                levels.y *= sqrt(max(0.0, 1.0 - lost.y * farRamp)) * mix(1.0, earth_ao, 0.55);
                vec2 light = clamp(levels / 15.0 * (15.0 / 16.0) + 0.5 / 16.0, vec2(8.0 / 256.0), vec2(248.0 / 256.0));
                voxy_emitFragment(VoxyFragmentParameters(colour, floor(earth_tile), earth_atlasUv(), earth_face, earth_look, light,
                        vec4(tint, 1.0), earth_blockId));
            }
            """;

    /** The slope depth's inputs the shading pass still reads, in place of the slope depth itself. */
    private static final String SHADE_INPUTS = """
            #ifndef EARTH_POSITION_IN
            #define EARTH_POSITION_IN
            in vec3 earth_position;
            #endif
            uniform float earth_NearReach;
            """;

    /** The depth pre-pass's fragment shader for a fade: no shader pack code, but its faces' depth where the pack's program has it. */
    static String packPrepassFragment(String version, String patch, int fade) {
        return version + "#define EARTH_OWN_DEPTH\n" + fade(fade) + VOXY_PARAMETERS + faceDepthAt(PACK_DECLARATIONS, faceDepthLocation(patch)) + PREPASS_MAIN;
    }

    /** The shading pass's fragment shader for a fade: the pack's Voxy code, as {@link #packFragment} splices it, without the depth work. */
    static String packShadeFragment(String version, String patch, int fade) {
        String own = packFragment(version, patch, true, fade);
        int location = faceDepthLocation(patch);
        String declarations = faceDepthAt(PACK_DECLARATIONS.replace(SLOPE_DEPTH, SHADE_INPUTS), location);
        return own.substring(0, own.length() - faceDepthAt(PACK_MAIN, location).length()) + declarations + SHADE_MAIN;
    }

    private static final Pattern BREAKS_PREPASS = Pattern.compile("\\bdiscard\\b|\\bgl_FragDepth\\b|\\bgl_SampleMask\\b|\\bdepth_(any|greater|less|unchanged)\\b");

    /**
     * Whether a pack's Voxy fragment code (as Iris preprocessed it, includes and all) leaves every
     * fragment it is given and its depth alone, which the pre-pass relies on: it decides each
     * pixel's face without the pack's code. Any mention of dropping fragments or writing depth,
     * even in a comment, keeps the pack on the one-pass draw.
     */
    static boolean prepassSafe(@Nullable String patch) {
        return patch != null && !BREAKS_PREPASS.matcher(patch).find();
    }
}
