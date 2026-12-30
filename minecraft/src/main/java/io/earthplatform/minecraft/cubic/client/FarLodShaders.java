package io.earthplatform.minecraft.cubic.client;

/**
 * GLSL for {@link FarLod}'s full-screen depth passes under a shader pack: merging the game's depth
 * with far terrain's, laying in far water's surface and floor, smoothing far terrain's depth, and
 * marching sun shadows and ambient occlusion across it. {@link FarLod} links these into its
 * programs on the render thread; the far terrain shaders themselves live in {@link FarShaders}.
 */
final class FarLodShaders {
    private FarLodShaders() {}

    static final String FULL_SCREEN = """
            #version 330 core
            out vec2 earth_uv;
            void main() {
                vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                earth_uv = corner;
                gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    /**
     * Far terrain's faces' own depth, kept as a colour by the depth pre-pass, copied into a depth
     * buffer for the shading pass to test against (see {@link FarGpu#DEPTH_PREPASS}).
     */
    static final String FACE_DEPTH = """
            #version 330 core
            uniform sampler2D earth_Far;
            void main() {
                gl_FragDepth = texelFetch(earth_Far, ivec2(gl_FragCoord.xy), 0).r;
            }
            """;

    /**
     * Far terrain's own depth as the game's depth buffer would hold it, and the one comparison with the
     * game's blocks that both the merge ({@link #MERGE}) and a far fragment's own test against them (see
     * {@link FarShaders#FRAGMENT}) make, so the colour a fragment keeps and the depth the merge writes
     * can never disagree: a fragment draws its colour only where the merge then writes its depth.
     * {@code earth_GameSteps} is the game's depth buffer's fixed-point range (zero for a float one), so
     * both sides compare what the buffer would store, not the float in front of it.
     */
    static final String FAR_AS_GAME = """
            uniform mat4 earth_FarInverse;
            uniform mat4 earth_GameProjection;
            uniform float earth_GameSteps;

            float earth_stored(float depth) {
                return earth_GameSteps > 0.0 ? floor(depth * earth_GameSteps + 0.5) : depth;
            }

            float earth_farAsGame(float far, vec2 pixel, vec2 size) {
                vec4 view = earth_FarInverse * vec4(vec3(pixel / size, far) * 2.0 - 1.0, 1.0);
                vec4 clip = earth_GameProjection * vec4(view.xyz / view.w, 1.0);
                return clamp(clip.z / clip.w * 0.5 + 0.5, 0.0, 1.0);
            }

            /** Whether far terrain's depth at this pixel is nearer, as stored, than the game's block's there: it wins the pixel. */
            bool earth_farWins(float far, vec2 pixel, vec2 size, float blocks) {
                return blocks >= 1.0 || earth_stored(earth_farAsGame(far, pixel, size)) < earth_stored(blocks);
            }
            """;

    /**
     * The nearer of the game's depth and far terrain's, in the game's projection; also kept as a
     * colour to compare with later. Far terrain's faces' own depth is used rather than its
     * smoothed slopes', which can lie over a narrow river. Far terrain wins a pixel by the same
     * test ({@link #FAR_AS_GAME}) the fragment drew its colour by.
     */
    static final String MERGE = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform sampler2D earth_Far;
            // Optional cancellation-free scalar depth mapping (1+gameA, gameB, 1+farA, farB) for high altitudes.
            uniform vec4 earth_DepthShift;
            """ + FAR_AS_GAME + """
            void main() {
                ivec2 texel = ivec2(gl_FragCoord.xy);
                float game = texelFetch(earth_Game, texel, 0).r;
                float far = texelFetch(earth_Far, texel, 0).r;
                float merged = game;
                if (far < 1.0) {
                    float asGame;
                    if (earth_DepthShift.y < 0.0 && earth_DepthShift.w < 0.0) {
                        float w = earth_DepthShift.w / min(2.0 * (far - 1.0) + earth_DepthShift.z, -1e-12);
                        asGame = clamp(1.0 + 0.5 * (earth_DepthShift.y / w - earth_DepthShift.x), 0.0, 1.0);
                    } else {
                        vec2 size = vec2(textureSize(earth_Game, 0));
                        asGame = earth_farAsGame(far, gl_FragCoord.xy, size);
                    }
                    if (game >= 1.0 || earth_stored(asGame) < earth_stored(game))
                        merged = min(game, asGame);
                }
                gl_FragDepth = merged;
            }
            """;

