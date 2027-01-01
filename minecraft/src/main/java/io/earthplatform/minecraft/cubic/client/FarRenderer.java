package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.NamedThreads;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.Timings;
import io.earthplatform.minecraft.cubic.ViewOrder;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.far.FarWorkers;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import io.earthplatform.minecraft.cubic.mixin.FrustumAccess;
import io.earthplatform.minecraft.diagnostics.BuildInfo;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.diagnostics.PerfFailures;
import io.earthplatform.minecraft.platform.Platform;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongPredicate;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.annotation.Nullable;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;

/**
 * Draws the voxel pyramid beyond the streamed cubes, the way Voxy does: columns of voxel
 * sections from the server, meshed on workers into 16-byte faces and drawn by the far terrain's
 * own shader, a multi-draw per buffer of faces (see {@link FarGpu}). With a shader pack the faces
 * go through the pack's Voxy fragment code, so the pack lights them as it lights Voxy's terrain.
 * Voxels whose cubes the client already draws are left out. Water keeps the block format and the
 * pack's own water shader.
 */
public final class FarRenderer {
    /**
     * Distance to the nearest edge of the coarsest level's square, as the frames being drawn use
     * it: read from {@link Far#reach} once a client tick (see {@link #tick}), between frames, so
     * the fog, the depth range, the shaders' edge and a pack's LOD distance all change together
     * when the far distance is changed while playing.
     */
    private static volatile float reach = Far.reach();
    /**
     * Where the haze over low ground ends, in meters: by default just inside the far view's edge,
     * so everything drawn stays clear and the haze only hides where the terrain stops. It no longer
     * follows the old 23 km plains haze. {@code -Dearthplatform.far.visibility} sets a real-world
     * visibility instead, in meters (about 20 to 50 km in humid air, 100 km and more in dry western
     * air), never past the edge. The levels beyond still show what rises above the haze (see
     * {@link FarShaders}), so distant mountains stand clear.
     */
    private static final float SET_VISIBILITY = Math.max(5_000.0F, Float.parseFloat(System.getProperty("earthplatform.far.visibility", "1e9")));

    private static float visibility() { return Math.min(edge(), SET_VISIBILITY); }

    /** Where far terrain fades out, just inside the coarsest square's nearest edge, in blocks. */
    static float edge() { return 0.95F * reach; }

    /** True when the haze sits at the far view's edge, which is in blocks, not ground meters. */
    public static boolean hazeAtEdge() { return SET_VISIBILITY >= edge(); }

    /**
     * Haze distances in blocks where a block is a meter, as at an Earth world's home latitude; see
     * {@link #hazeScale}. At the edge the haze starts thin at 70% of the way out; a set visibility
     * starts it a quarter of the way out.
     */
    public static float fogStart() { return (hazeAtEdge() ? 0.7F : 0.25F) * visibility(); }

    public static float fogEnd() { return visibility(); }

    /** The far plane of far terrain's depth range, which covers the coarsest square's corners. */
    public static float depthFar() { return 2.0F * reach; }

    /** Most recent vertical span of loaded far columns, used by {@link #viewDepthFar} so extreme altitudes never far-clip. */
    private static volatile double groundMinY = -64.0, groundMaxY = 320.0;

    /**
     * Far clip plane covering the far terrain square's corners at vertical separation {@code verticalSpan}.
     * Equals {@link #depthFar()} at ordinary altitudes and expands smoothly once the camera flies so high
     * (or deep) that terrain corners would otherwise lie past {@code 2 * reach}.
     */
    public static float depthFarForAltitude(double verticalSpan) {
        float base = depthFar();
        if (!Double.isFinite(verticalSpan) || verticalSpan <= 0.0) return base;
        double corner = Math.hypot(1.42 * reach, verticalSpan) * 1.15;
        return (float) Math.max(base, corner);
    }

    /** Far clip plane for the camera at {@code camY}, ensuring terrain stays inside the frustum at arbitrary altitudes. */
    public static float viewDepthFar(double camY) {
        if (!Double.isFinite(camY)) return depthFar();
        double span = Math.max(Math.abs(camY - groundMinY), Math.abs(camY - groundMaxY));
        return depthFarForAltitude(span);
    }

