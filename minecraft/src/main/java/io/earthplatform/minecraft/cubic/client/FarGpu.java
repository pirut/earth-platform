package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.far.Far;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Far terrain on the GPU, the way Voxy keeps it: every column's faces live in a few large buffer
 * textures, 16 bytes a face, and one multi-draw per buffer draws every visible group of faces with
 * the far terrain's own shader. A face is four ints:
 * <ol>
 *   <li>x and z in voxels (5 bits each), direction (3), width in voxels less one (4), light (block
 *       level in the high nibble, sky in the low; 8), and the low 7 bits of the column slot;</li>
 *   <li>its bottom (sides) or height (tops and bottoms) above the column's base, in 1/16 blocks,
 *       or for smooth ground (directions 6 and 7, see {@link FarMesher}) the texel its points start at;</li>
 *   <li>its height in 1/16 blocks (sides) or depth in voxels less one (tops and bottoms; 20 bits),
 *       and the rest of the column slot;</li>
 *   <li>its look in {@link FarLooks} (20 bits) and, under a shader pack, its ground slope's normal
 *       (12 bits, see {@link FarMesher#normalCode}).</li>
 * </ol>
 * A column slot holds the column's origin and level. Everything here runs on the render thread.
 */
final class FarGpu {
    private static final int QUAD_UNIT = 3, LOOK_UNIT = 4, COLUMN_UNIT = 5, ATLAS_UNIT = 0, LIGHT_UNIT = 2, BLOCKS_UNIT = 1;
    /** Past the units {@link FarLod} keeps for the game's depth. */
    private static final int GRID_UNIT = 8;
    /** Faces per buffer texture: 64 MB each. */
    private static final int ARENA_QUADS = 1 << 22;

    private final int vao;
    /**
     * Quad indices (0 1 2 0 2 3 for each face's four corners) for {@link #INDEXED} draws: with them a
     * face's corners are worked out four times instead of six, the GPU reusing the two that its
     * triangles share. Ranges longer than this split, which changes nothing drawn.
     */
    private int indices;
    static final int INDEX_QUADS = 1 << 16;
    /** Draws faces by index; -Dearthplatform.far.indexed=false draws six corners per face as before build 52. */
    static final boolean INDEXED = !"false".equals(System.getProperty("earthplatform.far.indexed"));
    private static final boolean INDEXED_ALLOCATOR = !"false".equals(System.getProperty("earthplatform.far.indexedAllocator"));
    private final int arenaQuads;
    private final List<Arena> arenas = new ArrayList<>();
    private final TextureBuffer columns = new TextureBuffer(GL30C.GL_RGBA32I, 4096, true);
    /**
     * Uploads the fade stamps selection writes once it ends, adjacent slots in one call;
     * -Dearthplatform.far.batchStamps=false uploads each stamp as it is written, as before build 61.
     */
    private static final boolean BATCH_STAMPS = !"false".equals(System.getProperty("earthplatform.far.batchStamps"));
    private final DirtyTexels stamped = new DirtyTexels();
    /**
     * By column slot, the texel its faces' grid of top colours starts at in their arena, or 0 for none (see
     * {@link #colours}): the far terrain's own shader blends coarse voxels' colours from it.
     */
    private final TextureBuffer grids = new TextureBuffer(GL30C.GL_RGBA32I, 4096, true);
    private final DirtyTexels gridded = new DirtyTexels();
    private boolean stamping;
    private final TextureBuffer looks = new TextureBuffer(GL30C.GL_RGBA32UI, 8192, true);
    private final it.unimi.dsi.fastutil.ints.IntArrayList freeSlots = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private int nextSlot, looksUploaded, looksRebinds;
    private final String version;
    /** Programs by fade ({@link #NO_FADE}, {@link #FADE_OUT}, {@link #FADE_IN}); a fade's program is built when first asked for. */
    private final Program[] vanilla = new Program[3], pack = new Program[3], packNear = new Program[3];
    private final boolean[] vanillaFailed = new boolean[3], packFailed = new boolean[3], packNearFailed = new boolean[3];
    /** The same three, drawing only where the game drew none of its blocks (see {@link FarShaders#GROUND}). */
    private final Program[] vanillaGround = new Program[3], packGround = new Program[3], packNearGround = new Program[3];
    private final boolean[] vanillaGroundFailed = new boolean[3], packGroundFailed = new boolean[3], packNearGroundFailed = new boolean[3];
    /** The vanilla three in far terrain's own finer depth, testing the game's blocks by hand (see {@link FarShaders#PRECISE_DEPTH}). */
    @Nullable private Program[] precise;
    @Nullable private boolean[] preciseFailed;
    /**
     * The game's projection while far terrain draws in its own finer depth (see {@link FarPlainDepth}); null otherwise. With
     * the inverse of the projection it draws in and the game's depth buffer's fixed-point range, which its test against the
     * game's blocks shares with the merge (see {@link FarLodShaders#FAR_AS_GAME}).
     */
    @Nullable private Matrix4f gameProjection, farInverse;
    private float gameSteps;
    /** Whether this draw bound the copy of the game's depth, to put back at its end. */
    private boolean blocksBound;
    /** 1x1 opaque white texture bound on unit 0 for Tier 3 terrain pack shaders, which receive far terrain colour through vertex colour. */
    private int whiteTexture;
    /** The Earth's curve and the high-altitude haze for this frame (see {@link EarthView}, {@link FarAtmosphere}). */
    private float curvature, atmosphere;
    @Nullable private FarShaders.PackPatch packSource;
    @Nullable private Object packPipeline;
    private boolean packOwnDepth, packJittered;
    private long quadBytes;

    /**
     * Under a shader pack with far terrain's own depth, draws the far terrain twice: a pre-pass
     * with only the program's fragment dropping and depth, then the shaded pass tested EQUAL
     * against the depth of the faces the pre-pass kept, with nothing in it that stops the GPU
     * testing depth before shading. The one-pass program drops fragments and writes depth, so
     * every face under a pixel was shaded, pack code and all, however many lay behind.
     * {@code -Dearthplatform.far.depthPrepass} is {@code true}, {@code false}, or by default
     * {@code auto}: on except on Apple's and AMD's GPUs (see {@link #prepassByDefault}).
     */
    private static final String DEPTH_PREPASS = System.getProperty("earthplatform.far.depthPrepass", "auto");
    /** Whether this GL draws the depth pre-pass (see {@link #DEPTH_PREPASS}). */
    final boolean depthPrepass;
    /** What {@link #begin} draws: the one-pass draw, the depth pre-pass, or the shading after it. */
    static final int ONE_PASS = 0, PREPASS = 1, SHADE = 2;
    private int phase = ONE_PASS;
    private final Program[] prepass = new Program[3], shading = new Program[3];
    private final boolean[] phasedFailed = new boolean[3];
    /** The fade clock both passes of a pre-passed draw read, so a fade's dither drops the same fragments in both; 0 when not. */
    private int frozenNow;
    /** The next {@link #begin} is a two-phase pre-pass's second pass (see {@link #restAfterFirst}). */
    private boolean secondPass;
    private int shadeDepthFunc;

    /** Faces drawn whole; faces fading out over the outer ring of their level; faces of the coarser level fading in there. */
    static final int NO_FADE = 0, FADE_OUT = 1, FADE_IN = 2;
    /** The top bit of a column slot's stamp: its fade is a merge, the coarser level taking back over (see {@link #stamp}). */
    static final int MERGING = 1 << 31;

    /** A column's faces in one arena: {@code counts} faces per group, starting at {@code start}. */
    /** A column's faces in an arena; smooth when they include smooth ground, whose slopes can face the camera from below. */
    record Allocation(Arena arena, FarArenaRanges.Allocation range, int start, int size, int[] counts, int[] firsts, boolean smooth, int colours) {}

    FarGpu() {
        RenderSystem.assertOnRenderThread();
        depthPrepass = prepassByDefault(DEPTH_PREPASS, GL11C.glGetString(GL11C.GL_VENDOR), GL11C.glGetString(GL11C.GL_RENDERER));
        vao = GL30C.glGenVertexArrays();
        if (INDEXED) {
            indices = GL15C.glGenBuffers();
            IntBuffer quad = MemoryUtil.memAllocInt(INDEX_QUADS * 6);
            try {
                for (int q = 0; q < INDEX_QUADS; q++) {
                    int c = q * 4;
                    quad.put(c).put(c + 1).put(c + 2).put(c).put(c + 2).put(c + 3);
                }
                quad.flip();
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, indices);
                GL15C.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, quad, GL15C.GL_STATIC_DRAW);
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
            } finally {
                MemoryUtil.memFree(quad);
            }
        }
        int max = GL11C.glGetInteger(GL31C.GL_MAX_TEXTURE_BUFFER_SIZE);
        arenaQuads = Math.max(1 << 16, Math.min(ARENA_QUADS, max));
        version = glslVersion() + (INDEXED ? "#define EARTH_INDEXED\n" : "");
        if (version.startsWith("#version 150"))
            EarthPlatformMod.LOGGER.info("Far terrain uses GLSL 1.50; this OpenGL context is 3.2");
    }

    /**
     * Whether to draw the depth pre-pass, from the flag and the GL's vendor and renderer. Measured
     * at Sharpest under Photon over Yosemite, it took an RTX 2080 Ti from 51.4 to 62.6 fps (far
     * terrain 13.5 to 10.4 ms of GPU time), while in build 61 it measured about 20% slower on an M4
     * Pro Mac. So {@code auto} leaves it off on Apple's GPUs. It has only ever been measured on those
     * two, and a build 80 player on an AMD GPU (Windows) crashed inside AMD's driver ({@code atio6axx.dll},
     * an access violation outside the JVM, issue 290) as far terrain's pack programs began to draw,
     * so {@code auto} also leaves it off on AMD's until it has been run there; the flag still turns it on.
     */
    static boolean prepassByDefault(String setting, @Nullable String vendor, @Nullable String renderer) {
        if ("true".equals(setting)) return true;
        if ("false".equals(setting)) return false;
        return !mentionsApple(vendor) && !mentionsApple(renderer) && !mentionsAmd(vendor) && !mentionsAmd(renderer);
    }

    private static boolean mentionsApple(@Nullable String text) {
        return text != null && text.toLowerCase(java.util.Locale.ROOT).contains("apple");
    }

    /** AMD's drivers name themselves "ATI Technologies Inc." (vendor) and "AMD Radeon ..." (renderer). */
    private static boolean mentionsAmd(@Nullable String text) {
        if (text == null) return false;
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("ati technologies") || lower.contains("amd") || lower.contains("radeon");
    }

    /**
     * True when this GL can draw far terrain. The shaders read integer buffer textures
     * ({@code usamplerBuffer}, {@code texelFetch}) and bit-cast look texels with {@code uintBitsToFloat},
     * and the draw is a vertex-array multi-draw with an unsigned-integer uniform. Those are OpenGL 3.0
     * to 3.2 features, plus {@code uintBitsToFloat}, which is GLSL 3.30 or {@code GL_ARB_shader_bit_encoding}.
     * A Fabric window's 3.2 core context has them and does not set {@code OpenGL33}.
     */
    static boolean supported() {
        GLCapabilities caps = GL.getCapabilities();
        boolean multiDraw = (INDEXED ? caps.glMultiDrawElementsBaseVertex : caps.glMultiDrawArrays) != 0;
        return supported(caps.glGenVertexArrays != 0, caps.glTexBuffer != 0, caps.glUniform1ui != 0, multiDraw,
                caps.OpenGL33 || caps.GL_ARB_shader_bit_encoding);
    }

    /** The feature check behind {@link #supported()}. */
    static boolean supported(boolean vertexArrays, boolean bufferTextures, boolean uintUniforms, boolean multiDraw, boolean bitCast) {
        return vertexArrays && bufferTextures && uintUniforms && multiDraw && bitCast;
    }

    /** The GLSL header baked into far terrain's programs, from the current context. */
    static String glslVersion() {
        GLCapabilities caps = GL.getCapabilities();
        return glslVersion(caps.OpenGL46, caps.OpenGL45, caps.OpenGL44, caps.OpenGL43, caps.OpenGL42, caps.OpenGL41, caps.OpenGL40, caps.OpenGL33,
                caps.GL_ARB_shader_bit_encoding, caps.GL_ARB_explicit_attrib_location);
    }

    /**
     * The same header from version flags. A 3.3 or newer context keeps the version it has always had
     * ({@code #version 330 core} through {@code 460}). A 3.2 core context rejects {@code #version 330},
     * so the header is {@code #version 150 core}. {@code uintBitsToFloat} and {@code layout(location)}
     * are GLSL 3.30; the shader text already uses both, and on 3.2 they compile when the driver
     * exposes the extensions that provide them. No shader body changes for that.
     */
    static String glslVersion(boolean gl46, boolean gl45, boolean gl44, boolean gl43, boolean gl42, boolean gl41, boolean gl40, boolean gl33,
            boolean bitEncoding, boolean explicitLocations) {
        if (gl46 || gl45 || gl44 || gl43 || gl42 || gl41 || gl40 || gl33) {
            String number = gl46 ? "460" : gl45 ? "450" : gl44 ? "440" : gl43 ? "430"
                    : gl42 ? "420" : gl41 ? "410" : gl40 ? "400" : "330";
            return "#version " + number + " core\n";
        }
        StringBuilder header = new StringBuilder("#version 150 core\n");
        // Extensions before any shader text: a #extension line after a declaration is an error.
        if (bitEncoding) header.append("#extension GL_ARB_shader_bit_encoding : enable\n");
        if (explicitLocations) header.append("#extension GL_ARB_explicit_attrib_location : enable\n");
        return header.toString();
    }

    long quadBytes() { return quadBytes; }

    // Columns ------------------------------------------------------------------------------------

    /** A slot for a column whose faces start at block (x0, baseY, z0) and whose voxels are 2^level blocks. */
    int slot(int x0, int baseY, int z0, int level) {
        int slot = freeSlots.isEmpty() ? nextSlot++ : freeSlots.popInt();
        columns.ensure(slot + 1);
        columns.upload(slot, new int[] {x0, baseY, z0, level});
        colours(slot, null);
        return slot;
    }

    void freeSlot(int slot) { freeSlots.add(slot); }

    /**
     * Notes where the faces now drawn for a slot keep their grid of top colours (see {@link FarColumnMesh#colours}),
     * or with null or faces that have none, that the slot has no such grid.
     */
    void colours(int slot, @Nullable Allocation faces) {
        if (!FarShaders.GRADIENT_ON || slot < 0) return;
        int value = faces == null ? 0 : faces.colours;
        grids.ensure(slot + 1);
        if (grids.contents[slot * 4] == value) return;
        // Uploaded together before the next draw: one write per column taken held every frame up behind it.
        grids.contents[slot * 4] = value;
        gridded.mark(slot);
    }

    /** Now on the fade clock: hundredths of a second, wrapping in 27 bits; never 0, which stands for "not fading". */
    static int now() {
        if (Flawless.active()) return Flawless.clock();
        int now = (int) (System.nanoTime() / 10_000_000L) & 0x7FFFFFF;
        return now == 0 ? 1 : now;
    }

    /**
     * Marks when a column's faces in a slot began to fade in or out over another level's (see
     * {@link FarShaders#fade}), or with 0 clears the mark. A merging fade runs the other way: the
     * coarser level takes back over from the finer one.
     */
    void stamp(int slot, int now, boolean merging) {
        if (slot < 0) return;
        if (stamping) {
            int at = slot * 4 + 3;
            columns.contents[at] = columns.contents[at] & 15 | now << 4 | (merging && now != 0 ? MERGING : 0);
            stamped.mark(slot);
            return;
        }
        int[] texel = columns.texel(slot);
        texel[3] = texel[3] & 15 | now << 4 | (merging && now != 0 ? MERGING : 0);
        columns.upload(slot, texel);
    }

    /**
     * From here until {@link #endStamps}, {@link #stamp} only writes the column table's CPU mirror. Nothing draws
     * with the table in between, so the GPU ends up with the same records as with one upload per stamp.
     */
    void beginStamps() {
        if (!BATCH_STAMPS) return;
        if (stamping) throw new IllegalStateException("Column stamp batch already open");
        stamping = true;
    }

    /** Uploads the stamps written since {@link #beginStamps}, each run of adjacent slots in one call. */
    void endStamps() {
        if (!BATCH_STAMPS) return;
        if (!stamping) throw new IllegalStateException("Column stamp batch not open");
        stamping = false;
        stamped.flush(columns::uploadRange);
    }

    /**
     * Uploads a column's faces, grouped, and the points of its smooth ground right after them (one
     * texel each; its faces are pointed at them), or null when there are none.
     */
    /** Whether the shader pack's far program is jittered for its TAA, so a dither changes every frame. */
    boolean jittered() { return packJittered; }

    @Nullable Allocation upload(int[] quads, int[] counts, @Nullable int[] grid) {
        int faces = quads.length / 4, size = faces + (grid == null ? 0 : grid.length / 4);
        if (faces == 0) return null;
        Arena arena = null;
        FarArenaRanges.Allocation range = null;
        for (Arena candidate : arenas) if ((range = candidate.allocate(size)) != null) { arena = candidate; break; }
        if (arena == null) {
            // More than a whole arena holds (only where the driver's texture buffers are small): a new one would
            // not take it either, and was made and kept, empty, on every remesh of such a column.
            if (size > arenaQuads) return null;
            arena = new Arena(arenaQuads);
            arenas.add(arena);
            range = arena.allocate(size);
            if (range == null) return null;
        }
        int start = range.start();
        if (grid != null && grid.length == FarColumnMesh.COLOUR_INTS) {
            // A blocky column's top colours go up in the same write as its faces: a second write a column cost as much time again.
            int[] both = Arrays.copyOf(quads, quads.length + grid.length);
            System.arraycopy(grid, 0, both, quads.length, grid.length);
            arena.buffer.upload(start, both);
        } else {
            if (grid != null) {
                for (int i = 0; i < quads.length; i += 4) if ((quads[i] >> 10 & 7) >= FarMesher.SMOOTH_TOP) quads[i + 1] = start + faces;
                arena.buffer.upload(start + faces, grid);
            }
            arena.buffer.upload(start, quads);
        }
        int[] firsts = new int[counts.length];
        for (int i = 0, at = start; i < counts.length; at += counts[FarMesher.STORED[i]], i++) firsts[FarMesher.STORED[i]] = at;
        quadBytes += size * 16L;
        boolean smooth = grid != null && grid.length != FarColumnMesh.COLOUR_INTS;
        return new Allocation(arena, range, start, size, counts.clone(), firsts, smooth, grid != null && !smooth ? start + faces : 0);
    }

    void free(@Nullable Allocation allocation) {
        if (allocation == null) return;
        allocation.arena.release(allocation.range);
        quadBytes -= allocation.size * 16L;
    }

    // Drawing ------------------------------------------------------------------------------------

    /**
     * Starts a far terrain draw with the vanilla program, or with the shader pack's Voxy patch
     * ({@code patch}, preprocessed by the pack) or the generic pack program when {@code packMode}.
     * When far terrain has its own depth ({@link FarLod}), the pack program drops fragments where
     * the game's depth (on {@link FarLod#vanillaUnit()}) already holds terrain, and those inside the
     * game's blocks' reach, which a {@code near} draw puts in the game's own depth beforehand.
     * With {@code ground} it draws only where the game drew none of its blocks, from the copy of
     * its depth {@link FarBlockDepth} made this frame, or as before if that program does not build.
     * Returns false when there is nothing usable to draw with.
     */
    boolean begin(boolean packMode, @Nullable FarShaders.PackPatch patch, Matrix4f modelView, Matrix4f projection, Vec3 camera, float[] shade,
            int frame, boolean near, boolean ground) {
        this.near = near;
        this.ground = ground;
        Program program = packMode ? packProgram(patch, NO_FADE) : vanillaProgram(NO_FADE);
        if (program == null && ground) {
            this.ground = false;
            program = packMode ? packProgram(patch, NO_FADE) : vanillaProgram(NO_FADE);
        }
        if (program == null) return false;
        uploadLooks();
        this.packMode = packMode;
        this.patch = patch;
        this.modelView = modelView;
        this.projection = projection;
        this.camera = camera;
        this.shade = shade;
        this.frame = frame;
        previousProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        use(program);

        int atlas = Minecraft.getInstance().getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
        int lightmap = RenderSystem.getShaderTexture(2);
        previousActive = GlStateManager._getActiveTexture();
        bind2d(ATLAS_UNIT, program.terrain ? whiteTexture() : atlas, packMode);
        bind2d(LIGHT_UNIT, lightmap, packMode);
        blocksBound = this.ground || precise();
        if (blocksBound) bind2d(BLOCKS_UNIT, FarBlockDepth.texture(), packMode);
        bindBuffer(LOOK_UNIT, looks.texture);
        bindBuffer(COLUMN_UNIT, columns.texture);
        if (FarShaders.GRADIENT_ON && !packMode) {
            gridded.flush(grids::uploadRange);
            bindBuffer(GRID_UNIT, grids.texture);
        }
        GlStateManager._activeTexture(previousActive);
        previousVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        GL30C.glBindVertexArray(vao);
        // Bound again every draw, as the near cubes' are, so nothing outside can leave another there.
        if (INDEXED) GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, indices);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        // A two-phase pre-pass's second pass keeps the first's clock: fades dither by it, and the shading pass must
        // meet every face at the depth the pre-pass left.
        if (phase == PREPASS && !secondPass) frozenNow = now();
        secondPass = false;
        if (phase == SHADE) {
            shadeDepthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
            RenderSystem.depthMask(false);
            RenderSystem.depthFunc(GL11C.GL_EQUAL);
        }
        for (Arena arena : arenas) arena.clearDraws();
        ranges = 0;
        drawingFade = NO_FADE;
        return true;
    }

    /**
     * Draws what is queued so far, then switches to the program for a fade (see {@link FarShaders}).
     * Returns false when that fade's program does not build: faces fading out are then drawn whole
     * by the plain program, and faces fading in should be left out.
     */
    boolean fade(int fade) {
        flush();
        drawingFade = fade;
        Program program = packMode ? packProgram(patch, fade) : vanillaProgram(fade);
        boolean built = program != null;
        if (program == null) program = packMode ? packProgram(patch, NO_FADE) : vanillaProgram(NO_FADE);
        if (program != null && program != current) {
            if (current.irisUniforms != null) current.irisUniforms.done();
            use(program);
        }
        return built;
    }

    private boolean packMode, near, ground;
    @Nullable private FarShaders.PackPatch patch;
    private Matrix4f modelView, projection;
    private Vec3 camera;
    private float[] shade;
    private int frame;
    /** Each level's fade length this frame, in hundredths of a second (see {@link FarFade}). */
    private float[] fadeTicks = new FarFade().table();

    /** Sets the fade lengths the next programs put in use draw with. */
    void fadeTicks(float[] ticks) { fadeTicks = ticks; }

    /** Pixels a far face reaches past its edges, enough to close the pinholes where merged faces meet mid-edge. */
    static final double GROW_PIXELS = 0.46;

    /**
     * How far a far face reaches past its edges per block of distance: {@link #GROW_PIXELS} on screen,
     * from the projection's field of view and the screen's height in pixels. A fixed share of the
     * distance was half a pixel at a normal field of view, but a zoom (a narrow field of view) made it
     * many pixels, so faces reached visibly through each other and flickered. Never more than
     * {@link FarNearSkip#GROW}, which the near-reach skip counts on.
     */
    static float grow(Matrix4f projection) {
        int height = Math.max(1, Minecraft.getInstance().getMainRenderTarget().height);
        double focal = Math.abs(projection.m11());
        if (!(focal > 0.0)) return (float) FarNearSkip.GROW;
        return (float) Math.min(FarNearSkip.GROW, GROW_PIXELS * 2.0 / (focal * height));
    }

    /** Puts a program in use with this draw's uniforms. */
    private void use(Program program) {
        GlStateManager._glUseProgram(program.id);
        current = program;
        if (program.irisUniforms != null) program.irisUniforms.apply();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer matrix = stack.mallocFloat(16);
            GL20C.glUniformMatrix4fv(program.location("earth_ModelView"), false, modelView.get(matrix));
            GL20C.glUniformMatrix4fv(program.location("earth_Projection"), false, projection.get(matrix));
            if (precise()) {
                GL20C.glUniformMatrix4fv(program.location("earth_GameProjection"), false, gameProjection.get(matrix));
                GL20C.glUniformMatrix4fv(program.location("earth_FarInverse"), false, farInverse.get(matrix));
                GL20C.glUniform1f(program.location("earth_GameSteps"), gameSteps);
            }
            GL20C.glUniform1fv(program.location("earth_Shade"), shade);
            if (program.dh) {
                // What Iris sets on a pack's Distant Horizons program in place of the old built-in matrices.
                Matrix4f inverse = new Matrix4f();
                GL20C.glUniformMatrix4fv(program.location("iris_ModelViewMatrix"), false, modelView.get(matrix));
                GL20C.glUniformMatrix4fv(program.location("iris_ModelViewMatrixInverse"), false, modelView.invert(inverse).get(matrix));
                GL20C.glUniformMatrix4fv(program.location("iris_ProjectionMatrix"), false, projection.get(matrix));
                GL20C.glUniformMatrix4fv(program.location("iris_ProjectionMatrixInverse"), false, projection.invert(inverse).get(matrix));
                GL20C.glUniformMatrix3fv(program.location("iris_NormalMatrix"), false,
                        modelView.invert(inverse).transpose3x3(new org.joml.Matrix3f()).get(stack.mallocFloat(9)));
                GL20C.glUniform1f(program.location("mircoOffset"), 0.01F);
                GL20C.glUniform1f(program.location("clipDistance"), FarLod.nearReach());
            } else if (program.terrain) {
                // What Iris sets on a pack's vanilla terrain program in place of the old built-in matrices and chunk state.
                Matrix4f inverse = new Matrix4f();
                GL20C.glUniformMatrix4fv(program.location("iris_ModelViewMat"), false, modelView.get(matrix));
                GL20C.glUniformMatrix4fv(program.location("iris_ModelViewMatInverse"), false, modelView.invert(inverse).get(matrix));
                GL20C.glUniformMatrix4fv(program.location("iris_ProjMat"), false, projection.get(matrix));
                GL20C.glUniformMatrix4fv(program.location("iris_ProjMatInverse"), false, projection.invert(inverse).get(matrix));
                GL20C.glUniformMatrix3fv(program.location("iris_NormalMat"), false,
                        modelView.invert(inverse).transpose3x3(new org.joml.Matrix3f()).get(stack.mallocFloat(9)));
                GL20C.glUniformMatrix4fv(program.location("iris_TextureMat"), false, new Matrix4f().get(matrix));
                GL20C.glUniform3f(program.location("iris_ChunkOffset"), 0.0F, 0.0F, 0.0F);
                GL20C.glUniform1f(program.location("iris_currentAlphaTest"), 0.0F);
            }
        }
        int bx = CameraSpace.block(camera.x), by = CameraSpace.block(camera.y), bz = CameraSpace.block(camera.z);
        GL20C.glUniform3i(program.location("earth_CameraBlock"), bx, by, bz);
        GL20C.glUniform3f(program.location("earth_CameraFraction"),
                CameraSpace.fraction(camera.x, bx), CameraSpace.fraction(camera.y, by), CameraSpace.fraction(camera.z, bz));
        GL20C.glUniform1f(program.location("earth_Grow"), grow(projection));
        if (EarthView.ENABLED) GL20C.glUniform1f(program.location("earth_Curvature"), curvature);
        if (FarAtmosphere.ENABLED) GL20C.glUniform1f(program.location("earth_Atmosphere"), atmosphere);
        GL20C.glUniform1i(program.location("earth_FogShape"), RenderSystem.getShaderFogShape().getIndex());
        GL20C.glUniform1f(program.location("earth_FogStart"), RenderSystem.getShaderFogStart());
        GL20C.glUniform1f(program.location("earth_FogEnd"), RenderSystem.getShaderFogEnd());
        float[] fog = RenderSystem.getShaderFogColor(), colour = RenderSystem.getShaderColor();
        GL20C.glUniform4f(program.location("earth_FogColor"), fog[0], fog[1], fog[2], fog[3]);
        if (FarShaders.RELIEF_ON && !packMode) {
            net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
            float angle = level == null ? 0.0F : level.getSunAngle(net.minecraft.client.Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false));
            // The sun's path, leant a little to the south so that noon still lights one side of a ridge; the moon by night, fainter.
            float x = -(float) Math.sin(angle), y = (float) Math.cos(angle), strength = 0.9F;
            if (y < 0.0F) { x = -x; y = -y; strength = 0.35F; }
            float length = (float) Math.sqrt(x * x + y * y + 0.3F * 0.3F);
            GL20C.glUniform4f(program.location("earth_Sun"), x / length, y / length, 0.3F / length, strength);
            GL20C.glUniform1f(program.location("earth_Haze"), 2.5F / Math.max(1.0F, FarRenderer.edge()));
        }
        GL20C.glUniform4f(program.location("earth_ColorModulator"), colour[0], colour[1], colour[2], colour[3]);
        if (program.terrain) GL20C.glUniform4f(program.location("iris_ColorModulator"), colour[0], colour[1], colour[2], colour[3]);
        GL20C.glUniform1i(program.location("earth_Quads"), QUAD_UNIT);
        GL20C.glUniform1i(program.location("earth_Looks"), LOOK_UNIT);
        GL20C.glUniform1i(program.location("earth_Columns"), COLUMN_UNIT);
        if (FarShaders.GRADIENT_ON && !packMode) GL20C.glUniform1i(program.location("earth_Grids"), GRID_UNIT);
        GL20C.glUniform1i(program.location("earth_Atlas"), ATLAS_UNIT);
        GL20C.glUniform1i(program.location("earth_Lightmap"), LIGHT_UNIT);
        GL20C.glUniform1i(program.location("earth_GameDepth"), FarLod.vanillaUnit());
        GL20C.glUniform1i(program.location("earth_Blocks"), BLOCKS_UNIT);
        if (packMode && packOwnDepth && !near) FarLod.shadowUniforms(program::location);
        GL20C.glUniform1f(program.location("earth_FadeHole"), Far.hole());
        GL20C.glUniform1f(program.location("earth_Edge"), FarRenderer.edge());
        GL20C.glUniform1f(program.location("earth_NearReach"), FarLod.nearReach());
        GL30C.glUniform1ui(program.location("earth_Now"), frozenNow != 0 ? frozenNow : now());
        GL20C.glUniform1fv(program.location("earth_FadeTicks"), fadeTicks);
        // Under a pack's TAA the dither moves every frame and blends into a smooth fade; without it, it holds still.
        GL20C.glUniform1f(program.location("earth_DitherFrame"), program.jittered ? frame & 63 : 0);
    }

    /** Draws every group as a range of its own, as before build 52, to compare the two (-Dearthplatform.far.splitRanges=true). */
    private static final boolean SPLIT_RANGES = Boolean.getBoolean("earthplatform.far.splitRanges");

    /** Ranges drawn since {@link #begin}: each is a draw of its own inside the multi-draws. */
    int ranges;

    private Program current;
    private int previousProgram, previousVao, previousActive;
    private final int[] previous2d = new int[16];

    /**
     * Queues the groups of a column's faces in a mask (bit per group), as few ranges as they make
     * in the order they are stored: an empty group between two wanted ones joins them. Each range
     * is a draw of its own in the multi-draw, and those cost the driver and the GPU more than the
     * faces in them at far terrain's sizes.
     */
    void add(Allocation allocation, int groups) { add(allocation, groups, 0, 0, 0, 0, 0, 0); }

    /** The same with the column's box, from the camera, which {@link FarHiddenCull} tests its ranges by. */
    void add(Allocation allocation, int groups, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        Arena arena = allocation.arena;
        arena.box(minX, minY, minZ, maxX, maxY, maxZ);
        if (SPLIT_RANGES) {
            for (int group = 0; group < FarMesher.GROUPS; group++) {
                int size = allocation.counts[group];
                if ((groups & 1 << group) != 0 && size > 0) arena.queue(allocation.firsts[group], size);
            }
            return;
        }
        // Each group starts where the ones stored before it end (see #upload): worked out here rather
        // than read from the allocation's firsts, an object of its own for every column.
        int first = -1, count = 0, at = allocation.start;
        int[] counts = allocation.counts;
        for (int group : FarMesher.STORED) {
            int size = counts[group];
            if ((groups & 1 << group) != 0 || size == 0 && first >= 0) {
                if (first < 0) first = at;
                count += size;
            } else if (first >= 0) {
                if (count > 0) arena.queue(first, count);
                first = -1;
                count = 0;
            }
            at += size;
        }
        if (first >= 0 && count > 0) arena.queue(first, count);
    }

    /**
     * The same for faces whose counts per group sit in a table, in the order the groups are stored
     * (see {@link FarMesher#STORED}), from {@code at}: the pick keeps them so for the columns it
     * draws (see FarRenderer#info), and queueing a column then reaches no objects of its own.
     */
    void add(Arena arena, int start, int[] stored, int at, int groups, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        arena.box(minX, minY, minZ, maxX, maxY, maxZ);
        if (SPLIT_RANGES) {
            int[] firsts = new int[FarMesher.GROUPS], sizes = new int[FarMesher.GROUPS];
            for (int k = 0, first = start; k < FarMesher.GROUPS; first += stored[at + k], k++) {
                firsts[FarMesher.STORED[k]] = first;
                sizes[FarMesher.STORED[k]] = stored[at + k];
            }
            for (int group = 0; group < FarMesher.GROUPS; group++) {
                if ((groups & 1 << group) != 0 && sizes[group] > 0) arena.queue(firsts[group], sizes[group]);
            }
            return;
        }
        int first = -1, count = 0, from = start;
        for (int k = 0; k < FarMesher.GROUPS; k++) {
            int size = stored[at + k];
            if ((groups & 1 << FarMesher.STORED[k]) != 0 || size == 0 && first >= 0) {
                if (first < 0) first = from;
                count += size;
            } else if (first >= 0) {
                if (count > 0) arena.queue(first, count);
                first = -1;
                count = 0;
            }
            from += size;
        }
        if (first >= 0 && count > 0) arena.queue(first, count);
    }

    /** Draws everything queued, ends any recording, and puts GL back as it was. */
    void end() {
        flush();
        recording = null;
        for (int unit : new int[] {QUAD_UNIT, LOOK_UNIT, COLUMN_UNIT}) bindBuffer(unit, 0);
        if (FarShaders.GRADIENT_ON && !packMode) bindBuffer(GRID_UNIT, 0);
        restore2d(ATLAS_UNIT);
        restore2d(LIGHT_UNIT);
        if (blocksBound) restore2d(BLOCKS_UNIT);
        GlStateManager._activeTexture(previousActive);
        GL30C.glBindVertexArray(previousVao);
        BufferUploader.invalidate();
        if (current.irisUniforms != null) current.irisUniforms.done();
        GlStateManager._glUseProgram(previousProgram);
        current = null;
        if (phase == SHADE) {
            RenderSystem.depthFunc(shadeDepthFunc);
            RenderSystem.depthMask(true);
        }
    }

    /**
     * After {@link #begin} for the far pass: whether its programs drop every fragment inside the
     * game's blocks' reach, as the pack's own-depth programs do (not the plain-colour fallback).
     */
    boolean dropsNearReach() { return packMode && !near && packPatched && packOwnDepth; }

    /** Sets what the next {@link #begin} draws; back to {@link #ONE_PASS} after the shading pass. */
    void phase(int phase) {
        this.phase = phase;
        if (phase == ONE_PASS) frozenNow = 0;
    }

    /**
     * Whether the far draw can go in two passes this frame: the pack's Voxy code builds with far
     * terrain's own depth and leaves its fragments and depth alone, every fade the one-pass draw
     * has a program for has both passes' programs too, and nothing blends.
     */
    boolean prepassReady(@Nullable FarShaders.PackPatch patch) {
        // A pack's Distant Horizons program is its own vertex shader too, which the pre-pass can't match corner for corner.
        if (!depthPrepass || patch == null || !patch.ownDepth() || patch.dh() || !prepassSafe(patch) || GL11C.glIsEnabled(GL11C.GL_BLEND)) return false;
        boolean wasNear = near, wasGround = ground;
        int was = phase;
        near = ground = false;
        try {
            for (int fade = NO_FADE; fade <= FADE_IN; fade++) {
                phase = ONE_PASS;
                if (packProgram(patch, fade) == null) continue;
                if (!packPatched || !packOwnDepth) return false;
                phase = PREPASS;
                if (packProgram(patch, fade) == null) return false;
                phase = SHADE;
                if (packProgram(patch, fade) == null) return false;
            }
            return true;
        } finally {
            near = wasNear;
            ground = wasGround;
            phase = was;
        }
    }

    /**
     * {@link FarShaders#prepassSafe} for a patch, worked out once per patch: run over the pack's
     * whole Voxy code every frame, it took a few percent of the render thread.
     */
    private boolean prepassSafe(FarShaders.PackPatch patch) {
        if (patch != checkedPatch) {
            checkedPatch = patch;
            patchSafe = FarShaders.prepassSafe(patch.fragment());
        }
        return patchSafe;
    }

    @Nullable private FarShaders.PackPatch checkedPatch;
    private boolean patchSafe;

    /** A pass of the pre-passed draw's program for a fade, built from the same patch as the one-pass program. */
    @Nullable private Program phasedProgram(FarShaders.PackPatch patch, int fade) {
        Program[] programs = phase == PREPASS ? prepass : shading;
        if (programs[fade] != null || phasedFailed[fade]) return programs[fade];
        int was = phase;
        phase = ONE_PASS;
        Program main = packProgram(patch, fade);
        phase = was;
        if (main == null || !packPatched || !packOwnDepth) return null;
        String jitter = main.jittered && ShaderBlocks.IRIS ? FarIrisUniforms.jitter(patch.taaOffset()) : null;
        String header = version + FarShaders.fade(fade) + FarShaders.INVARIANT;
        String fragment = phase == PREPASS ? FarShaders.packPrepassFragment(version, packCode(patch), fade) : FarShaders.packShadeFragment(version, packCode(patch), fade);
        Program built = linkPack(jitter, fragment, phase == PREPASS ? "far terrain depth pre-pass" : "far terrain after its pre-pass", header,
                phase != PREPASS && packSamplers);
        if (built != null && built.jittered != main.jittered) {
            built.close();
            built = null;
        }
        if (built == null) {
            phasedFailed[fade] = true;
            EarthPlatformMod.LOGGER.warn("Far terrain's depth pre-pass does not build with the shader pack; it draws in one pass");
        }
        programs[fade] = built;
        return built;
    }

    /** Draws everything queued, one multi-draw per buffer. */
    private void flush() {
        for (Arena arena : arenas) {
            if (arena.draws == 0) continue;
            if (recording != null) keep(recording, arena);
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + QUAD_UNIT);
            GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, arena.buffer.texture);
            GlStateManager._activeTexture(previousActive);
            arena.draw();
            ranges += arena.draws;
            arena.clearDraws();
        }
    }

    /**
     * The shading pass after a depth pre-pass draws the very ranges the pre-pass drew, in the same
     * order and with the same fades' programs: it plays what the pre-pass recorded (see
     * {@link #record}), rather than the caller queueing every column's face groups a second time,
     * which while the view moves cost the render thread as much as the pre-pass did.
     * {@code -Dearthplatform.far.replayPrepass=false} queues them again, for comparing.
     */
    static final boolean REPLAY = !"false".equals(System.getProperty("earthplatform.far.replayPrepass"));
    /** The fade whose program draws what is queued now. */
    private int drawingFade;
    /** Where what is drawn now is recorded, until {@link #end}; null when nothing is. */
    @Nullable private Recording recording;

    /**
     * What a pass drew, multi-draw by multi-draw, with the fade each was drawn with, for drawing it
     * again (see {@link #play}), and what the caller drew it for (see {@link #drew}).
     */
    /** A recording's ranges as {@link FarQueryCull} reads them: by multi-draw, then by range in it. */
    interface RangeSource {
        int draws();
        int ranges(int draw);
        /** Faces in the range, and its first face. */
        int count(int draw, int range);
        int first(int draw, int range);
        /** Writes the range's box at {@code at}: its low corner, the widest column in it, its high corner, 0. */
        void box(int draw, int range, FloatBuffer into, int at);
    }

    static final class Recording implements RangeSource {
        @Override public int draws() { return count; }
        @Override public int ranges(int draw) { return draws.get(draw).draws; }
        @Override public int count(int draw, int range) { return draws.get(draw).counts[range]; }
        @Override public int first(int draw, int range) { return draws.get(draw).firsts[range]; }
        @Override public void box(int draw, int range, FloatBuffer into, int at) {
            Kept kept = draws.get(draw);
            float[] boxes = kept.boxes;
            int from = range * 6;
            into.put(at, boxes[from]).put(at + 1, boxes[from + 1]).put(at + 2, boxes[from + 2]).put(at + 3, kept.reaches[range]);
            into.put(at + 4, boxes[from + 3]).put(at + 5, boxes[from + 4]).put(at + 6, boxes[from + 5]).put(at + 7, 0.0F);
        }

        private final List<Kept> draws = new ArrayList<>();
        private int count;
        private int pick = -1;
        private long setting;
        /** Counts up with every recording made in it. */
        private int version;

        int version() { return version; }

        /** How many ranges it draws, over all its multi-draws. */
        int rangeCount() {
            int ranges = 0;
            for (int i = 0; i < count; i++) ranges += draws.get(i).draws;
            return ranges;
        }

        /**
         * Writes each range, in drawing order, as its box (two vec4s: the low corner, then the high
         * one) and an indirect draw command (count, instances, first index, base vertex, base instance).
         */
        void writeRanges(FloatBuffer boxes, IntBuffer commands) {
            for (int i = 0; i < count; i++) {
                Kept draw = draws.get(i);
                for (int r = 0; r < draw.draws; r++) {
                    for (int k = 0; k < 6; k++) {
                        boxes.put(draw.boxes[r * 6 + k]);
                        if (k == 2 || k == 5) boxes.put(0.0F);
                    }
                    commands.put(draw.counts[r] * 6).put(1).put(0).put(draw.firsts[r] * 4).put(0);
                }
            }
        }

        /** Notes what the pass now recorded was drawn for: the caller's pick and setting. */
        void drew(int pick, long setting) {
            this.pick = pick;
            this.setting = setting;
        }

        /** Whether this holds a whole pass drawn for this pick and setting. */
        boolean holds(int pick, long setting) { return pick != -1 && this.pick == pick && this.setting == setting; }

        void close() {
            draws.clear();
            count = 0;
            pick = -1;
        }
    }

    private static final class Kept {
        Arena arena;
        int fade, draws;
        int[] firsts = new int[256], counts = new int[256];
        float[] boxes = new float[256 * 6];
        float[] reaches = new float[256];
    }

    /** Records what is drawn from now until {@link #end}, in place of what the recording held. */
    void record(Recording recording) {
        recording.count = 0;
        recording.pick = -1;
        recording.version++;
        this.recording = recording;
    }

    private void keep(Recording recording, Arena arena) {
        if (recording.count == recording.draws.size()) recording.draws.add(new Kept());
        Kept draw = recording.draws.get(recording.count++);
        if (draw.firsts.length < arena.draws) {
            draw.firsts = new int[arena.draws];
            draw.counts = new int[arena.draws];
            draw.boxes = new float[arena.draws * 6];
            draw.reaches = new float[arena.draws];
        }
        System.arraycopy(arena.reaches, 0, draw.reaches, 0, arena.draws);
        System.arraycopy(arena.firsts, 0, draw.firsts, 0, arena.draws);
        System.arraycopy(arena.counts, 0, draw.counts, 0, arena.draws);
        System.arraycopy(arena.boxes, 0, draw.boxes, 0, arena.draws * 6);
        draw.arena = arena;
        draw.fade = drawingFade;
        draw.draws = arena.draws;
    }

    /**
     * After {@link #begin}: draws what a recording holds, switching fades where it did, then ends as
     * {@link #end} does. False, drawing nothing, when it holds nothing (the caller then queues the
     * columns itself). The recording stays, to be drawn again.
     */
    boolean play(Recording recording) {
        if (recording.count == 0) return false;
        int commands = phase == SHADE && hiddenCull != null ? hiddenCull.commandsFor(recording) : 0;
        if (commands != 0) {
            playCulled(recording, commands);
            return true;
        }
        for (int i = 0; i < recording.count; i++) {
            Kept draw = recording.draws.get(i);
            if (draw.fade != drawingFade) fade(draw.fade);
            Arena arena = draw.arena;
            arena.clearDraws();
            if (arena.firsts.length < draw.draws) {
                arena.firsts = new int[draw.draws];
                arena.counts = new int[draw.draws];
                arena.boxes = new float[draw.draws * 6];
                arena.reaches = new float[draw.draws];
            }
            System.arraycopy(draw.firsts, 0, arena.firsts, 0, draw.draws);
            System.arraycopy(draw.counts, 0, arena.counts, 0, draw.draws);
            arena.draws = draw.draws;
            flush();
        }
        end();
        return true;
    }

    /** Where {@link FarQueryCull} binds its boxes while it tests: the faces' unit, bound again before every draw. */
    static final int QUERY_BOX_UNIT = QUAD_UNIT;
    @Nullable private FarQueryCull queryCull;
    private boolean queryCullChecked;

    /** Ranges the last one-pass draw left out or drew only on condition (see {@link FarQueryCull}). */
    int queryHidden() { return queryCull == null ? 0 : queryCull.hiddenCount(); }

    /**
     * After {@link #begin} for a one-pass draw: draws what a recording holds with the ranges hidden behind others left
     * out by occlusion queries (see {@link FarQueryCull}), then ends as {@link #end} does. The recording's boxes are
     * measured from a point (shiftX, shiftY, shiftZ) away from the camera. False, drawing nothing, when it can't.
     */
    boolean playQueried(Recording recording, float shiftX, float shiftY, float shiftZ) {
        if (phase != ONE_PASS || !INDEXED || recording.count == 0) return false;
        if (!queryCullChecked) {
            queryCullChecked = true;
            if (FarQueryCull.ENABLED && FarQueryCull.supported()) queryCull = new FarQueryCull();
        }
        FarQueryCull cull = queryCull;
        if (cull == null || !cull.prepare(recording, recording)) return false;
        for (int i = 0; i < recording.count; i++) {
            if (cull.seenRanges(i) == 0) continue;
            Kept draw = recording.draws.get(i);
            if (draw.fade != drawingFade) fade(draw.fade);
            faces(draw.arena);
            cull.drawSeen(i);
            ranges += cull.seenRanges(i);
        }
        // Two pixels' worth of distance for the pack's jitter, with the faces' own reach past their columns.
        int height = Math.max(1, Minecraft.getInstance().getMainRenderTarget().height);
        double focal = Math.abs(projection.m11());
        float share = grow(projection) * 1.5F + (focal > 0.0 ? (float) (4.0 / (focal * height)) : 0.0F);
        cull.test(new Matrix4f(projection).mul(modelView).translate(shiftX, shiftY, shiftZ), share,
                (float) Math.sqrt(shiftX * shiftX + shiftY * shiftY + shiftZ * shiftZ), dropsNearReach());
        for (int i = 0; i < recording.count; i++) {
            int groups = cull.groups(i);
            if (groups == 0) continue;
            Kept draw = recording.draws.get(i);
            if (draw.fade != drawingFade) fade(draw.fade);
            faces(draw.arena);
            for (int group = 0; group < groups; group++) ranges += cull.drawGroup(i, group);
        }
        end();
        return true;
    }

    private void faces(Arena arena) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + QUAD_UNIT);
        GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, arena.buffer.texture);
        GlStateManager._activeTexture(previousActive);
    }

    /**
     * The first pass of a two-phase depth pre-pass (see {@link FarHiddenCull#TWO_PHASE}), after {@link #begin}: draws
     * the ranges of the recording the last frame's test showed, then ends as {@link #end} does. False, drawing nothing,
     * when there is no such test of this recording; the caller then draws the pre-pass whole.
     */
    boolean playLastShown(Recording recording) {
        int commands = phase == PREPASS && hiddenCull != null && recording.count != 0 ? hiddenCull.lastShown(recording) : 0;
        if (commands == 0) return false;
        playCulled(recording, commands);
        return true;
    }

    /**
     * Between a two-phase pre-pass's passes: the commands of the ranges the first pass left out that the faces it drew
     * don't hide, or 0 when they can't be worked out (the caller then draws every range again: the same depth).
     */
    int restAfterFirst(Recording recording, int faces, int width, int height, Matrix4f modelView, Matrix4f projection,
            float shiftX, float shiftY, float shiftZ) {
        if (hiddenCull == null) return 0;
        secondPass = true;
        return hiddenCull.rest(recording, faces, width, height, new Matrix4f(projection).mul(modelView).translate(shiftX, shiftY, shiftZ), grow(projection));
    }

    /** After {@link #begin}: draws a recording through the indirect commands in {@code commands}, then ends as {@link #end} does. */
    void playCommands(Recording recording, int commands) { playCulled(recording, commands); }

    /** Draws a recording through the indirect commands {@link FarHiddenCull} has culled, then ends as {@link #end} does. */
    private void playCulled(Recording recording, int commands) {
        int bound = GL11C.glGetInteger(GL40C.GL_DRAW_INDIRECT_BUFFER_BINDING);
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, commands);
        long offset = 0;
        for (int i = 0; i < recording.count; i++) {
            Kept draw = recording.draws.get(i);
            if (draw.fade != drawingFade) fade(draw.fade);
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + QUAD_UNIT);
            GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, draw.arena.buffer.texture);
            GlStateManager._activeTexture(previousActive);
            GL43C.glMultiDrawElementsIndirect(GL11C.GL_TRIANGLES, GL11C.GL_UNSIGNED_INT, offset, draw.draws, 20);
            offset += 20L * draw.draws;
            ranges += draw.draws;
        }
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, bound);
        end();
    }

    /**
     * Far terrain's culling of ranges hidden behind others (see {@link FarHiddenCull}), where this GL
     * has it, the faces are drawn by index and the pre-pass draws; null otherwise.
     */
    @Nullable private FarHiddenCull hiddenCull;
    private boolean hiddenCullChecked;

    /**
     * After the depth pre-pass, before the shading pass: leaves out of that pass the ranges of
     * the pre-pass's recording that lie wholly behind the faces it kept. False when it can't.
     */
    boolean cullHidden(Recording recording, int faces, int width, int height, Matrix4f modelView, Matrix4f projection) {
        return cullHidden(recording, faces, width, height, modelView, projection, 0, 0, 0);
    }

    /**
     * The same, for a recording whose boxes are relative to a point (shiftX, shiftY, shiftZ) away
     * from the camera: where the view was last worked out, when it still holds (see FarRenderer).
     */
    boolean cullHidden(Recording recording, int faces, int width, int height, Matrix4f modelView, Matrix4f projection,
            float shiftX, float shiftY, float shiftZ) {
        if (!hiddenCullChecked) {
            hiddenCullChecked = true;
            if (FarHiddenCull.ENABLED && INDEXED && FarHiddenCull.supported()) hiddenCull = new FarHiddenCull();
        }
        if (hiddenCull == null || recording.count == 0) return false;
        return hiddenCull.cull(recording, faces, width, height, new Matrix4f(projection).mul(modelView).translate(shiftX, shiftY, shiftZ), grow(projection));
    }

    /** After the shading pass: its culling was for that pass alone. */
    void cullDone() { if (hiddenCull != null) hiddenCull.done(); }

    private int whiteTexture() {
        if (whiteTexture != 0) return whiteTexture;
        whiteTexture = GL11C.glGenTextures();
        int active = GlStateManager._getActiveTexture();
        int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, whiteTexture);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.ByteBuffer pixel = stack.malloc(4);
            pixel.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, 1, 1, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixel);
        }
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL13C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL13C.GL_CLAMP_TO_EDGE);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, bound);
        GlStateManager._activeTexture(active);
        return whiteTexture;
    }

    private void bind2d(int unit, int texture, boolean packMode) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
        previous2d[unit] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(texture);
        // A pack may leave a sampler object on the unit; the atlas's own filtering is wanted.
        if (packMode) IrisSamplers.unbind(unit);
    }

    private void restore2d(int unit) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(previous2d[unit]);
    }

    private static void bindBuffer(int unit, int texture) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
        GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, texture);
    }

    private void uploadLooks(FarLooks source) {
        // After a rebind every look's pack block id may differ, so all of them go up again. One that
        // lands while this copies leaves looksRebinds behind, and the next frame uploads them all.
        int rebinds = source.rebinds(), from = rebinds == looksRebinds ? looksUploaded : 0;
        int count = source.count();
        looksRebinds = rebinds;
        if (count == from) return;
        looks.ensure(count * 2);
        looks.upload(from * 2, source.copy(from, count));
        looksUploaded = count;
    }

    private FarLooks lookSource;

    void looks(FarLooks source) { lookSource = source; }

    private void uploadLooks() { if (lookSource != null) uploadLooks(lookSource); }

    // Programs -----------------------------------------------------------------------------------

    @Nullable private Program vanillaProgram(int fade) {
        if (ground) return vanillaGroundProgram(fade);
        if (gameProjection != null) return preciseProgram(fade);
        if (vanilla[fade] == null && !vanillaFailed[fade]) {
            String header = version + FarShaders.fade(fade);
            try { vanilla[fade] = Program.link(header + FarShaders.VERTEX, header + FarShaders.FRAGMENT, "far terrain"); }
            catch (IllegalStateException failure) {
                vanillaFailed[fade] = true;
                if (fade == NO_FADE) {
                    EarthPlatformMod.LOGGER.error("Far terrain shader failed to build; far terrain is off", failure);
                    FarTerrainNotices.request(FarTerrainNotice.Reason.SHADER_BUILD);
                }
                else EarthPlatformMod.LOGGER.warn("Far terrain's fade between levels failed to build; levels meet without it", failure);
            }
        }
        return vanilla[fade];
    }

    /** The vanilla program in far terrain's own finer depth (see {@link FarShaders#PRECISE_DEPTH}). */
    @Nullable private Program preciseProgram(int fade) {
        if (precise == null) {
            precise = new Program[3];
            preciseFailed = new boolean[3];
        }
        if (precise[fade] == null && !preciseFailed[fade]) {
            String header = version + FarShaders.PRECISE_DEPTH + FarShaders.fade(fade);
            try { precise[fade] = Program.link(header + FarShaders.VERTEX, header + FarShaders.FRAGMENT, "far terrain in its own depth"); }
            catch (IllegalStateException failure) {
                preciseFailed[fade] = true;
                if (fade == NO_FADE) EarthPlatformMod.LOGGER.warn("Far terrain in its own depth failed to build; it stays in the game's", failure);
            }
        }
        return precise[fade];
    }

    /** Whether the precise program builds, which far terrain needs before it draws in its own depth. */
    boolean preciseReady() { return preciseProgram(NO_FADE) != null; }

    /** Has the draws that follow use far terrain's own finer depth, against this game projection; {@code null} puts them back in the game's. */
    void plainDepth(@Nullable FarPlainDepth own) {
        gameProjection = own == null ? null : own.gameProjection();
        farInverse = own == null ? null : own.inverse();
        gameSteps = own == null ? 0 : FarBlockDepth.steps();
    }

    private boolean precise() { return gameProjection != null && !packMode; }

    void curvature(float value) { curvature = value; }

    void atmosphere(float value) { atmosphere = value; }

    /** The vanilla program drawing only where the game drew none of its blocks (see {@link FarShaders#GROUND}). */
    @Nullable private Program vanillaGroundProgram(int fade) {
        if (vanillaGround[fade] == null && !vanillaGroundFailed[fade]) {
            String header = version + FarShaders.GROUND + FarShaders.fade(fade);
            try { vanillaGround[fade] = Program.link(header + FarShaders.VERTEX, header + FarShaders.FRAGMENT, "far terrain under the game's blocks"); }
            catch (IllegalStateException failure) {
                vanillaGroundFailed[fade] = true;
                if (fade == NO_FADE) EarthPlatformMod.LOGGER.warn("Far terrain that leaves the game's blocks alone failed to build; it may cover them while they load", failure);
            }
        }
        return vanillaGround[fade];
    }

    /**
     * The program for the active pack: its Voxy patch when it has one that builds, else the generic
     * one, jittered for the pack's TAA when it asks for that, and given the pack's uniforms. Rebuilt
     * when the pack or its pipeline changes.
     */
    @Nullable private Program packProgram(@Nullable FarShaders.PackPatch patch, int fade) {
        Object pipeline = ShaderBlocks.IRIS ? FarIrisUniforms.pipeline() : null;
        boolean ownDepth = FarLod.active();
        if (!java.util.Objects.equals(patch, packSource) || pipeline != packPipeline || ownDepth != packOwnDepth) {
            for (int i = 0; i < pack.length; i++) {
                for (Program[] programs : new Program[][] {pack, packNear, packGround, packNearGround}) {
                    if (programs[i] != null) programs[i].close();
                    programs[i] = null;
                }
                packFailed[i] = packNearFailed[i] = packGroundFailed[i] = packNearGroundFailed[i] = false;
                if (prepass[i] != null) prepass[i].close();
                if (shading[i] != null) shading[i].close();
                prepass[i] = shading[i] = null;
                phasedFailed[i] = false;
            }
            packSource = patch;
            packCode = null;
            packPipeline = pipeline;
            packOwnDepth = ownDepth;
            packPatched = patch != null;
            packJittered = true;
        }
        if (near) return nearProgram(patch, fade);
        if (phase != ONE_PASS) return patch == null ? null : phasedProgram(patch, fade);
        if (ground) return groundProgram(patch, fade);
        if (pack[fade] != null || packFailed[fade]) return pack[fade];
        // Every fade builds as the plain program did: the same patch, jittered or not.
        String jitter = packJittered && patch != null && ShaderBlocks.IRIS ? FarIrisUniforms.jitter(patch.taaOffset()) : null;
        String header = version + FarShaders.fade(fade);
        if (packPatched && patch.dh()) {
            // The pack's own vertex shader places far terrain, with whatever jitter the pack gives its terrain.
            pack[fade] = ownDepth && FarLod.dhFits(patch.outputs())
                    ? linkPack(null, FarShaders.dhFragment(version, patch, true, fade, false), "far terrain (shader pack's Distant Horizons program)", header, true, patch)
                    : null;
            if (pack[fade] != null) {
                if (fade == NO_FADE) {
                    packJittered = false;
                    EarthPlatformMod.LOGGER.info("Far terrain uses the shader pack's Distant Horizons terrain program ({} targets)", patch.outputs());
                }
                return pack[fade];
            }
            if (fade != NO_FADE) {
                packFailed[fade] = true;
                EarthPlatformMod.LOGGER.warn("Far terrain's fade between levels does not build with the shader pack; levels meet without it");
                return null;
            }
            packPatched = false;
            EarthPlatformMod.LOGGER.warn("The shader pack's Distant Horizons terrain program does not build for far terrain; using plain colors");
            // From the next frame far terrain draws as under a pack with no support for it, in the game's own depth.
            if (ShaderBlocks.IRIS) FarDhPack.failed(patch);
        } else if (packPatched && patch.terrain()) {
            // The pack's own solid terrain program draws into the already-bound G-buffer targets (see FarTerrainPack).
            pack[fade] = linkPack(null, FarShaders.terrainFragment(version, patch, fade, false),
                    "far terrain (shader pack's terrain program)", header, true, patch);
            if (pack[fade] != null) {
                if (fade == NO_FADE) {
                    packJittered = false;
                    EarthPlatformMod.LOGGER.info("Far terrain uses the shader pack's solid terrain program ({} targets)", patch.outputs());
                }
                return pack[fade];
            }
            if (fade != NO_FADE) {
                packFailed[fade] = true;
                EarthPlatformMod.LOGGER.warn("Far terrain's fade between levels does not build with the shader pack; levels meet without it");
                return null;
            }
            packPatched = false;
            EarthPlatformMod.LOGGER.warn("The shader pack's solid terrain program does not build for far terrain; using plain colors");
            if (ShaderBlocks.IRIS) FarTerrainPack.failed(patch);
        } else if (packPatched) {
            pack[fade] = linkPack(jitter, FarShaders.packFragment(version, packCode(patch), ownDepth, fade), "far terrain (shader pack)", header, packSamplers);
            if (pack[fade] != null) {
                if (fade == NO_FADE) {
                    packJittered = pack[fade].jittered;
                    EarthPlatformMod.LOGGER.info("Far terrain uses the shader pack's Voxy fragment code{}", packJittered ? ", jittered for its TAA" : "");
                }
                return pack[fade];
            }
            if (fade != NO_FADE) {
                packFailed[fade] = true;
                EarthPlatformMod.LOGGER.warn("Far terrain's fade between levels does not build with the shader pack; levels meet without it");
                return null;
            }
            packPatched = false;
            EarthPlatformMod.LOGGER.warn("The shader pack's Voxy fragment code does not build for far terrain; drawing it with the pack's terrain program from the next frame");
            // Plain colours in the pack's targets would read as its encoded data (purple and green noise); its terrain program writes them as the pack expects.
            ShaderBlocks.voxyFailed(patch);
        }
        pack[fade] = linkPack(jitter, header + FarShaders.PACK_FALLBACK, "far terrain (plain, shader pack)", header, false);
        if (pack[fade] == null) {
            packFailed[fade] = true;
            if (fade == NO_FADE) {
                EarthPlatformMod.LOGGER.error("Far terrain shader failed to build");
                FarTerrainNotices.request(FarTerrainNotice.Reason.SHADER_BUILD);
            }
        } else if (fade == NO_FADE) {
            packJittered = pack[fade].jittered;
        }
        return pack[fade];
    }

    /**
     * The pack's program for far terrain inside the game's blocks' reach while it has its own depth
     * (see {@link FarShaders#packFragment}): built only once the main one is, from the same patch.
     */
    @Nullable private Program nearProgram(@Nullable FarShaders.PackPatch patch, int fade) {
        Program[] programs = ground ? packNearGround : packNear;
        boolean[] failed = ground ? packNearGroundFailed : packNearFailed;
        if (programs[fade] != null || failed[fade]) return programs[fade];
        boolean keep = ground;
        near = ground = false;
        Program main = packProgram(patch, fade);
        near = true;
        ground = keep;
        if (main == null || patch == null || !packPatched || !packOwnDepth) { failed[fade] = true; return null; }
        String jitter = main.jittered && ShaderBlocks.IRIS ? FarIrisUniforms.jitter(patch.taaOffset()) : null;
        programs[fade] = patch.dh()
                // In the game's own depth a Distant Horizons program has no place; the pack's own terrain program, as under a pack with no far terrain support.
                ? dhNearProgram(fade)
                : linkPack(jitter, FarShaders.packNearFragment(version, packCode(patch), fade, ground),
                ground ? "far terrain near by, under the game's blocks (shader pack)" : "far terrain near by (shader pack)", version + FarShaders.fade(fade), packSamplers);
        if (programs[fade] == null) {
            failed[fade] = true;
            if (ground) EarthPlatformMod.LOGGER.warn("Far terrain near by that leaves the game's blocks alone does not build with the shader pack; it may cover them while they load");
            else EarthPlatformMod.LOGGER.warn("Far terrain near by does not build with the shader pack; it is left out until the game's blocks load");
        }
        return programs[fade];
    }

    /**
     * Far terrain inside the game's blocks' reach under a pack's Distant Horizons program: drawn with
     * the pack's solid terrain program into the terrain targets the game's blocks go to, as the
     * blocks themselves would be. Plain colours only when the pack has no such program that builds:
     * a pack keeps encoded data in those targets (Photon's normals and materials in colortex1, say),
     * so a plain colour there reads as purple and green noise.
     */
    @Nullable private Program dhNearProgram(int fade) {
        FarShaders.PackPatch terrain = ShaderBlocks.terrainPatch();
        String header = version + (ground ? FarShaders.GROUND : "") + FarShaders.fade(fade);
        if (terrain != null) {
            Program program = linkPack(null, FarShaders.terrainFragment(version, terrain, fade, ground, true),
                    "far terrain near by (shader pack's terrain program)", header, true, terrain);
            if (program != null) return program;
            EarthPlatformMod.LOGGER.warn("The shader pack's terrain program does not build for far terrain near by; using plain colors there");
        }
        return linkPack(null, FarShaders.dhNearFragment(header), "far terrain near by (plain, shader pack)", version + FarShaders.fade(fade), false);
    }

    /**
     * The one-pass program drawing only where the game drew none of its blocks (see
     * {@link FarShaders#GROUND}), for far terrain in the game's own depth: built once the plain one
     * is, from the same patch or the same plain colours, and jittered alike.
     */
    @Nullable private Program groundProgram(@Nullable FarShaders.PackPatch patch, int fade) {
        if (packGround[fade] != null || packGroundFailed[fade]) return packGround[fade];
        ground = false;
        Program main = packProgram(patch, fade);
        ground = true;
        if (main == null) { packGroundFailed[fade] = true; return null; }
        String jitter = main.jittered && patch != null && ShaderBlocks.IRIS ? FarIrisUniforms.jitter(patch.taaOffset()) : null;
        String header = version + FarShaders.GROUND + FarShaders.fade(fade);
        packGround[fade] = packPatched && patch != null && patch.dh()
                ? linkPack(null, FarShaders.dhFragment(version, patch, packOwnDepth, fade, true), "far terrain under the game's blocks (shader pack's Distant Horizons program)",
                        header, true, patch)
                : packPatched && patch != null && patch.terrain()
                ? linkPack(null, FarShaders.terrainFragment(version, patch, fade, true), "far terrain under the game's blocks (shader pack's terrain program)",
                        header, true, patch)
                : packPatched && patch != null
                ? linkPack(jitter, FarShaders.packFragment(version, packCode(patch), packOwnDepth, fade, true), "far terrain under the game's blocks (shader pack)",
                        header, packSamplers)
                : linkPack(jitter, header + FarShaders.PACK_FALLBACK, "far terrain under the game's blocks (plain, shader pack)", header, false);
        if (packGround[fade] == null) {
            packGroundFailed[fade] = true;
            if (fade == NO_FADE) EarthPlatformMod.LOGGER.warn("Far terrain that leaves the game's blocks alone does not build with the shader pack; it may cover them while they load");
        }
        return packGround[fade];
    }

    /** Additional targets are safe to draw into only if the Voxy program linked. */
    java.util.List<Integer> voxyDrawBuffers(@Nullable FarShaders.PackPatch patch) {
        if (patch == null || patch.opaqueDrawBuffers().size() < 2) return java.util.List.of();
        boolean wasNear = near, wasGround = ground;
        near = ground = false;
        try {
            return packProgram(patch, NO_FADE) != null && packPatched ? patch.opaqueDrawBuffers() : java.util.List.of();
        } finally {
            near = wasNear;
            ground = wasGround;
        }
    }

    /** Whether the pack's Voxy code builds; once it fails, every fade uses the plain colours too. */
    private boolean packPatched;

    /** Links a pack program, jittered when {@code jitter} builds, and finds the pack's uniforms in it. */
    @Nullable private Program linkPack(@Nullable String jitter, String fragment, String name, String header, boolean samplers) {
        return linkPack(jitter, fragment, name, header, samplers, null);
    }

    /** The same; with a custom vertex {@code patch} (Distant Horizons or solid terrain), the pack's own vertex shader runs after far terrain's. */
    @Nullable private Program linkPack(@Nullable String jitter, String fragment, String name, String header, boolean samplers,
            @Nullable FarShaders.PackPatch custom) {
        Program program = null;
        if (custom != null && custom.dh()) {
            try { program = Program.link(FarShaders.dhVertex(header, custom), fragment, name); program.dh = true; }
            catch (IllegalStateException failure) {
                EarthPlatformMod.LOGGER.warn("Could not build {}", name, failure);
                return null;
            }
        } else if (custom != null && custom.terrain()) {
            try { program = Program.link(FarShaders.terrainVertex(header, custom), fragment, name); program.terrain = true; }
            catch (IllegalStateException failure) {
                EarthPlatformMod.LOGGER.warn("Could not build {}", name, failure);
                return null;
            }
        }
        if (program == null && jitter != null) {
            try { program = Program.link(FarShaders.packVertex(header, jitter), fragment, name); program.jittered = true; }
            catch (IllegalStateException failure) {
                EarthPlatformMod.LOGGER.warn("The shader pack's TAA jitter does not build for far terrain; far terrain goes without it", failure);
            }
        }
        if (program == null) {
            try { program = Program.link(FarShaders.packVertex(header, null), fragment, name); }
            catch (IllegalStateException failure) {
                EarthPlatformMod.LOGGER.warn("Could not build {}", name, failure);
                return null;
            }
        }
        if (ShaderBlocks.IRIS) {
            try { program.irisUniforms = FarIrisUniforms.create(program.id, name, samplers); }
            catch (FarIrisUniforms.TooManySamplers full) {
                EarthPlatformMod.LOGGER.warn("Shader pack {}: its code for far terrain reads more textures than are left for far terrain ({}); far terrain uses plain colours",
                        net.irisshaders.iris.Iris.getCurrentPackName(), full.getMessage());
                program.close();
                return null;
            }
        }
        return program;
    }

    /**
     * The pack's Voxy code as it is spliced into far terrain's programs: with declarations of the
     * uniforms and samplers its {@code voxy.json} lists that it reads without declaring, as Voxy
     * declares them for it (see {@link FarShaders#voxyDeclarations}). Nothing is added to code
     * that declares its own or reads none, such as Photon's. Worked out once per pack.
     */
    private String packCode(FarShaders.PackPatch patch) {
        if (packCode != null) return packCode;
        String declarations = "";
        packSamplers = false;
        if (ShaderBlocks.IRIS && (!patch.uniforms().isEmpty() || !patch.samplers().isEmpty())) {
            declarations = FarShaders.voxyDeclarations(patch.fragment(), patch.uniforms(), FarIrisUniforms.types(patch.uniforms()), patch.samplers());
            packSamplers = !FarShaders.declaredSamplers(patch.fragment(), patch.samplers()).isEmpty();
        }
        packCode = declarations + patch.fragment();
        return packCode;
    }

    @Nullable private String packCode;
    /** Whether {@link #packCode} declares samplers of the pack's, which its programs then bind as Iris does. */
    private boolean packSamplers;

    void close() {
        RenderSystem.assertOnRenderThread();
        for (Arena arena : arenas) arena.close();
        arenas.clear();
        columns.close();
        grids.close();
        looks.close();
        for (Program[] programs : new Program[][] {vanilla, precise, pack, packNear, vanillaGround, packGround, packNearGround})
            if (programs != null) for (Program program : programs) if (program != null) program.close();
        for (Program program : prepass) if (program != null) program.close();
        for (Program program : shading) if (program != null) program.close();
        if (hiddenCull != null) { hiddenCull.close(); hiddenCull = null; }
        if (queryCull != null) { queryCull.close(); queryCull = null; }
        GL30C.glDeleteVertexArrays(vao);
        if (indices != 0) GL15C.glDeleteBuffers(indices);
        if (whiteTexture != 0) { GL11C.glDeleteTextures(whiteTexture); whiteTexture = 0; }
    }

    /** A linked program and its uniform locations. */
    private static final class Program {
        final int id;
        private final Map<String, Integer> locations = new java.util.HashMap<>();
        /** The shader pack's uniforms; only ever set with Iris, so FarIrisUniforms never loads without it. */
        @Nullable FarIrisUniforms irisUniforms;
        boolean jittered;
        /** Whether this is a pack's Distant Horizons program, which takes its matrices under Iris's names. */
        boolean dh;
        /** Whether this is a pack's solid terrain program (see {@link FarTerrainPack}), which takes Iris's vanilla terrain uniforms. */
        boolean terrain;

        private Program(int id) { this.id = id; }

        int location(String name) { return locations.computeIfAbsent(name, key -> GL20C.glGetUniformLocation(id, key)); }

        static Program link(String vertexSource, String fragmentSource, String name) {
            return new Program(GlShaders.link(vertexSource, fragmentSource, name));
        }

        void close() {
            if (irisUniforms != null) irisUniforms.close();
            GL20C.glDeleteProgram(id);
        }
    }

    /**
     * A GL buffer seen by shaders as a buffer texture of 16-byte texels, with a copy of its contents
     * kept here: it grows by uploading that copy into a bigger buffer. Copying on the GPU with
     * glCopyBufferSubData did nothing on Apple's OpenGL ("gldCopyBufferSubData: NEEDS
     * IMPLEMENTATION" in the log), so once the column table outgrew its first size every far column
     * read zeros or junk for its place and scale and drew as stretched, slanted sheets.
     */
    private static final class TextureBuffer {
        final int format;
        int buffer, texture, capacity;
        /** What the buffer holds, for one that grows; null for a fixed-size one (the face arenas). */
        @Nullable private int[] contents;

        TextureBuffer(int format, int capacity, boolean grows) {
            this.format = format;
            this.capacity = capacity;
            if (grows) contents = new int[capacity * 4];
            buffer = GL15C.glGenBuffers();
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, buffer);
            GL15C.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, capacity * 16L, GL15C.GL_DYNAMIC_DRAW);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
            texture = GL11C.glGenTextures();
            attach();
        }

        private void attach() {
            int active = GlStateManager._getActiveTexture();
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + QUAD_UNIT);
            GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, texture);
            GL31C.glTexBuffer(GL31C.GL_TEXTURE_BUFFER, format, buffer);
            GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, 0);
            GlStateManager._activeTexture(active);
        }

        void ensure(int texels) {
            if (texels <= capacity) return;
            if (contents == null) throw new IllegalStateException("A fixed-size far buffer cannot grow");
            int grown = Math.max(texels, capacity * 2);
            contents = Arrays.copyOf(contents, grown * 4);
            int bigger = GL15C.glGenBuffers();
            IntBuffer ints = MemoryUtil.memAllocInt(contents.length);
            try {
                ints.put(contents).flip();
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, bigger);
                GL15C.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, ints, GL15C.GL_DYNAMIC_DRAW);
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
            } finally {
                MemoryUtil.memFree(ints);
            }
            GL15C.glDeleteBuffers(buffer);
            buffer = bigger;
            capacity = grown;
            attach();
        }

        /** A copy of one texel's ints, of a buffer that grows. */
        int[] texel(int texel) { return Arrays.copyOfRange(contents, texel * 4, texel * 4 + 4); }

        /** Writes ints starting at a texel. */
        void upload(int texel, int[] data) {
            IntBuffer ints = MemoryUtil.memAllocInt(data.length);
            try {
                ints.put(data).flip();
                if (contents != null) System.arraycopy(data, 0, contents, texel * 4, data.length);
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, buffer);
                GL15C.glBufferSubData(GL31C.GL_COPY_WRITE_BUFFER, texel * 16L, ints);
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
            } finally {
                MemoryUtil.memFree(ints);
            }
        }

        /** Uploads texels first up to end from what a buffer that grows holds. */
        void uploadRange(int first, int end) {
            IntBuffer ints = MemoryUtil.memAllocInt((end - first) * 4);
            try {
                ints.put(contents, first * 4, (end - first) * 4).flip();
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, buffer);
                GL15C.glBufferSubData(GL31C.GL_COPY_WRITE_BUFFER, first * 16L, ints);
                GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
            } finally {
                MemoryUtil.memFree(ints);
            }
        }

        void close() {
            GL11C.glDeleteTextures(texture);
            GL15C.glDeleteBuffers(buffer);
        }
    }

    /** One buffer texture of faces, with indexed free ranges and its queued draws. */
    static final class Arena {
        final TextureBuffer buffer;
        private final FarArenaRanges free;
        /**
         * Queued ranges: first face and face count, and the box of the columns in each (six floats, from the camera). Plain
         * arrays: a direct buffer checked its bounds and memory session on every one of the many reads and writes a frame.
         */
        int[] firsts = new int[1024], counts = new int[1024];
        float[] boxes = new float[1024 * 6];
        /** The widest column in each queued range, in blocks, which {@link FarQueryCull} grows its box by. */
        float[] reaches = new float[1024];
        /** The box of the column whose ranges are queued next (see {@link FarGpu#add}). */
        private float boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxY, boxMaxZ, boxReach;
        /** The same ranges as the multi-draw takes them: corner counts, and where each range starts. */
        private IntBuffer drawCounts = MemoryUtil.memAllocInt(1024), drawStarts = MemoryUtil.memAllocInt(1024);
        private PointerBuffer offsets = MemoryUtil.memAllocPointer(1024);
        int draws;

        Arena(int quads) {
            buffer = new TextureBuffer(GL30C.GL_RGBA32UI, quads, false);
            free = new FarArenaRanges(quads, INDEXED_ALLOCATOR);
        }

        @Nullable FarArenaRanges.Allocation allocate(int size) { return free.allocate(size); }

        void release(FarArenaRanges.Allocation range) { free.release(range); }

        void clearDraws() { draws = 0; }

        void box(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
            boxMinX = minX; boxMinY = minY; boxMinZ = minZ;
            boxMaxX = maxX; boxMaxY = maxY; boxMaxZ = maxZ;
            boxReach = Math.max(maxX - minX, maxZ - minZ);
        }

        /** Queues a range of faces. */
        void queue(int first, int count) {
            // Right after the last range, as the next column's faces often are: one longer range.
            if (!SPLIT_RANGES && draws > 0 && firsts[draws - 1] + counts[draws - 1] == first
                    && (!INDEXED || counts[draws - 1] + count <= INDEX_QUADS)) {
                counts[draws - 1] += count;
                int at = (draws - 1) * 6;
                float[] box = boxes;
                box[at] = Math.min(box[at], boxMinX);
                box[at + 1] = Math.min(box[at + 1], boxMinY);
                box[at + 2] = Math.min(box[at + 2], boxMinZ);
                box[at + 3] = Math.max(box[at + 3], boxMaxX);
                box[at + 4] = Math.max(box[at + 4], boxMaxY);
                box[at + 5] = Math.max(box[at + 5], boxMaxZ);
                reaches[draws - 1] = Math.max(reaches[draws - 1], boxReach);
                return;
            }
            // An indexed range reaches only as far as the quad indices do.
            while (INDEXED && count > INDEX_QUADS) {
                queue(first, INDEX_QUADS);
                first += INDEX_QUADS;
                count -= INDEX_QUADS;
            }
            if (draws == firsts.length) {
                firsts = java.util.Arrays.copyOf(firsts, draws * 2);
                counts = java.util.Arrays.copyOf(counts, draws * 2);
                boxes = java.util.Arrays.copyOf(boxes, draws * 12);
                reaches = java.util.Arrays.copyOf(reaches, draws * 2);
            }
            firsts[draws] = first;
            counts[draws] = count;
            int at = draws * 6;
            float[] box = boxes;
            box[at] = boxMinX;
            box[at + 1] = boxMinY;
            box[at + 2] = boxMinZ;
            box[at + 3] = boxMaxX;
            box[at + 4] = boxMaxY;
            box[at + 5] = boxMaxZ;
            reaches[draws] = boxReach;
            draws++;
        }

        /** Draws the queued ranges in one multi-draw, with the far program and this arena's faces bound. */
        void draw() {
            if (drawCounts.capacity() < draws) {
                drawCounts = MemoryUtil.memRealloc(drawCounts, firsts.length);
                drawStarts = MemoryUtil.memRealloc(drawStarts, firsts.length);
                offsets = MemoryUtil.memRealloc(offsets, firsts.length);
            }
            drawCounts.clear().limit(draws);
            drawStarts.clear().limit(draws);
            for (int i = 0; i < draws; i++) {
                drawCounts.put(i, counts[i] * 6);
                // Indexed, a range's corners count from its first face's (gl_VertexID adds the base); else its six per face.
                drawStarts.put(i, INDEXED ? firsts[i] * 4 : firsts[i] * 6);
            }
            if (INDEXED) {
                offsets.clear().limit(draws);
                for (int i = 0; i < draws; i++) offsets.put(i, 0L);
                GL32C.glMultiDrawElementsBaseVertex(GL11C.GL_TRIANGLES, drawCounts, GL11C.GL_UNSIGNED_INT, offsets, drawStarts);
            }
            else GL14C.glMultiDrawArrays(GL11C.GL_TRIANGLES, drawStarts, drawCounts);
        }

        void close() {
            buffer.close();
            MemoryUtil.memFree(drawCounts);
            MemoryUtil.memFree(drawStarts);
            MemoryUtil.memFree(offsets);
        }
    }

    /** Only loaded with Iris: keeps Iris's record of bound sampler objects right. */
    private static final class IrisSamplers {
        static void unbind(int unit) {
            if (ShaderBlocks.IRIS) net.irisshaders.iris.gl.IrisRenderSystem.bindSamplerToUnit(unit, 0);
        }
    }
}