    /**
     * Scalar depth conversion between the game's projection and far terrain's own projection for plain mode:
     * {@code earth_DepthShift = (1 + gameA, gameB, 1 + farA, farB)}, avoiding float32 cancellation near 1.0.
     * Pre-seeding {@link FarPlainDepth}'s 32-bit float depth buffer with {@link #SEED_DEPTH} lets hardware
     * Early-Z / HSR reject every far fragment behind near blocks with zero fragment {@code discard}, while
     * {@link #PLAIN_MERGE} tests {@code far < earth_seedDepth(game)} so colour and merged depth always agree.
     */
    private static final String PLAIN_DEPTH_SCALAR = """
            uniform vec4 earth_DepthShift;
            uniform float earth_GameSteps;

            float earth_seedDepth(float game) {
                if (game >= 1.0) return 1.0;
                float gCut = earth_GameSteps > 0.0
                        ? max(0.0, (floor(game * earth_GameSteps + 0.5) - 0.55) / earth_GameSteps)
                        : game;
                float w = earth_DepthShift.y / min(2.0 * (gCut - 1.0) + earth_DepthShift.x, -1e-9);
                return clamp(1.0 + 0.5 * (earth_DepthShift.w / w - earth_DepthShift.z), 0.0, 1.0);
            }
            """;

    /** Pre-seeds {@link FarPlainDepth}'s 32-bit depth texture from {@link FarBlockDepth} in one fullscreen pass. */
    static final String SEED_DEPTH = """
            #version 330 core
            uniform sampler2D earth_Game;
            """ + PLAIN_DEPTH_SCALAR + """
            void main() {
                float game = texelFetch(earth_Game, ivec2(gl_FragCoord.xy), 0).r;
                gl_FragDepth = earth_seedDepth(game);
            }
            """;

    /** Scalar merge of {@link FarPlainDepth}'s 32-bit depth back into the game's depth buffer. */
    static final String PLAIN_MERGE = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform sampler2D earth_Far;
            """ + PLAIN_DEPTH_SCALAR + """
            void main() {
                ivec2 texel = ivec2(gl_FragCoord.xy);
                float game = texelFetch(earth_Game, texel, 0).r;
                float far = texelFetch(earth_Far, texel, 0).r;
                float merged = game;
                if (far < earth_seedDepth(game)) {
                    float w = earth_DepthShift.w / min(2.0 * (far - 1.0) + earth_DepthShift.z, -1e-9);
                    float asGame = clamp(1.0 + 0.5 * (earth_DepthShift.y / w - earth_DepthShift.x), 0.0, 1.0);
                    merged = min(game, asGame);
                }
                gl_FragDepth = merged;
            }
            """;

    /**
     * Far water's surface in the game's depth: the value {@link #DEEPEN} laid its floor behind, as
     * the game's depth buffer holds it (see {@link #GAME_DEPTH}).
     */
    static final String GAME_DEPTH = """
            uniform mat4 earth_GameProjection;
            uniform float earth_GameSteps;
            float earth_storedDepth(float depth) {
                // Keep at least 2 depth steps below 1.0 so fast GPU reciprocals never round water onto the sky plane.
                float maxDepth = earth_GameSteps > 0.0 ? 1.0 - 2.0 / earth_GameSteps : 0.999998;
                return earth_GameSteps > 0.0
                        ? min(ceil(depth * earth_GameSteps) / earth_GameSteps, maxDepth)
                        : min(depth, maxDepth);
            }
            float earth_gameDepth(vec3 view) {
                vec4 clip = earth_GameProjection * vec4(view, 1.0);
                return earth_storedDepth(clamp(clip.z / clip.w * 0.5 + 0.5, 0.0, 1.0));
            }
            """;

    /**
     * How far the water's colour draw may have stored it nearer than it is, for a surface whose
     * depth changes by {@code slope} from one pixel to the next: its polygon offset, a few steps of
     * a float depth below 1 ({@code 2^-24} each) and a hundredth of the slope. The slope grows as
     * the camera comes down to the water. The hundredth has half as much again to spare, since a
     * driver may take the slope along the diagonal.
     */
    private static final String OFFSET_REACH = """
            const float earth_Step = 1.0 / 16777216.0;
            float earth_reach(float slope) {
                return 8.0 * earth_Step + 0.015 * slope;
            }
            """;

    /**
     * Far water's surface in the game's depth, only where its colour drew: where the scratch depth
     * ({@code earth_Game}) came nearer than it was before the water ({@code earth_Far}). The colour's
     * depth is only the mask; the depth written is the surface's own, as {@link #SURFACE} writes it.
     * It must move with the pack's jitter as the colour draw did ({@link #jittered}), or seen from
     * low over the water it lies too far from what drew. It draws with the depth test on, so the
     * nearest water stays and a block in front of it too, and marks every pixel it writes, which
     * {@link #DRAWN_REST} then leaves alone. A surface that doesn't agree with what drew (another
     * one, past a sub-pixel edge) is left to it.
     */
    static final String DRAWN_SURFACE = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform sampler2D earth_Far;
            layout(location = 0) out float earth_mark;
            """ + GAME_DEPTH + OFFSET_REACH + """
            void main() {
                // The depth as rasterised, as the colour draw's was: worked out again from the position it comes
                // out a step nearer on some drivers, and water drawn later on the same plane fails against it.
                float depth = clamp(gl_FragCoord.z, 0.0, 1.0);
                // Before any discard: derivatives after one are undefined.
                float slope = max(abs(dFdx(depth)), abs(dFdy(depth)));
                ivec2 texel = ivec2(gl_FragCoord.xy);
                float after = texelFetch(earth_Game, texel, 0).r;
                if (!(after < texelFetch(earth_Far, texel, 0).r)) discard;
                if (depth < after - earth_Step || depth > after + earth_reach(slope)) discard;
                gl_FragDepth = earth_storedDepth(depth);
                earth_mark = 1.0;
            }
            """;