    /**
     * Conservative omnidirectional depth bounds {@code out[0] = clearance, out[1] = farPlane} across all
     * walked columns for {@link FarLod#beginPass} before shader-pack per-frame uniforms are evaluated.
     */
    void altitudeDepthRange(double camX, double camY, double camZ, double[] out) {
        double minDist = Double.POSITIVE_INFINITY, maxDist = 0.0;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int w = 0; w < walkCount; w++) {
            int i = walkOrder[w];
            if (!drawnAny[i]) continue;
            int box = i * 6;
            double x0 = drawnBoxes[box], y0 = drawnBoxes[box + 1], z0 = drawnBoxes[box + 2];
            double x1 = drawnBoxes[box + 3], y1 = drawnBoxes[box + 4], z1 = drawnBoxes[box + 5];
            if (y0 < minY) minY = y0;
            if (y1 > maxY) maxY = y1;
            double dx = camX < x0 ? x0 - camX : (camX > x1 ? camX - x1 : 0.0);
            double dy = camY < y0 ? y0 - camY : (camY > y1 ? camY - y1 : 0.0);
            double dz = camZ < z0 ? z0 - camZ : (camZ > z1 ? camZ - z1 : 0.0);
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < minDist) minDist = d;
            double fx = Math.max(Math.abs(camX - x0), Math.abs(camX - x1));
            double fy = Math.max(Math.abs(camY - y0), Math.abs(camY - y1));
            double fz = Math.max(Math.abs(camZ - z0), Math.abs(camZ - z1));
            double f = Math.sqrt(fx * fx + fy * fy + fz * fz);
            if (f > maxDist) maxDist = f;
        }
        if (Double.isFinite(minY) && Double.isFinite(maxY)) {
            groundMinY = minY;
            groundMaxY = maxY;
        }
        out[0] = Double.isFinite(minDist) ? Math.max(0.0, minDist - 256.0) : 0.0;
        out[1] = Math.max(viewDepthFar(camY), maxDist * 1.15);
    }

    /**
     * The coarsest level's half-width in its columns, as this renderer plans and walks with it: read
     * from {@link Far#outer()} with {@link #reach}.
     */
    private int outer = Far.outer();
    /**
     * Levels drawn with block textures; coarser ones use each face's average colour, which is what
     * a texture blurs to at that distance anyway and stays steady when the camera moves.
     */
    private static final int TEXTURED_LEVELS = Integer.getInteger("earthplatform.far.textured", Far.MAX_LEVEL);
    /** Whether a level's faces carry textures: the levels from 1 up to {@link #TEXTURED_LEVELS}, and always level 0, a zoomed view's blocks. */
    static boolean textured(int level) { return level < Far.MIN_LEVEL || level <= TEXTURED_LEVELS; }
    /**
     * Whether a level fades into the next coarser one over the coarser level's outer ring of
     * middle columns (see {@link FarShaders#fade}), rather than meeting it at a seam.
     */
    private static final boolean FADE = !"false".equals(System.getProperty("earthplatform.far.fade"));
    /**
     * Whether a shader pack also gets that fade over the ring. Off: the two levels there are different surfaces, each
     * drawn at some of the pixels, and a pack's screen-space shadows and ambient occlusion read the depth between
     * them as holes, which lays a dark band where the levels meet. {@code true} turns it on again, for comparing.
     */
    private static final boolean BAND_FADE = Boolean.getBoolean("earthplatform.far.bandFade");
    /** The ring is for a pack jittered for its TAA, which blends the dither; without a pack the levels never had it. */
    static boolean bandFades(boolean pack, boolean jittered) { return bandFades(BAND_FADE, FADE, pack, jittered); }
    static boolean bandFades(boolean asked, boolean fade, boolean pack, boolean jittered) { return asked && fade && pack && jittered; }
    /** Whether this frame's levels fade into each other over a ring, or meet at a seam (see {@link #drawColumns}). */
    private boolean bandFade;
    /** How long each level's fades last at the camera's speed. */
    private final FarFade fadeLength = new FarFade();
    private static final int PLAN_TICKS = 10, MASK_TICKS = 4, RETRY_TICKS = 200, KEEP_TICKS = 1200, MAX_COLUMNS = 8000,
            FIRST_SETTLE_TICKS = 0, SETTLE_TICKS = 3, NEIGHBOUR_SETTLE_TICKS = 8, HIDDEN_SETTLE_TICKS = 40, MESHES_IN_FLIGHT = FarFlightPace.FLOOR;
    /** Speeds only elytra and the jet stream reach, in blocks a second. */
    static final double FAST_BLOCKS_PER_SECOND = 200, JET_BLOCKS_PER_SECOND = 800;
    /** The finest level at jet stream speed: 64-block voxels, as before the far levels reached farther. */
    private static final int JET_LEVEL = 6;
    private static final long UPLOAD_NANOS = 3_000_000L;
    /** Bytes of far meshes uploaded per frame after the first, {@code -Dearthplatform.far.uploadKb} (default 8192 KiB). */
    static final long UPLOAD_BYTES = Math.max(64, Integer.getInteger("earthplatform.far.uploadKb", 8192)) * 1024L;
    /** Chunk size per GPU upload slice in bytes ({@code -Dearthplatform.far.uploadSliceKb}, default 64 KiB). */
    private static final int UPLOAD_SLICE_BYTES = Math.clamp(Integer.getInteger("earthplatform.far.uploadSliceKb", 64), 1, 256) * 1024;
    /**
     * Milliseconds the render thread spends putting far columns and stand-ins received into the world for every client
     * tick's time (50 ms), {@code -Dearthplatform.far.decodeMs}: earned by time and spread over the frames (see
     * {@link FarInstallBudget}), not spent at once.
     */
    private static final long DECODE_NANOS = Math.max(1L, Long.getLong("earthplatform.far.decodeMs", 8L)) * 1_000_000L;
    /** Ticks between plans while a zoomed view pans (see {@link FarPlanDebounce}), {@code -Dearthplatform.far.zoomPlanTicks}. */
    static final int ZOOM_PLAN_TICKS = Math.clamp(Integer.getInteger("earthplatform.far.zoomPlanTicks", 3), 1, PLAN_TICKS);
    /**
     * Columns asked of the server and not yet back. Kept short so the server's queue always holds
     * what the player wants most now: with every missing column asked for at once, a walk or a turn
     * left thousands queued in the old order, and the view in front waited behind them.
     */
    private static final int IN_FLIGHT = Integer.getInteger("earthplatform.far.inFlight", 512);
    /**
     * The most asked for at once when the server keeps up (see {@link FarRequestWindow}), {@code
     * -Dearthplatform.far.mostInFlight}; setting {@code earthplatform.far.inFlight} keeps it at that number as before.
     */
    private static final int MOST_IN_FLIGHT = System.getProperty("earthplatform.far.inFlight") != null ? IN_FLIGHT
            : Math.clamp(Integer.getInteger("earthplatform.far.mostInFlight", 4096), IN_FLIGHT, 16384);
    private final FarRequestWindow inFlight = new FarRequestWindow(IN_FLIGHT, MOST_IN_FLIGHT);
    /** Far mesher threads: {@code clamp(cores / 2, 2, 12)}, or {@code -Dearthplatform.far.meshThreads}. */
    private static final int MESH_THREADS = Math.clamp(Integer.getInteger("earthplatform.far.meshThreads",
            Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 12)), 1, 16);
    private static final ExecutorService MESHER = Executors.newFixedThreadPool(MESH_THREADS,
            NamedThreads.numbered("Earth far mesher", Thread.NORM_PRIORITY - 1));

    /** An Earth world's metres per block at the equator, or 0 until the server says. */
    private volatile double metresPerBlock;
    private volatile @Nullable GlobeProjection projection;
    private final ClientCubeWorld world;
    private final Registry<Biome> biomes;
    private final FarTextureArray textureArray = new FarTextureArray();
    private final FarFaces faces = new FarFaces(textureArray);
    private final FarLooks looks = new FarLooks();
    @Nullable private FarGpu gpu;
    private final PoseStack patchPose = new PoseStack();
    /** Every column's water, in shared buffers (see {@link FarWaterBuffers}). */
    private final FarWaterBuffers waterBuffers = new FarWaterBuffers();
    /** Reusable packed (bufferId, region, index) sort buffer for depth-only far-water passes (beginDeepen/endWater). */
    private long[] waterDepthOrder = new long[256];
    /** Reusable 16 km region buckets for batched back-to-front far-water colour draws (zero per-frame heap churn). */
    private final WaterRegionBuckets waterRegionBuckets = new WaterRegionBuckets();
    private boolean unsupported;
    private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();
    /**
     * Far terrain without a pack in its own finer depth, so its faces and the clouds clip against
     * each other cleanly at any zoom (see {@link FarPlainDepth}): not with {@code -Dearthplatform.far.plainDepth=false}.
     */
    private static final boolean PLAIN_DEPTH = !"false".equals(System.getProperty("earthplatform.far.plainDepth"));
    @Nullable private FarPlainDepth plainDepth;
    private final double[] sceneDepthBounds = new double[2];
    /**
     * Opt-in real-cube zoom patch ({@code -Dearthplatform.zoom.cubes.patch=true}); defaults false so both plain mode
     * and shader packs use full-frustum ray-occluded {@link FarZoom} Level-0 blocks without circular cutout masks.
     */
    static final boolean ZOOM_PATCH = ZoomCubes.ENABLED && Boolean.getBoolean("earthplatform.zoom.cubes.patch");
    /** Zoom cubes (see {@link ZoomPatch}): created only when {@link #ZOOM_PATCH} is enabled. */
    @Nullable private final ZoomPatch patch;
    /** Whether the zoom patch drew in the current level pass, and which pass that was. */
    private boolean patchDraws;
    private int patchDrawsPass = -1;
    /** The level pass whose far terrain drew in {@link #plainDepth}, or -1. */
    private int plainDepthPass = -1;
    /** This frame's Earth curve (see {@link EarthView}), and the one the view was culled for: the most the camera's height can bring, or none. */
    private float curvature, cullCurvature;
    /** Whether the camera cruises high over the ground, and smoothing reaches down to {@link FarAtmosphere#FIRST_SMOOTH}. */
    private boolean cruising;
    private final Long2IntOpenHashMap requested = new Long2IntOpenHashMap();
    /** When each column was asked for, still in {@link #requested} or not. */
    private final FarAsks asks = new FarAsks();
    /** How columns held are asked for again. */
    private final FarChecks checks = new FarChecks(() -> io.earthplatform.minecraft.platform.ClientPlatform.INSTANCE.canSendToServer(CubePayloads.FarCheck.TYPE),
            io.earthplatform.minecraft.platform.Loader.INSTANCE.isModLoaded("flashback") || io.earthplatform.minecraft.platform.Loader.INSTANCE.isModLoaded("replaymod"));
    /** Keys asked for that brought nothing back, which share half the window (see {@link FarUnanswered}). */
    private final FarUnanswered unanswered = new FarUnanswered();
    /**
     * Whether the server sends quick stand-ins for the coarsest levels' columns (see
     * {@link CubePayloads.FarPreviewRequest}), and when each was last asked for.
     */
    private boolean previewsOffered;
    private final Long2IntOpenHashMap previewsAsked = new Long2IntOpenHashMap();
    /** Every request for a stand-in, for as long as an answer may be on its way: it may be the real column. */
    private final FarAsks standInAsks = new FarAsks();
    /** Set to plan at the next tick rather than the next turn of {@link #PLAN_TICKS}; true on join for 0-tick first plan. */
    private boolean planNow = true;
    /** Last position, look, and settings that launched a plan, to trigger immediate replan on join/teleport/big turn. */
    private boolean hasPlanned;
    private int lastPlanBx, lastPlanBz, lastPlanFinest, lastPlanOuter, lastPlanHole;
    private double lastPlanLookX, lastPlanLookZ = 1;
    /** When the zoomed view's changes plan (see {@link FarPlanDebounce}). */
    private final FarPlanDebounce zoomPlans = new FarPlanDebounce(ZOOM_PLAN_TICKS);
    /** Columns and stand-ins received and not read yet (see {@link FarDecodeQueue}). */
    private final FarDecodeQueue<DecodeJob> decodes = new FarDecodeQueue<>();
    /** Frame that last ran planning or mesh submission so multiple ticks in a slow frame do not repeat work. */
    private int plannedFrame = -1, submittedFrame = -1;
    /** The render thread's time for them, by frame. */
    private final FarInstallBudget installs = new FarInstallBudget(DECODE_NANOS);
    /** Installs since the last tick, for {@link #PATCH_BACKGROUND_COLUMNS}, which is by tick. */
    private int installedThisTick;
    /** Whether installs are going on between two ticks: what they are due then counts from the next one (see {@link #now}). */
    private boolean betweenTicks;
    /** Set as the world closes, so work still waiting for a decoder thread is not done for nobody. */
    private volatile boolean dropped;
    /** Where the player stood at the last tick (see {@link #leaveBehind}). */
    private boolean hasStood;
    private int stoodX, stoodZ;
    /** Stand-ins received, and how many the real column has replaced since. */
    private int previewsReceived, previewsReplaced;
    /** Missing columns in the order to ask for them, from the last plan, and how many of them have been looked at. */
    private LongArrayList plan = new LongArrayList();
    private FarFocus focus = FarFocus.EMPTY;
    private int planned;
    /** The player's horizontal look direction, so columns in view come before those behind. */
    private double lookX, lookZ = 1;
    /**
     * The zoomed view (see {@link FarZoom}), or null unzoomed; and the one the kept walk drew
     * for. The projection's focal length, the tangent of the angle to its corners and its width over
     * its height, from the last frame drawn.
     */
    @Nullable private FarZoom zoom;
    /** The columns the zoomed view's plan splits (see {@link FarZoom#plan}), and those the kept walk split; a new set comes with a new version. */
    private LongOpenHashSet zoomSplit = new LongOpenHashSet(), walkSplit = zoomSplit;
    /** What of {@link #zoomSplit} is for the world's own {@link #sights}, and stays when a zoom ends. */
    private LongOpenHashSet sightSplit = zoomSplit;
    /** The places the server says to draw finer than the ground round them. */
    private List<Far.Sight> sights = List.of();
    private int zoomVersion, walkZoomVersion;
    @Nullable private ZoomWalkChanges changedZoomRoots;
    private float focal;
    private double spread, aspect, tanHalfHorizFov, tanHalfVertFov;
    /** EMA-smoothed live camera velocity (blocks/s) and turn rates (deg/s) for zoomed safe-area lead. */
    private boolean hasMotionSample;
    private double prevEyeX, prevEyeY, prevEyeZ;
    private float prevYaw, prevPitch;
    private double smoothVelX, smoothVelY, smoothVelZ;
    private float smoothYawRate, smoothPitchRate;
    /** Exact camera pose of the last launched zoom plan, to trigger responsive replans on move/pan. */
    private boolean hasZoomPlanPose;
    private double lastZoomEyeX, lastZoomEyeY, lastZoomEyeZ;
    private float lastZoomYaw, lastZoomPitch;
    /** The columns the zoomed view wants, and those it would want but for {@link FarZoom#MAX_COLUMNS}, for the debug screen. */
    private int zoomWanted, zoomSeen;
    /** The zoomed view as the player has it, of which the plan counts as much zoom as it can (see {@link #zoom}). */
    @Nullable private FarZoom zoomView;
    /** The ticks the zoomed view still counts as bobbing (see {@link FarZoom#bobHold}). */
    private int bobHold;
    /** Columns the view wants at their own level, and how many of them are drawn: how settled the far terrain is. */
    private int wanted, settled, planSize, wantedInView, settledInView;
    /** Columns a replay keeps beyond what the plan wants, a quarter of them: it cannot ask for one again. */
    private static final int SPARE_COLUMNS = 4000;
    private final OwnedResultQueue<FarMesher.Built> built = new OwnedResultQueue<>(FarMesher.Built::free);
    private final List<Column> drawn = new ArrayList<>();
    /**
     * Each pick's number: a column drawn in it carries it (see {@link Column#drawnPick}), as a set
     * of drawn keys did, which every pick filled and every column's neighbours looked up.
     */
    private int pickSerial = 1;
    /**
     * Whether a pick finds a column's kids and sides through the links kept on it (see
     * {@link Column#kids}) rather than a hash lookup for each, which while the view moved was a
     * quarter of the render thread's time. Off with {@code -Dearthplatform.far.linkColumns=false},
     * for comparing; the pick is the same either way.
     */
    private static final boolean LINK_COLUMNS = !"false".equals(System.getProperty("earthplatform.far.linkColumns"));
    /** Off with {@code -Dearthplatform.far.cullTree=false}: every drawn column is tested against the view on its own. */
    private static final boolean CULL_TREE = !"false".equals(System.getProperty("earthplatform.far.cullTree"));
    private final FarCullTree cullTree = new FarCullTree();
    private static final boolean CACHE_PICK = !"false".equals(System.getProperty("earthplatform.far.cachePick"));
    private final FarPickState pick = new FarPickState();
    private final FarOrder order = new FarOrder();
    /**
     * Whether a view puts the columns in order starting from the last view's order (see {@link
     * FarOrder#sortFrom}); {@code -Dearthplatform.far.reuseOrder=false} sorts them afresh every
     * time, for comparing. The same order either way.
     */
    private static final boolean REUSE_ORDER = !"false".equals(System.getProperty("earthplatform.far.reuseOrder"));
    /** Uploads and fade stamps also invalidate a pick when no column has come or gone. */
    private int pickVersion;
    private boolean pickAnimating;
    /**
     * Whether a pick walks the pyramid again only when what the walk depends on has changed (see
     * {@link #walkDue}), not every frame the camera moves: flying, the walk was most of the render
     * thread's time, though what it found changed only every second or so. In between the camera
     * only looks again at the columns it found (see {@link #view}).
     * {@code -Dearthplatform.far.reuseWalk=false} walks whenever the view changes, as before;
     * the picture is the same either way.
     */
    private static final boolean REUSE_WALK = CACHE_PICK && !"false".equals(System.getProperty("earthplatform.far.reuseWalk"));
    /**
     * With {@code -Dearthplatform.far.checkWalk=true}, every frame that keeps the last walk walks
     * again anyway and logs where the two differ, which they never should.
     */
    private static final boolean CHECK_WALK = Boolean.getBoolean("earthplatform.far.checkWalk");
    /**
     * Whether a column meshed that the walk does not draw walks it again only when that changes what
     * it draws (see {@link #changesWalk}): a column meshed again, or the first of a parent's children
     * to come while the parent stands in for them, does not. Flying, most meshes were these, and
     * each walked the pyramid again. {@code -Dearthplatform.far.quietMeshes=false} walks again for
     * every one, as before; the picture is the same either way.
     */
    private static final boolean QUIET_MESHES = REUSE_WALK && !"false".equals(System.getProperty("earthplatform.far.quietMeshes"));
    /**
     * Whether, while the finest level drawn is a coarser one (high up, or as fast as the jet stream
     * or an ocean current), the walk waits for the camera to enter another column of the level above
     * it rather than of level 2 (see {@link #walkLevel}). At an ocean current's 900 blocks a second
     * the camera enters another level 2 column 14 times a second, and each walked the pyramid again,
     * though with level 6 the finest the walk then depends only on the level 7 column, 2,048 blocks
     * across. {@code -Dearthplatform.far.coarseWalks=false} walks at every level 2 column, as
     * before; the picture is the same either way.
     */
    private static final boolean COARSE_WALKS = REUSE_WALK && !"false".equals(System.getProperty("earthplatform.far.coarseWalks"));
    /**
     * Whether a column the kept walk draws, sent again (remade after blocks changed in it, as when
     * water settles in new ground), takes the place of the one it replaces in the walk rather than
     * walking the pyramid again (see {@link #drawInPlace}). It takes over that one's faces, fades
     * and links, so a walk would draw it just there. Walking near the ground, columns came again
     * about once a second, each walking the whole pyramid at once.
     * {@code -Dearthplatform.far.sentInPlace=false} walks again, as before; the picture is the same
     * either way.
     */
    private static final boolean SENT_IN_PLACE = REUSE_WALK && !"false".equals(System.getProperty("earthplatform.far.sentInPlace"));
    /**
     * Whether a walk due only for columns meshed or fades ended walks again just the branches of the
     * pyramid they change (see {@link #patch}), not the whole of it. A fade ending changes only what
     * is under the column it was seen at, and a column meshed only what is under the column the walk
     * stopped at on its way down to it (see {@link #meshRoot}). The branch's columns take the place of
     * the ones it drew before, in the walk's order, so the view sees what a whole walk would give.
     * Near the ground nearly every walk was one of these, each going over the whole pyramid.
     * {@code -Dearthplatform.far.partialWalks=false} walks all of it, as before; the picture is the
     * same either way.
     */
    private static final boolean PARTIAL_WALKS = QUIET_MESHES && !"false".equals(System.getProperty("earthplatform.far.partialWalks"));
    /**
     * Whether the camera entering another column at {@link #walkLevel} walks again just the branches
     * that change with it too (see {@link #moveRoots}), as {@link #PARTIAL_WALKS} does for meshes and
     * fades: at each level whose column under the camera changed, the ones a walk reached of the
     * columns that come into or leave the middle the next finer level draws instead. Moving over the
     * ground, these were the walks of the whole pyramid left.
     * {@code -Dearthplatform.far.movePatches=false} walks all of it, as before; the picture is the
     * same either way.
     */
    private static final boolean MOVE_PATCHES = PARTIAL_WALKS && !"false".equals(System.getProperty("earthplatform.far.movePatches"));
    /** What the last walk depended on (see {@link #walkDue}): the camera's column at {@link #walkLevel}, and the settings it saw. */
    private int walkX, walkZ, walkFinest, walkHole, walkOuter;
    /**
     * The level whose column under the camera the last walk depends on: {@link #WALK_LEVEL}, or with
     * {@link #COARSE_WALKS} the level above the finest one drawn, when the walk went through no column
     * at or below the finest level that was not meshed (see {@link #walkFine}).
     */
    private int walkLevel = WALK_LEVEL;
    /**
     * Whether the walk under way has come to a column at or below the finest level that is not
     * meshed. Only there does it ask where the camera is at a level that fine (see {@link #visit}):
     * whether finer columns stand in for it.
     */
    private boolean walkFine;
    /** The camera's block x and z the last walk saw, which the walk then saw everything from, and its top level column. */
    private int walkBx, walkBz, walkPx, walkPz;
    /**
     * The finest level whose column under the camera a walk asks for: only a level above the finest
     * one drawn, level 0 at the least, is ever split (see {@link Far#refined}).
     */
    private static final int WALK_LEVEL = Far.FINEST_LEVEL + 1;
    private boolean walkBand, walked;
    /** The fade clock when the last walk ran, and how long after that the first fade it saw under way ends, or MAX_VALUE. */
    private int walkNow, walkLeft = Integer.MAX_VALUE;
    /**
     * Since the last walk: a column it draws was taken away or replaced, so it is walked again at
     * once; or a column was meshed that it does not draw yet, which it will walk for soon (see
     * {@link #WALK_EVERY}).
     */
    private boolean walkStale, walkBehind;
    /**
     * Hundredths of a second the walk waits after the last one for changes that only add to what it
     * draws: columns meshed, which then fade in that much later at most, and fades ending, whose
     * last step the shaders show anyway. Flying over new ground, meshes came up nearly every
     * frame, and so did the walk.
     */
    private static final int WALK_EVERY = 10;
    /**
     * Where each drawn column comes in the walk's order (see {@link #walkKey}), by its place in
     * {@link #drawn}; and the places of the columns the kept walk draws, in that order. A whole walk
     * lists them in order; a patch (see {@link #patch}) adds its columns at the end of
     * {@link #drawn} and puts them here in place of the ones the branch drew before.
     */
    private long[] drawnKey = new long[4096];
    private boolean sequentialWalk;
    private int[] walkOrder = new int[4096];
    private int walkCount;
    /** The view branch each top column of the last whole walk went in, in the walk's order, for a patch from the top. */
    private int[] topNodes = new int[0];
    /**
     * The branches walked again since the last whole walk (see {@link #patch}): how many, and the
     * latest of them from each place, by its walk key, which a column's visit is checked against (see
     * {@link #visited}). The walk is walked whole again once the columns the patches took the place
     * of, left in {@link #drawn}, outnumber the ones it draws.
     */
    private int walkGeneration;
    private final Long2IntOpenHashMap patchedAt = new Long2IntOpenHashMap();
    /** The walk's order being made again by a patch, swapped with {@link #walkOrder} once it is. */
    private int[] spareOrder = new int[0];
    /**
     * The fades the kept walk saw under way (see {@link #running}): when each began and the level
     * whose fade length it runs on, and the column it was seen at, by place and walk key, whose
     * branch is walked again once the fade ends.
     */
    private int[] fadeStamps = new int[256], fadeLevels = new int[256];
    private long[] fadeKeys = new long[256], fadeColumns = new long[256];
    private int fadeCount;
    /** The places whose branches are walked again for the columns meshed since the last walk (see {@link #meshRoot}). */
    private final LongOpenHashSet meshRoots = new LongOpenHashSet();
    private final LongOpenHashSet dirtyPlaces = new LongOpenHashSet();
    private final Long2LongOpenHashMap patchRootsByKey = new Long2LongOpenHashMap();
    /** The column whose visit is under way and its walk key, which the fades the visit sees are noted at. */
    @Nullable private Column visiting;
    private long visitingKey;
    /** Counts up with every look at the walked columns from the camera (see {@link #view}), which the recorded passes are kept for. */
    private int viewSerial = 1;
    static final boolean FAST_WATER = !"false".equals(System.getProperty("earthplatform.far.fastWater"));
    /** Preserve water order while skipping dry columns and walls hidden by a drawn neighbor: places in {@link #shownDrawn}. */
    private final IntArrayList waterVisible = new IntArrayList(), waterSurfaces = new IntArrayList(), waterEdges = new IntArrayList();
    /** The level pass (see {@link LevelPasses}) whose water is drawn; a VR mod's second eye needs its own. */
    private int waterPass = -1;
    private int ticks, frame, uploadedFrame = -1, replaced;
    /**
     * Whether automatic level-0 (1x1x1 single-block) far columns fill the inner ring right outside near chunks
     * while close to the ground and moving below 100 blocks/s; {@code -Dearthplatform.far.nearBlocksLod=false} disables it.
     */
    private static final boolean NEAR_BLOCKS_LOD = !"false".equals(System.getProperty("earthplatform.far.nearBlocksLod"));
    /** The finest level asked for and drawn; coarser while the player is high up or fast (see {@link #finest}). */
    private int finest = Far.MIN_LEVEL;
    /** Meshes handed to the workers and not yet taken back, so the nearest due columns go first. */
    private int meshing;
    /** When the last frame began, and the frame time uploads and the meshers' queue keep pace with (see {@link FarFramePace}). */
    private long frameStart = System.nanoTime();
    private final FarFramePace pace = new FarFramePace();
    /** The meshes kept queued at the meshers, grown a step a tick (see {@link FarFramePace#meshCap}). */
    private int meshCap = MESHES_IN_FLIGHT;
    /** That queue as it would be without {@link #flight}, which the upload deadline goes by. */
    private int pacedCap = MESHES_IN_FLIGHT;
    /** Ready, nonbuilding columns left at the last flight-capped admission, for the upload deadline. */
    private int flightWaiting;
    /** Holds that queue back in flight while frames are slow (see {@link FarFlightPace}), {@code -Dearthplatform.far.flightPace=false} off. */
    private final FarFlightPace flight = new FarFlightPace();
    private final FarWorkCounts work = new FarWorkCounts();

    /** Columns installed, freed and meshed by frame since the last call, for the performance log. */
    FarWorkCounts.Counts takeWorkCounts() { return work.take(); }
    private boolean closed;

    /**
     * The last mesh version handed out, for every column alike. A column's versions once started
     * at 1 again whenever it was made anew (sent again before its first mesh was up, or evicted and
     * sent again), so a mesh still in flight for the column it replaced could match the new one and
     * be put up with the old column's slot, which had been freed and could be given to another
     * column: its faces were then drawn at that column's place and scale, stretched or squeezed.
     */
    private static int lastVersion;

    /** A mesh version no column has had; always positive, as failed meshes report theirs negated. */
    private static int nextVersion() {
        if (++lastVersion <= 0) lastVersion = 1;
        return lastVersion;
    }

    static final class Column implements FarZoom.Box {
        final long key;
        final int level, x0, z0, bottom;
        /** Its voxels as sections, or null for a column that came as runs, which are then in {@link #packet}. */
        @Nullable final LevelChunkSection[] sections;
        @Nullable final FarSurfacePacket packet;
        final char[] drops;
        /** How deep its water really is (see {@link io.earthplatform.minecraft.cubic.gen.FarColumn#depths}), or null where the server did not say. */
        @Nullable final byte[] depths;
        AABB box;
        /** A quick stand-in, shown until the real column asked for in its place comes. */
        final boolean preview;
        /** Block Y just above the column's highest voxel, or MIN_VALUE when it holds only air. */
        final int top;
        /** The section just above its box, so its box's top is this many widths up. */
        final int ceiling;
        @Nullable LongOpenHashSet drawnCubes;
        /** The cubes left out of the faces it draws now, and of the mesh being built (see {@link FarRenderer#holeFor}). */
        @Nullable LongOpenHashSet meshedCubes, buildingCubes;
        /**
         * The tick the plan last wanted it, while its place is crowded; otherwise the places keep it
         * (see {@link FarPlaces#lastWanted}), and this is only what they take in when it is placed.
         */
        int lastWanted;
        int version, due = -1, slot = -1;
        /** The slot of a replaced column's faces still drawn here, freed once this column's own faces are up. */
        int oldSlot = -1;
        boolean building, stale, meshed, showingPreview;
        /** Mesh builds begun for it (see {@link FarWorkCounts#meshing}). */
        int meshings;
        /** Mesh builds that threw since the last good one; see {@link #MESH_RETRIES}. */
        int meshFailures;
        /** Its mask changed while a finer level drew over it, so its remesh waits unless it is drawn. */
        boolean maskStale;
        /** Received since the last mask, which works its cubes out whole rather than from what changed (see {@link FarRenderer#maskChanges}). */
        boolean unmasked;
        /** The packet it came in, kept only for a replay recorder's snapshots (see {@link FarRenderer#KEEP_SENT}). */
        @Nullable CubePayloads.FarColumnData sent;
        @Nullable FarGpu.Allocation faces;
        @Nullable FarWaterBuffers.Mesh water;
        /** Water walls by side (north, south, west, east), drawn where that side's column is not. */
        @Nullable FarWaterBuffers.Mesh[] waterWalls = new FarWaterBuffers.Mesh[4];
        /** The sides it has water walls on, a bit each, which a view reads rather than reaching {@link #waterWalls}. */
        int wallSides;
        /** World Y of the lowest face under the column's base (see {@link #minY}), +Inf when none is. */
        double footY = Double.POSITIVE_INFINITY;

        /** Takes how far under its base a mesh's faces reach (see {@link FarMesher.Built}); true when the box grew or shrank. */
        boolean foot(double blocks) {
            double was = minY();
            footY = blocks < 0 ? (double) bottom * Far.width(level) + blocks : Double.POSITIVE_INFINITY;
            if (minY() == was) return false;
            box = new AABB(box.minX, minY(), box.minZ, box.maxX, box.maxY, box.maxZ);
            return true;
        }

        /** Face and water bytes uploaded for this column. */
        long bytes;
        /** About how much of Java's memory it takes, and what it holds as a number (see {@link FarContent}); a stand-in has none. */
        int ownBytes;
        final long print;
        /** Which picture of the ground it is, in the server's words, or 0 (see {@link FarChecks#picture}). */
        long picture;
        /**
         * Whether it is held only in case the view comes back (see {@link FarRenderer#rest}), the tick it was last
         * wanted before that, and its neighbours in {@link FarKept}.
         */
        boolean kept;
        int keptSince;
        @Nullable Column before, after;
        /** Something its mesh depends on changed while it was kept: meshed again when it is wanted again. */
        boolean outdated;
        /** How this frame draws it: whole, fading out at its level's edge, or fading in over its children (see {@link FarGpu#NO_FADE}). */
        int fade;
        /** Whether its children were drawn in its place last frame, and when it last began to fade (see {@link FarGpu#now}), or 0. */
        boolean split;
        int stamp;
        /** When a coarser column's fade was handed through it to its children (see {@link FarRenderer#handOver}), or 0, and the level whose length that fade runs on. */
        int throughStamp, throughLevel;
        /**
         * The level whose fade length (see {@link FarFade}) its stamp runs on: its own when it splits
         * or merges, its parent's when it fades in or out under it.
         */
        int fadeLevel;
        /** Whether it is fading back in over its children, the camera having moved off (see {@link FarRenderer#visit}). */
        boolean merging;
        /** Come while the kept walk stood, with what a walk notes of it still to note (see {@link FarRenderer#noteWalk}). */
        boolean unnoted;
        /** The last pick that drew it (see {@link FarRenderer#pickSerial}), and its place in {@link FarRenderer#drawn} then. */
        int drawnPick, drawnAt = -1;
        /**
         * Where the walk last visited it (see {@link FarRenderer#visit}), for a patch from it (see
         * {@link FarRenderer#patch}): its walk key, the view branch open then, whether its parent faded
         * over it, and the pick and patch that was.
         */
        long walkKey;
        int walkNode, walkPick, walkGeneration;
        boolean walkFading;
        /**
         * The held columns a level finer under it (north-west, north-east, south-west, south-east)
         * and beside it (north, south, west, east), kept as columns come and go (see
         * {@link FarRenderer#link}), so a pick walks the pyramid without a hash lookup per step.
         */
        final Column[] kids = new Column[4], sides = new Column[4];
        /** Where its square and top are in {@link FarRenderer#tops}, or -1 when it holds only air. */
        int topIndex = -1;

        Column(long key, int bottom, @Nullable LevelChunkSection[] sections, char[] drops, @Nullable byte[] depths, @Nullable FarSurfacePacket packet, boolean preview) {
            this.key = key;
            this.preview = preview;
            this.level = Far.level(key);
            this.bottom = bottom;
            this.sections = sections;
            this.packet = packet;
            this.drops = drops;
            this.depths = depths;
            int width = Far.width(level);
            x0 = Far.x(key) * width; z0 = Far.z(key) * width;
            // Drops lower a column by up to a voxel.
            ceiling = bottom + Math.max(1, rows() / 16);
            box = new AABB(x0, (double) bottom * width - Far.voxel(level), z0, x0 + width, (double) ceiling * width, z0 + width);
            int highest = -1;
            for (int cell = 0; cell < 256; cell++) highest = Math.max(highest, topRow(cell & 15, cell >> 4));
            top = highest < 0 ? Integer.MIN_VALUE : bottom * width + (highest + 1) * Far.voxel(level);
            ownBytes = FarContent.bytes(sections, packet) + (depths == null ? 0 : depths.length);
            print = preview ? 0 : FarContent.print(bottom, sections, drops, depths, packet);
        }

        /** How many voxel rows it holds. */
        int rows() { return packet != null ? packet.height() : sections.length * 16; }

        /** The highest row of a voxel column that is not air, or -1. */
        int topRow(int x, int z) {
            return packet != null ? packet.top(z * 16 + x, state -> !state.isAir()) : FarMesher.top(sections, x, z, false);
        }

        /** The block of a voxel within its rows. */
        BlockState state(int x, int row, int z) {
            if (packet != null) return packet.block(x, row, z);
            LevelChunkSection section = sections[row >> 4];
            return section == null ? net.minecraft.world.level.block.Blocks.AIR.defaultBlockState() : section.getBlockState(x, row & 15, z);
        }

        FarMesher.Side side() { return new FarMesher.Side(sections, bottom, drops, packet, drawnCubes, depths); }

        int baseY() { return bottom * Far.width(level); }

        /**
         * The lowest and highest top of its voxel columns, in blocks, then the same for each quarter a
         * finer column covers (north-west, north-east, south-west, south-east); worked out the first time
         * a zoomed view asks (see {@link FarZoom}).
         */
        // Save the rows we already visited for the bounds. A zoom ray can query one
        // coarse column thousands of times. Pay this cost only for queried columns.
        private record Relief(int[] bounds, short[] tops) {}
        @Nullable private volatile Relief relief;

        private Relief heights() {
            Relief known = relief;
            if (known != null) return known;
            short[] tops = new short[256];
            int[] found = new int[10];
            for (int i = 0; i < 10; i += 2) { found[i] = Integer.MAX_VALUE; found[i + 1] = Integer.MIN_VALUE; }
            int voxel = Far.voxel(level), base = baseY();
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int row = topRow(x, z);
                tops[z * 16 + x] = (short) row;
                if (row < 0) continue;
                int at = base + (row + 1) * voxel, quarter = 2 + 2 * ((z >> 3) * 2 + (x >> 3));
                found[0] = Math.min(found[0], at);
                found[1] = Math.max(found[1], at);
                found[quarter] = Math.min(found[quarter], at);
                found[quarter + 1] = Math.max(found[quarter + 1], at);
            }
            // A column or quarter of only air stands in as its whole box.
            for (int i = 0; i < 10; i += 2) if (found[i] > found[i + 1]) { found[i] = (int) box.minY; found[i + 1] = (int) box.maxY; }
            return relief = new Relief(found, tops);
        }

        @Override public double lowY() { return heights().bounds[0]; }
        @Override public double highY() { return heights().bounds[1]; }
        @Override public double voxel() { return Far.voxel(level); }

        /**
         * The top of the voxel column holding block x, z, less its drop. A voxel column of only air (a shaft dug to the
         * column's base) is no ground at all: minus infinity, so a ray goes on through it, where the lowest top
         * elsewhere in the column read the air as ground and put the spot too near.
         */
        @Override public double topAt(int bx, int bz) {
            int vx = Math.clamp((bx - x0) >> level, 0, 15), vz = Math.clamp((bz - z0) >> level, 0, 15);
            int row = heights().tops[vz * 16 + vx];
            return row < 0 ? Double.NEGATIVE_INFINITY : baseY() + (row + 1) * (double) Far.voxel(level) - drops[vz * 16 + vx] / (double) Far.DROP_UNIT;
        }

        /** The heights of the quarter a finer column covers ({@code dz * 2 + dx}), for that column until it is held. */
        @Override public FarZoom.Box quarter(int quarter) {
            int[] heights = heights().bounds;
            int low = heights[2 + 2 * quarter], high = heights[3 + 2 * quarter];
            return new FarZoom.Box() {
                @Override public double lowY() { return low; }
                @Override public double highY() { return high; }
                @Override public double voxel() { return Far.voxel(level); }
            };
        }

        // Its box's bounds, worked out as the box has them from the column's own fields: the pick
        // reads them for every column it draws, and reaching the box, an object of its own, for them
        // cost a cache miss each.
        double minX() { return x0; }
        double maxX() { return x0 + Far.width(level); }
        double minY() { return Math.min((double) bottom * Far.width(level) - Far.voxel(level), footY); }
        double maxY() { return (double) ceiling * Far.width(level); }
        double minZ() { return z0; }
        double maxZ() { return z0 + Far.width(level); }

        boolean hasWaterWalls() {
            return wallSides != 0;
        }

        /**
         * Keeps drawing the faces of the column this one replaces until its own are built, so a
         * column the server sends again (after an edit, or a repeated request) never leaves a gap
         * that a coarser level fills for a moment.
         */
        void takeOver(Column old, @Nullable FarGpu gpu) {
            drawnCubes = old.drawnCubes;
            meshedCubes = old.meshedCubes;
            faces = old.faces;
            water = old.water;
            waterWalls = old.waterWalls;
            wallSides = old.wallSides;
            footY = old.footY;
            box = new AABB(box.minX, minY(), box.minZ, box.maxX, box.maxY, box.maxZ);
            bytes = old.bytes;
            old.bytes = 0;
            showingPreview = old.preview || old.showingPreview;
            meshed = true;
            split = old.split;
            stamp = old.stamp;
            fadeLevel = old.fadeLevel;
            merging = old.merging;
            // Meshes of the old column still in flight no longer match.
            version = nextVersion();
            // The old faces use the old column's slot, or the one it kept from the column before it.
            oldSlot = old.oldSlot;
            if (old.bottom == bottom) slot = old.slot;
            else if (oldSlot < 0) oldSlot = old.slot;
            else if (old.slot >= 0 && gpu != null) gpu.freeSlot(old.slot);
        }

        /** The same-level column at a corner: north-west, north-east, south-west, south-east. */
        long diagonal(int corner) {
            return Far.key(level, Far.x(key) + ((corner & 1) == 0 ? -1 : 1), Far.z(key) + (corner < 2 ? -1 : 1));
        }

        long neighbour(int side) {
            int x = Far.x(key), z = Far.z(key);
            return switch (side) {
                case 0 -> Far.key(level, x, z - 1);
                case 1 -> Far.key(level, x, z + 1);
                case 2 -> Far.key(level, x - 1, z);
                default -> Far.key(level, x + 1, z);
            };
        }

        void close(@Nullable FarGpu gpu, FarWaterBuffers waterBuffers) {
            waterBuffers.free(water);
            water = null;
            for (int side = 0; side < 4; side++) { waterBuffers.free(waterWalls[side]); waterWalls[side] = null; }
            wallSides = 0;
            if (gpu != null) {
                gpu.free(faces);
                if (slot >= 0) gpu.freeSlot(slot);
                freeOldSlots(gpu);
            }
            faces = null;
            slot = -1;
        }

        void freeOldSlots(FarGpu gpu) {
            if (oldSlot >= 0) gpu.freeSlot(oldSlot);
            oldSlot = -1;
        }

        /** Stands where the walk visited the column it replaces, which a walk would visit it just as. */
        void walkedAs(Column old) {
            walkKey = old.walkKey;
            walkNode = old.walkNode;
            walkPick = old.walkPick;
            walkGeneration = old.walkGeneration;
            walkFading = old.walkFading;
        }
    }

    FarRenderer(ClientCubeWorld world) {
        this.world = world;
        this.patch = ZOOM_PATCH ? new ZoomPatch(world) : null;
        this.biomes = world.client().registryAccess().registryOrThrow(Registries.BIOME);
        requested.defaultReturnValue(FarAsks.NONE);
        previewsAsked.defaultReturnValue(Integer.MIN_VALUE / 2);
        // Until the server says it supports zoom (see #zoomCaps), zoomed views stop at level 1.
        FarZoom.finest = Far.MIN_LEVEL;
    }

    private long diagnosticReceivedColumns, diagnosticReceivedEstimatedBytes;
    record PerfState(int wanted,int settled,int wantedInView,int settledInView,int held,int visible,int requested,int meshing,long ownedBytes,int drawnRanges,int replacements,long receivedColumns,long receivedEstimatedBytes,long javaBytes,int keptColumns,long keptBytes,long keepBudget,int askedAgain,int unchanged) {}
    PerfState perfState() { return new PerfState(wanted,settled,wantedInView,settledInView,columns.size(),shown,requested.size(),meshing,vertexBytes(),drawnRanges(),replaced,diagnosticReceivedColumns,diagnosticReceivedEstimatedBytes,ownBytes,columns.size()-wantedHeld,keptBytes(),keep.bytes(),askedAgain,unchanged); }

    public int columnCount() { return columns.size(); }

    /** A held column's square of ground and the block Y just above its highest voxel. */
    public interface TopVisitor { void accept(int x0, int z0, int width, int top); }

    /** Visits every held column that holds anything, with how high its terrain reaches. */
    public void forEachTop(TopVisitor visitor) {
        int[] tops = this.tops;
        for (int at = 0, end = topCount * 4; at < end; at += 4) visitor.accept(tops[at], tops[at + 1], tops[at + 2], tops[at + 3]);
    }

    /** Counts up whenever a column {@link #forEachTop} visits comes or goes. */
    public int topsVersion() { return topsVersion; }

    /**
     * Every held column that holds anything, as its x0, z0, width and top, side by side: the cloud
     * deck looks them all over every frame (see EarthClouds), and going through the columns
     * themselves, scattered over the heap, took most of the render thread without a shader pack.
     */
    private int[] tops = new int[4 * 1024];
    private Column[] topColumns = new Column[1024];
    private int topCount, topsVersion;

    private void addTop(Column column) {
        if (column.top == Integer.MIN_VALUE) return;
        if (topCount == topColumns.length) {
            topColumns = java.util.Arrays.copyOf(topColumns, topCount * 2);
            tops = java.util.Arrays.copyOf(tops, topCount * 8);
        }
        int at = topCount * 4;
        tops[at] = column.x0;
        tops[at + 1] = column.z0;
        tops[at + 2] = Far.width(column.level);
        tops[at + 3] = column.top;
        topColumns[topCount] = column;
        column.topIndex = topCount++;
        topsVersion++;
    }

    private void removeTop(Column column) {
        int index = column.topIndex;
        if (index < 0) return;
        int last = --topCount;
        if (index != last) {
            System.arraycopy(tops, last * 4, tops, index * 4, 4);
            topColumns[index] = topColumns[last];
            topColumns[index].topIndex = index;
        }
        topColumns[last] = null;
        column.topIndex = -1;
        topsVersion++;
    }

    /** Held columns by place, for finding one, or that none is held, without a hash lookup (see {@link FarPlaces}). */
    private final FarPlaces<Column> places = new FarPlaces<>(column -> column.key, columns::get, column -> column.meshed,
            column -> column.lastWanted, (column, tick) -> column.lastWanted = tick);

    @Nullable private Column held(int level, int x, int z) { return places.get(level, x, z); }

    @Nullable private Column held(long key) { return places.get(key); }
    /** Ranges of faces the last draw of far terrain asked the GPU for (see {@link FarGpu#add}). */
    public int drawnRanges() { return drawCount.ranges(); }

    private final FarDrawCount drawCount = new FarDrawCount();
    /** Maintained on the render thread so the debug overlay never walks every column. */
    private long vertexBytes;
    private static final boolean TRACK_BYTES = !"false".equals(System.getProperty("earthplatform.far.trackBytes"));

    /** About how much of Java's memory the held columns take. */
    private long ownBytes;
    /** How much far terrain is kept that the view does not want. */
    private FarKeepBudget keep = FarKeepBudget.here();
    /** Of the columns held, those the view wants, and their bytes: from the last plan, and what came since. */
    private int wantedHeld;
    private long wantedBytes;

    /** What is held at a place takes so many bytes more, and is so many columns more: for the counts here and for the planner's. */
    private void grew(long key, long bytes, int more) {
        changedColumns.grew(key, (int) bytes, more);
        if (!wantedKeys.contains(key)) return;
        wantedBytes += bytes;
        wantedHeld += more;
    }

    /** Columns asked for again as the server may have forgotten them (see {@link FarUnsure}), and those that came back the same. */
    private int askedAgain, unchanged;

    private long keptBytes() { return vertexBytes + ownBytes - wantedBytes; }

    /** GPU memory of every uploaded column's faces and water, in bytes. */
    public long vertexBytes() {
        if (TRACK_BYTES) return vertexBytes;
        long total = 0;
        for (Column column : columns.values()) total += column.bytes;
        return total;
    }

    /** The far terrain's GPU side, made on first use on the render thread; null where this GL cannot draw it. */
    @Nullable private FarGpu gpu() {
        if (gpu == null && !unsupported) {
            if (!FarGpu.supported()) {
                unsupported = true;
                FarTerrainNotices.request(FarTerrainNotice.Reason.UNSUPPORTED_GL);
                EarthPlatformMod.LOGGER.warn("Far terrain needs buffer textures, integer uniforms and multi-draw; it is off");
                return null;
            }
            gpu = new FarGpu();
            waterBuffers.attach(gpu);
            gpu.looks(looks);
            gpu.textureArray(textureArray);
        }
        return gpu;
    }
    public int drawnCount() { return walkCount; }
    /** For the debug screen: the zoom counted and the columns it wants of those in view, or nothing unzoomed. */
    public String zoomInfo() {
        FarZoom zoom = this.zoom;
        return zoom == null ? "" : "Far zoom: " + zoom + ", " + zoomWanted + "/" + zoomSeen + " columns";
    }
    /** Share of the columns wanted at their own level that are meshed, in percent: 100 once the view has fully refined. */
    public int settledPercent() { return wanted == 0 ? 0 : (int) (100L * settled / wanted); }
    /** The same for the columns in view only, the ones within 60 degrees of where the player looks. */
    public int settledInViewPercent() { return wantedInView == 0 ? 0 : (int) (100L * settledInView / wantedInView); }

    private boolean inView(long key, int bx, int bz) {
        return inView(key, bx, bz, lookX, lookZ);
    }

    private static boolean inView(long key, int bx, int bz, double lookX, double lookZ) {
        int width = Far.width(Far.level(key));
        double cx = (Far.x(key) + 0.5) * width - bx, cz = (Far.z(key) + 0.5) * width - bz, length = Math.sqrt(cx * cx + cz * cz);
        return length < width || cx * lookX + cz * lookZ >= 0.5 * length;
    }
    /** Columns received again while already held, as when the server pushes an edit. */
    public int replacedCount() { return replaced; }

    // Columns ------------------------------------------------------------------------------------

    /** Takes a column or stand-in from the server; it is read under the frame's share of time (see {@link #install}). */
    public void receive(CubePayloads.FarColumnData payload) {
        if (closed || !Far.valid(payload.key())) return;
        if (BuildInfo.diagnostics()) { diagnosticReceivedColumns++; diagnosticReceivedEstimatedBytes += payload.size(); }
        if (!payload.preview()) inFlight.received();
        else {
            // A stand-in that comes after the real column is of no use; and the real one stays asked for.
            Column have = columns.get(payload.key());
            if (have != null && !have.preview) { previewsAsked.remove(payload.key()); return; }
        }
        decodes.offer(payload.key(), new DecodeJob(payload), payload.preview());
    }

    /**
     * Starts decoding the columns and stand-ins received (including zero-copy {@link LocalPipe} handoffs) and puts the
     * decoded ones in the world while this moment's share of time lasts. Runs in every tick and at the start of every
     * frame: the budget goes by the time passed, so running more often only makes each run shorter.
     */
    void install() {
        var dim = world.client().dimension();
        long start = System.nanoTime();
        boolean waiting = decodes.size() > 0 || LocalPipe.hasFar(dim);
        long usual = pace.smoothed(), grant = installs.grant(start, usual, waiting);
        if (!waiting) return;
        boolean filling = fillingPatch();
        takeLocal(dim, filling ? PATCH_BACKGROUND_COLUMNS : LOCAL_AHEAD, LOCAL_TAKEN);
        // Handing work to the decoders goes on in a frame with nothing left to spend, or the next would find nothing decoded;
        // never more than half of a frame's share, so installing always gets its turn.
        decodes.prepare(filling ? Math.min(DECODE_AHEAD, PATCH_BACKGROUND_COLUMNS) : Math.max(DECODE_AHEAD, LOCAL_AHEAD),
                System.nanoTime() + Math.max(grant / 4, Math.min(PREPARE_NANOS, installs.share(usual) / 2)), System::nanoTime, DecodeJob::start);
        startLocal();
        int most = filling ? 2 * PATCH_BACKGROUND_COLUMNS - installedThisTick : Integer.MAX_VALUE;
        if (grant > 0 && most > 0) {
            long from = System.nanoTime(), left = Math.max(grant / 4, grant - (from - start));
            // A quarter of it is the stand-ins' while any wait (see FarDecodeQueue#drain).
            decodes.drainReady(from, left, left / 4, most, System::nanoTime, DecodeJob::ready, DecodeJob::install);
        }
        // The whole run, so one past the budget shows as itself, not in a mean over columns.
        long spent = System.nanoTime() - start;
        installs.spent(spent);
        Timings.FAR_DECODE_TICK.add(spent);
    }

    /** {@link #install} at the start of a frame, between two ticks. */
    void installFrame() {
        betweenTicks = true;
        try { install(); }
        finally { betweenTicks = false; }
    }

    /**
     * The tick that columns installed now are scheduled from: between ticks, the next one. Meshes begin at ticks, and
     * a column installed just after one waits for its neighbours until the next, as when all of them were installed there.
     */
    private int now() { return betweenTicks ? ticks + 1 : ticks; }

    /** Most columns taken from {@link LocalPipe} into each lane at once, and most of them decoding or waiting to be installed. */
    private static final int LOCAL_TAKEN = 1024, LOCAL_AHEAD = 2048;
    /** What a frame may spend on handing work to the decoders however little it has to install with. */
    private static final long PREPARE_NANOS = 250_000L;

    /**
     * Takes singleplayer's far columns from {@link LocalPipe} to be prepared like any others: they need no decoding, but
     * going over their cells and copying their drops took more of the render thread than the rest of installing them.
     */
    private void takeLocal(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim, int ahead, int most) {
        for (int taken = 0; taken < most && decodes.waiting(false) < ahead; taken++) {
            LocalPipe.FarColumn column = LocalPipe.pollFarReal(dim);
            if (column == null) break;
            receiveLocal(column);
        }
        for (int taken = 0; taken < most && decodes.waiting(true) < ahead; taken++) {
            LocalPipe.FarColumn column = LocalPipe.pollFarPreview(dim);
            if (column == null) break;
            receiveLocal(column);
        }
    }

    private void receiveLocal(LocalPipe.FarColumn column) {
        if (closed || !Far.valid(column.key())) return;
        if (BuildInfo.diagnostics()) {
            diagnosticReceivedColumns++;
            diagnosticReceivedEstimatedBytes += column.estimatedBytes();
        }
        if (!column.preview()) inFlight.received();
        else {
            Column have = columns.get(column.key());
            if (have != null && !have.preview) {
                previewsAsked.remove(column.key());
                return;
            }
        }
        decodes.offer(column.key(), new DecodeJob(column), column.preview());
    }

    /**
     * After a jump across the world (a teleport, not flight), lets go of what was received for the place left and is not
     * installed yet: it would have been installed ahead of the new place's columns, to be thrown away a minute later.
     * What a decoder thread is still making of it is never looked at. Asked for again if it is ever wanted again, but
     * for a newer version of a column still held: the plan would see the old one and not ask, so that is installed.
     * A replay cannot ask for anything again, and keeps all.
     */
    void leaveBehind(int bx, int bz) {
        boolean jumped = hasStood && (Math.abs((long) bx - stoodX) >= Far.width(Far.MAX_LEVEL) || Math.abs((long) bz - stoodZ) >= Far.width(Far.MAX_LEVEL));
        hasStood = true;
        stoodX = bx;
        stoodZ = bz;
        if (!jumped || CubicClient.inReplay()) return;
        takeLocal(world.client().dimension(), Integer.MAX_VALUE, Integer.MAX_VALUE);
        decodes.drop((key, preview) -> {
            if (Far.near(key, bx, bz)) return false;
            Column have = preview ? null : columns.get(key);
            return have == null || have.preview;
        }, (key, preview) -> {
            // A real column may have taken the place of the stand-in asked for along with it.
            previewsAsked.remove(key);
            if (preview) return;
            answered(key);
            // The server goes on counting it as sent.
            changedColumns.dropped(key);
        });
    }

    /** What the server says of the columns it sends next. */
    public void asOf(CubePayloads.FarAsOf payload) { checks.said(payload); }

    /** The server names columns that are still as they are here. */
    public void same(CubePayloads.FarSame payload) {
        if (closed) return;
        checks.same(payload, (key, asked) -> {
            inFlight.received();
            answered(key);
            Column have = columns.get(key);
            // It counts as sent there, and is not here any more.
            if (have == null || have.preview) changedColumns.dropped(key);
            else {
                // Not if a guess has come in place of the one asked about: that one is the same, and this is still to be asked for.
                if (have.picture != 0) changedColumns.answered(key, false, FarAsks.NONE, asks.last(key, ticks), ticks, asked);
                stillTheSame(have);
            }
        });
    }

    /** The same again, as most asked for after coming back are: its mesh stands, and its neighbours'. */
    private void stillTheSame(Column have) {
        unchanged++;
        places.want(have.level, Far.x(have.key), Far.z(have.key), ticks);
        if (!have.meshed && !have.building && have.due < 0) due(have, now() + FIRST_SETTLE_TICKS);
    }

    /** A real column came: closes its request. */
    private void answered(long key) {
        again.answered(key);
        unanswered.answered(key);
        requested.remove(key);
    }

    // Separate lanes keep a burst of stand-ins from occupying the real-column decoder.
    private static final int DECODE_AHEAD = Math.clamp(Integer.getInteger("earthplatform.far.decodeAhead", 512), 1, 4096);
    private static final int DECODE_THREADS = Math.clamp(Integer.getInteger("earthplatform.far.decodeThreads",
            Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 2, 4)), 1, 8);
    private static final DecodeLane REAL_DECODER = new DecodeLane("Earth far column decoder", DECODE_THREADS);
    private static final DecodeLane PREVIEW_DECODER = new DecodeLane("Earth far preview decoder", 1);

    private static final class DecodeLane {
        final ExecutorService worker;
        final java.util.concurrent.Semaphore slots = new java.util.concurrent.Semaphore(DECODE_AHEAD);

        DecodeLane(String name, int threads) {
            worker = threads <= 1
                    ? Executors.newSingleThreadExecutor(NamedThreads.numbered(name, Thread.NORM_PRIORITY - 1))
                    : Executors.newFixedThreadPool(threads, NamedThreads.numbered(name, Thread.NORM_PRIORITY - 1));
        }
    }

    /** Local columns not yet given to a decoder thread. Preparing one takes a few millionths of a second, so they go in handfuls. */
    private final List<DecodeJob> localReal = new ArrayList<>(), localPreviews = new ArrayList<>();
    private static final int LOCAL_HANDFUL = 32;

    private void startLocal() {
        startLocal(localReal, REAL_DECODER);
        startLocal(localPreviews, PREVIEW_DECODER);
    }

    private static void startLocal(List<DecodeJob> jobs, DecodeLane lane) {
        for (int from = 0; from < jobs.size(); from += LOCAL_HANDFUL) {
            DecodeJob[] handful = jobs.subList(from, Math.min(jobs.size(), from + LOCAL_HANDFUL)).toArray(DecodeJob[]::new);
            CompletableFuture<Void> done = CompletableFuture.runAsync(() -> { for (DecodeJob job : handful) job.prepareLocal(); }, lane.worker);
            for (DecodeJob job : handful) job.prepared = done;
        }
        jobs.clear();
    }

    /**
     * One column or stand-in received: from the wire, to be decoded, or from {@link LocalPipe}, only to be prepared. A
     * decoder thread reads what came and makes a {@link Column} nothing else has seen; the renderer's own state and GL
     * are left to {@link #install}, on the render thread. A job no longer in the queue is never installed.
     */
    private final class DecodeJob {
        @Nullable final CubePayloads.FarColumnData payload;
        @Nullable final LocalPipe.FarColumn local;
        final long key;
        final boolean preview;
        CompletableFuture<Column> decoded;
        /** For a local one: its handful is done, and {@link #made} or {@link #failure} is there to be read. */
        CompletableFuture<Void> prepared;
        private boolean started;
        @Nullable private Column made;
        @Nullable private Throwable failure;
        long unpackNanos;
        /** What was said of it (see {@link FarChecks}). */
        final long picture;
        final int since;

        DecodeJob(CubePayloads.FarColumnData payload) {
            this.payload = payload;
            local = null;
            key = payload.key();
            preview = payload.preview();
            picture = preview ? 0 : checks.picture();
            since = preview ? FarAsks.NONE : checks.since();
        }

        DecodeJob(LocalPipe.FarColumn local) {
            this.local = local;
            payload = null;
            key = local.key();
            preview = local.preview();
            picture = FarChecks.picture(local.said());
            since = checks.since(local.said());
        }

        /** Hands it to a decoder thread; false if that has no room for it yet. */
        boolean start() {
            if (started) return true;
            if (local != null) {
                started = true;
                (preview ? localPreviews : localReal).add(this);
                return true;
            }
            DecodeLane lane = preview ? PREVIEW_DECODER : REAL_DECODER;
            // Replacements can remove an entry while its worker is still reading it. Charge it
            // until it exits, so rapid resends and world changes cannot build an unbounded backlog.
            if (!lane.slots.tryAcquire()) return false;
            started = true;
            decoded = CompletableFuture.supplyAsync(() -> {
                try { return dropped ? null : decodeColumn(); }
                finally { lane.slots.release(); }
            }, lane.worker);
            return true;
        }

        @Nullable Column decodeColumn() {
            long start = System.nanoTime();
            try { return local != null ? unpack(local) : unpack(payload); }
            finally { unpackNanos = System.nanoTime() - start; Timings.FAR_DECODE.add(unpackNanos); }
        }

        void prepareLocal() {
            if (dropped) return;
            try { made = decodeColumn(); }
            catch (Throwable failed) { failure = failed; }
        }

        boolean ready() { return local != null ? prepared != null && prepared.isDone() : decoded != null && decoded.isDone(); }

        long install() {
            // Only the explicitly synchronous flawless-frame drain takes an unprepared job.
            Column column;
            long start = System.nanoTime();
            try {
                if (local != null) {
                    if (prepared == null) prepareLocal();
                    else prepared.join();
                    if (failure != null) throw new java.util.concurrent.CompletionException(failure);
                    column = made;
                } else column = decoded == null ? decodeColumn() : decoded.join();
            }
            catch (java.util.concurrent.CompletionException failed) {
                PerfFailures.record(PerfFailures.Stage.PACKET_DECODE, failed);
                column = null;
            }
            if (column != null) column.picture = picture;
            applyDecoded(key, preview, payload, column, since);
            work.installed();
            installedThisTick++;
            // A stand-in is charged what its unpacking took on the worker, as when it ran here: a burst of them must not
            // flood the meshers during a pan. A real column is charged only what it took here. Charged its unpacking too
            // (0.04 ms), a tick's 3.5 ms let about 85 through, 1,700 a second: on a 14-core Mac thousands of columns
            // waited to be read while still counting as asked for, and the far workers used three cores of fourteen.
            return preview ? unpackNanos : System.nanoTime() - start;
        }
    }

    /** A local column needs no decoding; its cells are gone over and its drops copied. On a decoder thread. */
    @Nullable private static Column unpack(LocalPipe.FarColumn local) {
        FarSurfacePacket packet = local.packet();
        if (packet != null && packet.level() != Far.level(local.key())) return null;
        return new Column(local.key(), packet != null ? packet.bottom() : local.bottom(), local.sections(), unsigned(local.drops()), local.depths(), packet, local.preview());
    }

    @Nullable private Column unpack(CubePayloads.FarColumnData payload) {
        Column column = null;
        byte[] depths = payload.deep() ? payload.depths() : null;
        if (payload.compact()) {
            try {
                FarSurfacePacket packet = FarSurfacePacket.decode(payload.packet(), biomes.asHolderIdMap());
                if (packet.level() == Far.level(payload.key())) column = new Column(payload.key(), packet.bottom(), null, unsigned(payload.drops()), depths, packet, payload.preview());
            } catch (java.io.IOException unreadable) {
                PerfFailures.record(PerfFailures.Stage.PACKET_DECODE, unreadable);
            }
        } else {
            LevelChunkSection[] sections = new LevelChunkSection[payload.sections().size()];
            for (int i = 0; i < sections.length; i++) {
                byte[] bytes = payload.sections().get(i);
                if (bytes.length > 0) sections[i] = CubeCodec.readSection(bytes, biomes);
            }
            column = new Column(payload.key(), payload.bottom(), sections, unsigned(payload.drops()), depths, null, payload.preview());
        }
        return column;
    }

    private void applyDecoded(long key, boolean preview, @Nullable CubePayloads.FarColumnData payload, @Nullable Column column, int since) {
        previewsAsked.remove(key);
        if (preview) {
            // Checked again: the real column may have been read since this one came.
            Column have = columns.get(key);
            if (have != null && !have.preview) return;
            previewsReceived++;
        }
        else answered(key);
        if (column == null) {
            if (preview) return;
            // Unreadable, and the server counts it as sent: one held is no longer known to be the latest.
            Column have = columns.get(key);
            if (have == null || have.preview) changedColumns.dropped(key);
            else changedColumns.left(key, ticks);
            return;
        }
        if (!preview) {
            Column have = columns.get(key);
            changedColumns.answered(key, have == null || have.preview, asks.firstOf(standInAsks, key, ticks), asks.last(key, ticks), ticks, since);
            if (have != null && !have.preview && have.print == column.print) {
                have.picture = column.picture;
                stillTheSame(have);
                return;
            }
        }
        column.lastWanted = ticks;
        if (KEEP_SENT && payload != null) {
            column.sent = payload;
            column.ownBytes += payload.size();
        }
        Column old = columns.put(column.key, column);
        columnsVersion++;
        int grown = column.ownBytes - (old == null ? 0 : old.ownBytes);
        ownBytes += grown;
        grew(key, grown, old == null ? 1 : 0);
        places.add(column);
        link(column);
        column.unmasked = true;
        unmasked.add(column);
        if (old != null) {
            if (old.preview && !column.preview) previewsReplaced++;
            else replaced++;
            boolean inPlace = SENT_IN_PLACE && old.meshed && listed(old);
            if (listed(old) && !inPlace) walkStale = true;
            column.drawnPick = old.drawnPick;
            dueColumns.remove(old);
            forget(old);
            if (old.meshed) {
                column.takeOver(old, gpu);
                column.walkedAs(old);
                places.meshed(column);
            }
            else {
                // One not meshed starts afresh, as walking every frame, and is noted like any column come
                // (see noteWalk): the walk may no longer come where it saw the one it replaces.
                column.drawnCubes = old.drawnCubes;
                free(old);
            }
            if (column.drawnCubes != null) masked.add(column);
            if (inPlace) drawInPlace(old, column);
        }
        changedColumns.set(column.key, column, column.meshed);
        if (REUSE_WALK && !column.meshed) {
            column.unnoted = true;
            unnoted.add(column.key);
        }
        addTop(column);
        // First mesh (or real replacing a stand-in) starts immediately so terrain appears without delay.
        if (!column.meshed || (old != null && old.preview && !column.preview)) due(column, now() + FIRST_SETTLE_TICKS);
        else schedule(column);
        int level = column.level, x = Far.x(column.key), z = Far.z(column.key);
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            Column side = held(level, x + direction.getStepX(), z + direction.getStepZ());
            if (side != null) scheduleNeighbour(column, side);
        }
        // Smooth ground meets its diagonal neighbours at its corners too.
        if (level >= FarAtmosphere.smoothFrom(cruising)) {
            for (int corner = 0; corner < 4; corner++) {
                Column diagonal = held(column.diagonal(corner));
                if (diagonal != null) scheduleNeighbour(column, diagonal);
            }
        }
    }

    /**
     * Schedules a neighbour remesh after {@code arrived} lands so boundary walls, slope normals, and
     * colour gradients match cleanly whether a stand-in or real column arrived (coalescing stand-ins
     * over {@link #NEIGHBOUR_SETTLE_TICKS} and resolving real arrivals promptly in {@link #SETTLE_TICKS}).
     */
    private void scheduleNeighbour(Column arrived, Column neighbour) {
        if (!neighbour.meshed) {
            if (neighbour.due < 0) due(neighbour, now() + FIRST_SETTLE_TICKS);
            return;
        }
        int delay = arrived.preview ? NEIGHBOUR_SETTLE_TICKS : SETTLE_TICKS;
        int target = now() + delay;
        if (neighbour.due < 0 || neighbour.due > target) due(neighbour, target);
    }

    /** Lets go of the bookkeeping kept for a column on top of the map, as it leaves the map. */
    private void forget(Column column) {
        takeBack(column);
        removeTop(column);
        staleMasks.remove(column);
        masked.remove(column);
    }

    /**
     * Takes a shader pack coming, going or remapping its blocks. Far faces only carry look ids, and
     * the looks take the new block ids in place, so only water, which is built in the pack's vertex
     * format, is meshed again. Rebuilding every column cost about a minute at a few frames a second.
     */
    void shadersChanged(@Nullable Object2IntMap<BlockState> ids) {
        looks.rebind(ids);
        for (Column column : columns.values()) {
            if (column.building || column.water != null || column.hasWaterWalls()) renew(column);
        }
    }

    /** Meshes a column again as something its mesh depends on changed; one only kept, once it is wanted again (see {@link #wake}). */
    private void renew(Column column) {
        if (column.kept) column.outdated = true;
        else schedule(column);
    }

    /**
     * The block atlas was stitched again (resource packs changed or reloaded): every look is read from it afresh
     * and every column meshes again, since far water carries atlas positions in its vertices and biome tints
     * follow the pack's colour maps. What is drawn stays drawn until its new mesh is in.
     */
    void resourcesReloaded() {
        FarMesher.invalidateTagCaches();
        faces.clear();
        looks.reload(faces);
        for (Column column : columns.values()) renew(column);
    }

    /**
     * Meshes again the levels whose smoothing cruising changes, as the camera starts or stops
     * cruising, or a shader pack comes or goes while it cruises.
     */
    private void cruise(double height) {
        boolean cruise = FarAtmosphere.cruise(height, cruising, ShaderBlocks.packInUse());
        if (cruise == cruising) return;
        cruising = cruise;
        // This comes in flight, not behind a loading screen: a few columns a tick.
        smoothing.begin(columns.values());
    }

    private final FarSweep<Column> smoothing = new FarSweep<>();

    private void smooth(Column column) {
        if (column.level >= FarAtmosphere.FIRST_SMOOTH && column.level < FarMesher.SMOOTH_FROM && columns.get(column.key) == column) renew(column);
    }

    /** Meshes a column a few ticks from now, so neighbours arriving together cost one mesh each. */
    /** Tries of a column whose mesh build throws before it is left as it is. */
    private static final int MESH_RETRIES = 3;

    private void schedule(Column column) {
        if (column.due < 0) due(column, now() + SETTLE_TICKS);
    }

    /**
     * For finding a coarse column left drawn: with {@code -Dearthplatform.far.chainLog=N}, every half second the log gets the
     * state of the columns at every level under the player, N blocks ahead and 4N blocks ahead (FARCHAIN lines): held as
     * a stand-in or real, meshed, drawn, asked for, in its level's middle or ring, ready, and its children's.
     */
    private static final int CHAIN_LOG = Integer.getInteger("earthplatform.far.chainLog", 0);

    private void chainLog(int bx, int bz) {
        for (int ahead : new int[] {0, CHAIN_LOG, CHAIN_LOG * 4}) {
            int px = bx + (int) (lookX * ahead), pz = bz + (int) (lookZ * ahead);
            StringBuilder out = new StringBuilder("FARCHAIN tick " + ticks + " ahead " + ahead + " finest " + finest + " window " + inFlight.size()
                    + " asked " + requested.size() + " planned " + planned + "/" + plan.size() + " meshing " + meshing + " standInsAsked " + previewsAsked.size() + " |");
            for (int level = Far.MAX_LEVEL; level >= Far.FINEST_LEVEL; level--) {
                int x = Far.column(px, level), z = Far.column(pz, level);
                Column column = held(level, x, z);
                int kids = 0, kidsReal = 0, kidsAsked = 0;
                if (level > Far.FINEST_LEVEL) for (int d = 0; d < 4; d++) {
                    Column kid = held(level - 1, 2 * x + (d & 1), 2 * z + (d >> 1));
                    if (kid != null && kid.meshed) kids++;
                    if (kid != null && !kid.preview) kidsReal++;
                    if (requested.containsKey(Far.key(level - 1, 2 * x + (d & 1), 2 * z + (d >> 1)))) kidsAsked++;
                }
                out.append(" L").append(level).append(':').append(column == null ? "none" : (column.preview ? "standin" : "real") + (column.meshed ? "+meshed" : "") + (drawn(column) ? "+DRAWN" : ""))
                        .append(requested.containsKey(Far.key(level, x, z)) ? "+asked" : "")
                        .append(column != null && column.split ? "+split" : "").append(column != null && column.stamp != 0 ? "+fading" : "")
                        .append(column != null && column.throughStamp != 0 ? "+through" : "").append(column != null && column.unmasked ? "+unmasked" : "")
                        .append(Far.refined(level, x, z, bx, bz, finest) ? " mid" : " ring")
                        .append(level > Far.FINEST_LEVEL && ready(level, x, z, bx, bz) ? " ready" : "")
                        .append(" kids ").append(kids).append("m/").append(kidsReal).append("r/").append(kidsAsked).append('a');
                if (level >= 7) for (int d = 0; d < 4; d++) {
                    int kx = 2 * x + (d & 1), kz = 2 * z + (d >> 1);
                    Column kid = held(level - 1, kx, kz);
                    int grand = 0;
                    for (int e = 0; e < 4; e++) { Column g = held(level - 2, 2 * kx + (e & 1), 2 * kz + (e >> 1)); if (g != null && g.meshed) grand++; else if (g != null) grand += 10; }
                    out.append(" [k").append(d).append(kid == null ? " none" : kid.preview ? " standin" : " real").append(kid != null && kid.meshed ? "+meshed" : "")
                            .append(ready(level - 1, kx, kz, bx, bz) ? " ready" : " NOTREADY").append(" grand ").append(grand).append(']');
                }
            }
            EarthPlatformMod.LOGGER.info(out.toString());
        }
    }

    /** Asks for missing columns, forgets old ones, refreshes masks and starts due meshes. */
    public void tick() {
        // A far distance set since the last tick, from the pause menu or the settings file, takes effect here.
        reach = Far.reach();
        outer = Far.outer();
        ticks++;
        inFlight.tick();
        var player = Minecraft.getInstance().player;
        if (closed || player == null) return;
        installedThisTick = 0;
        leaveBehind(player.getBlockX(), player.getBlockZ());
        stoodAt(player.getBlockX(), player.getBlockZ());
        install();
        // A rider's own velocity stays at nothing; its boat's is how fast it goes.
        var motion = player.getRootVehicle().getDeltaMovement();
        double blocksPerSecond = motion.horizontalDistance() * 20.0;
        double height = chooseFinest(player.getX(), player.getY(), player.getZ(), blocksPerSecond, NEAR_BLOCKS_LOD && FarZoom.finest == Far.FINEST_LEVEL);
        if (MESH_QUEUE && FarFlightPace.ENABLED) flight.tick(FarFlightPace.speed(blocksPerSecond, Minecraft.getInstance().isPaused()), pace.smoothed());
        if (FarAtmosphere.CRUISES) cruise(height);
        smoothing.slice(EVICT_NANOS, System::nanoTime, this::smooth);
        fadeLength.tick(blocksPerSecond);
        if (ticks % MASK_TICKS == 0) mask();
        for (Column column : staleMasks) if (column.drawnPick == pickSerial && column.due >= 0) due(column, Math.min(column.due, ticks + SETTLE_TICKS));
        double yaw = Math.toRadians(player.getYRot());
        lookX = -Math.sin(yaw);
        lookZ = Math.cos(yaw);
        int bx = player.getBlockX(), bz = player.getBlockZ();
        lastSubmitBx = bx;
        lastSubmitBz = bz;
        hasSubmitCoords = true;
        zoom(player);
        if (patch != null) {
            patch.setShaderPackActive(ShaderBlocks.packInUse());
            patch.setViewportTanHalfWidth(tanHalfHorizFov);
            patch.tick(zoomView != null, Minecraft.getInstance().gameRenderer.getMainCamera(), zoomFovFactor, curvature, FarLod.nearReach());
        }
        if (submittedFrame != frame) {
            submittedFrame = frame;
            submitDue(bx, bz);
            if (CHAIN_LOG > 0 && ticks % 10 == 0) chainLog(bx, bz);
        }
        // Only with no plan being made: one under way counts on the columns held when it began, and one of those gone
        // meanwhile that it wants would not be asked for until the plan after it.
        if (pendingPlan == null) evictSlice();
        wakeSlice();
        int currentHole = Far.hole();
        if (!hasPlanned
                || Math.abs((long) bx - lastPlanBx) >= 64 || Math.abs((long) bz - lastPlanBz) >= 64
                || lookX * lastPlanLookX + lookZ * lastPlanLookZ < 0.7
                || finest != lastPlanFinest || outer != lastPlanOuter || currentHole != lastPlanHole) {
            planNow = true;
        }
        if (ticks % PLAN_TICKS == 0 || zoomPlans.due(ticks)) planNow = true;
        if (plannedFrame != frame && ((pendingPlan != null && pendingPlan.isDone()) || (planNow && pendingPlan == null))) {
            plannedFrame = frame;
            if (pendingPlan != null) {
                var done = pendingPlan;
                pendingPlan = null;
                PlanSnapshot result = finished(done, this::planFailed);
                // A completed turn may lag the eye briefly. Never reinstate a zoom after leaving
                // it, or a plan from before a teleport or a change of drawing distance.
                if (result != null && (zoomView == null) == (result.view == null) && result.finest == finest
                        && result.outer == outer && result.hole == currentHole
                        && Math.abs((long) bx - result.bx) < Far.width(Far.MAX_LEVEL)
                        && Math.abs((long) bz - result.bz) < Far.width(Far.MAX_LEVEL)) {
                    apply(result);
                    evict();
                } else planNow = true;
            }
            if (planNow) {
                planNow = false;
                hasPlanned = true;
                lastPlanBx = bx;
                lastPlanBz = bz;
                lastPlanLookX = lookX;
                lastPlanLookZ = lookZ;
                lastPlanFinest = finest;
                lastPlanOuter = outer;
                lastPlanHole = currentHole;
                zoomPlans.planned(ticks);
                Vec3 eyePos = player.getEyePosition();
                float playerYaw = player.getYRot(), playerPitch = player.getXRot();
                if (zoomView != null) {
                    hasZoomPlanPose = true;
                    lastZoomEyeX = eyePos.x;
                    lastZoomEyeY = eyePos.y;
                    lastZoomEyeZ = eyePos.z;
                    lastZoomYaw = playerYaw;
                    lastZoomPitch = playerPitch;
                } else {
                    hasZoomPlanPose = false;
                }
                FarZoom.Motion zoomMotion = zoomView != null
                        ? new FarZoom.Motion(smoothVelX, smoothVelY, smoothVelZ, smoothYawRate, smoothPitchRate)
                        : FarZoom.Motion.STILL;
                boolean replay = CubicClient.inReplay();
                int[] went = replay ? new int[0] : stood(bx, bz);
                var input = new PlanSnapshot(bx, bz, FarLead.at(bx, bz, motion.x * 20.0, motion.z * 20.0),
                        finest, currentHole, outer, lookX, lookZ, zoomView, eyePos,
                        playerYaw, playerPitch, zoomMotion, tanHalfHorizFov, tanHalfVertFov,
                        patch == null || zoomView == null ? null : patch.ring(),
                        plannerColumns, plannerMeshed, walkSplit, zoomSplit, wantedKeys,
                        previewsOffered && PREVIEWS, previewsAsked.clone(), ticks, new PlanResult(),
                        plannerHeld, !replay, sights);
                var batch = plannedBatch = changedColumns;
                changedColumns = new FarPlanColumns<>();
                pendingPlan = CompletableFuture.supplyAsync(() -> {
                    batch.apply(input.columns, input.meshed, input.held, went, input.tick);
                    return input.compute();
                }, PLANNER);
            }
        }
        request();
        if (previewFrame != frame) {
            previewFrame = frame;
            askPreviews();
        }
    }

    /** Wraps an angular delta in degrees into {@code [-180, 180)}. */
    static float wrapDegrees(float delta) {
        delta %= 360.0F;
        if (delta >= 180.0F) delta -= 360.0F;
        if (delta < -180.0F) delta += 360.0F;
        return delta;
    }

    /** True when the exact eye moved past 8 blocks or exact yaw/pitch turned past 12% of half-FOV since the last zoom plan. */
    static boolean zoomPoseDrifted(double eyeX, double eyeY, double eyeZ, float yaw, float pitch,
            double lastX, double lastY, double lastZ, float lastYaw, float lastPitch,
            double tanHalfH, double tanHalfV) {
        double movedSq = square(eyeX - lastX) + square(eyeY - lastY) + square(eyeZ - lastZ);
        if (movedSq > 8.0 * 8.0) return true;
        double halfFovH = tanHalfH > 1e-6 ? Math.atan(tanHalfH) : Math.toRadians(35.0);
        double halfFovV = tanHalfV > 1e-6 ? Math.atan(tanHalfV) : Math.toRadians(20.0);
        double dYawRad = Math.abs(Math.toRadians(wrapDegrees(yaw - lastYaw))) * Math.cos(Math.toRadians(pitch));
        double dPitchRad = Math.abs(Math.toRadians(pitch - lastPitch));
        return dYawRad > 0.12 * halfFovH || dPitchRad > 0.12 * halfFovV;
    }

    /**
     * Works out the zoomed view's eye (see {@link FarZoom}) from the last frame's projection and where
     * the player looks. Zoom counts against the game's field of view, or the default 70 degrees when
     * that is wider: a field of view set narrow in the options shows the far ground bigger too.
     */
    private void zoom(net.minecraft.world.entity.player.Player player) {
        double normal = 1 / Math.tan(Math.toRadians(Math.max(Minecraft.getInstance().options.fov().get(), 70)) / 2);
        var eye = player.getEyePosition();
        float yaw = player.getYRot(), pitch = player.getXRot();
        if (!hasMotionSample) {
            hasMotionSample = true;
            prevEyeX = eye.x; prevEyeY = eye.y; prevEyeZ = eye.z;
            prevYaw = yaw; prevPitch = pitch;
            smoothVelX = smoothVelY = smoothVelZ = 0.0;
            smoothYawRate = smoothPitchRate = 0.0F;
        } else {
            double dx = eye.x - prevEyeX, dy = eye.y - prevEyeY, dz = eye.z - prevEyeZ;
            float dYaw = wrapDegrees(yaw - prevYaw), dPitch = pitch - prevPitch;
            prevEyeX = eye.x; prevEyeY = eye.y; prevEyeZ = eye.z;
            prevYaw = yaw; prevPitch = pitch;
            if (dx * dx + dy * dy + dz * dz > 100.0 * 100.0) {
                smoothVelX = smoothVelY = smoothVelZ = 0.0;
                smoothYawRate = smoothPitchRate = 0.0F;
            } else {
                double alpha = 0.45;
                smoothVelX += alpha * (dx * 20.0 - smoothVelX);
                smoothVelY += alpha * (dy * 20.0 - smoothVelY);
                smoothVelZ += alpha * (dz * 20.0 - smoothVelZ);
                smoothYawRate += (float) (alpha * (dYaw * 20.0F - smoothYawRate));
                smoothPitchRate += (float) (alpha * (dPitch * 20.0F - smoothPitchRate));
            }
        }
        double height = eye.y - ground(player.getBlockX(), player.getBlockZ(), eye.y);
        FarZoom before = zoomView;
        FarZoom.nearBlocks = FarLod.nearReach();
        // The view as the game draws it may be tipped by walking (view bobbing), and ground is drawn lower under the Earth's curve.
        // Counted a client tick at a time, as this runs, and held for a second after the bob dies away, so a jump does not change the view twice.
        bobHold = FarZoom.bobHold(Minecraft.getInstance().options.bobView().get(), player.bob, player.oBob, bobHold);
        zoomFovFactor = normal > 0 ? (float) Math.clamp(focal / normal, 1.0, 100.0) : 1.0f;
        zoomView = ZOOM ? FarZoom.at(focal / normal, spread * focal / normal, aspect, bobHold > 0, cullCurvature, eye.x, eye.y, eye.z, height,
                yaw, pitch, zoomView) : null;
        // A view that zooms in is planned for at once; panning/turning or moving > 8 blocks while zoomed is debounced (see FarPlanDebounce).
        if (zoomView != null && zoomView != before) zoomPlans.changed(before == null || zoomView.steps() > before.steps());
        else if (zoomView != null && hasZoomPlanPose
                && zoomPoseDrifted(eye.x, eye.y, eye.z, yaw, pitch, lastZoomEyeX, lastZoomEyeY, lastZoomEyeZ, lastZoomYaw, lastZoomPitch,
                        tanHalfHorizFov, tanHalfVertFov)) {
            zoomPlans.changed(false);
        }
        // The plan works out how much of the zoom counts; unzoomed, the walk drops it at once.
        if (zoomView == null) {
            hasZoomPlanPose = false;
            zoomPlans.cancel();
            zoom = null;
            if (zoomSplit != sightSplit) {
                changedZoomRoots = null;
                zoomSplit = sightSplit;
                zoomVersion++;
            }
        }
    }

    /**
     * Whether a zoomed view sharpens the far terrain it looks at (see {@link FarZoom}).
     * {@code -Dearthplatform.far.zoom=false} keeps the levels round the player alone, as before.
     */
    private static final boolean ZOOM = !"false".equals(System.getProperty("earthplatform.far.zoom"));

    private static final ExecutorService PLANNER = Executors.newSingleThreadExecutor(
            NamedThreads.numbered("Earth far planner", Thread.NORM_PRIORITY - 1));
    @Nullable private CompletableFuture<PlanSnapshot> pendingPlan;
    private int planFailures;

    /** A finished plan's result, or null when it failed: then {@code failed} hears why. */
    @Nullable static <T> T finished(CompletableFuture<T> plan, java.util.function.Consumer<Throwable> failed) {
        try {
            return plan.join();
        } catch (CompletionException | CancellationException failure) {
            failed.accept(failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
            return null;
        }
    }

    /**
     * A plan that failed may have applied only part of its batch of column changes, so the
     * planner's copy of the columns starts again from every column held, and the next tick plans afresh.
     */
    private void planFailed(Throwable failure) {
        if (planFailures++ == 0) EarthPlatformMod.LOGGER.error("Far plan failed; planning again from every column", failure);
        else if (planFailures % 100 == 0) EarthPlatformMod.LOGGER.warn("Far plan failed {} times: {}", planFailures, failure.toString());
        changedColumns.whole();
        for (Column column : columns.values()) {
            changedColumns.set(column.key, column, column.meshed);
            changedColumns.grew(column.key, (int) (column.ownBytes + column.bytes), 1);
            if (column.kept) changedColumns.kept(column.key, true);
        }
    }
    // Only the planner reads or writes these, in submission order. A finished
    // result can be discarded without losing the batch applied before computing it.
    private final Long2ObjectOpenHashMap<Column> plannerColumns = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet plannerMeshed = new LongOpenHashSet();
    private final FarPlanHeld plannerHeld = new FarPlanHeld();
    private FarPlanColumns<Column> changedColumns = new FarPlanColumns<>();
    /** What the plan now being made was given, which the plan before it does not know of; null once it has taken over. */
    @Nullable private FarPlanColumns<Column> plannedBatch;
    /** Where the player has been since the last plan began, tick, x and z in turn, a place every few chunks (see {@link FarUnsure#stood}). */
    private final IntArrayList stood = new IntArrayList();

    private void stoodAt(int bx, int bz) { stoodAt(bx, bz, ticks); }

    /**
     * The server has put the player here, between two ticks. Taken away and back within one, as after a pause, the player
     * was never seen away by {@link #tick}, and the server may have forgotten columns all the same.
     */
    public void movedTo(int bx, int bz) { stoodAt(bx, bz, ticks + 1); }

    private void stoodAt(int bx, int bz, int tick) {
        // Nothing is asked for in a replay, and no plan takes these.
        if (CubicClient.inReplay()) return;
        int end = stood.size();
        if (end == 0 || Math.abs((long) bx - stood.getInt(end - 2)) >= 64 || Math.abs((long) bz - stood.getInt(end - 1)) >= 64) {
            stood.add(tick);
            stood.add(bx);
            stood.add(bz);
        }
    }

    /** Hands those over to a plan, and starts over from where the player is. */
    private int[] stood(int bx, int bz) {
        stood.add(ticks);
        stood.add(bx);
        stood.add(bz);
        int[] places = stood.toIntArray();
        stood.clear();
        return places;
    }

    /** Held columns to ask for again after all the missing ones. */
    private final FarAgain again = new FarAgain();
    private LongArrayList previewPlan = new LongArrayList();
    private int previewCursor, previewFrame = -1;
    private LongOpenHashSet wantedKeys = new LongOpenHashSet();

    /** Owned by one worker until completion. Column geometry is immutable after decode.
     * The worker never reads a column's changing mesh, place, links or draw state: how many bytes it takes and whether it is
     * only kept come with the changes, in {@code held}. {@code asks} is whether held columns may be asked for again. */
    record PlanSnapshot(int bx, int bz, @Nullable int[] lead, int finest, int hole, int outer,
            double lookX, double lookZ, @Nullable FarZoom view, Vec3 eye, float yaw, float pitch,
            FarZoom.Motion zoomMotion, double tanHalfH, double tanHalfV,
            @Nullable FarZoom.Ring ring, Long2ObjectOpenHashMap<Column> columns, LongOpenHashSet meshed,
            LongOpenHashSet walkSplit, LongOpenHashSet oldSplit, LongOpenHashSet oldWanted,
            boolean previews, Long2IntOpenHashMap asked, int tick, PlanResult out,
            @Nullable FarPlanHeld held, boolean asks, List<Far.Sight> sights) {
        PlanSnapshot compute() {
            LongArrayList missing = new LongArrayList();
            LongArrayList bare = new LongArrayList();
            LongArrayList bareLater = new LongArrayList();
            int[] near = new int[2];
            int[] counts = out.counts;
            Far.Window window = new Far.Window(bx, bz, finest, hole, outer);
            // What a distance past the default adds: it waits behind what is near, and has no say in when that is in.
            var added = Far.added(bx, bz, finest, hole, outer);
            window.forEach(key -> {
                counts[4]++;
                int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                boolean held = want(key);
                if (previews && level >= Far.PREVIEW_LEVEL) {
                    // The edge a farther distance adds waits with the nearer rings, behind them (see standInOrder): each list
                    // is asked for after the one before it, whatever the ranks in them.
                    if (!held && level >= BACKDROP_LEVEL) (added.test(key) ? bareLater : bare).add(key);
                    else if (!held && level > finest + 1 && !Far.refined(level, x, z, bx, bz, finest, hole, outer)) bareLater.add(key);
                    else { Column column = columns.get(key); if (column != null && column.preview) missing.add(key); }
                }
                if (!Far.refined(level, x, z, bx, bz, finest, hole, outer)) {
                    if (level <= finest + 1 && !added.test(key) && inView(key, bx, bz, lookX, lookZ)) { near[0]++; if (!held) near[1]++; }
                    Column has = held ? columns.get(key) : null;
                    boolean isMeshed = has != null && !has.preview && this.meshed.contains(key);
                    counts[0]++;
                    if (isMeshed) counts[1]++;
                    if (inView(key, bx, bz, lookX, lookZ)) {
                        counts[2]++;
                        if (isMeshed) counts[3]++;
                    }
                }
                if (!held) missing.add(key);
            });
            if (lead != null) Far.around(lead[0], lead[1], finest, hole, outer, key -> {
                if (window.contains(key)) return;
                counts[4]++;
                if (!want(key)) missing.add(key);
                else if (previews) {
                    Column column = columns.get(key);
                    if (column != null && column.preview) missing.add(key);
                }
            });
            LongOpenHashSet zoomed = out.zoomed;
            LongArrayList zoomMissing = new LongArrayList(), zoomBare = new LongArrayList();
            LongOpenHashSet split = out.split;
            if (view != null) {
                FarZoom.Horizon horizon = horizon();
                LongArrayList aim = new LongArrayList(8);
                LongArrayList seen = view.plan(horizon, eye.x, eye.y, eye.z, yaw, pitch, Far.column(bx, Far.MAX_LEVEL), Far.column(bz, Far.MAX_LEVEL), outer,
                        (level, x, z) -> columns.get(Far.key(level, x, z)),
                        window::contains, FarZoom.MAX_COLUMNS, split, ring,
                        zoomMotion, tanHalfH, tanHalfV, oldSplit, aim);
                out.focus = FarFocus.from(seen, aim);
                for (int i = 0; i < seen.size(); i++) {
                    long key = seen.getLong(i);
                    zoomed.add(key);
                    counts[4]++;
                    if (!want(key)) {
                        zoomMissing.add(key);
                        if (previews && Far.level(key) >= Far.PREVIEW_LEVEL) zoomBare.add(key);
                    } else {
                        Column column = columns.get(key);
                        if (column != null && column.preview) zoomMissing.add(key);
                    }
                }
            }
            FarSights.plan(sights, bx, bz, finest, hole, outer, window::contains, view == null ? split : out.sightSplit, zoomed::add);
            if (view != null) split.addAll(out.sightSplit);
            // The ones a zoomed view did not ask for already. A column drawn coarser stands in for them, so they take their turn.
            for (long key : zoomed) if (!out.wanted.contains(key)) {
                counts[4]++;
                if (!want(key)) missing.add(key);
                else {
                    Column column = columns.get(key);
                    if (column != null && column.preview) missing.add(key);
                }
            }
            sortByRank(missing, key -> priority(key, bx, bz, lookX, lookZ, finest, hole, outer, this::childrenReady));
            out.plan.addAll(zoomMissing);
            out.plan.addAll(missing);
            sortByRank(out.again, key -> priority(key, bx, bz, lookX, lookZ, finest, hole, outer, this::childrenReady));
            if (previews) {
                orderPreviews(zoomBare, added);
                orderPreviews(bare, added);
                // The nearer rings and the edge wait until the ground round the player is in. Where its data cannot be had
                // that is never: the stand-ins end at the default distance, and the view stops at about 94 km.
                if (near[1] * 8 <= near[0]) orderPreviews(bareLater, added);
            }
            out.focus.promote(out.plan);
            out.focus.promote(out.previews);
            changedRoots(oldSplit, split, out.zoomRoots);
            changedRoots(split, oldSplit, out.zoomRoots);
            out.walkChanges = new ZoomWalkChanges(out.zoomRoots, meshed, bx, bz, finest, hole, outer);
            for (long key : oldWanted) if (!out.wanted.contains(key)) out.departed.add(key);
            return this;
        }

        private boolean want(long key) {
            boolean first = out.wanted.add(key);
            Column column = columns.get(key);
            if (column == null) return false;
            if (first) {
                if (!oldWanted.contains(key)) out.returned.add(key);
                if (held == null) return true;
                out.held++;
                out.heldBytes += held.bytes.get(key);
                if (asks && !column.preview && held.unsure.ask(key, held.kept.contains(key), bx, bz, tick)) out.again.add(key);
            }
            return true;
        }

        private boolean childrenReady(int level, int x, int z, int bx, int bz) {
            for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
                int child = level - 1, cx = 2 * x + dx, cz = 2 * z + dz;
                long key = Far.key(child, cx, cz);
                if (!meshed.contains(key) && (!(Far.refined(child, cx, cz, bx, bz, finest, hole, outer) || walkSplit.contains(key))
                        || !childrenReady(child, cx, cz, bx, bz))) return false;
            }
            return true;
        }

        private void orderPreviews(LongArrayList keys, java.util.function.LongPredicate added) {
            keys.removeIf((long key) -> asked.containsKey(key) && tick - asked.get(key) <= RETRY_TICKS);
            sortByRank(keys, key -> standInOrder(key, bx, bz, lookX, lookZ, finest, hole, outer, added));
            out.previews.addAll(keys);
        }

        private FarZoom.Horizon horizon() {
            FarZoom.Horizon horizon = view.horizon();
            // The view's own columns, not those kept from elsewhere, of which there may be as many again.
            for (var entry : Long2ObjectMaps.fastIterable(columns)) {
                long key = entry.getLongKey();
                if (!out.wanted.contains(key) && !oldWanted.contains(key)) continue;
                Column column = entry.getValue();
                int width = Far.width(column.level), half = width / 2;
                if (!view.across(column.x0 + half, column.z0 + half, width)) continue;
                horizon.add(column.x0 + half, column.z0 + half, width, column.lowY(), column.voxel());
                for (int quarter = 0; quarter < 4; quarter++) {
                    horizon.add(column.x0 + (quarter % 2 + 0.5) * half, column.z0 + (quarter / 2 + 0.5) * half, half,
                            column.quarter(quarter).lowY(), column.voxel());
                }
            }
            horizon.finish();
            return horizon;
        }
    }

    static final class PlanResult {
        FarFocus focus = FarFocus.EMPTY;
        final int[] counts = new int[5];
        final LongArrayList plan = new LongArrayList(), previews = new LongArrayList(), departed = new LongArrayList();
        final LongOpenHashSet wanted = new LongOpenHashSet(), zoomed = new LongOpenHashSet(), split = new LongOpenHashSet();
        /** Held columns wanted again, those to ask for again (see {@link FarUnsure}), and how many wanted ones are held, and their bytes. */
        final LongArrayList returned = new LongArrayList(), again = new LongArrayList();
        int held;
        long heldBytes;
        /** The part of {@link #split} for the world's sights, where a zoomed view splits more: the same set where none does. */
        LongOpenHashSet sightSplit = new LongOpenHashSet();
        final LongOpenHashSet zoomRoots = new LongOpenHashSet();
        ZoomWalkChanges walkChanges;
    }

    static final class ZoomWalkChanges {
        final LongOpenHashSet all, stationary;
        final int bx, bz, finest, hole, outer;

        ZoomWalkChanges(LongOpenHashSet changed, LongOpenHashSet meshed, int bx, int bz, int finest, int hole, int outer) {
            this.bx = bx;
            this.bz = bz;
            this.finest = finest;
            this.hole = hole;
            this.outer = outer;
            all = new LongOpenHashSet();
            stationary = new LongOpenHashSet();
            for (var it = changed.iterator(); it.hasNext(); ) {
                long key = it.nextLong();
                int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                long root = key;
                for (int at = level; at <= Far.MAX_LEVEL; at++) {
                    long ancestor = Far.key(at, x >> (at - level), z >> (at - level));
                    if (meshed.contains(ancestor)) {
                        root = ancestor;
                        break;
                    }
                }
                all.add(root);
                if (!Far.refined(level, x, z, bx, bz, finest, hole, outer)) stationary.add(root);
            }
            dropCoveredRoots(stationary);
            dropCoveredRoots(all);
        }

        LongOpenHashSet roots(int x, int z, int finest, int hole, int outer) {
            return x == bx && z == bz && this.finest == finest && this.hole == hole && this.outer == outer ? stationary : all;
        }
    }

    static void changedRoots(LongOpenHashSet from, LongOpenHashSet to, LongOpenHashSet roots) {
        for (var it = from.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            if (to.contains(key)) continue;
            roots.add(key);
        }
    }

    static void dropCoveredRoots(LongOpenHashSet roots) {
        for (var it = roots.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            int x = Far.x(key), z = Far.z(key);
            for (int level = Far.level(key) + 1; level <= Far.MAX_LEVEL; level++) {
                x >>= 1;
                z >>= 1;
                if (roots.contains(Far.key(level, x, z))) {
                    it.remove();
                    break;
                }
            }
        }
    }

    private void apply(PlanSnapshot input) {
        PlanResult out = input.out;
        int bx = input.bx, bz = input.bz, hole = input.hole;
        int[] lead = input.lead, counts = out.counts;
        LongOpenHashSet zoomed = out.zoomed;
        for (long key : out.departed) places.want(Far.level(key), Far.x(key), Far.z(key), ticks);
        wantedKeys = out.wanted;
        // As of when the plan was begun, and what changed since.
        wantedHeld = out.held + changedColumns.columns(wantedKeys);
        wantedBytes = out.heldBytes + changedColumns.bytes(wantedKeys);
        waking.addAll(out.returned);
        plannedBatch = null;
        // The walk splits just the columns the plan asked for the children of, and walks again when they change.
        if (!out.zoomRoots.isEmpty() || input.oldSplit != zoomSplit) {
            changedZoomRoots = input.oldSplit == walkSplit && input.oldSplit == zoomSplit ? out.walkChanges : null;
            zoomSplit = out.split;
            zoomVersion++;
        }
        sightSplit = input.view == null ? zoomSplit : out.sightSplit;
        this.zoom = input.view;
        zoomSeen = zoomed.size();
        zoomWanted = zoomed.size();
        wanted = counts[0];
        planSize = counts[4];
        settled = counts[1];
        wantedInView = counts[2];
        settledInView = counts[3];
        // A request the server dropped (its player had moved on) or one for a place left behind
        // frees its place for the columns wanted now; one still wanted is asked for again later.
        // One whose real column came and waits to be read stays, so the 192 asked for still count it (see FarDecodeQueue).
        requested.long2IntEntrySet().removeIf(entry -> {
            boolean late = ticks - entry.getIntValue() > RETRY_TICKS;
            boolean unwanted = !Far.kept(entry.getLongKey(), bx, bz, input.finest, hole, input.outer)
                    && (lead == null || !Far.kept(entry.getLongKey(), lead[0], lead[1], input.finest, hole, input.outer)) && !zoomed.contains(entry.getLongKey());
            boolean go = FarRequests.letGo(unwanted, late, waitingReal(entry.getLongKey()));
            // One asked for again, for land that stands already, has a turn of its own.
            if (go && !again.letGo(entry.getLongKey(), late, ticks) && late && !unwanted) unanswered.missed(entry.getLongKey());
            return go;
        });
        again.plan(out.again, key -> !asks.recent(key, RETRY_TICKS, ticks));
        // What a zoomed view looks at comes first, already in order: the player is looking right at it, and behind
        // everything else it sharpened only once the whole far view had loaded.
        focus = out.focus;
        decodes.focus(focus);
        plan = out.plan;
        unanswered.planned(plan, requested.keySet());
        planned = 0;
        replanned = true;
        previewPlan = out.previews;
        previewCursor = 0;
        previewsAsked.long2IntEntrySet().removeIf(entry -> ticks - entry.getIntValue() > RETRY_TICKS && !decodes.contains(entry.getLongKey()));
    }

    /**
     * Whether to ask the server for quick stand-ins of the two coarsest levels' columns: on unless
     * {@code -Dearthplatform.far.previews=false}, which shows the far terrain as it came before them.
     */
    private static final boolean PREVIEWS = !"false".equals(System.getProperty("earthplatform.far.previews"));

    /** Bound fresh background work while the crosshair and the rest of its real patch are loading. */
    private static final int PATCH_BACKGROUND_COLUMNS = Math.max(1, Integer.getInteger("earthplatform.zoom.backgroundColumns", 4));

    private boolean fillingPatch() { return patch != null && patch.filling(); }

    private int requestWindow() { return fillingPatch() ? Math.min(IN_FLIGHT, PATCH_BACKGROUND_COLUMNS) : inFlight.size(); }

    /**
     * Asks for the stand-ins of the coarsest columns that hold nothing, all at once: they cost the
     * server a millisecond or two each, so the horizon stands seconds after arriving somewhere
     * new instead of the half minute and more its real columns take. The ones drawn at their own
     * level and in view first, nearest first, then the middles in view, which stand in for the finer
     * levels until those come; then the same behind.
     */
    /**
     * Sorts {@code keys} in place by {@code rank}, lowest first, and by key among equal ranks. Each rank is worked
     * out once and sorted beside its key: looking both ranks up in a map at every comparison, tens of thousands of
     * keys every plan, was about a seventh of the render thread while a far view filled.
     */
    static void sortByRank(LongArrayList keys, java.util.function.LongUnaryOperator rank) {
        int size = keys.size();
        if (size < 2) return;
        long[] ranks = new long[size], sorted = keys.elements();
        for (int i = 0; i < size; i++) ranks[i] = rank.applyAsLong(sorted[i]);
        it.unimi.dsi.fastutil.longs.LongArrays.quickSort(ranks, sorted, 0, size);
    }

    private void askPreviews() {
        int room = Math.min(requestWindow() - previewsAsked.size(), CubePayloads.FarPreviewRequest.MAX_KEYS);
        if (room <= 0 || previewCursor == previewPlan.size()) return;
        LongArrayList ask = new LongArrayList();
        int stop = Math.min(previewPlan.size(), previewCursor + room);
        while (previewCursor < stop) {
            long key = previewPlan.getLong(previewCursor++);
            if (columns.containsKey(key) || previewsAsked.containsKey(key) || decodes.contains(key)) continue;
            ask.add(key);
            previewsAsked.put(key, ticks);
        }
        if (ask.isEmpty()) return;
        standInAsks.asked(ask, ticks);
        server.accept(new CubePayloads.FarPreviewRequest(ask.toLongArray()));
    }

    private static final int BACKDROP_LEVEL = Far.BACKDROP_LEVEL;

    /**
     * The order stand-ins are asked for and first meshed in: what is in view first; of that the
     * backdrop, then the levels' own rings from the coarsest in, nearest first in each. The real
     * columns come from the player outward, so the two meet in the middle, and the ground round
     * the player, which the real columns reach in a second or two anyway, does not wait behind
     * stand-ins for it. Then the edge a distance past the default adds (see {@link Far#DEFAULT_OUTER}),
     * which is several times the columns of the backdrop inside it: asked for with that, it held up the
     * stand-ins near by. The finer levels' middles last. The rings near by that are out of view stay behind the
     * edge in view: ahead of it, the edge a player looks at came about half as late again. The server makes the
     * edge's stand-ins on threads of their own, so what is near never waits on them there.
     */
    static long standInOrder(long key, int bx, int bz, double lookX, double lookZ, int finest, int hole, int outer) {
        return standInOrder(key, bx, bz, lookX, lookZ, finest, hole, outer, Far.added(bx, bz, finest, hole, outer));
    }

    /** The same, with what the distance adds ({@link Far#added}) already worked out, for a whole list of keys. */
    private static long standInOrder(long key, int bx, int bz, double lookX, double lookZ, int finest, int hole, int outer,
            java.util.function.LongPredicate added) {
        int level = Far.level(key), width = Far.width(level);
        long x0 = (long) Far.x(key) * width, z0 = (long) Far.z(key) * width;
        long dx = Math.max(0, Math.max(x0 - bx, bx - (x0 + width))), dz = Math.max(0, Math.max(z0 - bz, bz - (z0 + width)));
        int tier = level >= BACKDROP_LEVEL ? added.test(key) ? 2 : 0 : Far.refined(level, Far.x(key), Far.z(key), bx, bz, finest, hole, outer) ? 3 : 1;
        return (inView(key, bx, bz, lookX, lookZ) ? 0 : 4L << 40) + ((long) tier << 40) + ((long) (Far.MAX_LEVEL - level) << 32) + Math.min(Math.max(dx, dz), (1L << 32) - 1);
    }

    /** Whether columns never meshed go ahead of remeshes, in their own order; {@code -Dearthplatform.far.firstMeshOrder=false} for comparing. */
    private static final boolean FIRST_MESH_ORDER = !"false".equals(System.getProperty("earthplatform.far.firstMeshOrder"));
    /** Whether the far meshers' queue grows with the frame time; {@code -Dearthplatform.far.meshQueue=false} for comparing. */
    private static final boolean MESH_QUEUE = !"false".equals(System.getProperty("earthplatform.far.meshQueue"));

    /** The order real columns never meshed are first meshed in: in view first, from the player outward. */
    private long firstMeshOrder(long key, int bx, int bz) {
        int level = Far.level(key), width = Far.width(level);
        long x0 = (long) Far.x(key) * width, z0 = (long) Far.z(key) * width;
        long dx = Math.max(0, Math.max(x0 - bx, bx - (x0 + width))), dz = Math.max(0, Math.max(z0 - bz, bz - (z0 + width)));
        if (!RING_ORDER) return (inView(key, bx, bz) ? -1L << 40 : 4L << 40) + Math.max(dx, dz);
        // In the order they were asked for: a column behind the player can be one of the four, or sixteen, a coarse
        // column in view waits for before it gives way (see priority). Left behind everything in view, the level 6
        // columns behind the player were meshed last, and on a Mac the coarsest stand-in stood over ground that was
        // all there from 3 s until 10 s.
        return Math.min(priority(key, bx, bz), 1L << 39) - (1L << 40);
    }

    /** Stand-ins received and how many of them their real columns have replaced, for diagnostics. */
    public String previews() { return previewsOffered ? previewsReceived + " stand-ins, " + previewsReplaced + " replaced" : "no stand-ins"; }

    /**
     * The most columns at the head of a new plan asked for once more though they are asked for already, {@code
     * -Dearthplatform.far.refresh}, 0 for none. The server makes what waits in the order of the latest plan it was told
     * of (see {@code FarSchedule}), so after a turn or a move what the player looks at now is made before what was
     * asked for earlier. A server without that ignores columns asked for twice.
     */
    private static final int REFRESH = Math.max(0, Integer.getInteger("earthplatform.far.refresh", 2048));
    /** Set when a new plan takes over, until the server is told of it. */
    private boolean replanned;

    /**
     * Tells the server the plan is new, then asks in the plan's order for the head of it: columns asked for and not
     * back once more, and between them the columns the new plan puts ahead that were never asked for. For those there
     * is room for a second window over the usual one, or after a turn the old view's columns, all still asked for,
     * would leave none for the new view until they came.
     */
    private boolean waitingReal(long key) {
        return decodes.waitingReal(key) || LocalPipe.hasPendingFarReal(world.client().dimension(), key);
    }

    private void refresh() {
        if (requested.isEmpty()) return;
        LongArrayList keys = new LongArrayList();
        LongArrayList fresh = new LongArrayList();
        int room = fillingPatch() ? 0 : Math.min(Math.min(MOST_IN_FLIGHT, 2 * requestWindow()) - requestsOpen(), MOST_IN_FLIGHT - requested.size());
        planned = FarRequests.again(plan, REFRESH, room, key -> requested.containsKey(key) && !waitingReal(key),
                unanswered.fresh(FarRequests.onItsWay(key -> { Column have = held(key); return have != null && !have.preview; }, requested::containsKey, this::waitingReal)), keys, fresh);
        if (keys.isEmpty()) return;
        for (int i = 0; i < fresh.size(); i++) requested.put(fresh.getLong(i), ticks);
        server.accept(new CubePayloads.FarRequest(new long[0]));
        for (int from = 0; from < keys.size(); from += CubePayloads.FarRequest.MAX_KEYS)
            send(keys.subList(from, Math.min(keys.size(), from + CubePayloads.FarRequest.MAX_KEYS)));
    }

    private void send(LongList keys) {
        asks.asked(keys, ticks);
        server.accept(new CubePayloads.FarRequest(keys.toLongArray()));
    }

    /** Requests that take room in the window: of those for columns held already, no more than their share of it as it is now. */
    private int requestsOpen() { return requested.size() - again.beyond(requestWindow()); }

    private static final int MAX_REQUEST_PACKETS_PER_TICK = 4;
    /** Where requests go; a test puts a server of its own here. */
    private java.util.function.Consumer<net.minecraft.network.protocol.common.custom.CustomPacketPayload> server = payload -> Platform.INSTANCE.sendToServer(payload);

    /** Tops the columns asked of the server back up to the active request window, in the plan's order; the server makes them in the order asked. */
    private void request() {
        if (replanned) {
            replanned = false;
            if (REFRESH > 0) refresh();
        }
        int window = requestWindow(), room = Math.min(window - requestsOpen(), MOST_IN_FLIGHT - requested.size());
        if (room <= 0 || planned >= plan.size() && unanswered.isEmpty() && !again.waiting(window)) return;
        LongArrayList keys = new LongArrayList();
        var onItsWay = FarRequests.onItsWay(key -> { Column have = held(key); return have != null && !have.preview; }, requested::containsKey, this::waitingReal);
        // Its answer may have come since the plan that says to ask was begun.
        LongPredicate askedAlready = key -> asks.recent(key, RETRY_TICKS, ticks) || requested.containsKey(key) || waitingReal(key) || changedColumns.hasAnswer(key)
                || plannedBatch != null && plannedBatch.hasAnswer(key);
        for (int packets = 0; packets < MAX_REQUEST_PACKETS_PER_TICK && room > 0; packets++) {
            keys.clear();
            int most = Math.min(room, CubePayloads.FarRequest.MAX_KEYS);
            // A real column received and not read yet is on its way as much as one asked for; a stand-in waiting is not.
            planned = unanswered.next(plan, planned, most, window, requested.keySet(), onItsWay, keys);
            // With nothing left missing, those held that may have been built on since (see FarUnsure).
            boolean held = keys.isEmpty() && again.waiting(window);
            if (held) {
                again.next(most, window, askedAlready, keys);
                askedAgain += keys.size();
            }
            if (keys.isEmpty()) break;
            for (int i = 0; i < keys.size(); i++) requested.put(keys.getLong(i), ticks);
            if (held) {
                asks.asked(keys, ticks);
                server.accept(checks.ask(keys, key -> { Column have = columns.get(key); return have == null ? 0 : have.picture; }, ticks));
            }
            else send(keys);
            room -= keys.size();
        }
    }

    /**
     * Levels whose middles stand in while the finer levels inside them load. The two coarsest
     * levels' columns cost four to thirteen times as much to make as the rest (at Yosemite, 33
     * and 97 ms against 4 to 15), and their middles only ever stand in for the 23 to 94 km the
     * next finer square already covers, so making them first spent the first minute after
     * arriving on ground nobody sees.
     */
    private static final int STAND_IN_LEVELS = 6;
    /** How much later the two coarsest levels' own rings come, past the haze, where only mountains show. */
    private static final double LEVEL_7_LATER = 1.5, LEVEL_8_LATER = 2.0;

    /**
     * The order to ask for a column in: by how far it is from a position in its own widths, so the
     * columns right around the player come first instead of last, when coarse voxels stood in
     * for them close up after every move. Columns out of view, and the two coarsest levels, wait.
     */
    /**
     * Whether far terrain's real columns come in as rings growing out from the player: asked for and first meshed by
     * how many blocks away they are, whatever their level. Before, each level filled its own ring from its inside
     * out at once, so the far levels, a few columns covering kilometres each, stood finished while the ground
     * between them and the player was still coming. The quick stand-ins keep their own order, the horizon first:
     * brought in nearest first they stood as slabs over the player's ground until the real columns replaced them.
     * A middle's real column comes just before its children, and four siblings count as in view together.
     * {@code -Dearthplatform.far.ringOrder=false} for the old order, for comparing.
     */
    static final boolean RING_ORDER = !"false".equals(System.getProperty("earthplatform.far.ringOrder"));

    /** How far in blocks the nearest point of a square is from a position, as the crow flies. */
    static long blocksAway(long x0, long z0, int width, int bx, int bz) {
        long dx = Math.max(0, Math.max(x0 - bx, bx - (x0 + width))), dz = Math.max(0, Math.max(z0 - bz, bz - (z0 + width)));
        return (long) Math.sqrt((double) dx * dx + (double) dz * dz);
    }

    /**
     * How much later a square out of view is asked for: {@link ViewOrder#later} at the point of it nearest the way
     * the player looks. A square reaching into view counts as in view, so a coarse column never weighs more than
     * the finer ones inside it.
     */
    static double viewWeight(long x0, long z0, int width, int bx, int bz, double lookX, double lookZ) {
        double ax = x0 - bx, az = z0 - bz, cx = ax + width, cz = az + width;
        if (ax <= 0 && cx >= 0 && az <= 0 && cz >= 0) return 1.0;
        // The look ray through the square: straight ahead of the player.
        double near = 0, far = Double.MAX_VALUE;
        boolean hit = true;
        if (lookX != 0) { double a = ax / lookX, b = cx / lookX; near = Math.max(near, Math.min(a, b)); far = Math.min(far, Math.max(a, b)); }
        else hit = ax <= 0 && cx >= 0;
        if (lookZ != 0) { double a = az / lookZ, b = cz / lookZ; near = Math.max(near, Math.min(a, b)); far = Math.min(far, Math.max(a, b)); }
        else hit &= az <= 0 && cz >= 0;
        if (hit && near <= far) return 1.0;
        return Math.min(Math.min(ViewOrder.later(ax, az, lookX, lookZ, 0), ViewOrder.later(cx, az, lookX, lookZ, 0)),
                Math.min(ViewOrder.later(ax, cz, lookX, lookZ, 0), ViewOrder.later(cx, cz, lookX, lookZ, 0)));
    }

    /**
     * How many times as far real far terrain straight behind the player counts as when it is asked for and first
     * meshed in ring order ({@code -Dearthplatform.far.behind}, 4 as it was), and the blocks round the player within
     * which ground behind counts as it is ({@code -Dearthplatform.far.allRound}).
     */
    static final double FAR_BEHIND = Math.max(1.0, Double.parseDouble(System.getProperty("earthplatform.far.behind", "16")));
    static final int ALL_ROUND = Integer.getInteger("earthplatform.far.allRound", 512);

    interface Children { boolean at(int level, int x, int z, int bx, int bz); }

    private long priority(long key, int bx, int bz) {
        return priority(key, bx, bz, lookX, lookZ, finest, Far.hole(), outer, this::childrenReady);
    }

    static long priority(long key, int bx, int bz, double lookX, double lookZ, int finest, int hole, int outer, Children ready) {
        int level = Far.level(key), width = Far.width(level);
        long x0 = (long) Far.x(key) * width, z0 = (long) Far.z(key) * width;
        long dx = Math.max(0, Math.max(x0 - bx, bx - (x0 + width))), dz = Math.max(0, Math.max(z0 - bz, bz - (z0 + width)));
        int x = Far.x(key), z = Far.z(key);
        int levelHole = Far.hole(level, hole, outer);
        // Level-0 columns hidden directly under loaded near chunks wait behind the visible ring right outside them.
        long hiddenNear = level == Far.FINEST_LEVEL
                && blocksAway(x0, z0, width, bx, bz) < Math.max(0.0, FarZoom.nearBlocks - 32.0) ? (1L << 24) : 0L;
        if (RING_ORDER) {
            int up = level == STAND_IN_LEVELS && level + 2 <= Far.MAX_LEVEL ? 2 : level < Far.MAX_LEVEL ? 1 : 0;
            int pwidth = width << up;
            long px0 = (long) (x >> up) * pwidth, pz0 = (long) (z >> up) * pwidth;
            double together = viewWeight(px0, pz0, pwidth, bx, bz, lookX, lookZ);
            if (together > 1.0 && ViewOrder.BEHIND > 1.0) {
                together = blocksAway(px0, pz0, pwidth, bx, bz) < ALL_ROUND ? 1.0 : 1.0 + (together - 1.0) * (FAR_BEHIND - 1.0) / (ViewOrder.BEHIND - 1.0);
            }
            long away = (long) (blocksAway(px0, pz0, pwidth, bx, bz) * together) * 32;
            long drawn = away + 16 + (Far.MAX_LEVEL - level) + hiddenNear;
            if (!Far.refined(level, x, z, bx, bz, finest, hole, outer)) return drawn;
            if (Math.max(Math.abs(x - Far.column(bx, level)), Math.abs(z - Far.column(bz, level))) >= levelHole - 1) return drawn;
            return level <= STAND_IN_LEVELS && !ready.at(level, x, z, bx, bz) ? away + (Far.MAX_LEVEL - level) : drawn + (1L << 32);
        }
        double behind = ViewOrder.later(x0 + width / 2.0 - bx, z0 + width / 2.0 - bz, lookX, lookZ, width);
        double later = level == 7 ? LEVEL_7_LATER : level == 8 ? LEVEL_8_LATER : 1.0;
        long order = (long) (Math.max(dx, dz) * 100 * behind * later) / width * 8 + level + hiddenNear;
        if (!Far.refined(level, x, z, bx, bz, finest, hole, outer)) return order;
        int rings = Math.max(Math.abs(x - Far.column(bx, level)), Math.abs(z - Far.column(bz, level)));
        if (rings >= levelHole - 1) return order;
        return level <= STAND_IN_LEVELS && !ready.at(level, x, z, bx, bz) ? order : order + (1L << 32);
    }

    /**
     * The finest level worth asking for. A level's hole is no wider than the player's height above
     * the ground is worth nothing more, as it only covers the ground straight below. Speed counts
     * too: each level is a ring 47 columns across, so crossing one column width brings in 47 new
     * ones, and at the jet stream's 1,500 blocks a second level 4 alone needs about 480 columns a
     * second, more than the server keeps up with. Coming back down needs a fifth less height and
     * half the speed, so the levels do not flicker at the edge.
     */
    static int finest(double height, double blocksPerSecond, int current) {
        return finest(height, blocksPerSecond, current, false);
    }

    /**
     * As {@link #finest(double, double, int)}, optionally allowing {@link Far#FINEST_LEVEL} (1x1x1 single-block
     * columns) right outside near chunks while close to the ground and moving below 100 blocks/s.
     */
    static int finest(double height, double blocksPerSecond, int current, boolean blockLevel) {
        int finest = blockLevel ? Far.FINEST_LEVEL : Far.MIN_LEVEL;
        if (finest == Far.FINEST_LEVEL) {
            double blockHeight = Math.max(240.0, (double) Far.hole(Far.MIN_LEVEL) * Far.width(Far.FINEST_LEVEL));
            double heightLimit = blockHeight * (Far.FINEST_LEVEL < current ? 0.8 : 1.0);
            double speedLimit = 100.0 * (current > Far.FINEST_LEVEL ? 0.5 : 1.0);
            if (height < heightLimit && blocksPerSecond < speedLimit) return Far.FINEST_LEVEL;
            finest = Far.MIN_LEVEL;
        }
        int hole = Far.hole();
        while (finest < Far.MAX_LEVEL && hole * Far.width(finest) * (finest < current ? 0.8 : 1.0) <= height) finest++;
        double slack = current > finest ? 0.5 : 1.0;
        if (blocksPerSecond >= JET_BLOCKS_PER_SECOND * slack) finest = Math.max(finest, JET_LEVEL);
        else if (blocksPerSecond >= FAST_BLOCKS_PER_SECOND * slack) finest = Math.max(finest, 3);
        return finest;
    }

    /** Further in one tick than any flight goes: the player was put there, by a teleport or a respawn. */
    private static final double PUT_BLOCKS = 256;
    /** Where the player was when the finest level was last chosen. */
    private double choseX = Double.NaN, choseY, choseZ;
    /** The level of the column {@link #ground} last read, past the coarsest when it read none. */
    private int groundFrom;
    /** The finest of those the finest level has been chosen from since the player was put where they are. */
    private int choseFrom;
    /** A player moving less than this in a tick, about a walk, is slow. */
    private static final double SLOW_BLOCKS = 0.3;
    /** How many ticks on end the margin alone holds a slow player's level coarser before it lets go: five seconds. */
    static final int REST_TICKS = 100;
    /** The ticks on end that has been so, and the coarsest level the rule without the margin gave in them. */
    private int heldTicks, heldAt;

    /**
     * Chooses the finest level for where the player is, and returns how high over the ground that is. The margin
     * that keeps a level from flapping (see {@link #finest(double, double, int, boolean)}) holds along a way
     * travelled only: held over a teleport it kept the level of the place left, and a view come back to from higher up
     * stood one level coarser than before for as long as the player stayed there. Ground may load after the teleport,
     * so the margin is also left out, once, when the ground is read from a column finer than any since then. A coarser
     * one does not count, and each level counts once, so columns coming and going cannot make the level flap.
     *
     * <p>Nor does the margin hold for a player come to rest, or barely moving: it may put a change off, not leave a
     * coarser world for good. Once it alone has held the level for {@link #REST_TICKS} on end, the level is the one
     * the rule gives without it. A height swinging over a threshold starts the count anew each time it is over, so
     * the level stays.
     */
    double chooseFinest(double x, double y, double z, double blocksPerSecond, boolean blockLevel) {
        double dx = x - choseX, dy = y - choseY, dz = z - choseZ;
        boolean put = !(dx * dx + dy * dy + dz * dz < PUT_BLOCKS * PUT_BLOCKS);
        choseX = x;
        choseY = y;
        choseZ = z;
        double height = y - ground(Mth.floor(x), Mth.floor(z), y);
        int current = put || groundFrom < choseFrom ? Far.FINEST_LEVEL : finest;
        choseFrom = put ? groundFrom : Math.min(choseFrom, groundFrom);
        finest = finest(height, blocksPerSecond, current, blockLevel);
        int plain = finest(height, blocksPerSecond, Far.FINEST_LEVEL, blockLevel);
        // A paused player stands still but keeps its speed, which the speed's own margin goes by.
        boolean slow = blocksPerSecond < SLOW_BLOCKS * 20 && dx * dx + dy * dy + dz * dz < SLOW_BLOCKS * SLOW_BLOCKS;
        if (plain < finest && slow) {
            heldAt = heldTicks == 0 ? plain : Math.max(heldAt, plain);
            if (++heldTicks >= REST_TICKS) {
                finest = heldAt;
                heldTicks = 0;
            }
        } else heldTicks = 0;
        return height;
    }

    /** The ground's height under a block position from the finest column held there, or {@code fallback} when none is. */
    private double ground(int bx, int bz, double fallback) {
        for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
            Column column = held(level, Far.column(bx, level), Far.column(bz, level));
            if (column == null) continue;
            groundFrom = level;
            int row = column.topRow((bx - column.x0) >> level, (bz - column.z0) >> level);
            if (row >= 0) return column.baseY() + (row + 1) * (double) Far.voxel(level);
            return column.baseY();
        }
        groundFrom = Far.MAX_LEVEL + 1;
        return fallback;
    }

    /**
     * Whether the far terrain has open sea at a block column: the top of the finest column held there is water whose
     * top voxel holds the sea's top block Y {@code surface}, not land, ice or a lake above the sea. 1 for sea, 0 for
     * anything else, -1 while no column is held there.
     */
    public int sea(int bx, int bz, int surface) {
        for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
            Column column = held(level, Far.column(bx, level), Far.column(bz, level));
            if (column == null) continue;
            int x = (bx - column.x0) >> level, z = (bz - column.z0) >> level, voxel = Far.voxel(level);
            int row = column.topRow(x, z);
            if (row >= 0) {
                int bottom = column.baseY() + row * voxel;
                return column.state(x, row, z).getBlock() == net.minecraft.world.level.block.Blocks.WATER && surface >= bottom && surface < bottom + voxel ? 1 : 0;
            }
            return 0;
        }
        return -1;
    }

    /**
     * After a plan: lists the columns the view does not want any more, for {@link #evictSlice} to lay by, or goes on
     * with those listed. Columns go when they and the others laid by take more than {@link #keep} allows, the longest
     * unwanted first, and not for their age.
     */
    void evict() {
        // With no column left unwanted long enough to be laid by, going over every column for the unwanted ones, each
        // reached on the heap, twice a second even standing still, would be for nothing. Where the room is nearly used
        // up and few of them are laid by, all are, before those few have gone; then not again until most of these have.
        boolean replay = CubicClient.inReplay();
        boolean low = !replay && kept.size() * 4 < columns.size() - wantedHeld && over() > -keep.bytes() / 8;
        if (!eviction.running() && (replay ? excess() > 0 : low || ticks - oldestUnwanted > KEEP_TICKS)) {
            long start = System.nanoTime();
            restAll = low;
            eviction.collect(columns.values(), ticks);
            Timings.FAR_EVICT.since(start);
            // Listing and freeing begin with the next tick.
            evictedAt = ticks;
        }
        evictSlice();
    }

    /** Bytes held past the room for them (see {@link FarKeepBudget#over}). */
    private long over() { return keep.over(keptBytes(), columns.size() - wantedHeld, planSize); }

    /**
     * In a replay, columns held past the room for them. The plan alone can want more than MAX_COLUMNS (about 17,000 at
     * the default detail), and a replay cannot ask for a column again, so it keeps several times as many.
     */
    private int excess() { return columns.size() - Math.max(MAX_COLUMNS, planSize + SPARE_COLUMNS) * 4; }

    private final FarEviction<Column> eviction = new FarEviction<>(REAL_DECODER.worker, FarRenderer::evictRank);

    /**
     * Of columns as long unwanted, as a whole view left in one step is, the finest go first, and the four under one coarser
     * column together: it is drawn in place of its four unless all are there. So what a small budget keeps of a view is
     * all of its coarser levels, not a scatter of columns hardly any of which can be drawn.
     */
    static int evictRank(Column column) {
        return column.level << 14 | (Far.x(column.key) >> 1 & 127) << 7 | Far.z(column.key) >> 1 & 127;
    }
    /** The columns laid by. */
    private final FarKept kept = new FarKept();
    /** Whether the list being gone through is for all unwanted columns, not only those unwanted for {@link #KEEP_TICKS}. */
    private boolean restAll;
    /** The tick {@link #evictSlice} last ran. */
    private int evictedAt;
    /**
     * Most columns freed in a tick, and for how long: up to 10,000 a second, about twice what a fast fill brings. More is
     * freed a tick once too much is held (see {@link #evictSlice}), so that stays bounded.
     */
    private static final int EVICT_COLUMNS = 512;
    private static final long EVICT_NANOS = 1_000_000L;
    /** Bytes held too much for each further tick's worth to go in one: a thousand usual columns. */
    private static final long EVICT_BYTES = 1000 * FarKeepBudget.USUAL;

    /**
     * Frees a tick's worth of the columns laid by where too much is held, and lays by one of what {@link #evict} listed;
     * up to four where slow plans left no turn or far too much is held.
     */
    void evictSlice() {
        if (evictedAt == ticks) return;
        boolean replay = CubicClient.inReplay();
        long over = replay ? Math.max(0, excess()) * FarKeepBudget.USUAL : over();
        int turns = (int) Math.clamp(Math.max(ticks - evictedAt, 1 + over / EVICT_BYTES), 1, 4);
        evictedAt = ticks;
        if (!eviction.running() && (replay || over <= 0 || kept.size() == 0)) return;
        long start = System.nanoTime(), nanos = turns * EVICT_NANOS;
        int most = turns * EVICT_COLUMNS, gone = 0;
        // Those already laid by go first, in half the time where there is a list to go on with: neither waits for the other.
        if (!replay) gone = freeKept(most, start, eviction.running() ? nanos / 2 : nanos);
        if (eviction.running()) {
            int listed = eviction.slice(replay ? most : 8 * most, replay ? nanos : nanos / 2, System::nanoTime,
                    tick -> replay ? excess() > 0 : restAll || ticks - tick > KEEP_TICKS,
                    column -> columns.get(column.key) == column && !column.kept && !wantedKeys.contains(column.key),
                    places::lastWanted, replay ? this::evict : this::rest);
            if (replay) gone = listed;
            if (!eviction.running()) oldestUnwanted = eviction.oldest();
        }
        work.freed(gone);
        Timings.FAR_EVICT.since(start);
    }

    /**
     * Frees the columns laid by the longest while too much is held; returns how many went. Those only taken back into use
     * or put at the end of the chain count as well: there may be a whole view of them.
     */
    private int freeKept(int most, long start, long nanos) {
        int gone = 0;
        Column column;
        for (int step = 0; step < most && over() > 0 && (column = kept.first()) != null; step++) {
            if (step > 0 && step % 32 == 0 && System.nanoTime() - start >= nanos) break;
            int last = places.lastWanted(column);
            if (wantedKeys.contains(column.key)) wake(column);
            else if (last != column.keptSince) {
                // Wanted and left again since, before it was woken.
                kept.remove(column);
                kept.add(column, last);
            } else {
                evict(column);
                gone++;
            }
        }
        return gone;
    }

    /**
     * Lays by a column the view has not wanted for a while. It keeps its mesh, and is drawn from the first frame the
     * view comes back to it; but nothing that goes over the far terrain each frame looks at it (see {@link #forEachTop}).
     */
    private void rest(Column column) {
        kept.add(column, places.lastWanted(column));
        changedColumns.kept(column.key, true);
        removeTop(column);
    }

    private void takeBack(Column column) {
        if (!column.kept) return;
        kept.remove(column);
        changedColumns.kept(column.key, false);
    }

    /** Takes a column laid by back into use. */
    private void wake(Column column) {
        places.front(column);
        if (!column.kept) return;
        takeBack(column);
        addTop(column);
        if (column.outdated) {
            column.outdated = false;
            schedule(column);
        }
    }

    /** Columns held that the view wants again, to be woken a few a tick: a whole view at once took 5 to 15 ms. */
    private final LongArrayList waking = new LongArrayList();

    private void wakeSlice() {
        long start = waking.isEmpty() ? 0 : System.nanoTime();
        while (!waking.isEmpty()) {
            for (int i = Math.min(32, waking.size()); i > 0; i--) {
                Column column = columns.get(waking.removeLong(waking.size() - 1));
                // Not one left again meanwhile: it stays laid by.
                if (column != null && wantedKeys.contains(column.key)) wake(column);
            }
            if (System.nanoTime() - start >= EVICT_NANOS) break;
        }
    }

    private void evict(Column column) {
        columns.remove(column.key);
        ownBytes -= column.ownBytes;
        grew(column.key, -column.ownBytes, -1);
        changedColumns.set(column.key, null, false);
        places.remove(column);
        unlink(column);
        // A masked neighbour now sees this evicted side as absent: neighbour at() reads air,
        // border drops fall back to its own edge, and border seam faces/extensions can change.
        for (int i = 0; i < 4; i++) {
            Column side = held(column.neighbour(i));
            if (side != null && side.drawnCubes != null) schedule(side);
        }
        columnsVersion++;
        if (listed(column)) walkStale = true;
        dueColumns.remove(column);
        forget(column);
        free(column);
    }

    /**
     * No column held but no longer wanted, nor laid by, was last wanted before this tick (see {@link #evict}): the
     * oldest left by the last look for them, or that look's tick if none was left.
     */
    private int oldestUnwanted;

    /** Counts up whenever a column comes or goes; with {@link CubeRenderer#compiledVersion}, what {@link #mask} last saw. */
    private int columnsVersion, maskedColumns = -1, maskedCompiled = -1;

    /** How often the sea under the drawn cubes is looked over again, and what it was last time. */
    private static final int SUNK_TICKS = 20;
    private int sunkAt = Integer.MIN_VALUE / 2;
    private LongOpenHashSet sunk = new LongOpenHashSet();

    /**
     * The cubes of nothing but water from the lowest drawn in each column up: the sea goes on
     * below them, past the cubes loaded. Far terrain still draws inside them, so its seabed shows
     * through the water as it does farther out, where the deep sea was a pale grey-blue of sky
     * seen through water with nothing under it.
     */
    private LongOpenHashSet sunk(LongOpenHashSet compiled) {
        if (ticks - sunkAt < SUNK_TICKS) return sunk;
        sunkAt = ticks;
        LongOpenHashSet sunk = new LongOpenHashSet();
        for (LongIterator it = compiled.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            int x = CubeKey.x(key), z = CubeKey.z(key);
            if (compiled.contains(CubeKey.pack(x, CubeKey.y(key) - 1, z))) continue;
            // The lowest drawn cube of its column: climb while the cubes are all water.
            for (int y = CubeKey.y(key); ; y++) {
                long up = CubeKey.pack(x, y, z);
                if (!compiled.contains(up) || !allWater(world.cube(up))) break;
                sunk.add(up);
            }
        }
        this.sunk = sunk;
        return sunk;
    }

    private static boolean allWater(@Nullable io.earthplatform.minecraft.cubic.Cube cube) {
        if (cube == null) return false;
        // A palette keeps states no longer used, so count the blocks themselves.
        int[] water = new int[1];
        cube.section.getStates().count((state, count) -> { if (state.getBlock() == net.minecraft.world.level.block.Blocks.WATER) water[0] += count; });
        return water[0] == 4096;
    }

    /**
     * Hands each column the cubes the cube renderer already draws inside it (plus a voxel's margin),
     * and remeshes the columns whose set changed.
     */
    private void mask() {
        // Standing still nothing changes, and working the sets out again cost a third of the
        // render thread's own time every fourth tick.
        int compiledVersion = world.renderer().compiledVersion();
        if (compiledVersion == maskedCompiled && columnsVersion == maskedColumns) return;
        maskedCompiled = compiledVersion;
        maskedColumns = columnsVersion;
        LongOpenHashSet compiled = world.renderer().compiledCubes(), sunk = sunk(compiled);
        if (MASK_CHANGES && handedOut != null) maskChanges(compiled, sunk);
        else maskWhole(compiled, sunk);
        for (Column column : unmasked) column.unmasked = false;
        unmasked.clear();
        if (CHECK_MASK) checkMask(compiled, sunk);
    }

    /** Every column's cubes worked out afresh (see {@link #mask}). */
    private void maskWhole(LongOpenHashSet compiled, LongOpenHashSet sunk) {
        Long2ObjectOpenHashMap<LongOpenHashSet> sets = cubesByColumn(compiled, sunk);
        // Only the columns with drawn cubes in them, now or before, can change: going over every
        // column held for them took as long as working out the sets.
        List<Column> touched = new ArrayList<>(masked);
        for (LongIterator it = sets.keySet().iterator(); it.hasNext(); ) {
            Column column = held(it.nextLong());
            if (column != null && column.drawnCubes == null) touched.add(column);
        }
        for (Column column : touched) {
            LongOpenHashSet set = sets.get(column.key);
            if (Objects.equals(set, column.drawnCubes)) continue;
            // A cube gone from under a drawn column leaves a hole until it remeshes: that comes first.
            hand(column, set, column.drawnCubes != null && (set == null || !set.containsAll(column.drawnCubes)));
        }
        if (!MASK_CHANGES) return;
        // What was handed out, for the next mask to start from.
        handedOut = new LongOpenHashSet(compiled.size());
        for (LongIterator it = compiled.iterator(); it.hasNext(); ) {
            long cube = it.nextLong();
            if (!sunk.contains(cube)) handedOut.add(cube);
        }
    }

    /** The drawn cubes not sunk, by the held columns they are inside (plus a voxel's margin). */
    private Long2ObjectOpenHashMap<LongOpenHashSet> cubesByColumn(LongOpenHashSet compiled, LongOpenHashSet sunk) {
        Long2ObjectOpenHashMap<LongOpenHashSet> sets = new Long2ObjectOpenHashMap<>();
        for (LongIterator it = compiled.iterator(); it.hasNext(); ) {
            long cube = it.nextLong();
            if (sunk.contains(cube)) continue;
            int bx = CubeKey.x(cube) << 4, bz = CubeKey.z(cube) << 4;
            for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
                int v = Far.voxel(level);
                for (int x = Far.column(bx - v, level); x <= Far.column(bx + 15 + v, level); x++) {
                    for (int z = Far.column(bz - v, level); z <= Far.column(bz + 15 + v, level); z++) {
                        if (places.has(level, x, z)) sets.computeIfAbsent(Far.key(level, x, z), unused -> new LongOpenHashSet()).add(cube);
                    }
                }
            }
        }
        return sets;
    }

    /**
     * The same as {@link #maskWhole}, from what changed since the last mask: the cubes drawn, gone
     * or sunk since change the columns they are inside, and the columns received since have their
     * cubes worked out whole. Every other column's cubes are as that mask handed them out. Flying,
     * cubes come and go only at the edges of what is loaded, but working every column's cubes out
     * afresh, the coarse ones over all of them included, took a sixth of the render thread's time.
     */
    private void maskChanges(LongOpenHashSet compiled, LongOpenHashSet sunk) {
        LongOpenHashSet earlier = handedOut;
        LongArrayList gone = new LongArrayList(), come = new LongArrayList();
        for (LongIterator it = earlier.iterator(); it.hasNext(); ) {
            long cube = it.nextLong();
            if (!compiled.contains(cube) || sunk.contains(cube)) gone.add(cube);
        }
        for (LongIterator it = compiled.iterator(); it.hasNext(); ) {
            long cube = it.nextLong();
            if (!sunk.contains(cube) && !earlier.contains(cube)) come.add(cube);
        }
        for (int i = 0; i < gone.size(); i++) earlier.remove(gone.getLong(i));
        for (int i = 0; i < come.size(); i++) earlier.add(come.getLong(i));
        Long2ObjectOpenHashMap<LongArrayList> added = new Long2ObjectOpenHashMap<>(), removed = new Long2ObjectOpenHashMap<>();
        for (int i = 0; i < come.size(); i++) byColumn(come.getLong(i), added);
        for (int i = 0; i < gone.size(); i++) byColumn(gone.getLong(i), removed);
        LongOpenHashSet changed = new LongOpenHashSet(added.keySet());
        changed.addAll(removed.keySet());
        for (LongIterator it = changed.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            Column column = held(key);
            if (column == null || column.unmasked) continue;
            // A new set rather than the old one changed: a mesh under way may be reading that.
            LongOpenHashSet set = column.drawnCubes == null ? new LongOpenHashSet() : column.drawnCubes.clone();
            LongArrayList in = added.get(key), out = removed.get(key);
            if (in != null) for (int i = 0; i < in.size(); i++) set.add(in.getLong(i));
            if (out != null) for (int i = 0; i < out.size(); i++) set.remove(out.getLong(i));
            hand(column, set.isEmpty() ? null : set, out != null);
        }
        if (unmasked.isEmpty()) return;
        // The columns received since: only those over the cubes' ground can have any.
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (LongIterator it = earlier.iterator(); it.hasNext(); ) {
            long cube = it.nextLong();
            int bx = CubeKey.x(cube) << 4, bz = CubeKey.z(cube) << 4;
            minX = Math.min(minX, bx); maxX = Math.max(maxX, bx);
            minZ = Math.min(minZ, bz); maxZ = Math.max(maxZ, bz);
        }
        for (Column column : unmasked) {
            if (columns.get(column.key) != column) continue;
            LongOpenHashSet set = null;
            int level = column.level, x = Far.x(column.key), z = Far.z(column.key), width = Far.width(level), v = Far.voxel(level);
            // A cube at block x bx is inside it when its x is between column(bx - v) and column(bx + 15 + v), as in cubesByColumn.
            if ((long) x * width - 15 - v <= maxX && (long) (x + 1) * width + v - 1 >= minX && (long) z * width - 15 - v <= maxZ && (long) (z + 1) * width + v - 1 >= minZ) {
                for (LongIterator it = earlier.iterator(); it.hasNext(); ) {
                    long cube = it.nextLong();
                    int bx = CubeKey.x(cube) << 4, bz = CubeKey.z(cube) << 4;
                    if (x < Far.column(bx - v, level) || x > Far.column(bx + 15 + v, level) || z < Far.column(bz - v, level) || z > Far.column(bz + 15 + v, level)) continue;
                    if (set == null) set = new LongOpenHashSet();
                    set.add(cube);
                }
            }
            if (Objects.equals(set, column.drawnCubes)) continue;
            hand(column, set, column.drawnCubes != null && (set == null || !set.containsAll(column.drawnCubes)));
        }
    }

    /** Notes a cube under every held column it is inside, as {@link #cubesByColumn} goes over them. */
    private void byColumn(long cube, Long2ObjectOpenHashMap<LongArrayList> lists) {
        int bx = CubeKey.x(cube) << 4, bz = CubeKey.z(cube) << 4;
        for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
            int v = Far.voxel(level);
            for (int x = Far.column(bx - v, level); x <= Far.column(bx + 15 + v, level); x++) {
                for (int z = Far.column(bz - v, level); z <= Far.column(bz + 15 + v, level); z++) {
                    if (places.has(level, x, z)) lists.computeIfAbsent(Far.key(level, x, z), unused -> new LongArrayList()).add(cube);
                }
            }
        }
    }

    /** Gives a column its new cubes, remeshing it as soon as it needs; {@code lost} when some it had are gone. */
    private void hand(Column column, @Nullable LongOpenHashSet set, boolean lost) {
        boolean floorMoves = column.depths != null && column.packet != null && (column.drawnCubes == null) != (set == null);
        column.drawnCubes = set;
        if (set != null) masked.add(column);
        else masked.remove(column);
        scheduleMasked(column, lost);
        // Cardinal neighbours with drawn cubes read this column's drawnCubes snapshot to predict
        // its smoothing and border downhill-seam extensions; remesh them when this snapshot changes.
        for (int i = 0; i < 4; i++) {
            Column side = beside(column, i);
            if (side != null && side.drawnCubes != null) scheduleMasked(side, lost);
            // So do all where its water's floor moves between its true height and its voxels' (see FarMesher#floor).
            else if (side != null && floorMoves) scheduleMasked(side, false);
        }
        // Smooth ground takes the height of its corners from the columns across them too.
        if (floorMoves && column.level >= FarAtmosphere.smoothFrom(cruising)) for (int corner = 0; corner < 4; corner++) {
            Column diagonal = held(column.diagonal(corner));
            if (diagonal != null) scheduleMasked(diagonal, false);
        }
    }

    private void scheduleMasked(Column column, boolean lost) {
        if (lost && column.drawnPick == pickSerial) {
            due(column, ticks);
            return;
        }
        // Coarse columns under the finer ones near the player see every cube that compiles there;
        // remeshing each at once kept the far meshers busy with columns nobody sees, so hidden
        // ones gather their changes into one remesh a while later.
        if (column.drawnPick == pickSerial || !column.meshed) schedule(column);
        else {
            column.maskStale = true;
            staleMasks.add(column);
            if (column.due < 0) due(column, ticks + HIDDEN_SETTLE_TICKS);
        }
    }

    /** For {@link #CHECK_MASK}: works every column's cubes out afresh and logs where they differ from what a mask handed out. */
    private void checkMask(LongOpenHashSet compiled, LongOpenHashSet sunk) {
        Long2ObjectOpenHashMap<LongOpenHashSet> sets = cubesByColumn(compiled, sunk);
        int wrong = 0;
        StringBuilder differ = new StringBuilder();
        for (Column column : columns.values()) {
            LongOpenHashSet set = sets.get(column.key);
            if (Objects.equals(set, column.drawnCubes)) continue;
            if (wrong++ < 6) differ.append(" [L").append(column.level).append(' ').append(Far.x(column.key)).append(',').append(Far.z(column.key))
                    .append(" has ").append(column.drawnCubes == null ? 0 : column.drawnCubes.size()).append(" of ").append(set == null ? 0 : set.size()).append(']');
        }
        if (wrong > 0) EarthPlatformMod.LOGGER.warn("Far mask check: {} columns differ from a whole mask (after {} masks that matched):{}", wrong, masksMatched, differ);
        else if (++masksMatched % 100 == 1) EarthPlatformMod.LOGGER.info("Far mask check: {} masks matched", masksMatched);
    }

    private int masksMatched;

    /**
     * Starts due meshes, the drawn columns nearest the player first, keeping only a short queue at
     * the workers: with every due column queued at once, in no order, a backlog (after a teleport
     * or a shader reload) left coarse stand-ins near the player until it had all drained.
     */
    private void submitDue(int bx, int bz) { submitDue(bx, bz, false); }

    /** Starts the due meshes, or with {@code now} every waiting one, without the few ticks' wait for neighbours. */
    private void submitDue(int bx, int bz, boolean now) {
        // Only the first few can start. Ordering every waiting column each tick, as after a long
        // teleport with tens of thousands of them, took the render thread longer than the meshing.
        // At a low frame rate the meshers finish far more than the short queue between two frames' uploads, and stood idle.
        // It follows the smoothed frame time, a step a tick: from one slow frame's time it jumped to 2,048 at once.
        int target = MESH_QUEUE ? FarFramePace.meshTarget(pace.smoothed(), MESH_THREADS, MESHES_IN_FLIGHT) : MESHES_IN_FLIGHT;
        if (!now) {
            pacedCap = FarFramePace.meshCap(pacedCap, target);
            // Let go, the queue grows back a step at a time too.
            meshCap = FarFramePace.meshCap(meshCap, MESH_QUEUE && FarFlightPace.ENABLED ? flight.meshCap(pacedCap) : pacedCap);
        }
        flightWaiting = 0;
        boolean patchFill = !now && fillingPatch();
        boolean countWaiting = !now && !patchFill && MESH_QUEUE && FarFlightPace.ENABLED
                && flight.holding() && pacedCap > meshCap;
        int eligible = 0;
        int admission = now ? target : meshCap;
        if (patchFill) admission = Math.min(admission, PATCH_BACKGROUND_COLUMNS);
        int free = admission - meshing;
        if (dueColumns.isEmpty()) return;
        admissionBatch.begin(Math.min(free, dueColumns.size()));
        var added = Far.added(bx, bz, finest, Far.hole(), outer);
        for (Column column : dueColumns) {
            if (!now && column.due > ticks) continue;
            if (column.building) {
                alreadyBuilding.add(column);
                continue;
            }
            if (countWaiting) eligible++;
            if (free <= 0) continue;
            // A zoomed child is invisible until its siblings along the path are
            // drawable too. Use the same bounded ordering for the mesh and network.
            int focused = focus.size() == 0 || column.preview ? -1 : focus.rank(column.key);
            if (focused >= 0 && (!column.meshed || column.showingPreview)) {
                admissionBatch.offer(Long.MIN_VALUE + focused, column);
                continue;
            }
            long order;
            // A column never meshed and in view fills a hole there: before the remeshes of what is drawn already, the
            // real ones first, then the stand-ins in their own order; one behind comes after the remeshes. Between
            // the two go the remeshes of the two finest levels' drawn columns, the ground round the player: its
            // first meshes are made before its neighbours and the cubes over it are known, and on a Mac, left
            // behind some seventeen thousand stand-ins, it stood as slabs and steps for two seconds longer.
            // A stand-in over the player's own ground is not hurried: meshed, the walk draws it whole over the finer levels
            // until every finer column under it is in, a slab for the first seconds after a travel. The rest of the
            // middles still come early, so no sky shows between the horizon and the near ground.
            boolean overGround = column.preview && Far.refined(column.level, Far.x(column.key), Far.z(column.key), bx, bz, finest)
                    && nearSquare(column, bx, bz);
            if (FIRST_MESH_ORDER && !column.meshed && !overGround) order = column.preview ? standInOrder(column.key, bx, bz, lookX, lookZ, finest, Far.hole(), outer, added) - (4L << 40) : firstMeshOrder(column.key, bx, bz) - (5L << 40);
            else if (FIRST_MESH_ORDER && column.drawnPick == pickSerial && column.level <= finest + 1) order = priority(column.key, bx, bz) - (5L << 40);
            else order = (column.drawnPick == pickSerial ? 0 : 1L << 40) + priority(column.key, bx, bz);
            admissionBatch.offer(order, column);
        }
        // Submitting clears the due flag, so do this only once traversal has ended.
        try {
            for (Column column : alreadyBuilding) submit(column);
            admissionBatch.sort();
            for (int i = 0; i < admissionBatch.size(); i++) submit(admissionBatch.get(i));
            if (countWaiting) flightWaiting = eligible - admissionBatch.size();
        } finally {
            admissionBatch.clear();
            alreadyBuilding.clear();
        }
    }

    private final FarAdmission<Column> admissionBatch = new FarAdmission<>();
    private final List<Column> alreadyBuilding = new ArrayList<>();

    /** Whether a column's square reaches within the two finest levels' rings round the player. */
    private boolean nearSquare(Column column, int bx, int bz) {
        int width = Far.width(column.level);
        long dx = Math.max(0, Math.max(column.x0 - bx, bx - (column.x0 + width))), dz = Math.max(0, Math.max(column.z0 - bz, bz - (column.z0 + width)));
        return Math.max(dx, dz) < 24L * Far.width(Math.min(Far.MAX_LEVEL, finest + 1));
    }

    /** Sets when a column is next meshed, keeping {@link #dueColumns} to the columns with a time. */
    private void due(Column column, int at) {
        column.due = at;
        dueColumns.add(column);
    }

    /** The columns waiting to be meshed: those with a {@code due} time, so a tick looks at them alone, not every column held. */
    private final java.util.Set<Column> dueColumns = new java.util.HashSet<>();
    /**
     * The columns whose remesh waits while they are hidden (see {@link Column#maskStale}), so a tick
     * looks at them alone for any drawn again; looking at every drawn column for them, tens of
     * thousands spread over the heap, took a few milliseconds a tick.
     */
    private final java.util.Set<Column> staleMasks = new java.util.HashSet<>();
    /** The columns with cubes drawn in them (see {@link Column#drawnCubes}), the only ones {@link #mask} can change. */
    private final java.util.Set<Column> masked = new java.util.HashSet<>();
    /** The columns received since the last mask (see {@link Column#unmasked}). */
    private final List<Column> unmasked = new ArrayList<>();
    /** The cubes the last mask handed out, drawn and not sunk, for the next one to start from (see {@link #maskChanges}); null before the first. */
    @Nullable private LongOpenHashSet handedOut;
    /**
     * Whether a mask works from what changed since the last one (see {@link #maskChanges});
     * {@code -Dearthplatform.far.maskChanges=false} works every column's cubes out afresh each time,
     * for comparing. The same cubes for every column either way.
     */
    private static final boolean MASK_CHANGES = !"false".equals(System.getProperty("earthplatform.far.maskChanges"));
    /** With {@code -Dearthplatform.far.checkMask=true}, every mask also works every column's cubes out afresh and logs any that differ, which none should. */
    private static final boolean CHECK_MASK = Boolean.getBoolean("earthplatform.far.checkMask");

    private void submit(Column column) {
        column.due = -1;
        dueColumns.remove(column);
        column.maskStale = false;
        staleMasks.remove(column);
        FarGpu gpu = gpu();
        if (gpu == null) return;
        if (column.building) { column.stale = true; return; }
        column.building = true;
        work.meshing(++column.meshings, wanted == 0 || settled < wanted);
        column.stale = false;
        column.buildingCubes = column.drawnCubes;
        if (column.slot < 0) column.slot = gpu.slot(column.x0, column.baseY(), column.z0, column.level);
        FarMesher.Side[] sides = new FarMesher.Side[4], diagonals = new FarMesher.Side[4];
        for (int i = 0; i < 4; i++) {
            Column side = held(column.neighbour(i));
            if (side != null) sides[i] = side.side();
            Column diagonal = held(column.diagonal(i));
            if (diagonal != null) diagonals[i] = diagonal.side();
        }
        var level = world.client();
        float[] shade = new float[6];
        for (Direction direction : Direction.values()) shade[direction.get3DDataValue()] = level.getShade(direction, true);
        FarMesher.Job job = new FarMesher.Job(column.key, column.version = nextVersion(), column.level, column.slot, column.x0, column.z0, column.bottom,
                column.sections, column.drops, sides, diagonals, column.drawnCubes, textured(column.level), looks, faces,
                ShaderBlocks.ids(), shade, white(), column.packet, FarAtmosphere.smoothFrom(cruising), EarthView.cutsWater(ShaderBlocks.packInUse()), column.depths);
        meshing++;
        MESHER.execute(() -> {
            if (built.isClosed()) return;
            FarWorkers.mesherEnter();
            long start = System.nanoTime();
            try {
                built.add(FarMesher.build(job));
                Timings.FAR_MESH.since(start);
            }
            catch (Throwable failure) {
                PerfFailures.record(PerfFailures.Stage.FAR_MESH,failure);
                EarthPlatformMod.LOGGER.error("Far column mesh failed", failure);
                built.add(new FarMesher.Built(job.key(), -job.version(), new int[0], new int[FarMesher.GROUPS], null, null, new FarMesher.Part[4]));
            } finally {
                FarWorkers.mesherExit();
            }
        });
    }

    private boolean hasSubmitCoords;
    private int lastSubmitBx, lastSubmitBz;

    @Nullable private Upload pendingUpload;

    /**
     * Uploads finished meshes: at least one slice every frame, and more while an eighth of the smoothed frame time lasts
     * (see {@link FarFramePace}) and their bytes fit in {@link #UPLOAD_BYTES} (see {@link FarUploadBudget}).
     */
    private void upload(FarGpu gpu) { upload(gpu, false); }

    private void upload(FarGpu gpu, boolean all) {
        long begin = System.nanoTime();
        gpu.reclaim(all ? Long.MAX_VALUE : begin + UPLOAD_NANOS / 4);
        if (!MESH_QUEUE || !FarFlightPace.ENABLED || !flight.holding() || fillingPatch() || dueColumns.isEmpty()) flightWaiting = 0;
        FarUploadBudget budget = all ? null : new FarUploadBudget(begin, pace.uploadNanos(UPLOAD_NANOS, MESH_QUEUE && FarFlightPace.ENABLED ? flight.backlog(meshing, flightWaiting, pacedCap) : meshing, pacedCap),
                FarFramePace.uploadBytes(UPLOAD_BYTES, pace.smoothed()));
        while (pendingUpload != null || built.peek() != null) {
            FarMesher.Built next = pendingUpload == null ? built.peek() : pendingUpload.result;
            boolean live = next.version() > 0 && owner(next) != null;
            long cost = live ? Math.min(UPLOAD_SLICE_BYTES, pendingUpload == null ? next.bytes() : pendingUpload.bytes) : 0;
            if (budget != null && !budget.mayStart(System.nanoTime(), cost)) break;
            if (pendingUpload == null) pendingUpload = new Upload(built.remove(), gpu);
            Upload upload = pendingUpload;
            long written = upload.advance(live, live ? owner(next) : null);
            if (upload.finished()) {
                take(gpu, upload);
                pendingUpload = null;
            }
            if (budget != null) budget.spend(written);
        }
        if (!all && hasSubmitCoords && meshing < meshCap / 2 && !dueColumns.isEmpty()) {
            submitDue(lastSubmitBx, lastSubmitBz);
        }
    }

    /** Owns the source and private GPU destinations until every slice is ready for the same swap. */
    private final class Upload {
        private static final int PARTS = 7;
        private int part, offset;
        final FarMesher.Built result;
        final long bytes;
        @Nullable FarGpu.Allocation faces;
        final FarWaterBuffers.Mesh[] water = new FarWaterBuffers.Mesh[5];
        final FarGpu gpu;

        Upload(FarMesher.Built result, FarGpu gpu) {
            this.result = result;
            this.gpu = gpu;
            bytes = result.version() > 0 ? result.bytes() : 0;
        }

        boolean finished() { return part == PARTS; }

        long advance(boolean live, @Nullable Column column) {
            if (!live) {
                discard();
                part = PARTS;
                return 0;
            }
            if (part == 0 && offset == 0) begin();
            while (!finished()) {
                int remaining = units(part) - offset;
                if (remaining > 0) {
                    int stride = stride(part);
                    int count = Math.min(remaining, Math.max(1, UPLOAD_SLICE_BYTES / stride));
                    write(column, part, offset, count);
                    offset += count;
                    if (count == remaining) { part++; offset = 0; }
                    return (long) count * stride;
                }
                part++;
                offset = 0;
            }
            return 0;
        }

        void begin() { faces = gpu.reserve(result.quads(), result.counts(), result.points()); }

        @Nullable private FarMesher.Part waterPart(int part) {
            return part == 2 ? result.water() : result.waterWalls()[part - 3];
        }

        int units(int part) {
            if (part < 2) {
                int[] data = part == 0 ? result.quads() : result.points();
                return data == null || faces == null ? 0 : data.length / 4;
            }
            FarMesher.Part mesh = waterPart(part);
            return mesh == null ? 0 : mesh.mesh().drawState().vertexCount() / 4;
        }

        int stride(int part) {
            return part < 2 ? 16 : waterPart(part).mesh().drawState().format().getVertexSize() * 4;
        }

        void write(Column column, int part, int offset, int count) {
            if (part < 2) {
                gpu.write(faces, part == 0 ? result.quads() : result.points(), offset, count,
                        part == 0 ? 0 : result.quads().length / 4, part == 0 && result.grid() != null);
            } else {
                FarMesher.Part mesh = waterPart(part);
                if (offset == 0) water[part - 2] = waterBuffers.reserve(mesh);
                waterBuffers.write(water[part - 2], mesh, offset, count, column.x0, column.baseY(), column.z0);
            }
        }

        void discard() {
            gpu.free(faces);
            for (var mesh : water) waterBuffers.free(mesh);
        }
    }

    /** The column a finished mesh is for, or null if it is to be thrown away: its column went, or was meshed or sent again since. */
    @Nullable private Column owner(FarMesher.Built result) {
        Column column = held(result.key());
        return closed || column == null || Math.abs(result.version()) != column.version ? null : column;
    }

    private void take(FarGpu gpu, Upload upload) {
        FarMesher.Built result = upload.result;
        meshing--;
        Column column = owner(result);
        if (column == null) { result.free(); return; }
        column.building = false;
        if (result.version() < 0) {
            // The build threw. Tried again a few times, a while apart: left alone, a column that had no mesh
            // yet stayed without one, and the coarse column over it could never give way to its finer ones.
            if (++column.meshFailures < MESH_RETRIES && column.due < 0) due(column, ticks + RETRY_TICKS);
        } else {
            column.meshFailures = 0;
        }
        if (result.version() > 0) {
            work.meshed();
            pickVersion++;
            noteWalk(column);
            // A column the walk draws is drawn as before, from its new mesh; one it does not, it may draw now.
            boolean listed = listed(column), first = !column.meshed;
            // Which way the walk goes toward it is worked out before it counts as meshed, and again
            // after; for a patch, even when the walk is due already, as the patch walks again only where it changes.
            boolean ask = QUIET_MESHES && walked && !listed && (PARTIAL_WALKS || !walkBehind) && first;
            int before = ask ? walkPath(column) : 0;
            column.showingPreview = false;
            column.meshed = true;
            if (first) changedColumns.set(column.key, column, true);
            places.meshed(column);
            // Meshed again it changes nothing the walk sees: whether it is meshed is all the walk reads of its mesh.
            if (!listed && (PARTIAL_WALKS || !walkBehind) && (ask ? changesWalk(column, before) : !QUIET_MESHES || !walked)) {
                walkBehind = true;
                if (PARTIAL_WALKS && ask) meshRoots.add(meshRoot(column, before));
            }
            long resultBytes = result.bytes();
            grew(column.key, resultBytes - column.bytes, 0);
            vertexBytes += resultBytes - column.bytes;
            column.bytes = resultBytes;
            gpu.free(column.faces);
            column.faces = upload.faces;
            gpu.colours(column.slot, column.faces);
            column.meshedCubes = column.buildingCubes;
            waterBuffers.free(column.water);
            column.water = upload.water[0];
            column.wallSides = 0;
            for (int side = 0; side < 4; side++) {
                waterBuffers.free(column.waterWalls[side]);
                column.waterWalls[side] = upload.water[side + 1];
                if (column.waterWalls[side] != null) column.wallSides |= 1 << side;
            }
            // A drawn column's box is in the walk's tables too.
            if (column.foot(result.foot()) && listed) rebox(column.drawnAt, column);
            result.free();
            column.freeOldSlots(gpu);
            if (listed) {
                // What the view noted of its faces and water is worked out again, and the view looked at again.
                drawnInfo[column.drawnAt] = -1;
                drawnAny[column.drawnAt] = column.faces != null || column.water != null;
                pick.invalidate();
            }
        }
        if (column.stale) schedule(column);
    }

    /** The middle two texels of the plain white sprite (u0, v0, u1, v1) for untextured water; see {@link FarFaces#white}. */
    private static float[] white() {
        return FarFaces.white();
    }

    // Drawing ------------------------------------------------------------------------------------

    /** For a flawless frame: starts every waiting mesh and uploads every finished one; returns how many are left. */
    int settle(int bx, int bz) {
        FarGpu gpu = closed ? null : gpu();
        if (gpu == null) return 0;
        var dim = world.client().dimension();
        takeLocal(dim, Integer.MAX_VALUE, Integer.MAX_VALUE);
        decodes.drain(System.nanoTime(), Long.MAX_VALUE, 0, System::nanoTime, DecodeJob::install);
        submitDue(bx, bz, true);
        upload(gpu, true);
        return meshing + dueColumns.size() + decodes.size() + LocalPipe.farCount(dim);
    }

    public void beginFrame() {
        FarGovernor.drawn();
        drawCount.begin();
        FarGpuTimers.frame();
        frame++;
        long now = System.nanoTime();
        pace.frame(now - frameStart);
        frameStart = now;
        work.frame();
        // Before this frame's uploads, as a tick's installs were.
        if (!closed && Minecraft.getInstance().player != null) installFrame();
        // At this point the previous frame has swapped. Feed the driver's copy queue before
        // drawing the current frame's near terrain and depth passes into the same GL context.
        if (gpu != null && gpu.mapRanges && !closed && farDrawFrame == frame - 1) uploadFrame(gpu);
    }

    private int farDrawFrame = -1;

    private void uploadFrame(FarGpu gpu) {
        uploadedFrame = frame;
        long start = System.nanoTime();
        upload(gpu);
        Timings.FAR_UPLOAD.since(start);
    }

    /** Draws the columns for the camera's squares, using a finer level only once all four of its columns are ready. */
    public void draw(Camera camera, Frustum frustum, Matrix4f modelView, Matrix4f projection) {
        // Invalidate before fluid, closed/GPU-null, empty-view or failed-submit returns.
        drawCount.begin();
        // Under water, lava or powder snow the near fog hides everything far terrain would draw;
        // drawn anyway, the sea's surface far above showed through it from the deep sea floor.
        if (camera.getFluidInCamera() != net.minecraft.world.level.material.FogType.NONE) return;
        FarGpu gpu = closed ? null : gpu();
        if (gpu == null) return;
        farDrawFrame = frame;
        if (uploadedFrame != frame) uploadFrame(gpu);
        long start = System.nanoTime();
        try { drawColumns(gpu, camera, frustum, modelView, projection); }
        finally { Timings.FAR_DRAW.since(start); }
    }

    private void drawColumns(FarGpu gpu, Camera camera, Frustum frustum, Matrix4f modelView, Matrix4f projection) {
        Vec3 position = camera.getPosition();
        int bx = (int) Math.floor(position.x), bz = (int) Math.floor(position.z);
        focal = Math.abs(projection.m11());
        spread = Math.hypot(1 / projection.m00(), 1 / projection.m11());
        aspect = Math.abs(projection.m11() / projection.m00());
        tanHalfHorizFov = projection.m00() != 0.0F ? Math.abs(1.0 / projection.m00()) : 0.0;
        tanHalfVertFov = projection.m11() != 0.0F ? Math.abs(1.0 / projection.m11()) : 0.0;
        gpu.fadeTicks(fadeLength.table());
        boolean pack = ShaderBlocks.packInUse();
        // A pack's shaders are built with neither the Earth's curve nor the haze (see FarShaders#PACK_VERTEX).
        if (pack) flatten();
        else if (EarthView.ENABLED || FarAtmosphere.ENABLED) {
            double height = position.y - ground(bx, bz, position.y);
            if (FarAtmosphere.ENABLED) gpu.atmosphere(FarAtmosphere.blend(height));
            if (EarthView.ENABLED) curve(gpu, height, position.x, position.z, false);
        }
        // Spatial dither still runs in the shaders every frame; only timed arrivals need a new pick.
        boolean band = bandFades(pack, gpu.jittered());
        gpu.fadeRing(band);
        FrustumAccess plain = frustum.getClass() == Frustum.class && frustum instanceof FrustumAccess view ? view : null;
        // The fade clock, read once for the frame: a walk is due, and is walked, by the same time.
        int now = FarGpu.now();
        if (REUSE_WALK) {
            boolean due = walkDue(bx, bz, band, now);
            if (due) walk(gpu, bx, bz, band, now, PARTIAL_WALKS && walkKept(band));
            for (int i = 0; i < unnoted.size(); i++) {
                Column column = held(unnoted.getLong(i));
                if (column != null) noteWalk(column);
            }
            unnoted.clear();
            // A camera moving or turning within the walk's ground only sees the same columns from elsewhere.
            if (plain == null) pick.invalidate();
            if (plain == null || pick.changed(position.x, position.y, position.z, camera.rotation(), plain.earthplatform$matrix(),
                    plain.earthplatform$camX(), plain.earthplatform$camY(), plain.earthplatform$camZ(), pickSerial, 0, 0, 0, false)
                    || CHECK_WALK) {
                if (CHECK_WALK || !viewHolds(plain)) view(position, frustum);
            }
            // Only a walk with nothing waiting draws all a fresh one would.
            if (CHECK_WALK && !due && !walkBehind(now)) checkWalk(gpu, position, frustum, bx, bz, band, now);
        } else {
            viewHeld = false;
            boolean changed = true;
            if (CACHE_PICK && plain != null) {
                changed = pick.changed(position.x, position.y, position.z, camera.rotation(), plain.earthplatform$matrix(),
                        plain.earthplatform$camX(), plain.earthplatform$camY(), plain.earthplatform$camZ(),
                        columnsVersion, pickVersion, finest, Far.hole(), band);
            } else pick.invalidate();
            if (changed || pickAnimating) {
                walk(gpu, bx, bz, band, now, false);
                view(position, frustum);
            }
        }
        if (shown == 0) {
            patchDraws = false;
            if (patch != null) {
                patch.setShaderPackActive(pack);
                patch.notDrawnThisFrame(pack && !patch.supportsShaderPack() ? "shader pack"
                        : !pack && patch.shaderFailed() ? "its shader failed to build" : null);
            }
            return;
        }
        // Where the view was worked out from: what the passes queue is placed from there (see VIEW_MARGIN).
        Vec3 seen = viewHeld ? viewPosition : position;
        // Under a pack with Voxy support far terrain keeps its own, finer depth (see FarLod).
        boolean own = pack && FarLod.active();
        Matrix4f farProjection = own ? FarLod.project(projection) : projection;
        RenderType type = RenderType.solid();
        type.setupRenderState();
        ShaderInstance shader = RenderSystem.getShader();
        // Applying the terrain shader binds a shader pack's terrain buffers, which the far terrain draws into too.
        shader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, projection, Minecraft.getInstance().getWindow());
        shader.apply();
        // Upload pending texture-array sprites and update compiledTexArray BEFORE preciseReady()/voxyDrawBuffers()/prepassReady()
        // so cached shader programs are never compiled against a stale texture-array state and thrown away inside begin().
        gpu.syncTextureArray();
        // Far terrain without a pack draws in its own finer depth, so two faces a block or ten apart
        // kilometres out keep their order, zoomed or not (see FarPlainDepth); it begins after the
        // columns inside the reach, which stay in the game's depth.
        boolean precise = PLAIN_DEPTH && !pack && camera.getFluidInCamera() == FogType.NONE && gpu.preciseReady();
        float[] shade = new float[6];
        for (Direction direction : Direction.values()) shade[direction.get3DDataValue()] = world.client().getShade(direction, true);
        float reach = FarLod.nearReach();
        reachLists(seen, reach);
        // While the ground near the player loads, far terrain inside the reach leaves the game's blocks alone.
        boolean standIns = !near.isEmpty() && settling(now);
        boolean ground = NEAR_GROUND && standIns && FarBlockDepth.copy();
        if (own) {
            // Far terrain inside the game's blocks' reach goes in the game's own depth, as without a pack's Voxy support.
            long setting = Float.floatToIntBits(reach) & 0xFFFFFFFFL;
            boolean again = REUSE_DRAWS && nearDraws.holds(viewSerial, setting);
            if (!near.isEmpty() && gpu.begin(pack, ShaderBlocks.voxyPatch(), modelView, projection, position, shade, frame, true, ground)) {
                long timer = FarGpuTimers.begin("near opaque");
                try { drawEach(gpu, nearDraws, again, near, seen, setting); }
                finally { FarGpuTimers.end(timer, gpu.ranges, -1); }
            }
            var voxyPatch = ShaderBlocks.voxyPatch();
            FarLod.beginDraw(modelView, position.x, position.y, position.z, voxyPatch, gpu.voxyDrawBuffers(voxyPatch));
        }
        patchDraws = false;
        patchDrawsPass = LevelPasses.current();
        if (own && gpu.depthPrepass && FarLod.prepassReady() && gpu.prepassReady(ShaderBlocks.voxyPatch())) {
            patchDraws = patch != null && patchGate(patch, true, true, camera);
            if (patchDraws) gpu.patchMask(patch.mask(position, curvature, false));
            // Depth first, then shading only the faces it kept (see FarGpu#DEPTH_PREPASS).
            long setting = Float.floatToIntBits(reach) & 0xFFFFFFFFL | PREPASSED;
            // The shading pass draws again what the pre-pass drew, so without that it needs the columns.
            boolean again = REUSE_DRAWS && FarGpu.REPLAY && farDraws.holds(viewSerial, setting);
            IntArrayList far = again ? NONE : FarNearSkip.ENABLED ? beyondReach(seen) : allShown();
            FarLod.beginPrepass();
            gpu.phase(FarGpu.PREPASS);
            if (gpu.begin(true, ShaderBlocks.voxyPatch(), modelView, farProjection, position, shade, frame, false, false)) {
                long timer = FarGpuTimers.begin("far depth prepass");
                try {
                    // In two passes where the last frame's test of this recording stands (see FarHiddenCull#TWO_PHASE).
                    if (again && gpu.playLastShown(farDraws)) {
                        int rest = gpu.restAfterFirst(farDraws, FarLod.facesTexture(), FarLod.width(), FarLod.height(), modelView, farProjection,
                                (float) (seen.x - position.x), (float) (seen.y - position.y), (float) (seen.z - position.z));
                        if (gpu.begin(true, ShaderBlocks.voxyPatch(), modelView, farProjection, position, shade, frame, false, false)) {
                            if (rest != 0) gpu.playCommands(farDraws, rest);
                            else drawEach(gpu, farDraws, true, far, seen, setting);
                        }
                        twoPhaseFrames++;
                    } else drawEach(gpu, farDraws, again, far, seen, setting);
                }
                finally { FarGpuTimers.end(timer, gpu.ranges, -1); }
            }
            FarLod.beginShade();
            // Ranges the pre-pass shows wholly hidden are left out of the shading pass (see FarHiddenCull).
            if (FarGpu.REPLAY && farDraws.holds(viewSerial, setting)) {
                long timer = FarGpuTimers.begin("far hidden cull");
                try {
                    gpu.cullHidden(farDraws, FarLod.facesTexture(), FarLod.width(), FarLod.height(), modelView, farProjection,
                            (float) (seen.x - position.x), (float) (seen.y - position.y), (float) (seen.z - position.z));
                }
                finally { FarGpuTimers.end(timer); }
            }
            gpu.phase(FarGpu.SHADE);
            if (gpu.begin(true, ShaderBlocks.voxyPatch(), modelView, farProjection, position, shade, frame, false, false)) {
                long timer = FarGpuTimers.begin("far opaque");
                try { if (!FarGpu.REPLAY || !farDraws.holds(viewSerial, setting) || !gpu.play(farDraws)) drawEach(gpu, far, seen); }
                finally { FarGpuTimers.end(timer, gpu.ranges, -1); }
                drawCount.submitted(gpu.ranges);
            }
            gpu.cullDone();
            gpu.phase(FarGpu.ONE_PASS);
            FarLod.endShade();
            if (patchDraws) gpu.patchMask(null);
        } else {
            // Without far terrain's own depth, the columns inside the reach go first and on their own
            // while they leave the game's blocks alone; the rest draw as ever.
            boolean apart = ground && !own;
            int ranges = 0;
            if (apart) {
                long setting = Float.floatToIntBits(reach) & 0xFFFFFFFFL;
                boolean again = REUSE_DRAWS && nearDraws.holds(viewSerial, setting);
                // In the game's projection, as under a pack: stand-ins at the player's feet are nearer than far terrain's own near plane.
                if (gpu.begin(pack, pack ? ShaderBlocks.voxyPatch() : null, modelView, projection, position, shade, frame, false, true)) {
                    long timer = FarGpuTimers.begin("near opaque");
                    try { drawEach(gpu, nearDraws, again, near, seen, setting); }
                    finally { FarGpuTimers.end(timer, gpu.ranges, -1); }
                    ranges = gpu.ranges;
                }
            }
            // The game's depth copied from here on holds the stand-ins too, which far terrain then tests itself against and is merged with.
            double sceneMinW = 0.0;
            float sceneMaxFar = viewDepthFar(position.y);
            if (precise && preciseDepth(true, standIns, apart)) {
                FarPlainDepth.sceneDepthBounds(projection, modelView, position.x, position.y, position.z,
                        drawnBoxes, shownDrawn, shown, cullCurvature, viewHeld ? VIEW_MOVE : 0.0, sceneDepthBounds);
                sceneMinW = sceneDepthBounds[0];
                if (sceneDepthBounds[1] > 0.0) sceneMaxFar = Math.max(sceneMaxFar, (float) (sceneDepthBounds[1] * 1.15));
            }
            precise = preciseDepth(precise, standIns, apart) && plainDepth().begin(projection, reach, sceneMinW, sceneMaxFar);
            if (precise) {
                farProjection = plainDepth.projection();
                gpu.plainDepth(plainDepth);
                plainDepthPass = LevelPasses.current();
            }
            // The zoom patch draws, and far terrain leaves its tiles to it, in FarPlainDepth (plain mode) or Iris terrain buffers (shader pack).
            boolean ownDepthForPatch = pack || precise;
            patchDraws = patch != null && patchGate(patch, ownDepthForPatch, pack, camera);
            if (patchDraws) gpu.patchMask(patch.mask(position, curvature, false));
            if (gpu.begin(pack, pack ? ShaderBlocks.voxyPatch() : null, modelView, farProjection, position, shade, frame, false, false)) {
                long timer = FarGpuTimers.begin("far opaque");
                // Under a pack's own depth, columns wholly inside the game's blocks' reach draw no pixel there.
                boolean skipNear = own && FarNearSkip.ENABLED && gpu.dropsNearReach();
                long setting = (skipNear ? Float.floatToIntBits(reach) & 0xFFFFFFFFL | SKIPS_NEAR
                        : apart ? Float.floatToIntBits(reach) & 0xFFFFFFFFL | AFTER_NEAR : 0) | (pack ? PACK : 0) | (precise ? PRECISE : 0);
                boolean again = REUSE_DRAWS && farDraws.holds(viewSerial, setting);
                IntArrayList far = again ? NONE : skipNear ? beyondReach(seen) : apart ? outsideReach() : allShown();
                try {
                    // Drawn again as recorded, the ranges hidden behind others are left out (see FarQueryCull).
                    if (!again || !gpu.playQueried(farDraws, (float) (seen.x - position.x), (float) (seen.y - position.y), (float) (seen.z - position.z))) {
                        drawEach(gpu, farDraws, again, far, seen, setting);
                    }
                }
                finally { FarGpuTimers.end(timer, gpu.ranges, -1); }
                drawCount.submitted(ranges + gpu.ranges);
            }
            if (patchDraws) {
                gpu.patchMask(null);
                if (!pack) {
                    long timer = FarGpuTimers.begin("zoom patch");
                    patchPose.last().pose().set(modelView);
                    float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
                    try { patch.drawOpaqueAndCutout(patchPose, farProjection, camera, partialTick, false); }
                    finally { FarGpuTimers.end(timer); }
                }
            }
        }
        if (precise) {
            plainDepth.end();
            gpu.plainDepth(null);
        }
        if (own) FarLod.endDraw();
        long deepenTimer = own ? FarGpuTimers.begin("water deepen") : 0;
        if (own && FarLod.beginDeepen(modelView)) {
            waterBuffers.begin();
            int rawCount = FAST_WATER ? waterSurfaces.size() : shown;
            int n = 0;
            for (int i = 0; i < rawCount; i++) {
                int at = FAST_WATER ? waterSurfaces.getInt(i) : i;
                Column column = shownColumn(at);
                if (column.water == null || column.fade == FarGpu.FADE_IN) continue;
                if (n == waterDepthOrder.length) waterDepthOrder = Arrays.copyOf(waterDepthOrder, n * 2);
                waterDepthOrder[n++] = waterDepthSortKey(column, column.water.bufferId(), at);
            }
            if (n > 1) Arrays.sort(waterDepthOrder, 0, n);
            long place = NO_PLACE;
            for (int i = 0; i < n; i++) {
                Column column = shownColumn((int) (waterDepthOrder[i] & 0x1FFFFFL));
                place = waterPlace(column, position, place, FarLod::offset);
                waterBuffers.draw(column.water);
            }
            waterBuffers.end();
            FarLod.endDeepen();
        }
        FarGpuTimers.end(deepenTimer);
        shader.clear();
        type.clearRenderState();
        // Under an active shader pack, draw real zoom-patch cubes through Iris's terrain RenderTypes AFTER FarLod.endDraw()
        // using the game projection (matching Iris's depthtex0 and gbufferProjectionInverse).
        if (pack && patchDraws && patch != null) {
            long timer = FarGpuTimers.begin("zoom patch");
            patchPose.last().pose().set(modelView);
            float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
            try { patch.drawOpaqueAndCutout(patchPose, projection, camera, partialTick, true); }
            finally { FarGpuTimers.end(timer); }
        }
    }

    /**
     * Lists the columns in view, in order, that reach inside the game's blocks' reach somewhere
     * ({@link #near}), and those of them that come near the player's ground ({@link #inner}): their
     * places in {@link #shownDrawn}, once per view and reach. The view has them nearest first by
     * their middles, so the search stops at the first whose middle lies too far off for any column
     * to reach in.
     */
    private void reachLists(Vec3 position, float reach) {
        if (reachSerial == viewSerial && reachFor == reach) return;
        reachSerial = viewSerial;
        reachFor = reach;
        near.clear();
        inner.clear();
        // A view held while the camera moves (see VIEW_MARGIN) lists every column that comes as near from anywhere it may be.
        double move = viewHeld ? VIEW_MOVE : 0.0;
        double within = Math.max(reach * 0.5, reach - INNER_MARGIN) + move, last = reach + move + Far.width(Far.MAX_LEVEL) * 0.7072;
        reach += (float) move;
        for (int i = 0; i < shown && shownDistance[i] < last * last; i++) {
            int at = shownDrawn[i] * 6;
            double dx = Math.max(0.0, Math.max(drawnBoxes[at] - position.x, position.x - drawnBoxes[at + 3]));
            double dz = Math.max(0.0, Math.max(drawnBoxes[at + 2] - position.z, position.z - drawnBoxes[at + 5]));
            double distance = dx * dx + dz * dz;
            if (distance >= reach * reach) continue;
            near.add(i);
            // The game's blocks lie only so far above and below the player: in the jet stream, nowhere near the ground.
            if (distance < within * within && drawnBoxes[at + 1] < position.y + NEAR_HEIGHT + move && drawnBoxes[at + 4] > position.y - NEAR_HEIGHT - move) inner.add(i);
        }
    }

    /** The view and reach {@link #near} and {@link #inner} were listed for. */
    private int reachSerial;
    private float reachFor;
    /**
     * How far inside the reach's edge the ground near the player ends (see {@link #settling}): at the
     * edge, blocks come and go as the player walks, and far terrain there has always waited a moment
     * to be cut away from under them.
     */
    private static final double INNER_MARGIN = 64.0;
    /** How far above and below the player the game's blocks can lie, with a cube to spare (see {@link CubeRenderer}). */
    private static final double NEAR_HEIGHT = (Cubic.VERTICAL_RADIUS + 2) * 16.0;

    /** The columns in view, in order, left out of {@link #near}: the rest of a pass that draws those apart. */
    private IntArrayList outsideReach() {
        rest.clear();
        for (int i = 0, j = 0; i < shown; i++) {
            if (j < near.size() && near.getInt(j) == i) j++;
            else rest.add(i);
        }
        return rest;
    }

    /**
     * Whether the ground near the player is still loading, or was a moment ago (see {@link #GROUND_LINGER}):
     * a column drawn near the player ({@link #inner}) stands in for finer ones not all here yet, or
     * still draws voxels where blocks the game draws have come since its mesh, or came since the
     * last mask and so has not been told of any yet.
     */
    private boolean settling(int now) {
        for (int i = 0, count = inner.size(); i < count; i++) {
            Column column = shownColumn(inner.getInt(i));
            if (column.unmasked || column.drawnCubes != column.meshedCubes
                    || !column.split && Far.refined(column.level, Far.x(column.key), Far.z(column.key), walkBx, walkBz, walkFinest)) {
                groundAt = now;
                groundSeen = true;
                return true;
            }
        }
        return groundSeen && (now - groundAt & 0x7FFFFFF) < GROUND_LINGER;
    }

    /**
     * Whether far terrain inside the game's blocks' reach leaves those blocks alone while the ground
     * near the player loads (see {@link #settling}): it draws only where the game drew none of its
     * blocks, from a copy of the game's depth (see {@link FarBlockDepth}). Joining a world or arriving
     * somewhere new, coarse far voxels standing in under the player for finer columns on their way,
     * and far voxels not cut away yet where blocks had come, covered the blocks at the player's feet
     * for seconds. Once the ground has loaded far terrain is cut away under every block and draws
     * as before, with no copy. {@code -Dearthplatform.far.nearGround=false} always draws it as before.
     */
    private static final boolean NEAR_GROUND = !"false".equals(System.getProperty("earthplatform.far.nearGround"));
    /**
     * Hundredths of a second far terrain goes on leaving the blocks alone after the ground near the
     * player last loaded: a block the game draws waits for the next mask, up to a fifth of a second,
     * before its far column learns of it (see {@link #mask}).
     */
    private static final int GROUND_LINGER = 200;
    /** When the ground near the player last loaded, on the fade clock (see {@link FarGpu#now}), once it has. */
    private int groundAt;
    private boolean groundSeen;

    /** The columns in view, in order, that reach past the game's blocks' reach somewhere (see {@link FarNearSkip}). */
    private IntArrayList beyondReach(Vec3 position) {
        // Left out only where it would be from anywhere the camera may be while a view is held (see VIEW_MARGIN).
        double reach = FarLod.nearReach() - (viewHeld ? VIEW_MOVE : 0.0);
        beyond.clear();
        for (int i = 0; i < shown; i++) {
            int at = shownDrawn[i] * 6;
            if (!FarNearSkip.dropped(drawnBoxes[at], drawnBoxes[at + 1], drawnBoxes[at + 2], drawnBoxes[at + 3], drawnBoxes[at + 4], drawnBoxes[at + 5],
                    position.x, position.y, position.z, reach)) beyond.add(i);
        }
        return beyond;
    }

    /** Every column in view, in order. */
    private IntArrayList allShown() {
        if (all.size() != shown) {
            all.clear();
            for (int i = 0; i < shown; i++) all.add(i);
        }
        return all;
    }

    /** The lists of columns in view the passes draw, made once rather than every frame. */
    private final IntArrayList near = new IntArrayList(), inner = new IntArrayList(), beyond = new IntArrayList(), rest = new IntArrayList(),
            all = new IntArrayList();
    private static final IntArrayList NONE = new IntArrayList();

    /**
     * What the near pass and the far pass (the depth pre-pass, or the one pass) last queued, and the
     * pick and setting they were queued for. While the pick stands (the view and the columns as they
     * were) a pass draws its recording again rather than going over every column: standing still
     * that was most of the render thread's own time in far terrain, with every column's box and
     * faces spread over the heap. {@code -Dearthplatform.far.reuseDraws=false} queues them every frame.
     */
    private static final boolean REUSE_DRAWS = !"false".equals(System.getProperty("earthplatform.far.reuseDraws"));
    private final FarGpu.Recording nearDraws = new FarGpu.Recording(), farDraws = new FarGpu.Recording();
    /**
     * A far pass's setting, besides the near reach: drawn after a pre-pass, leaving out what lies
     * inside the reach, under a pack, or after the columns inside the reach were drawn apart.
     */
    /** Frames whose depth pre-pass went in two passes (see FarHiddenCull#TWO_PHASE), for the performance log. */
    private int twoPhaseFrames;
    int twoPhaseFrames() { return twoPhaseFrames; }
    /** Ranges the last frame's far draw left out or drew only on condition of occlusion queries (see FarQueryCull). */
    public int queryHiddenRanges() { return gpu == null ? 0 : gpu.queryHidden(); }

    private static final long PREPASSED = 1L << 32, SKIPS_NEAR = 1L << 33, PACK = 1L << 34, AFTER_NEAR = 1L << 35, PRECISE = 1L << 36;

    /**
     * Draws a pass's columns, keeping what it queued, or with {@code again} what it queued for this
     * pick and setting before; the columns are then not needed.
     */
    private void drawEach(FarGpu gpu, FarGpu.Recording recording, boolean again, IntArrayList columns, Vec3 position, long setting) {
        if (again && gpu.play(recording)) return;
        gpu.record(recording);
        drawEach(gpu, columns, position);
        recording.drew(viewSerial, setting);
    }

    /**
     * Whether the walk must run again (see {@link #REUSE_WALK}). It depends on the camera only
     * through the column it is in at {@link #walkLevel}, as every coarser level's column follows
     * from that one, and otherwise on the finest level, the sharpness, the band, the columns held
     * and meshed, and the fades it saw under way: what it draws changes when the first of them ends.
     * A column it draws taken away walks it at once; a column meshed or a fade ended waits for
     * {@link #WALK_EVERY} to pass since the last walk. A column it draws meshed again only has
     * what the view noted of it worked out again (see {@link #upload}).
     */
    private boolean walkDue(int bx, int bz, boolean band, int now) {
        if (!walkHolds(bx, bz, band)) return true;
        return walkBehind(now) && (now - walkNow & 0x7FFFFFF) >= WALK_EVERY;
    }

    /** Whether all the kept walk depends on but the columns meshed and the fades it saw is as it saw it (see {@link #walkDue}). */
    private boolean walkHolds(int bx, int bz, boolean band) {
        return zoomVersion == walkZoomVersion && walkKept(band) && Far.column(bx, walkLevel) == walkX && Far.column(bz, walkLevel) == walkZ;
    }

    /** The same but for the camera's column, which a patch can follow (see {@link #moveRoots}). */
    private boolean walkKept(boolean band) {
        return walked && !walkStale && finest == walkFinest && Far.hole() == walkHole && outer == walkOuter && band == walkBand
                && (zoomVersion == walkZoomVersion || changedZoomRoots != null);
    }

    /** Whether something the kept walk does not draw yet has changed: a column meshed, or a fade it saw ended. */
    private boolean walkBehind(int now) {
        return walkBehind || walkLeft != Integer.MAX_VALUE && (now - walkNow & 0x7FFFFFF) >= walkLeft;
    }

    /**
     * How far a walk from the last walk's camera goes down toward a column (see {@link #visit}): a
     * bit for each level above the column whose column there it goes down through, from the top
     * until the first it stops at; all of them set when it reaches the column itself. -1 when the
     * walk starts nowhere over it. Worked out from the places' tags, as {@link #childrenReady} is.
     */
    private int walkPath(Column column) {
        int level = column.level, x = Far.x(column.key), z = Far.z(column.key), bx = walkBx, bz = walkBz;
        // The walk starts at the top level's columns around the camera's.
        int top = Far.MAX_LEVEL - level;
        if (Math.abs((x >> top) - Far.column(bx, Far.MAX_LEVEL)) > walkOuter || Math.abs((z >> top) - Far.column(bz, Far.MAX_LEVEL)) > walkOuter) return -1;
        int path = 0;
        for (int at = Far.MAX_LEVEL; at > level; at--) {
            int ax = x >> (at - level), az = z >> (at - level);
            boolean meshed = places.meshed(at, ax, az);
            boolean refined = Far.refined(at, ax, az, bx, bz, finest) || zoomed(at, ax, az, held(at, ax, az)) || !meshed && Far.refined(at, ax, az, bx, bz, Far.FINEST_LEVEL);
            if (!refined || meshed && !childrenReady(at, ax, az, bx, bz)) break;
            path |= 1 << at;
        }
        return path;
    }

    /**
     * Whether a column the walk does not draw, just meshed for the first time, changes what a walk
     * would draw now; {@code before} is its {@link #walkPath} from just before it was meshed. The
     * walk reads nothing of it but whether it is meshed, where it reaches it; and above it, where a
     * column's children are all ready, which it may have just made so. Where the walk stops above
     * it, at a column that draws in its place, nothing under that column is looked at, unless that
     * column is fading back in over its children (see {@link #merge}), when whether they are all
     * meshed counts.
     */
    private boolean changesWalk(Column column, int before) {
        int after = walkPath(column);
        if (after != before) return true;
        if (after < 0) return false;
        int above = (1 << Far.MAX_LEVEL + 1) - (1 << column.level + 1);
        if (after == above) return true;
        // The level it stops at: the highest one above the column it does not go down through.
        int stop = 31 - Integer.numberOfLeadingZeros(above & ~after);
        if (stop != column.level + 1) return false;
        Column parent = held(stop, Far.x(column.key) >> 1, Far.z(column.key) >> 1);
        return parent != null && (parent.merging || parent.split);
    }

    /**
     * Notes on a column not meshed that came while the kept walk stood what a walk visiting it notes,
     * where the walk comes down to its place (see {@link #walkPath}): whether the walk goes down
     * through it to its children ({@link Column#split}), as it does where the column is in the middle
     * of its level (see {@link #visit}). That counts once the column is meshed: its children were
     * drawn in its place all along, so they do not fade in over it again. Walking every frame, the
     * walk came by and noted it while the column was not meshed yet; the kept walk may not come by
     * till after, and the column drew over its children for a moment as they faded in over it again:
     * arriving at Yosemite, about one column meshed in twelve. Done once the walk is up to date for
     * the frame (see {@link #drawColumns}), or before the column is meshed if that comes first.
     */
    private void noteWalk(Column column) {
        if (!column.unnoted) return;
        column.unnoted = false;
        // A walk since that visited it noted it itself.
        if (!walked || column.meshed || visited(column)) return;
        int level = column.level;
        if (walkPath(column) == (1 << Far.MAX_LEVEL + 1) - (1 << level + 1))
            column.split = Far.refined(level, Far.x(column.key), Far.z(column.key), walkBx, walkBz, Far.FINEST_LEVEL) || zoomed(level, Far.x(column.key), Far.z(column.key), column);
    }

    /** The places of the columns come since the last frame (see {@link #noteWalk}), by key: one gone again is not kept. */
    private final LongArrayList unnoted = new LongArrayList();

    /** Whether the kept walk draws this column (see {@link #drawn}), at its place in {@link #drawn}. */
    private boolean listed(Column column) {
        int at = column.drawnAt;
        return column.drawnPick == pickSerial && at >= 0 && at < drawn.size() && drawn.get(at) == column;
    }

    /**
     * Puts a column sent again where the kept walk drew the one it replaced (see {@link #SENT_IN_PLACE}),
     * with what a walk notes of it there: its fade, and its box from its own data. The view's branch
     * holding it takes the box in; a box only ever grows, and a column in a bigger one is still tested
     * by its own box, so the view keeps the same columns.
     */
    private void drawInPlace(Column old, Column column) {
        int at = old.drawnAt;
        drawn.set(at, column);
        column.drawnAt = at;
        column.fade = old.fade;
        rebox(at, column);
        drawnAny[at] = column.faces != null || column.water != null;
        drawnInfo[at] = -1;
        pick.invalidate();
    }

    /** Takes a drawn column's box into the walk's tables again, at its place in them. */
    private void rebox(int at, Column column) {
        double minX = column.minX(), minY = column.minY(), minZ = column.minZ(), maxX = column.maxX(), maxY = column.maxY(), maxZ = column.maxZ();
        int box = at * 6;
        drawnBoxes[box] = minX;
        drawnBoxes[box + 1] = minY;
        drawnBoxes[box + 2] = minZ;
        drawnBoxes[box + 3] = maxX;
        drawnBoxes[box + 4] = maxY;
        drawnBoxes[box + 5] = maxZ;
        cullTree.regrow(at, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * The place whose branch a column just meshed changes (see {@link #changesWalk}), from its
     * {@link #walkPath} before: the column the walk stopped at on its way down to it, or the column
     * itself where it reached it. Above that the walk goes down as before, as a column meshed only
     * makes more columns ready.
     */
    private long meshRoot(Column column, int before) {
        int above = (1 << Far.MAX_LEVEL + 1) - (1 << column.level + 1);
        if (before == above) return column.key;
        int stop = 31 - Integer.numberOfLeadingZeros(above & ~before), shift = stop - column.level;
        return Far.key(stop, Far.x(column.key) >> shift, Far.z(column.key) >> shift);
    }

    /** Bits of a walk key (see {@link #walkKey}) for each level. */
    private static final int KEY_BITS = 3;

    private static int keyShift(int level) { return KEY_BITS * (level - Far.FINEST_LEVEL); }

    /** The walk key of a column's child in a quarter (north-west, north-east, south-west, south-east). */
    private static long childKey(long key, int level, int slot) { return key | (long) (slot + 1) << keyShift(level - 1); }

    /** The last walk key in a column's branch. */
    private static long lastKey(long key, int level) { return key | (1L << keyShift(level)) - 1; }

    /**
     * Where a place comes in the kept walk's order: the top column it is under, numbered in the order
     * the walk goes over them, then at each level down the quarter it is in, numbered from 1, so a
     * column comes before its quarters and they before the next column. Its whole branch has the keys
     * from its own to {@link #lastKey}. -1 for a place the walk starts nowhere over.
     */
    private long walkKey(int level, int x, int z) {
        int top = Far.MAX_LEVEL - level, side = 2 * walkOuter + 1;
        int tx = (x >> top) - walkPx + walkOuter, tz = (z >> top) - walkPz + walkOuter;
        if (tx < 0 || tz < 0 || tx >= side || tz >= side) return -1;
        long key = (long) (tz * side + tx) << keyShift(Far.MAX_LEVEL);
        for (int at = Far.MAX_LEVEL - 1; at >= level; at--)
            key |= (long) (((z >> at - level) & 1) * 2 + ((x >> at - level) & 1) + 1) << keyShift(at);
        return key;
    }

    /**
     * Walks again only the branches of the kept walk that changed since (see {@link #PARTIAL_WALKS}):
     * the columns meshed and the fades ended since, and with {@link #MOVE_PATCHES} the camera's column
     * at {@link #walkLevel} (see {@link #moveRoots}). Each is walked from the nearest column at or over
     * the change that the walk visited, with what it was visited with, from the camera now, as a whole
     * walk would. Returns false, having changed nothing, when the whole pyramid is better walked again.
     */
    private boolean patch(int bx, int bz, int now) {
        // A change with no place noted, or a walk worn by many patches, is walked whole.
        if (walkBehind && meshRoots.isEmpty() || drawn.size() - walkCount > walkCount) return false;
        LongArrayList changes = new LongArrayList();
        boolean moved = Far.column(bx, walkLevel) != walkX || Far.column(bz, walkLevel) != walkZ;
        if (moved && (!MOVE_PATCHES || !moveRoots(bx, bz, changes))) return false;
        if (changedZoomRoots != null) {
            for (long key : changedZoomRoots.roots(bx, bz, finest, Far.hole(), outer)) moveRoot(Far.level(key), Far.x(key), Far.z(key), changes);
        }
        dirtyPlaces.clear();
        dirtyPlaces.addAll(meshRoots);
        for (int i = 0; i < fadeCount; i++) {
            if ((now - fadeStamps[i] & 0x7FFFFFF) >= fadeLength.ticks(fadeLevels[i])) dirtyPlaces.add(fadeColumns[i]);
        }
        for (var it = dirtyPlaces.iterator(); it.hasNext(); ) changes.add(patchPlace(it.nextLong()));
        patchRootsByKey.clear();
        for (int i = 0; i < changes.size(); i++) {
            long root = changes.getLong(i);
            long key = walkKey(Far.level(root), Far.x(root), Far.z(root));
            if (key >= 0) patchRootsByKey.put(key, root);
        }
        long[] sorted = patchRootsByKey.keySet().toLongArray();
        Arrays.sort(sorted);
        long[] roots = new long[sorted.length];
        int kept = 0;
        long end = -1;
        for (long key : sorted) {
            if (key <= end) continue;
            long root = patchRootsByKey.get(key);
            roots[kept] = root;
            sorted[kept++] = key;
            end = lastKey(key, Far.level(root));
        }
        pickNow = now;
        walkFine = false;
        patch(roots, sorted, kept, bx, bz);
        // Come to a column at or below the finest level not meshed, a patch asked where the camera is at
        // finer levels, as the next whole walk will (see walk).
        if (walkFine && walkLevel != WALK_LEVEL) {
            walkLevel = WALK_LEVEL;
            moved = true;
        }
        // Walked again from where the camera is now, the walk is one from there.
        if (moved) {
            walkX = Far.column(bx, walkLevel);
            walkZ = Far.column(bz, walkLevel);
            walkBx = bx;
            walkBz = bz;
        }
        meshRoots.clear();
        walkBehind = false;
        walkNow = now;
        walkLeft = Integer.MAX_VALUE;
        for (int i = 0; i < fadeCount; i++) walkLeft = Math.min(walkLeft, fadeLength.ticks(fadeLevels[i]) - (now - fadeStamps[i] & 0x7FFFFFF));
        pick.invalidate();
        return true;
    }

    /**
     * Walks the branches from these places again (see {@link #patch(int, int, int)}), with their walk
     * keys, in order and none under another. The columns each draws take the place of the ones it drew
     * before in the walk's order, the drawn columns beside either work out again what they note of
     * them, and the fades seen in it are seen anew.
     */
    private void patch(long[] roots, long[] keys, int count, int bx, int bz) {
        if (count == 0) return;
        long[] lasts = new long[count];
        int[] from = new int[count], to = new int[count], start = new int[count], end = new int[count];
        List<Column> before = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            lasts[i] = lastKey(keys[i], Far.level(roots[i]));
            from[i] = walkIndex(keys[i]);
            to[i] = walkIndex(lasts[i] + 1);
            for (int w = from[i]; w < to[i]; w++) {
                Column column = drawn.get(walkOrder[w]);
                column.drawnPick = 0;
                before.add(column);
            }
        }
        int kept = 0;
        for (int i = 0; i < fadeCount; i++) {
            if (within(keys, lasts, count, fadeKeys[i])) continue;
            fadeStamps[kept] = fadeStamps[i];
            fadeLevels[kept] = fadeLevels[i];
            fadeKeys[kept] = fadeKeys[i];
            fadeColumns[kept++] = fadeColumns[i];
        }
        fadeCount = kept;
        for (int i = 0; i < count; i++) {
            int level = Far.level(roots[i]);
            patchedAt.put(keys[i], ++walkGeneration);
            Column column = held(roots[i]);
            boolean top = level == Far.MAX_LEVEL;
            start[i] = drawn.size();
            int outer = cullTree.reopen(top ? topNodes[(int) (keys[i] >>> keyShift(Far.MAX_LEVEL))] : column.walkNode);
            visit(column, level, Far.x(roots[i]), Far.z(roots[i]), bx, bz, !top && column.walkFading, keys[i]);
            cullTree.closeAgain(outer);
            end[i] = drawn.size();
        }
        int size = drawn.size();
        makeRoom(size);
        // The walk's order again, each branch's columns in place of the ones it drew before.
        int[] order = spareOrder.length >= walkOrder.length ? spareOrder : new int[walkOrder.length];
        int at = 0, next = 0;
        for (int i = 0; i < count; i++) {
            System.arraycopy(walkOrder, next, order, at, from[i] - next);
            at += from[i] - next;
            for (int d = start[i]; d < end[i]; d++) order[at++] = d;
            next = to[i];
        }
        System.arraycopy(walkOrder, next, order, at, walkCount - next);
        walkCount = at + walkCount - next;
        spareOrder = walkOrder;
        walkOrder = order;
        sequentialWalk = false;
        java.util.Arrays.fill(drawnInfo, start[0], size, -1);
        for (Column gone : before) sidesAgain(gone);
        for (int i = start[0]; i < size; i++) sidesAgain(drawn.get(i));
    }

    /** Whether a walk key is in one of these branches, given by their first and last keys in order, none in another. */
    private static boolean within(long[] keys, long[] lasts, int count, long key) {
        int low = 0, high = count;
        while (low < high) {
            int middle = low + high >>> 1;
            if (keys[middle] <= key) low = middle + 1;
            else high = middle;
        }
        return low > 0 && key <= lasts[low - 1];
    }

    /**
     * The places to walk again from for the camera having entered another column at {@link #walkLevel}
     * (see {@link #MOVE_PATCHES}), into {@code out}: where a walk from the camera now goes otherwise
     * than the kept walk from where it saw the camera. That differs only at the levels whose column
     * under the camera changed, and there only at the columns that come into or leave the middle the
     * next finer level draws instead (see {@link Far#refined}), or its outer ring that a pack fades
     * (see {@link #visit}). Such a column the walk visited, meshed, is walked again from itself; one not
     * meshed from the nearest meshed column over it, as whether that one's children are all ready
     * (see {@link #childrenReady}) may turn on it. Returns false for a move too far to be worth it,
     * or one into another top column, which moves the whole walk.
     */
    private boolean moveRoots(int bx, int bz, LongArrayList out) {
        if (Far.column(bx, Far.MAX_LEVEL) != walkPx || Far.column(bz, Far.MAX_LEVEL) != walkPz) return false;
        for (int level = walkLevel; level < Far.MAX_LEVEL; level++) {
            int ox = Far.column(walkBx, level), oz = Far.column(walkBz, level), nx = Far.column(bx, level), nz = Far.column(bz, level);
            if (ox == nx && oz == nz) continue;
            if (Math.abs(nx - ox) > MOVE_STEPS || Math.abs(nz - oz) > MOVE_STEPS) return false;
            int hole = Far.hole(level), lowX = Math.min(ox, nx), highX = Math.max(ox, nx), lowZ = Math.min(oz, nz), highZ = Math.max(oz, nz);
            for (int z = lowZ - hole; z <= highZ + hole; z++) {
                // A row inside both middles, off both rings, changes only near their sides.
                boolean inside = z > highZ - hole && z < lowZ + hole;
                for (int x = lowX - hole; x <= highX + hole; x++) {
                    if (inside && x > highX - hole && x < lowX + hole) {
                        x = lowX + hole - 1;
                        continue;
                    }
                    int was = Math.max(Math.abs(x - ox), Math.abs(z - oz)), is = Math.max(Math.abs(x - nx), Math.abs(z - nz));
                    if ((was <= hole) == (is <= hole) && (!bandFade || (was == hole) == (is == hole))) continue;
                    moveRoot(level, x, z, out);
                }
            }
        }
        return true;
    }

    /** How many columns of a level the camera may have moved by for {@link #moveRoots}: past that, the pyramid is walked whole. */
    private static final int MOVE_STEPS = 4;

    /** The place to walk again from for a column coming into or leaving a middle (see {@link #moveRoots}), if any, into {@code out}. */
    private void moveRoot(int level, int x, int z, LongArrayList out) {
        for (int at = level; at <= Far.MAX_LEVEL; at++) {
            int ax = x >> (at - level), az = z >> (at - level);
            if (!places.meshed(at, ax, az)) continue;
            // The walk reads of a column it never reached, and of the ones over it up to the nearest meshed one, nothing that changes here.
            Column column = held(at, ax, az);
            if (column != null && visited(column)) out.add(column.key);
            return;
        }
        // No meshed column over it: from the nearest one the walk reached, as for a change under it.
        out.add(patchPlace(Far.key(level, x, z)));
    }

    /** The first place in {@link #walkOrder} whose column's walk key is not below this one. */
    private int walkIndex(long key) {
        int low = 0, high = walkCount;
        while (low < high) {
            int middle = low + high >>> 1;
            if (drawnKey[walkOrder[middle]] < key) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    /** The place to walk again from for a change at a place: the nearest column at or over it the kept walk visited, or the top column's place over it. */
    private long patchPlace(long place) {
        int level = Far.level(place), x = Far.x(place), z = Far.z(place);
        for (; level < Far.MAX_LEVEL; level++, x >>= 1, z >>= 1) {
            Column column = held(level, x, z);
            if (column != null && visited(column)) return column.key;
        }
        return Far.key(Far.MAX_LEVEL, x, z);
    }

    /**
     * Whether the kept walk visits a column: the last whole walk or a patch since did, and no later
     * patch walked a branch it is in again. Those are the branches from its own place and the places
     * over it, whose walk keys are its own with the quarters below their levels left out.
     */
    private boolean visited(Column column) {
        if (column.walkPick != pickSerial) return false;
        if (walkGeneration == 0) return true;
        long key = column.walkKey;
        for (int level = column.level; level <= Far.MAX_LEVEL; level++) {
            if (patchedAt.get(key & -(1L << keyShift(level))) > column.walkGeneration) return false;
        }
        return true;
    }

    /** Has the drawn columns beside one work out again what they note of it (see {@link #infoOf}), as it came, went or fades otherwise. */
    private void sidesAgain(Column column) {
        for (int side = 0; side < 4; side++) {
            Column beside = beside(column, side);
            if (beside != null && listed(beside)) drawnInfo[beside.drawnAt] = -1;
        }
    }

    /**
     * Walks the pyramid for the columns to draw and how (see {@link #visit}), with the fades it starts
     * written to the GPU together; {@code partly} only its branches the columns meshed and fades ended
     * since the last walk change, where it can (see {@link #patch}).
     */
    private void walk(FarGpu gpu, int bx, int bz, boolean band, int now, boolean partly) {
        long start = System.nanoTime();
        gpu.beginStamps();
        try {
            walkSplit = zoomSplit;
            walkZoomVersion = zoomVersion;
            if (!partly || !patch(bx, bz, now)) walk(bx, bz, band, now);
            changedZoomRoots = null;
        } finally {
            gpu.endStamps();
            Timings.FAR_WALK.since(start);
        }
    }

    /**
     * For {@link #CHECK_WALK}, on a frame that kept the last walk and has just looked at it again:
     * walks and looks afresh, and logs anything the two draw differently.
     */
    private void checkWalk(FarGpu gpu, Vec3 position, Frustum frustum, int bx, int bz, boolean band, int now) {
        List<Column> columns = shownColumns(), waters = new ArrayList<>(), edges = new ArrayList<>();
        int[] groups = java.util.Arrays.copyOf(shownGroups, shown), infos = new int[shown];
        for (int i = 0; i < shown; i++) infos[i] = drawnInfo[shownDrawn[i]];
        for (int i = 0; i < waterSurfaces.size(); i++) waters.add(shownColumn(waterSurfaces.getInt(i)));
        for (int i = 0; i < waterEdges.size(); i++) edges.add(shownColumn(waterEdges.getInt(i)));
        int left = walkLeft, since = now - walkNow & 0x7FFFFFF, patches = walkGeneration;
        walk(gpu, bx, bz, band, now, false);
        view(position, frustum);
        List<Column> fresh = shownColumns();
        boolean same = columns.equals(fresh) && java.util.Arrays.equals(groups, java.util.Arrays.copyOf(shownGroups, shown));
        for (int i = 0; same && i < shown; i++) {
            same = infos[i] == drawnInfo[shownDrawn[i]];
        }
        for (int i = 0; same && i < waterSurfaces.size(); i++) same = i < waters.size() && waters.get(i) == shownColumn(waterSurfaces.getInt(i));
        for (int i = 0; same && i < waterEdges.size(); i++) same = i < edges.size() && edges.get(i) == shownColumn(waterEdges.getInt(i));
        same &= waters.size() == waterSurfaces.size() && edges.size() == waterEdges.size();
        if (same) checksPassed++;
        else {
            EarthPlatformMod.LOGGER.warn("Far walk check: the kept walk drew {} columns in view where a fresh one draws {} (after {} frames that matched; fades left {}, since {}; patches {})",
                    columns.size(), shown, checksPassed, left, since, patches);
            java.util.Set<Column> kept = new java.util.HashSet<>(columns), walked = new java.util.HashSet<>(fresh);
            StringBuilder differ = new StringBuilder();
            int listed = 0;
            for (Column column : columns) if (!walked.contains(column) && listed++ < 6) differ.append(" kept-only ").append(describe(column));
            for (Column column : fresh) if (!kept.contains(column) && listed++ < 12) differ.append(" fresh-only ").append(describe(column));
            EarthPlatformMod.LOGGER.warn("Far walk check:{}", differ);
        }
        if (checksPassed % 1000 == 1) EarthPlatformMod.LOGGER.info("Far walk check: {} frames matched", checksPassed);
    }

    private int checksPassed;

    private String describe(Column column) {
        Column parent = column.level < Far.MAX_LEVEL ? held(column.level + 1, Far.x(column.key) >> 1, Far.z(column.key) >> 1) : null;
        return "[L" + column.level + " " + Far.x(column.key) + "," + Far.z(column.key) + " meshed " + column.meshed + " split " + column.split
                + " merging " + column.merging + " age " + age(column, pickNow) + " fade " + column.fade + " faces " + (column.faces != null)
                + " water " + (column.water != null) + (parent == null ? " no parent" : " parent split " + parent.split + " merging " + parent.merging
                + " age " + age(parent, pickNow) + " meshed " + parent.meshed + " drawn " + drawn(parent)) + "]";
    }

    private void walk(int bx, int bz, boolean band, int now) {
        walkSplit = zoomSplit;
        walkZoomVersion = zoomVersion;
        drawn.clear();
        pickSerial++;
        pickAnimating = false;
        pickNow = now;
        walkLeft = Integer.MAX_VALUE;
        walkFine = false;
        // The dithered ring between levels only blends where a pack's TAA moves the dither every frame
        // and averages it; without one it stays put, and where the two levels' outlines differ, as at
        // cliff edges, it left fixed specks of sky. There levels meet at a plain seam.
        bandFade = band;
        int px = Far.column(bx, Far.MAX_LEVEL), pz = Far.column(bz, Far.MAX_LEVEL), outer = this.outer, side = 2 * outer + 1;
        cullTree.clear(CULL_TREE);
        walkGeneration = 0;
        patchedAt.clear();
        fadeCount = 0;
        meshRoots.clear();
        if (topNodes.length != side * side) topNodes = new int[side * side];
        int top = 0;
        for (int z = pz - outer; z <= pz + outer; z++) for (int x = px - outer; x <= px + outer; x++) {
            int parent = cullTree.open();
            topNodes[top] = cullTree.current();
            visit(held(Far.MAX_LEVEL, x, z), Far.MAX_LEVEL, x, z, bx, bz, false, (long) top++ << keyShift(Far.MAX_LEVEL));
            cullTree.close(parent);
        }
        int count = drawn.size();
        makeRoom(count);
        java.util.Arrays.fill(drawnInfo, 0, count, -1);
        for (int i = 0; i < count; i++) walkOrder[i] = i;
        walkCount = count;
        sequentialWalk = true;
        walked = true;
        walkBx = bx;
        walkBz = bz;
        walkPx = px;
        walkPz = pz;
        // Every column it came to at or below the finest level meshed, the walk asked where the camera
        // is only at the levels above (see Far.refined), so only at the one above the finest.
        walkLevel = COARSE_WALKS && !walkFine ? Math.min(Far.MAX_LEVEL, Math.max(WALK_LEVEL, finest + 1)) : WALK_LEVEL;
        walkX = Far.column(bx, walkLevel);
        walkZ = Far.column(bz, walkLevel);
        walkFinest = finest;
        walkHole = Far.hole();
        walkOuter = outer;
        walkBand = band;
        walkStale = false;
        walkBehind = false;
        walkNow = pickNow;
    }

    /**
     * Looks at the walked columns from the camera: which are in view, nearest first, which of their
     * faces turn to it, and which water shows. Only flat tables are read for most of them, never
     * the columns themselves, spread over the heap.
     */
    private void view(Vec3 position, Frustum frustum) {
        viewSerial++;
        boolean tree = CULL_TREE && frustum.getClass() == Frustum.class && frustum instanceof FrustumAccess;
        // Held while the camera moves a little (see VIEW_MARGIN): every column in a wider view, each grown by the move.
        viewHeld = VIEW_MARGIN && tree;
        double grow = viewHeld ? VIEW_MOVE : 0.0;
        FrustumIntersection test = null;
        if (tree) {
            FrustumAccess view = (FrustumAccess) frustum;
            test = view.earthplatform$intersection();
            if (viewHeld) {
                viewMatrix.set(view.earthplatform$matrix());
                test = viewWide.set(viewWider.scaling(1.0F / VIEW_WIDEN, 1.0F / VIEW_WIDEN, 1.0F).mul(viewMatrix), false);
                viewPosition = position;
                viewCamX = view.earthplatform$camX();
                viewCamY = view.earthplatform$camY();
                viewCamZ = view.earthplatform$camZ();
                viewPick = pickSerial;
                viewInvalidations = pick.invalidations();
            }
            cullTree.classify(test, view.earthplatform$camX(), view.earthplatform$camY(), view.earthplatform$camZ(), grow, cullCurvature);
        }
        // The columns in view, from what addDrawn noted of each: only those are looked at again.
        FrustumAccess view = tree ? (FrustumAccess) frustum : null;
        int count = drawn.size(), kept = 0;
        order.clear(count);
        // In the walk's order, which is that of their places in drawn but after a patch (see patch).
        for (int w = 0; w < walkCount; w++) {
            int i = walkOrder[w];
            int seen = tree ? cullTree.state(i) : FarCullTree.PARTLY;
            if (seen == FarCullTree.OUTSIDE) {
                if (sequentialWalk) w = cullTree.afterOutside(i) - 1;
                continue;
            }
            if (!drawnAny[i]) continue;
            int at = i * 6;
            double minX = drawnBoxes[at], minY = drawnBoxes[at + 1], minZ = drawnBoxes[at + 2];
            double maxX = drawnBoxes[at + 3], maxY = drawnBoxes[at + 4], maxZ = drawnBoxes[at + 5];
            // Under the Earth's curve a column is drawn as much lower as its farthest corner drops.
            if (seen == FarCullTree.PARTLY && cullCurvature > 0) minY -= EarthView.drop(minX, maxX, minZ, maxZ, position.x, position.z, grow, cullCurvature);
            if (seen == FarCullTree.PARTLY && !(view != null
                    // As Frustum.isVisible tests a box: its corners as floats from the frustum's camera.
                    ? test.testAab((float) (minX - grow - view.earthplatform$camX()), (float) (minY - grow - view.earthplatform$camY()),
                            (float) (minZ - grow - view.earthplatform$camZ()), (float) (maxX + grow - view.earthplatform$camX()),
                            (float) (maxY + grow - view.earthplatform$camY()), (float) (maxZ + grow - view.earthplatform$camZ()))
                    : frustum.isVisible(cullCurvature == 0 ? drawn.get(i).box : new AABB(minX, minY, minZ, maxX, maxY, maxZ)))) continue;
            // As AABB.getCenter() works it out, without making a Vec3 for each column.
            double dx = minX + 0.5 * (maxX - minX) - position.x, dz = minZ + 0.5 * (maxZ - minZ) - position.z;
            order.add(dx * dx + dz * dz, i);
            if (kept == keptDrawn.length) keptDrawn = java.util.Arrays.copyOf(keptDrawn, kept * 2);
            keptDrawn[kept++] = i;
        }
        // Nearest first, and in the walk's order where two are as near: from the last view's order
        // while the walk stands, which the camera moving a little changes only here and there.
        if (REUSE_ORDER) order.sortFrom(pickSerial, count);
        else order.sort();
        if (shownDrawn.length < kept) {
            int size = Math.max(kept, shownDrawn.length * 2);
            shownDrawn = new int[size];
            shownGroups = new int[size];
            shownDistance = new double[size];
        }
        for (int i = 0; i < kept; i++) {
            int at = order.index(i), index = keptDrawn[at];
            shownDrawn[i] = index;
            shownDistance[i] = order.value(at);
            shownGroups[i] = faceGroups(index, info(index), position, grow);
        }
        shown = kept;
        if (FAST_WATER) pickWater();
    }

    /**
     * While the camera only moves a few blocks or turns a little, the far columns in view stay as the
     * last view found them, and every pass draws again what it drew: flying, the view and the queueing
     * of tens of thousands of columns were most of far terrain's own work on the render thread, every
     * frame. So a view takes in every column it would from anywhere within {@link #VIEW_MOVE} blocks,
     * turned up to the slack of a view {@link #VIEW_WIDEN} times as wide, with the faces each could
     * turn toward the camera from there, and holds while the camera stays in that room. Columns it
     * takes in that the camera does not see draw no pixel, and nothing it draws inside the game's
     * blocks' reach changes (see {@link #reachLists}), so the picture is the same; the hidden-range
     * test is told where the camera has moved since. {@code -Dearthplatform.far.viewMargin=false}
     * works the view out whenever the camera moves or turns, for comparing.
     */
    static final boolean VIEW_MARGIN = !"false".equals(System.getProperty("earthplatform.far.viewMargin"));
    /** How far the camera may move from where a held view was worked out (see {@link #VIEW_MARGIN}). */
    static final double VIEW_MOVE = 16.0;
    /** How much wider a held view is than the camera's, across: its slack for turning (see {@link #VIEW_MARGIN}). */
    static final float VIEW_WIDEN = 1.15F;
    /** Whether the last view may be held (see {@link #VIEW_MARGIN}), and where it was worked out from. */
    private boolean viewHeld;
    private Vec3 viewPosition = Vec3.ZERO;
    private double viewCamX, viewCamY, viewCamZ;
    private int viewPick, viewInvalidations;
    private final Matrix4f viewMatrix = new Matrix4f(), viewWider = new Matrix4f(), viewCheck = new Matrix4f();
    private final FrustumIntersection viewWide = new FrustumIntersection();
    private final org.joml.Vector4f viewCorner = new org.joml.Vector4f();

    /**
     * Whether the last view still holds for the camera's frustum: worked out with room to move
     * (see {@link #VIEW_MARGIN}), nothing it shows changed since, the camera within {@link
     * #VIEW_MOVE} of where it was, and every corner of its frustum within the wider view's, as the
     * frustum seen from where the view was worked out.
     */
    private boolean viewHolds(@Nullable FrustumAccess frustum) {
        if (!viewHeld || frustum == null || viewPick != pickSerial || viewInvalidations != pick.invalidations()) return false;
        double dx = frustum.earthplatform$camX() - viewCamX, dy = frustum.earthplatform$camY() - viewCamY, dz = frustum.earthplatform$camZ() - viewCamZ;
        // The grown boxes take in a move of up to VIEW_MOVE each way; a little is kept for rounding.
        double most = VIEW_MOVE - 0.5;
        if (Math.abs(dx) > most || Math.abs(dy) > most || Math.abs(dz) > most) return false;
        // The frustum's corners, from its camera, as the wider view sees them.
        viewCheck.set(frustum.earthplatform$matrix()).invert();
        viewWider.scaling(1.0F / VIEW_WIDEN, 1.0F / VIEW_WIDEN, 1.0F).mul(viewMatrix);
        for (int corner = 0; corner < 8; corner++) {
            viewCorner.set((corner & 1) != 0 ? 1.0F : -1.0F, (corner & 2) != 0 ? 1.0F : -1.0F, (corner & 4) != 0 ? 1.0F : -1.0F, 1.0F);
            viewCheck.transform(viewCorner);
            if (!(viewCorner.w != 0.0F)) return false;
            viewCorner.div(viewCorner.w);
            viewCorner.w = 1.0F;
            viewWider.transform(viewCorner);
            float w = viewCorner.w * 0.999F;
            if (!(w > 0.0F) || Math.abs(viewCorner.x) > w || Math.abs(viewCorner.y) > w || viewCorner.z > viewCorner.w * 1.001F) return false;
        }
        return true;
    }

    /** The columns in view, nearest first; their places in {@link #drawn}, distances squared and face groups; and how many there are. */
    private int[] shownDrawn = new int[4096], shownGroups = new int[4096];
    private double[] shownDistance = new double[4096];
    private int shown;

    /**
     * A column in view by its place in {@link #shownDrawn}. Listing the columns themselves for each
     * view, every one a reference stored into a list the collector keeps track of, took as long as
     * all the rest of putting them in order while flying.
     */
    private Column shownColumn(int at) { return drawn.get(shownDrawn[at]); }

    /** The columns in view, nearest first, as a list (for {@link #checkWalk}). */
    private List<Column> shownColumns() {
        List<Column> columns = new ArrayList<>(shown);
        for (int i = 0; i < shown; i++) columns.add(shownColumn(i));
        return columns;
    }

    /**
     * The fade clock (see {@link FarGpu#now}) for the whole of a pick, read once: read for every
     * column visited, it cost as much as some of the pick's own work.
     */
    private int pickNow;

    /**
     * Each drawn column's box (six bounds) and whether it holds faces or water, by its place in
     * {@link #drawn}, noted while the pick has the column at hand: two drawn columns in three lie out
     * of view, and reaching each of them again only to find that took the render thread a few
     * milliseconds a frame while moving.
     */
    private double[] drawnBoxes = new double[6 * 4096];
    private boolean[] drawnAny = new boolean[4096];
    /** The drawn columns kept in view, by their place in {@link #drawn}, in their order there. */
    private int[] keptDrawn = new int[4096];

    /**
     * What a view needs of a drawn column besides its box (see {@link #info}), by its place in
     * {@link #drawn}, worked out the first time the column is in view after a walk and kept until
     * the next, as the columns in view change little from frame to frame; -1 until then. With its
     * faces' arena (null when it has none), their first face, and their counts per group in the
     * order they are stored (see {@link FarGpu#add(FarGpu.Arena, int, int[], int, int, float, float, float, float, float, float)}).
     */
    private int[] drawnInfo = new int[4096], drawnStart = new int[4096], drawnCounts = new int[4096 * FarMesher.GROUPS];
    private FarGpu.Arena[] drawnArena = new FarGpu.Arena[4096];
    /**
     * A drawn column's info: its fade in the low bits, then whether it has faces, smooth ones, and
     * water, the sides with no drawn column beside them (where its walls can show), and the sides
     * whose water walls are drawn.
     */
    private static final int FADES = 3, FACES = 1 << 2, SMOOTH = 1 << 3, WATER = 1 << 4, OPEN = 8, WATER_SIDES = 12;

    /** A drawn column's info (see {@link #FADES}), worked out from the column and its sides when not yet known since the walk. */
    private int info(int index) {
        int info = drawnInfo[index];
        if (info >= 0) return info;
        info = infoOf(index);
        drawnInfo[index] = info;
        return info;
    }

    private int infoOf(int index) {
        Column column = drawn.get(index);
        int info = column.fade;
        FarGpu.Allocation faces = column.faces;
        if (faces != null) {
            info |= FACES | (faces.smooth() ? SMOOTH : 0);
            drawnArena[index] = faces.arena();
            drawnStart[index] = faces.start();
            int[] counts = faces.counts();
            for (int k = 0; k < FarMesher.GROUPS; k++) drawnCounts[index * FarMesher.GROUPS + k] = counts[FarMesher.STORED[k]];
        } else drawnArena[index] = null;
        if (column.water != null) info |= WATER;
        for (int side = 0; side < 4; side++) {
            Column beside = beside(column, side);
            if (!drawn(beside)) info |= 1 << OPEN + side;
            // Water stays with the finer level where two levels fade into each other.
            if (column.fade != FarGpu.FADE_IN && (column.wallSides & 1 << side) != 0 && !waterDrawn(beside)) info |= 1 << WATER_SIDES + side;
        }
        return info;
    }

    /** Adds a column to this pick's drawn ones, with its walk key, in the view-culling node that is open (see {@link FarCullTree}). */
    private void addDrawn(Column column, long key) {
        int index = drawn.size();
        double minX = column.minX(), minY = column.minY(), minZ = column.minZ(), maxX = column.maxX(), maxY = column.maxY(), maxZ = column.maxZ();
        cullTree.own(index, minX, minY, minZ, maxX, maxY, maxZ);
        if (index == drawnAny.length) {
            drawnAny = java.util.Arrays.copyOf(drawnAny, index * 2);
            drawnBoxes = java.util.Arrays.copyOf(drawnBoxes, index * 12);
            drawnKey = java.util.Arrays.copyOf(drawnKey, index * 2);
        }
        drawnKey[index] = key;
        int at = index * 6;
        drawnBoxes[at] = minX;
        drawnBoxes[at + 1] = minY;
        drawnBoxes[at + 2] = minZ;
        drawnBoxes[at + 3] = maxX;
        drawnBoxes[at + 4] = maxY;
        drawnBoxes[at + 5] = maxZ;
        drawnAny[index] = column.faces != null || column.water != null;
        drawn.add(column);
        column.drawnPick = pickSerial;
        column.drawnAt = index;
    }

    /** Room in the tables kept by place in {@link #drawn} besides those {@link #addDrawn} grows, and in {@link #walkOrder}, for this many places. */
    private void makeRoom(int count) {
        if (drawnInfo.length < count) {
            int size = Math.max(count, drawnInfo.length * 2);
            drawnInfo = java.util.Arrays.copyOf(drawnInfo, size);
            drawnArena = java.util.Arrays.copyOf(drawnArena, size);
            drawnStart = java.util.Arrays.copyOf(drawnStart, size);
            drawnCounts = java.util.Arrays.copyOf(drawnCounts, size * FarMesher.GROUPS);
        }
        if (walkOrder.length < count) walkOrder = java.util.Arrays.copyOf(walkOrder, Math.max(count, walkOrder.length * 2));
    }

    /** Water uses the same sorted pick and neighbor coverage in every pass. */
    private void pickWater() {
        waterVisible.clear();
        waterSurfaces.clear();
        waterEdges.clear();
        for (int i = 0; i < shown; i++) {
            int info = drawnInfo[shownDrawn[i]];
            if ((info & FADES) == FarGpu.FADE_IN) continue;
            boolean surface = (info & WATER) != 0, edge = (info >> WATER_SIDES & 15) != 0;
            if (surface) waterSurfaces.add(i);
            if (edge) waterEdges.add(i);
            if (surface || edge) waterVisible.add(i);
        }
    }

    /** The water sides of a column in view to draw walls on: those where no column of its water is drawn beside it. */
    private int waterSides(int at) { return drawnInfo[shownDrawn[at]] >> WATER_SIDES & 15; }

    /** Draws columns in view: whole ones first, then those fading out, then those fading in, each with its own program. */
    private void drawEach(FarGpu gpu, IntArrayList columns, Vec3 position) {
        int[] list = columns.elements();
        int count = columns.size(), fades = 0;
        for (int i = 0; i < count; i++) fades |= 1 << (drawnInfo[shownDrawn[list[i]]] & FADES);
        for (int fade = FarGpu.NO_FADE; fade <= FarGpu.FADE_IN; fade++) {
            if ((fades & 1 << fade) == 0) continue;
            if (fade != FarGpu.NO_FADE && !gpu.fade(fade) && fade == FarGpu.FADE_IN) break;
            for (int i = 0; i < count; i++) if ((drawnInfo[shownDrawn[list[i]]] & FADES) == fade) queue(gpu, list[i], position);
        }
        gpu.end();
    }

    /** Queues the faces of a column in view (by its place in {@link #shownDrawn}) that can face the camera, and its walls where its neighbours are not drawn. */
    private void queue(FarGpu gpu, int at, Vec3 position) {
        int index = shownDrawn[at];
        FarGpu.Arena arena = drawnArena[index];
        if (arena == null) return;
        int box = index * 6;
        // Under the Earth's curve the box reaches down as far as the column can be drawn, as the view
        // was culled (see view): FarQueryCull tests it where it shows.
        double minY = cullCurvature == 0 ? drawnBoxes[box + 1] : drawnBoxes[box + 1] - EarthView.drop(drawnBoxes[box], drawnBoxes[box + 3],
                drawnBoxes[box + 2], drawnBoxes[box + 5], position.x, position.z, viewHeld ? VIEW_MOVE : 0.0, cullCurvature);
        gpu.add(arena, drawnStart[index], drawnCounts, index * FarMesher.GROUPS, shownGroups[at],
                (float) (drawnBoxes[box] - position.x), (float) (minY - position.y), (float) (drawnBoxes[box + 2] - position.z),
                (float) (drawnBoxes[box + 3] - position.x), (float) (drawnBoxes[box + 4] - position.y), (float) (drawnBoxes[box + 5] - position.z));
    }

    /**
     * The face groups of a drawn column that can show from where the camera is, from its box and info
     * alone, or from anywhere within {@code grow} blocks of it.
     */
    private int faceGroups(int index, int info, Vec3 position, double grow) {
        if ((info & FACES) == 0) return 0;
        int at = index * 6;
        double minX = drawnBoxes[at] - grow, minY = drawnBoxes[at + 1] - grow, minZ = drawnBoxes[at + 2] - grow;
        double maxX = drawnBoxes[at + 3] + grow, maxY = drawnBoxes[at + 4] + grow, maxZ = drawnBoxes[at + 5] + grow;
        // Only face groups turned toward the camera can show. Smooth ground's slopes, cliffs among them,
        // face sideways too, so it shows from below its column as well.
        int groups = 0;
        if (position.y < maxY) groups |= 1;
        if (position.y > minY || (info & SMOOTH) != 0) groups |= 1 << 1;
        if (position.z < maxZ) groups |= 1 << 2;
        if (position.z > minZ) groups |= 1 << 3;
        if (position.x < maxX) groups |= 1 << 4;
        if (position.x > minX) groups |= 1 << 5;
        // Walls only where no drawn column stands beside it.
        if ((info & 1 << OPEN) != 0 && position.z < minZ + 2 * grow + 1) groups |= 1 << FarMesher.FIRST_WALL;
        if ((info & 1 << OPEN + 1) != 0 && position.z > maxZ - 2 * grow - 1) groups |= 1 << FarMesher.FIRST_WALL + 1;
        if ((info & 1 << OPEN + 2) != 0 && position.x < minX + 2 * grow + 1) groups |= 1 << FarMesher.FIRST_WALL + 2;
        if ((info & 1 << OPEN + 3) != 0 && position.x > maxX - 2 * grow - 1) groups |= 1 << FarMesher.FIRST_WALL + 3;
        return groups;
    }

    /**
     * Drops as sent, read unsigned: 256-block voxels drop up to 65,535 256ths of a block, past a
     * short's range, and read signed the coarsest columns stood up to 128 blocks over the ground.
     */
    private static char[] unsigned(short[] drops) {
        char[] out = new char[drops.length];
        for (int i = 0; i < drops.length; i++) out[i] = (char) drops[i];
        return out;
    }

    /** Sets an Earth world's metres per block at the equator, from the server. */
    public void scale(double metresPerBlock, boolean previews) {
        scale(metresPerBlock, previews, MercatorGrid.PROJECTION_ID);
    }

    /**
     * Whether each column keeps the packet it came in: only with Flashback installed, whose snapshots
     * hold the far terrain the client has (see {@link ClientCubeWorld#snapshot}). A replay cannot ask
     * the server for columns, so without them a replay started past its first moments had no far terrain.
     */
    private static final boolean KEEP_SENT = io.earthplatform.minecraft.platform.Loader.INSTANCE.isModLoaded("flashback")
            && !"false".equals(System.getProperty("earthplatform.far.replaySnapshots"));
    private String projectionId = MercatorGrid.PROJECTION_ID;

    /** The scale and every column held, as the packets that brought them (see {@link ClientCubeWorld#snapshot}). Client thread. */
    void snapshot(java.util.function.Consumer<net.minecraft.network.protocol.common.custom.CustomPacketPayload> out) {
        // No stand-ins are offered in a replay: its server answers no requests.
        out.accept(new CubePayloads.EarthScale(metresPerBlock, false, projectionId));
        if (!sights.isEmpty()) out.accept(new CubePayloads.FarSights(sights));
        for (Column column : columns.values()) {
            // Not the places left a while ago: the replay would hold them for good, as they were then. They are asked for
            // again on going back, or the replay would never have them.
            if (column.kept && !wantedKeys.contains(column.key)) changedColumns.left(column.key, ticks);
            else if (column.sent != null) out.accept(column.sent.deep() ? new CubePayloads.FarDeepColumn(column.sent) : column.sent);
        }
    }

    /** Sets an Earth world's metres per block and projection, from the server. */
    public void scale(double metresPerBlock, boolean previews, String projectionId) {
        this.metresPerBlock = metresPerBlock;
        this.projectionId = projectionId;
        this.projection = metresPerBlock > 0 ? GlobeProjection.of(projectionId, metresPerBlock) : null;
        // The first plan went out before the server said so: plan again now, to ask for the stand-ins at once.
        if (previews && !previewsOffered) planNow = true;
        previewsOffered = previews;
    }

    /** Sets the places to draw finer than the ground round them, from the server. */
    public void sights(List<Far.Sight> sights) {
        if (sights.equals(this.sights)) return;
        this.sights = List.copyOf(sights);
        planNow = true;
    }

    /** An Earth world's metres per block at the equator, or 0 before the server says or outside Earth worlds. */
    public double metresPerBlock() { return metresPerBlock; }

    /** The active Earth projection, or null before the server says or outside Earth worlds. */
    @Nullable public GlobeProjection projection() { return projection; }

    /** Sets this frame's Earth curve, and has the view culled again when the curve comes or goes. */
    private void curve(FarGpu gpu, double height, double x, double z, boolean pack) {
        double blocksPerMetre = hazeScale(x, z);
        curvature = EarthView.curvature(height, blocksPerMetre, pack);
        // Without its own water shader, curved ground would part from flat water at every shore.
        if (curvature > 0 && FarWaterShader.get() == null) curvature = 0;
        gpu.curvature(curvature);
        // The view is culled for the whole curve, so it holds while the camera climbs or comes down.
        float cull = curvature > 0 ? EarthView.full(blocksPerMetre) : 0;
        if ((cull > 0) != (cullCurvature > 0)) pick.invalidate();
        cullCurvature = cull;
    }

    /** No Earth curve, under a pack: what an earlier frame without one set is undone, and the view culled again for it. */
    private void flatten() {
        if (cullCurvature > 0) pick.invalidate();
        curvature = cullCurvature = 0;
    }

    /**
     * Whether far terrain without a pack draws in its own finer depth this frame, as {@code wanted}:
     * not while stand-ins under the player ({@code standIns}, see {@link #settling}) were left in the
     * far pass rather than drawn {@code apart} in the game's projection first, since the finer
     * depth's near plane would clip them at the player's feet. The clouds then clip against the
     * game's depth for the frame.
     */
    static boolean preciseDepth(boolean wanted, boolean standIns, boolean apart) { return wanted && (apart || !standIns); }

    /** Latest zoomed FOV scale (focal / normal, >= 1 when zoomed) for server aim validation. */
    private float zoomFovFactor = 1.0f;

    /**
     * Whether the zoom patch draws this frame (in {@link FarPlainDepth} for plain mode or {@link FarLod} for shader
     * packs when {@link ZoomPatch#supportsShaderPack()}), uploading its meshes first; otherwise it is told why not.
     */
    private static boolean patchGate(ZoomPatch patch, boolean ownDepth, boolean pack, Camera camera) {
        patch.setShaderPackActive(pack);
        boolean ready = pack ? patch.supportsShaderPack() : patch.shaderReady();
        if (pack) {
            if (ownDepth && ready) {
                patch.upload();
                patch.drawsThisFrame(null);
                return true;
            }
        } else if (ZoomMask.gate(true, ownDepth, false, ready)) {
            patch.upload();
            patch.drawsThisFrame(null);
            return true;
        }
        patch.drawsThisFrame(pack && !ready ? "shader pack" : !ready ? "its shader failed to build"
                : camera.getFluidInCamera() != FogType.NONE ? "camera in a fluid" : "far terrain not in its own depth this frame");
        return false;
    }

    /** Optional zoom patch protocol receivers (called on the client game thread). */
    public void zoomCaps(CubePayloads.ZoomCaps payload) {
        FarZoom.finest = payload.enabled() ? Far.FINEST_LEVEL : Far.MIN_LEVEL;
        if (patch != null) patch.receiveCaps(payload);
    }
    public void zoomPlan(CubePayloads.ZoomPlan payload) { if (patch != null) patch.receivePlan(payload); }
    public void zoomTile(CubePayloads.ZoomTile payload) { if (patch != null) patch.receiveTile(payload); }

    /** The zoom patch's line for the debug screen, or nothing with zoom cubes off. */
    public String patchInfo() { return patch == null ? "" : patch.info(); }

    /** This frame's Earth curve, which the layered clouds follow too (see {@link EarthView}). */
    public float curvature() { return curvature; }

    /** Far terrain's own depth, made the first time it is drawn in. */
    private FarPlainDepth plainDepth() {
        if (plainDepth == null) plainDepth = new FarPlainDepth();
        return plainDepth;
    }

    /** Far terrain's own depth as this level pass drew it, for the layered clouds; 0 when it did not (see {@link FarPlainDepth}). */
    public int plainDepthTexture() { return plainDepth != null && plainDepthPass == LevelPasses.current() ? plainDepth.texture() : 0; }

    /** The projection {@link #plainDepthTexture} was drawn with, or the game's while there is none. */
    public Matrix4f plainDepthProjection(Matrix4f game) { return plainDepthTexture() != 0 ? plainDepth.projection() : game; }

    /**
     * Blocks per ground metre at a block Z, relative to the world's home latitude, where a block
     * is a metre: the map stretches toward the poles, so haze that is 22 km deep at home spans
     * more blocks farther north. 1 outside Earth worlds.
     */
    public float hazeScale(double z) {
        return hazeScale(0.0, z);
    }

    public float hazeScale(double x, double z) {
        GlobeProjection p = projection;
        if (p != null && !p.isWebMercator()) {
            return (float) (1.0 / p.groundMetresPerBlock(x, z));
        }
        // A world's scale makes a block a metre at home: metres per block there is sec(home latitude).
        double scale = metresPerBlock;
        return scale > 0 ? (float) (Math.cosh(z * scale / MercatorGrid.RADIUS) / scale) : 1.0F;
    }

    /** Draws the visible columns' water see-through, farthest first, before the near cubes' own water. */
    /**
     * How much nearer far water is drawn per block away, as a share of its distance, once divided by
     * the near plane's distance: two steps of a 24-bit depth buffer, which grow with distance squared
     * and shrink as the near plane moves out. Vanilla's near plane is 0.05 blocks; VR mods bring it
     * in to 0.02 so hands and controllers aren't clipped, and the steps grow to match.
     */
    private static final double WATER_LIFT = 2.0 / (1 << 24);

    private static double square(double value) { return value * value; }

    /** A perspective projection's near plane distance, whichever mod set it; vanilla's 0.05 if it can't be read. */
    static double nearPlane(Matrix4f projection) {
        double near = projection.m32() / (projection.m22() - 1.0);
        return near > 1.0E-4 && near < 16.0 ? near : 0.05;
    }

    /** How a water pass sets where the meshes it draws next are drawn from, relative to the camera. */
    private interface WaterOffset { void set(float x, float y, float z); }

    /** No place yet (see {@link #waterPlace}). */
    private static final long NO_PLACE = Long.MIN_VALUE;
    private static final double LN2 = Math.log(2.0);

    /**
     * Before a column's water is drawn in a pass: sets where its meshes are drawn from, unless
     * they are drawn from where the last column's were ({@code last}, or {@link #NO_PLACE}), and
     * returns that place. With {@link FarWaterBuffers#BATCH} that is the cube they are placed in,
     * which the columns before may share, drawn in one multi-draw with them; otherwise the column.
     */
    /** Packs {@code (bufferId, regionX, regionY, regionZ, shownIndex)} for grouping non-blended depth-only water passes. */
    private static long waterDepthSortKey(Column column, int bufferId, int shownIndex) {
        int shift = Integer.numberOfTrailingZeros(FarWaterBuffers.REGION);
        int rx = FarWaterBuffers.region(column.x0) >> shift;
        int ry = FarWaterBuffers.region(column.baseY()) >> shift;
        int rz = FarWaterBuffers.region(column.z0) >> shift;
        return ((long) (bufferId & 0x3F) << 57)
                | ((long) (rx & 0x3FFF) << 43)
                | ((long) (ry & 0xFF) << 35)
                | ((long) (rz & 0x3FFF) << 21)
                | (shownIndex & 0x1FFFFFL);
    }

    /** Packs the 16 km {@link FarWaterBuffers#REGION} key {@code ((x>>14), (y>>14), (z>>14))} (always non-negative, distinct from {@link #NO_PLACE}). */
    static long waterRegionKey(int x0, int baseY, int z0) {
        int shift = Integer.numberOfTrailingZeros(FarWaterBuffers.REGION);
        return ((long) (FarWaterBuffers.region(x0) >> shift) & 0x1FFFFFL) << 42
                | ((long) (FarWaterBuffers.region(baseY) >> shift) & 0x1FFFFFL) << 21
                | ((long) (FarWaterBuffers.region(z0) >> shift) & 0x1FFFFFL);
    }

    /**
     * Zero-allocation per-frame grouper that buckets back-to-front water columns by 16 km {@link FarWaterBuffers#REGION}.
     * Because columns are fed farthest-first, a region's first appearance is its farthest column, so distinct regions
     * naturally land in exact back-to-front order while preserving exact back-to-front column order within each region.
     */
    static final class WaterRegionBuckets {
        private static final int MAP_THRESHOLD = 16;
        private long[] regionKeys = new long[32];
        private int[] head = new int[32];
        private int[] tail = new int[32];
        private int[] items = new int[256];
        private int[] next = new int[256];
        private final Long2IntOpenHashMap map = new Long2IntOpenHashMap(64);
        private int regionCount, itemCount;
        private boolean useMap;

        WaterRegionBuckets() { map.defaultReturnValue(-1); }

        void reset() {
            if (useMap) {
                map.clear();
                useMap = false;
            }
            regionCount = 0;
            itemCount = 0;
        }

        void add(long regionKey, int item) {
            int bucket = -1;
            if (!useMap) {
                for (int b = 0; b < regionCount; b++) {
                    if (regionKeys[b] == regionKey) { bucket = b; break; }
                }
            } else {
                bucket = map.get(regionKey);
            }
            if (bucket < 0) {
                bucket = regionCount++;
                if (bucket == regionKeys.length) {
                    int size = regionKeys.length * 2;
                    regionKeys = Arrays.copyOf(regionKeys, size);
                    head = Arrays.copyOf(head, size);
                    tail = Arrays.copyOf(tail, size);
                }
                regionKeys[bucket] = regionKey;
                head[bucket] = -1;
                tail[bucket] = -1;
                if (useMap) {
                    map.put(regionKey, bucket);
                } else if (regionCount >= MAP_THRESHOLD) {
                    map.clear();
                    for (int b = 0; b < regionCount; b++) map.put(regionKeys[b], b);
                    useMap = true;
                }
            }
            int slot = itemCount++;
            if (slot == items.length) {
                int size = items.length * 2;
                items = Arrays.copyOf(items, size);
                next = Arrays.copyOf(next, size);
            }
            items[slot] = item;
            next[slot] = -1;
            if (head[bucket] < 0) head[bucket] = tail[bucket] = slot;
            else {
                next[tail[bucket]] = slot;
                tail[bucket] = slot;
            }
        }

        int regionCount() { return regionCount; }
        int itemCount() { return itemCount; }
        int head(int bucket) { return head[bucket]; }
        int item(int slot) { return items[slot]; }
        int next(int slot) { return next[slot]; }
    }

    private long waterPlace(Column column, Vec3 position, long last, WaterOffset offset) {
        if (!FarWaterBuffers.BATCH) {
            offset.set((float) (column.x0 - position.x), (float) (column.baseY() - position.y), (float) (column.z0 - position.z));
            return NO_PLACE;
        }
        int x = FarWaterBuffers.region(column.x0), y = FarWaterBuffers.region(column.baseY()), z = FarWaterBuffers.region(column.z0);
        long place = waterRegionKey(column.x0, column.baseY(), column.z0);
        if (place == last) return place;
        waterBuffers.flush();
        offset.set((float) (x - position.x), (float) (y - position.y), (float) (z - position.z));
        return place;
    }

    public void drawWater(Camera camera, Matrix4f modelView, Matrix4f projection) {
        if (closed || waterPass == LevelPasses.current() || camera.getFluidInCamera() != net.minecraft.world.level.material.FogType.NONE) return;
        waterPass = LevelPasses.current();
        boolean any = FAST_WATER && !waterVisible.isEmpty();
        if (!FAST_WATER)
            for (int i = 0; i < shown && !any; i++) {
                Column column = shownColumn(i);
                any = column.fade != FarGpu.FADE_IN && (column.water != null || column.hasWaterWalls());
            }
        boolean drawPatchTranslucent = patch != null && patchDraws && patchDrawsPass == LevelPasses.current();
        if (!any && !drawPatchTranslucent) return;
        long start = System.nanoTime();
        try { drawWaterColumns(camera, modelView, projection, any, drawPatchTranslucent); }
        finally { Timings.FAR_WATER.since(start); }
    }

    private void drawWaterColumns(Camera camera, Matrix4f modelView, Matrix4f projection, boolean drawFarWater, boolean drawPatchTranslucent) {
        Vec3 position = camera.getPosition();
        boolean pack = ShaderBlocks.packInUse();
        // Without a shader pack, draw plain far water in FarPlainDepth's 32-bit float depth (eliminating octave-scaling
        // cracks and seabed z-fighting) using earthplatform_water for depth absorption, waves, Fresnel, sun glint, and scattering.
        ShaderInstance farWater = !pack ? FarWaterShader.get() : null;
        boolean plainWaterDepth = !pack && plainDepthTexture() != 0
                && (farWater != null || !drawFarWater) && FarWaterShader.beginPlainDepth(plainDepth);
        Matrix4f waterProjection = plainWaterDepth ? plainDepth.projection() : projection;
        try {
            if (drawFarWater) {
                RenderType type = RenderType.translucent();
                type.setupRenderState();
                ShaderInstance shader = RenderSystem.getShader();
                ZoomMask waterMask = patch != null && patchDraws && patchDrawsPass == LevelPasses.current() ? patch.mask(position, curvature, true) : null;
                boolean hazed = FarShaders.RELIEF_ON && !pack;
                if (farWater != null) {
                    shader = farWater;
                    shader.safeGetUniform("EarthCurvature").set(curvature);
                    shader.safeGetUniform("EarthFlat").set((float) EarthView.FLAT);
                    shader.safeGetUniform("EarthDepthBias").set((float) WATER_LIFT);
                    shader.safeGetUniform("EarthGrow").set(FarWaterShader.grow(waterProjection.m11(),
                            Minecraft.getInstance().getMainRenderTarget().height));
                    shader.safeGetUniform("EarthHaze").set(hazed ? 2.5F / Math.max(1.0F, edge()) : 0.0F);
                }
                shader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, waterProjection, Minecraft.getInstance().getWindow());
                shader.apply();
                if (farWater != null) {
                    FarWaterShader.environment(shader, position, edge(), gpu == null ? 0.0F : gpu.atmosphere(),
                            faces.waterSpriteBounds(), faces.waterSpriteMean(), plainWaterDepth ? plainDepth : null);
                }
                boolean waterMaskBound = false;
                try {
                    if (farWater != null) {
                        if (waterMask != null) {
                            FarWaterShader.mask(shader, waterMask, position);
                            waterMaskBound = true;
                        } else {
                            FarWaterShader.bindEmptyMaskIfNeeded(shader);
                            waterMaskBound = true;
                        }
                    }
                    // With far terrain in its own depth, far hills hide the water behind them this way instead.
                    boolean own = pack && FarLod.active() && FarLod.beginWater();
                    long colourTimer = FarGpuTimers.begin("far water colour");
                    Uniform offset = shader.CHUNK_OFFSET;
                    // No ModelViewMat octave-scaling when using 32-bit float plain depth, farWater, or FarLod!
                    Uniform view = own || plainWaterDepth || farWater != null ? null : shader.MODEL_VIEW_MATRIX;
                    Matrix4f nearer = new Matrix4f();
                    double lift = WATER_LIFT / nearPlane(projection);
                    float lastX = Float.NaN, lastY = Float.NaN, lastZ = Float.NaN, lastScale = Float.NaN;
                    long place = NO_PLACE;
                    boolean waterPolygonOffset = plainWaterDepth || own;
                    if (waterPolygonOffset) {
                        // Compensate for 8-bit hardware subpixel vertex snapping across large merged water quads at extreme altitudes
                        // (Y = 200k-1,000k+): -0.01 pixel of depth slope is 1/100th of a pixel yet >2x worst-case subpixel snap.
                        GL11C.glEnable(GL11C.GL_POLYGON_OFFSET_FILL);
                        GL11C.glPolygonOffset(-0.01F, -2.0F);
                    }
                    waterBuffers.begin();
                    try {
                    for (int pass = 0; pass < 2; pass++) {
                        // Water walls go last: where the next level's water stands as high, its surface is
                        // already in the depth buffer and hides them, so they only show across a step.
                        IntArrayList water = pass == 0 ? waterSurfaces : waterEdges;
                        int count = FAST_WATER ? water.size() : shown;
                        if (FarWaterBuffers.BATCH && view == null) {
                            // Bucket by 16 km region while scanning back-to-front so distinct regions stay
                            // back-to-front by farthest column and column order within each region is preserved.
                            waterRegionBuckets.reset();
                            for (int i = count - 1; i >= 0; i--) {
                                int at = FAST_WATER ? water.getInt(i) : i;
                                Column column = shownColumn(at);
                                if (!FAST_WATER && (column.fade == FarGpu.FADE_IN || (pass == 0 ? column.water == null : !column.hasWaterWalls()))) continue;
                                waterRegionBuckets.add(waterRegionKey(column.x0, column.baseY(), column.z0), at);
                            }
                            for (int b = 0, buckets = waterRegionBuckets.regionCount(); b < buckets; b++) {
                                for (int slot = waterRegionBuckets.head(b); slot >= 0; slot = waterRegionBuckets.next(slot)) {
                                    int at = waterRegionBuckets.item(slot);
                                    Column column = shownColumn(at);
                                    if (offset != null) {
                                        place = waterPlace(column, position, place, (x, y, z) -> {
                                            offset.set(x, y, z);
                                            offset.upload();
                                        });
                                    }
                                    if (pass == 0) {
                                        waterBuffers.draw(column.water);
                                        continue;
                                    }
                                    for (int side = 0; side < 4; side++) {
                                        FarWaterBuffers.Mesh wall = column.waterWalls[side];
                                        if (FAST_WATER ? (waterSides(at) & 1 << side) == 0 : wall == null || waterDrawn(beside(column, side))) continue;
                                        waterBuffers.draw(wall);
                                    }
                                }
                            }
                            continue;
                        }
                        for (int i = count - 1; i >= 0; i--) {
                            int at = FAST_WATER ? water.getInt(i) : i;
                            Column column = shownColumn(at);
                            // Water stays with the finer level where two levels fade into each other.
                            if (!FAST_WATER && (column.fade == FarGpu.FADE_IN || (pass == 0 ? column.water == null : !column.hasWaterWalls()))) continue;
                            if (offset != null && FarWaterBuffers.BATCH) {
                                place = waterPlace(column, position, place, (x, y, z) -> {
                                    offset.set(x, y, z);
                                    offset.upload();
                                });
                            } else if (offset != null) {
                                float x = (float) (column.x0 - position.x), y = (float) (column.baseY() - position.y), z = (float) (column.z0 - position.z);
                                if (!FAST_WATER || x != lastX || y != lastY || z != lastZ) {
                                    offset.set(x, y, z);
                                    offset.upload();
                                    lastX = x; lastY = y; lastZ = z;
                                }
                            }
                            if (view != null) {
                                // In the shared depth buffer a step of depth spans hundreds of blocks kilometres
                                // off, and a lake's bed a few blocks under its water showed through it in dark
                                // stripes. Drawn shrunk toward the camera the water covers the same pixels, at a
                                // depth nearer by a couple of those steps.
                                // The box's center as AABB.getCenter() works it out, without making a Vec3 for each column.
                                double distance = Math.sqrt(shownDistance[at] + square(column.box.minY + 0.5 * (column.box.maxY - column.box.minY) - position.y));
                                // Batched, columns about as far away share a scale, so they can share a draw: the farthest
                                // of their sixteenth of an octave of distance, two depth steps nearer at most 4% more.
                                if (FarWaterBuffers.BATCH) distance = Math.pow(2.0, Math.ceil(Math.log(Math.max(distance, 1.0)) / LN2 * 16.0) / 16.0);
                                float scale = (float) Math.max(0.8, 1.0 - distance * lift);
                                if (!FAST_WATER || scale != lastScale) {
                                    waterBuffers.flush();
                                    view.set(nearer.set(modelView).scale(scale));
                                    view.upload();
                                    lastScale = scale;
                                }
                            }
                            if (pass == 0) {
                                waterBuffers.draw(column.water);
                                continue;
                            }
                            for (int side = 0; side < 4; side++) {
                                FarWaterBuffers.Mesh wall = column.waterWalls[side];
                                if (FAST_WATER ? (waterSides(at) & 1 << side) == 0 : wall == null || waterDrawn(beside(column, side))) continue;
                                waterBuffers.draw(wall);
                            }
                        }
                    }
                    waterBuffers.flush();
                    } finally {
                        if (waterPolygonOffset) {
                            GL11C.glPolygonOffset(0.0F, 0.0F);
                            GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
                        }
                    }
                    FarGpuTimers.end(colourTimer);
                    if (offset != null) offset.set(0.0F, 0.0F, 0.0F);
                    if (view != null) view.set(modelView);
                    if (own) FarLod.endWater(modelView, () -> {
                        waterBuffers.begin();
                        int rawCount = FAST_WATER ? waterVisible.size() : shown;
                        int n = 0;
                        for (int i = 0; i < rawCount; i++) {
                            int at = FAST_WATER ? waterVisible.getInt(i) : i;
                            Column column = shownColumn(at);
                            if (!FAST_WATER && (column.fade == FarGpu.FADE_IN || column.water == null && !column.hasWaterWalls())) continue;
                            int bufId = 0;
                            if (column.water != null) bufId = column.water.bufferId();
                            else {
                                for (int side = 0; side < 4; side++) {
                                    if (column.waterWalls[side] != null) { bufId = column.waterWalls[side].bufferId(); break; }
                                }
                            }
                            if (n == waterDepthOrder.length) waterDepthOrder = Arrays.copyOf(waterDepthOrder, n * 2);
                            waterDepthOrder[n++] = waterDepthSortKey(column, bufId, at);
                        }
                        if (n > 1) Arrays.sort(waterDepthOrder, 0, n);
                        long at0 = NO_PLACE;
                        for (int i = 0; i < n; i++) {
                            int at = (int) (waterDepthOrder[i] & 0x1FFFFFL);
                            Column column = shownColumn(at);
                            at0 = waterPlace(column, position, at0, FarLod::offset);
                            if (column.water != null) {
                                waterBuffers.draw(column.water);
                            }
                            for (int side = 0; side < 4; side++) {
                                FarWaterBuffers.Mesh wall = column.waterWalls[side];
                                if (FAST_WATER ? (waterSides(at) & 1 << side) == 0 : wall == null || waterDrawn(beside(column, side))) continue;
                                waterBuffers.draw(wall);
                            }
                        }
                        waterBuffers.flush();
                    });
                } finally {
                    if (waterMaskBound) FarWaterShader.mask(shader, null, position);
                }
                shader.clear();
                waterBuffers.end();
                type.clearRenderState();
            }
            if (drawPatchTranslucent) {
                long timer = FarGpuTimers.begin("zoom patch translucent");
                patchPose.last().pose().set(modelView);
                float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
                try { patch.drawTranslucent(patchPose, waterProjection, camera, partialTick, pack); }
                finally { FarGpuTimers.end(timer); }
            }
        } finally {
            if (plainWaterDepth) FarWaterShader.endPlainDepth();
        }
    }

    /**
     * Draws a column, or its four children where a finer level replaces it. A replaced column only
     * stands in while its children load if it has a mesh itself: it is asked for last, so after a
     * goto it usually has none, and waiting for every child down to the finest level left the
     * ground around the player empty until the whole tree under it had arrived.
     */
    /**
     * Whether a column giving way hands over at once to the finest columns ready under it; {@code
     * -Dearthplatform.far.fadeThrough=false} for the old way, for comparing. Before, each level faded in over its
     * parent and only then gave way to its own children, so after a travel, with every level under the coarsest
     * stand-in long since meshed, the view still stepped down one level every half second: three seconds on a Mac
     * from the stand-in letting go to the ground at its finest.
     */
    /**
     * Whether a column gives way to its children without a fade while the far view is still loading (see {@link
     * #loadingView}); {@code -Dearthplatform.far.instantLoad=false} fades always, for comparing.
     */
    private static final boolean INSTANT_LOAD = !"false".equals(System.getProperty("earthplatform.far.instantLoad"));

    /**
     * Whether the far view is still coming in: under three quarters of the far terrain in view is real and meshed,
     * as after a travel or on joining. Flying on over loaded terrain, with only the few new columns at the edge
     * missing, it is not, and levels fade into each other as before.
     */
    private boolean loadingView() { return settledInView * 4 < wantedInView * 3; }

    private static final boolean FADE_THROUGH = !"false".equals(System.getProperty("earthplatform.far.fadeThrough"));

    /**
     * Starts the fade of a column's children over it, at {@code now} on {@code fadeLevel}'s length. A child that
     * would give way to its own children as soon as its fade was done (see {@link #visit}) is passed through
     * instead: marked split, with no fade of its own, and its children fade in over the column in its place, and
     * so on down. A child not meshed draws nothing, so its children are looked at the same way.
     */
    private void handOver(@Nullable Column column, int level, int x, int z, int bx, int bz, int now, int fadeLevel) {
        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
            Column child = kid(column, level, x, z, dx, dz);
            int cx = 2 * x + dx, cz = 2 * z + dz;
            boolean meshed = child != null && child.meshed;
            if (FADE_THROUGH && level - 1 > Far.FINEST_LEVEL && (meshed ? !child.split && !child.merging : true)
                    && Far.refined(level - 1, cx, cz, bx, bz, finest) && childrenReady(level - 1, cx, cz, bx, bz)) {
                if (meshed) {
                    child.split = true;
                    stamp(child, 0, level - 1);
                }
                if (child != null) {
                    child.throughStamp = now;
                    child.throughLevel = fadeLevel;
                }
                handOver(child, level - 1, cx, cz, bx, bz, now, fadeLevel);
            } else if (meshed) stamp(child, now, fadeLevel);
        }
    }

    private void visit(@Nullable Column column, int level, int x, int z, int bx, int bz, boolean fading, long key) {
        if (column != null) {
            if (PARTIAL_WALKS) {
                column.walkKey = key;
                column.walkNode = cullTree.current();
                column.walkFading = fading;
                column.walkPick = pickSerial;
                column.walkGeneration = walkGeneration;
                // The fades it sees, here and on its children before they are visited, are noted at it.
                visiting = column;
                visitingKey = key;
            }
            if (FADE) running(column.stamp, column.fadeLevel);
        }
        boolean meshed = column != null && column.meshed;
        if (!meshed && level <= finest) walkFine = true;
        // Rising into the jet stream layer makes a coarser level the finest: until its columns
        // arrive, the finer ones already here keep standing in for them.
        boolean refined = Far.refined(level, x, z, bx, bz, finest) || zoomed(level, x, z, column) || !meshed && Far.refined(level, x, z, bx, bz, Far.FINEST_LEVEL);
        if (refined && (!meshed || childrenReady(level, x, z, bx, bz))) {
            // The outer ring of a level's middle: drawn under its children too, fading in as they fade out.
            // The shader puts the ring at the shared hole, so where the coarsest level keeps a narrower
            // middle (an extreme sharpness) the two levels meet at a plain seam instead.
            boolean band = bandFade && meshed && Far.refined(level, x, z, bx, bz, finest)
                    && Math.max(Math.abs(x - Far.column(bx, level)), Math.abs(z - Far.column(bz, level))) == Far.hole(level)
                    && Far.hole(level) == Far.hole();
            boolean arriving = false;
            if (FADE && meshed) {
                int now = pickNow;
                if (column.merging) {
                    // The camera has come back mid-merge: the children turn round and fade back in from where they got to.
                    int start = now - Math.max(0, fadeLength.ticks(level) - age(column, now)) & 0x7FFFFFF;
                    column.merging = false;
                    column.split = true;
                    stamp(column, start == 0 ? 1 : start, level);
                    for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
                        Column child = kid(column, level, x, z, dx, dz);
                        if (child != null && child.meshed) stamp(child, column.stamp, level);
                    }
                }
                if (!column.split) {
                    // Its children have just all arrived: they fade in over it rather than pop in, once
                    // its own fade in over its parent is done, so levels sharpen one after another.
                    if (age(column, now) < fadeLength.ticks(level + 1)) {
                        column.fade = fading ? FarGpu.FADE_OUT : FarGpu.NO_FADE;
                        addDrawn(column, key);
                        return;
                    }
                    column.split = true;
                    // While the view is still loading, at once: the fade is there so terrain does not pop as the
                    // camera moves, and after a travel it only kept ground that was ready off the screen.
                    int start = INSTANT_LOAD && loadingView() ? 0 : now;
                    stamp(column, start, level);
                    handOver(column, level, x, z, bx, bz, start, level);
                }
                arriving = age(column, now) < fadeLength.ticks(level);
            } else if (column != null) column.split = true;
            // A column handed straight through (see handOver) passes its parent's fade on to its children, and so
            // does one not meshed, which draws nothing of its own.
            boolean through = fading && (!meshed || column.throughStamp != 0 && (pickNow - column.throughStamp & 0x7FFFFFF) < fadeLength.ticks(column.throughLevel));
            if (band || arriving) {
                column.fade = FarGpu.FADE_IN;
                addDrawn(column, key);
            }
            int parent = cullTree.open();
            for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++)
                visit(kid(column, level, x, z, dx, dz), level - 1, 2 * x + dx, 2 * z + dz, bx, bz, band || arriving || FADE_THROUGH && through, childKey(key, level, dz * 2 + dx));
            cullTree.close(parent);
            return;
        }
        boolean wasSplit = column != null && column.split;
        if (column != null) column.split = false;
        if (meshed) {
            if (FADE && (wasSplit || column.merging) && merge(column, level, x, z, wasSplit, key)) return;
            column.fade = fading ? FarGpu.FADE_OUT : FarGpu.NO_FADE;
            addDrawn(column, key);
        }
    }

    /**
     * Fades a column back in over its children once the camera has moved off and it no longer
     * needs them, the way they faded in over it, instead of swapping them out at once: flying along,
     * a level's edge moves over the land behind as well as ahead. Returns false once the fade is done.
     */
    private boolean merge(Column column, int level, int x, int z, boolean starting, long key) {
        int now = pickNow;
        // With a child already gone, the column would fade in over a hole: it is drawn whole instead.
        boolean whole = true;
        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
            Column child = kid(column, level, x, z, dx, dz);
            if (child == null || !child.meshed) whole = false;
        }
        if (starting && whole) {
            // Mid-way through fading in over it, the children go no further and turn back from there.
            int left = column.merging ? 0 : Math.max(0, fadeLength.ticks(level) - age(column, now));
            int start = now - left & 0x7FFFFFF;
            column.merging = true;
            stamp(column, start == 0 ? 1 : start, true, level);
            for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
                Column child = kid(column, level, x, z, dx, dz);
                if (child != null && child.meshed) stamp(child, column.stamp, true, level);
            }
        }
        if (whole && column.merging && age(column, now) < fadeLength.ticks(level)) {
            column.fade = FarGpu.FADE_IN;
            addDrawn(column, key);
            for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
                Column child = kid(column, level, x, z, dx, dz);
                child.fade = FarGpu.FADE_OUT;
                addDrawn(child, childKey(key, level, dz * 2 + dx));
            }
            return true;
        }
        if (!column.merging) return false;
        // Done: no stale merge left on any of them for the next fade to start from.
        int stamp = column.stamp;
        column.merging = false;
        stamp(column, 0, false, level);
        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
            Column child = kid(column, level, x, z, dx, dz);
            if (child != null && child.stamp == stamp) stamp(child, 0, false, level);
        }
        return false;
    }

    /**
     * Whether far terrain drawn now still leaves a hole for a cube, so the cube renderer keeps
     * drawing a cube it has dropped there (see {@link CubeRenderer#drop}).
     */
    boolean holeFor(long cube) {
        int bx = CubeKey.x(cube) << 4, bz = CubeKey.z(cube) << 4;
        for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
            int v = Far.voxel(level);
            for (int x = Far.column(bx - v, level); x <= Far.column(bx + 15 + v, level); x++) {
                for (int z = Far.column(bz - v, level); z <= Far.column(bz + 15 + v, level); z++) {
                    Column column = held(level, x, z);
                    if (column != null && column.drawnPick == pickSerial && column.meshedCubes != null && column.meshedCubes.contains(cube)) return true;
                }
            }
        }
        return false;
    }

    /** Hundredths of a second since a column last began to fade, on the clock {@link FarGpu#now} keeps. */
    private static int age(Column column, int now) {
        return column.stamp == 0 ? Integer.MAX_VALUE : now - column.stamp & 0x7FFFFFF;
    }

    /**
     * Notes a fade the walk sees, begun at a stamp (0 for none) and running on a level's fade length
     * (see {@link Column#fadeLevel}): while it runs, the walk needs doing again when it ends (see
     * {@link #walkDue}), as then what the walk draws changes.
     */
    private void running(int stamp, int level) {
        if (stamp == 0) return;
        int left = fadeLength.ticks(level) - (pickNow - stamp & 0x7FFFFFF);
        if (left <= 0) return;
        if (CACHE_PICK) pickAnimating = true;
        if (left < walkLeft) walkLeft = left;
        if (PARTIAL_WALKS) {
            // Only what is under the column being visited changes when it ends (see patch).
            if (fadeCount == fadeStamps.length) {
                int size = fadeCount * 2;
                fadeStamps = java.util.Arrays.copyOf(fadeStamps, size);
                fadeLevels = java.util.Arrays.copyOf(fadeLevels, size);
                fadeKeys = java.util.Arrays.copyOf(fadeKeys, size);
                fadeColumns = java.util.Arrays.copyOf(fadeColumns, size);
            }
            fadeStamps[fadeCount] = stamp;
            fadeLevels[fadeCount] = level;
            fadeKeys[fadeCount] = visitingKey;
            fadeColumns[fadeCount++] = visiting.key;
        }
    }

    /** Starts a column's fade now on a level's fade length, in the slots its faces are drawn with. */
    private void stamp(Column column, int now, int level) { stamp(column, now, false, level); }

    /**
     * Starts a column's fade, or a merge's (see {@link #merge}), at a time, or with 0 clears it. The
     * fade runs on {@code level}'s length: the coarser of the two levels taking over from each other.
     */
    private void stamp(Column column, int now, boolean merging, int level) {
        pickVersion++;
        if (now != 0) {
            pickAnimating = true;
            running(now, level);
        }
        column.stamp = now;
        column.fadeLevel = level;
        if (gpu == null) return;
        gpu.stamp(column.slot, now, merging);
        gpu.stamp(column.oldSlot, now, merging);
    }

    /** True when a column's water is drawn this frame: drawn, and not fading in over finer water. */
    /** Whether the last pick drew a column, which may be missing. */
    private boolean drawn(@Nullable Column column) { return column != null && column.drawnPick == pickSerial; }

    /** Whether the last pick drew a column's water: drawn, and not fading in over the finer level. */
    private boolean waterDrawn(@Nullable Column column) { return drawn(column) && column.fade != FarGpu.FADE_IN; }

    /**
     * Whether a level's column x, z can be drawn: meshed itself, or refined with all its children
     * ready. Answered from the places' tags (see {@link FarPlaces#meshed}), not the columns.
     */
    private boolean ready(int level, int x, int z, int bx, int bz) {
        if (places.meshed(level, x, z)) return true;
        return (Far.refined(level, x, z, bx, bz, finest) || zoomed(level, x, z, held(level, x, z))) && childrenReady(level, x, z, bx, bz);
    }

    /**
     * Whether the kept walk's zoomed view (see {@link FarZoom}) draws a level's column x, z with its next finer level:
     * one the plan asked for the children of. Asking the view itself split every column within its reach that was not
     * held yet, all the way down, so a sharper zoom would have walked hundreds of thousands of places nothing was held at.
     */
    private boolean zoomed(int level, int x, int z, @Nullable Column column) {
        return walkSplit.contains(Far.key(level, x, z));
    }

    private boolean childrenReady(int level, int x, int z, int bx, int bz) {
        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
            if (!ready(level - 1, 2 * x + dx, 2 * z + dz, bx, bz)) return false;
        }
        return true;
    }

    /** A column's kid from its links when the column is held, or else from the map: kids can be held under a missing column. */
    @Nullable private Column kid(@Nullable Column column, int level, int x, int z, int dx, int dz) {
        return LINK_COLUMNS && column != null ? column.kids[dz * 2 + dx] : held(level - 1, 2 * x + dx, 2 * z + dz);
    }

    /** The held column beside one (north, south, west, east), or null. */
    @Nullable private Column beside(Column column, int side) {
        return LINK_COLUMNS ? column.sides[side] : columns.get(column.neighbour(side));
    }

    /** Links a column just put in the map with its parent, kids and sides (see {@link Column#kids}). */
    private void link(Column column) {
        int level = column.level, x = Far.x(column.key), z = Far.z(column.key);
        if (level > Far.FINEST_LEVEL)
            for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) column.kids[dz * 2 + dx] = held(level - 1, 2 * x + dx, 2 * z + dz);
        if (level < Far.MAX_LEVEL) {
            Column parent = held(level + 1, x >> 1, z >> 1);
            if (parent != null) parent.kids[(z & 1) * 2 + (x & 1)] = column;
        }
        for (int side = 0; side < 4; side++) {
            Column beside = held(column.neighbour(side));
            column.sides[side] = beside;
            if (beside != null) beside.sides[side ^ 1] = column;
        }
    }

    /** Unlinks a column just taken out of the map. */
    private void unlink(Column column) {
        int level = column.level, x = Far.x(column.key), z = Far.z(column.key);
        if (level < Far.MAX_LEVEL) {
            Column parent = held(level + 1, x >> 1, z >> 1);
            int at = (z & 1) * 2 + (x & 1);
            if (parent != null && parent.kids[at] == column) parent.kids[at] = null;
        }
        for (int side = 0; side < 4; side++) {
            Column beside = column.sides[side];
            if (beside != null && beside.sides[side ^ 1] == column) beside.sides[side ^ 1] = null;
        }
    }

    /** Releases the bytes once; replacement columns transfer ownership without changing the total. */
    private void free(Column column) {
        grew(column.key, -column.bytes, 0);
        vertexBytes -= column.bytes;
        column.bytes = 0;
        column.close(gpu, waterBuffers);
    }

    void close() {
        FarZoom.finest = Far.MIN_LEVEL;
        hasMotionSample = false;
        hasZoomPlanPose = false;
        if (plainDepth != null) plainDepth.close();
        if (patch != null) patch.close();
        FarWaterShader.closeResources();
        textureArray.close();
        FarGovernor.left();
        FarGpuTimers.close();
        closed = dropped = true;
        focus = FarFocus.EMPTY;
        decodes.clear();
        localReal.clear();
        localPreviews.clear();
        eviction.clear();
        if (pendingUpload != null) {
            pendingUpload.discard();
            pendingUpload.result.free();
            pendingUpload = null;
        }
        built.close();
        smoothing.clear();
        waking.clear();
        kept.clear();
        for (Column column : columns.values()) free(column);
        columns.clear();
        ownBytes = wantedBytes = wantedHeld = 0;
        waterBuffers.close();
        places.clear();
        java.util.Arrays.fill(topColumns, null);
        topCount = 0;
        topsVersion++;
        staleMasks.clear();
        masked.clear();
        unmasked.clear();
        handedOut = null;
        nearDraws.close();
        farDraws.close();
        pick.invalidate();
        drawn.clear();
        walkCount = 0;
        fadeCount = 0;
        meshRoots.clear();
        patchedAt.clear();
        unnoted.clear();
        visiting = null;
        shown = 0;
        all.clear();
        waterVisible.clear();
        waterSurfaces.clear();
        waterEdges.clear();
        dueColumns.clear();
        flightWaiting = 0;
        if (gpu != null) { gpu.close(); gpu = null; }
    }
}