    /**
     * The water pixels {@link #DRAWN_SURFACE} did not mark, drawn after it with the depth test on:
     * the colour draw's depth moved back past its polygon offset. The slope is the colour depth's
     * change to its neighbours, the larger of the two sides, so it is never short where one side is
     * a flatter water. Where either side along x or y drew no water the slope isn't known, and the
     * depth goes as far back as depth goes. No limit holds otherwise: the slope per pixel grows as
     * the window gets smaller. So it is not nearer than the water, and clouds in front of it stay.
     */
    static final String DRAWN_REST = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform sampler2D earth_Far;
            uniform sampler2D earth_Mark;
            """ + GAME_DEPTH + OFFSET_REACH + """
            // The change in depth to the neighbours along one axis, or the whole depth range where either side drew no water.
            float earth_change(ivec2 texel, ivec2 axis, float after) {
                float change = 0.0;
                for (int side = -1; side <= 1; side += 2) {
                    ivec2 at = texel + axis * side;
                    if (any(lessThan(at, ivec2(0))) || any(greaterThanEqual(at, textureSize(earth_Game, 0)))) return 1.0;
                    float other = texelFetch(earth_Game, at, 0).r;
                    if (!(other < texelFetch(earth_Far, at, 0).r)) return 1.0;
                    change = max(change, abs(other - after));
                }
                return change;
            }
            void main() {
                ivec2 texel = ivec2(gl_FragCoord.xy);
                if (texelFetch(earth_Mark, texel, 0).r > 0.5) discard;
                float after = texelFetch(earth_Game, texel, 0).r;
                if (!(after < texelFetch(earth_Far, texel, 0).r)) discard;
                float slope = max(earth_change(texel, ivec2(1, 0), after), earth_change(texel, ivec2(0, 1), after));
                gl_FragDepth = earth_storedDepth(after + earth_reach(slope));
            }
            """;

    /** Far water's surface, in the game's depth, unless far terrain stands in front of it. */
    static final String SURFACE = """
            #version 330 core
            uniform sampler2D earth_Far;
            uniform vec2 earth_NearFar;
            in vec3 earth_view;
            """ + GAME_DEPTH + """
            void main() {
                float far = texelFetch(earth_Far, ivec2(gl_FragCoord.xy), 0).r;
                float n = earth_NearFar.x, f = earth_NearFar.y;
                float front = (n * f) / max(n + (1.0 - far) * (f - n), 1e-6);
                float lodStep = front * front * 5.96e-8 / max(n, 0.05);
                if (far < 1.0 && -earth_view.z > front + max(2.0, 2.5 * lodStep)) discard;
                gl_FragDepth = earth_gameDepth(earth_view);
            }
            """;

    /** One direction of {@link FarLod#smooth}: a Gaussian over nine pixels of linear depth, leaving out pixels on the far side of an edge. */
    static final String SMOOTH = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform ivec2 earth_Step;
            uniform vec2 earth_NearFar;
            uniform float earth_Focal;
            uniform float earth_NearReach;
            in vec2 earth_uv;

            float earth_linear(float depth) {
                float n = earth_NearFar.x, f = earth_NearFar.y;
                return (n * f) / max(n + (1.0 - depth) * (f - n), 1e-6);
            }

            void main() {
                ivec2 texel = ivec2(gl_FragCoord.xy);
                float centre = texelFetch(earth_Game, texel, 0).r;
                if (centre >= 1.0) {
                    gl_FragDepth = centre;
                    return;
                }
                float z = earth_linear(centre), sum = z, weights = 1.0;
                ivec2 size = textureSize(earth_Game, 0);
                for (int i = 1; i <= 4; i++) {
                    float weight = exp(-float(i * i) / 8.0);
                    for (int sign = -1; sign <= 1; sign += 2) {
                        ivec2 at = clamp(texel + earth_Step * i * sign, ivec2(0), size - 1);
                        float other = texelFetch(earth_Game, at, 0).r;
                        if (other >= 1.0) continue;
                        float zo = earth_linear(other);
                        if (abs(zo - z) > 0.03 * z) continue;
                        sum += zo * weight;
                        weights += weight;
                    }
                }
                // Close to the game's blocks, where the finest far voxels (two blocks) span plenty of
                // pixels, the steps keep their depth so the pack shadows them step by step as it does
                // the blocks in front (see FarShaders' earth_faceShare); smaller, they're smoothed.
                // Aligned with FarShaders' earth_slopeDepth [nearReach, nearReach + 192] transition.
                float beyond = smoothstep(earth_NearReach, earth_NearReach + 192.0, z);
                float steps = mix(1.0, smoothstep(2.0, 10.0, earth_Focal * 2.0 / z), beyond);
                float n = earth_NearFar.x, f = earth_NearFar.y, smoothed = mix(sum / weights, z, steps);
                gl_FragDepth = clamp(1.0 - (n * (f - smoothed)) / max(smoothed * (f - n), 1e-6), 0.0, 1.0);
            }
            """;

    static final String DEEPEN_VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 Position;
            uniform mat4 earth_ModelView;
            uniform mat4 earth_Projection;
            uniform vec3 earth_Offset;
            out vec3 earth_view;
            void main() {
                vec4 view = earth_ModelView * vec4(Position + earth_Offset, 1.0);
                earth_view = view.xyz;
                gl_Position = earth_Projection * view;
            #ifdef EARTH_JITTER
                gl_Position.xy += earth_taaOffset() * gl_Position.w;
            #endif
            }
            """;

    /** {@link #DEEPEN_VERTEX} moved with the pack's TAA jitter, {@code jitter} declaring {@code earth_taaOffset()}. */
    static String jittered(String jitter) {
        return DEEPEN_VERTEX.replaceFirst("\n", "\n#define EARTH_JITTER\n" + java.util.regex.Matcher.quoteReplacement(jitter));
    }

    /**
     * Far water's floor, where the water shows over far terrain: its bed's own depth, as the pack
     * finds under its own water up close, or a few depth steps behind the surface if that is
     * further. It replaces the slope depth there, which across a narrow channel can lie well off
     * the bed.
     *
     * <p>Packs measure the water from its surface in the game's depth, which kilometres off is
     * hundreds of blocks coarse, to this floor. Laid behind the true surface, that span jumped by a
     * whole depth step every few rows, and Photon's fog under far seas showed as horizontal bands.
     * So the floor lies its depth behind the surface as the game's depth holds it, which {@link
     * #SURFACE} then writes there.
     */
    static final String DEEPEN = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform sampler2D earth_Far;
            uniform mat4 earth_Projection;
            uniform float earth_GameNear;
            uniform vec2 earth_NearFar;
            uniform vec2 earth_GameDepthShift;
            in vec3 earth_view;
            """ + GAME_DEPTH + """
            void main() {
                ivec2 texel = ivec2(gl_FragCoord.xy);
                float bed = texelFetch(earth_Far, texel, 0).r;
                if (bed >= 1.0 || texelFetch(earth_Game, texel, 0).r < 1.0) discard;
                // Far water lies level with the top of its bed's voxel, so it may sit a little behind it.
                float n = earth_NearFar.x, f = earth_NearFar.y;
                float behind = (n * f) / max(n + (1.0 - bed) * (f - n), 1e-6);
                float lodStep = behind * behind * 5.96e-8 / max(n, 0.05);
                if (-earth_view.z > behind + max(2.0, 2.5 * lodStep)) discard;
                // The pack's water is tested against this floor through the game's projection (see
                // beginWater), where one step of a float depth spans z * z * 2^-24 / near blocks: a
                // hundred at 10 km. Within a few steps the surface and floor round alike and the
                // water drew on alternate rows and flickered as the camera moved.
                // A least depth of its own read shallow seas deeper far off than near by, a darker
                // ring around the blocks' lighter disk.
                float distance = length(earth_view);
                float surface = -earth_view.z;
                float step = distance * distance * 5.96e-8 / earth_GameNear;
                // Keep a gentle 2.5-block optical floor on bare shallow LOD seabeds (e.g. 1-2 block
                // sandy reefs without near seagrass) so translucent shader packs read them as shallow
                // water rather than dry sand, without darkening into a ring against near chunks.
                float deep = max(4.0 * step * surface / distance, max(behind - surface, 2.5));
                float gameDepth = earth_gameDepth(earth_view);
                float front = earth_GameDepthShift.y < 0.0
                        ? earth_GameDepthShift.y / min(2.0 * (gameDepth - 1.0) + earth_GameDepthShift.x, -1e-12)
                        : surface;
                float floorW = min(max(front, surface) + deep, f * 0.999);
                vec4 clip = earth_Projection * vec4(earth_view * (floorW / max(surface, 1e-3)), 1.0);
                gl_FragDepth = max(clamp(clip.z / clip.w * 0.5 + 0.5, 0.0, 0.999999), bed);
            }
            """;

    /**
     * One step of {@link FarLod#shadows}: red is 1 where a far hill stands between the pixel and the sun,
     * green how far the ground around closes in above the pixel (walls and floors of valleys),
     * blue is {@code clamp(log2(max(-view.z, 1.0)) / 16.0, 0.0, 1.0)} (normalized for {@code GL_RGBA8})
     * for frame-reprojection disocclusion rejection, and alpha is 1 on terrain.
     */
    static final String SUN = """
            #version 330 core
            uniform sampler2D earth_Game;
            uniform mat4 earth_Projection;
            uniform mat4 earth_FarInverse;
            uniform vec2 earth_NearFar;
            uniform vec3 earth_Sun;
            uniform bool earth_SunUp;
            uniform vec3 earth_Up;
            uniform vec2 earth_Focal;
            in vec2 earth_uv;
            out vec4 earth_shadow;

            vec3 earth_view(vec2 uv, float depth) {
                vec4 view = earth_FarInverse * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
                return view.xyz / view.w;
            }

            float earth_sun(vec3 start, float distance, float noise) {
                if (!earth_SunUp) return 0.0;
                float n = earth_NearFar.x, f = earth_NearFar.y;
                float fPlusN = f + n, fMinusN = f - n, twoNF = 2.0 * n * f;
                start += earth_Sun * (1.0 + 0.004 * distance);
                float t = (2.0 + 0.002 * distance) * (1.0 + noise);
                for (int i = 0; i < 32; i++, t *= 1.3) {
                    vec3 at = start + earth_Sun * t;
                    vec4 clip = earth_Projection * vec4(at, 1.0);
                    if (clip.w <= 0.0) break;
                    vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
                    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) break;
                    float other = texture(earth_Game, uv).r;
                    if (other >= 1.0) continue;
                    float behind = -at.z;
                    float front = (n * f) / max(n + (1.0 - other) * (f - n), 1e-6);
                    // Behind far terrain, but not so far behind it that the step passed beyond a ridge.
                    if (front < behind - 0.5 - 0.001 * behind && behind - front < 30.0 + 0.3 * t) return 1.0;
                }
                return 0.0;
            }

            // How far the terrain round the pixel rises above it, out to a share of its distance: the
            // ambient light a valley floor or a wall at the foot of a cliff doesn't get.
            float earth_occlusion(vec3 centre, float distance, float noise) {
                float radius = 24.0 + 0.02 * distance, total = 0.0;
                vec2 pixels = earth_Focal * radius / distance;
                for (int i = 0; i < 12; i++) {
                    float angle = (float(i) + noise) * 2.39996323;
                    float reach = sqrt((float(i) + 0.5) / 12.0);
                    vec2 uv = earth_uv + vec2(cos(angle), sin(angle)) * reach * pixels / vec2(textureSize(earth_Game, 0));
                    float other = texture(earth_Game, uv).r;
                    if (other >= 1.0) continue;
                    vec3 step = earth_view(uv, other) - centre;
                    float span = length(step);
                    if (span < 1.0 || span > 2.0 * radius) continue;
                    total += clamp(dot(step, earth_Up) / span - 0.1, 0.0, 1.0);
                }
                return total / 12.0;
            }

            void main() {
                float depth = texture(earth_Game, earth_uv).r;
                earth_shadow = vec4(0.0);
                if (depth >= 1.0) return;
                vec3 start = earth_view(earth_uv, depth);
                float distance = length(start);
                // Interleaved noise spreads the steps between neighbouring pixels.
                float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
                earth_shadow = vec4(earth_sun(start, distance, noise), earth_occlusion(start, distance, noise),
                        clamp(log2(max(-start.z, 1.0)) * (1.0 / 16.0), 0.0, 1.0), 1.0);
            }
            """;
}
