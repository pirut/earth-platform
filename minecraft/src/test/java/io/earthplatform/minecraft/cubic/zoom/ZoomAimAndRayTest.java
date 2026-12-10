package io.earthplatform.minecraft.cubic.zoom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.gen.HighlandsGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import java.util.Arrays;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link ZoomAimValidator}, {@link ZoomRay}, curvature clamping, {@link ZoomReducedHalo}, and generator opt-in. */
class ZoomAimAndRayTest {
    private static Registry<Biome> biomes;

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> r = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
        net.minecraft.data.registries.VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> r.register(h.key(), h.value(), net.minecraft.core.RegistrationInfo.BUILT_IN));
        biomes = r.freeze();
    }

    private static ZoomAimValidator.ServerPose pose(double speed, double height, double bpm) {
        return new ZoomAimValidator.ServerPose(true, true, 0, 100, 0, 0, -0.1, 1.0, speed, height, bpm);
    }

    @Test void validatorRejectsInvalidSpoofedAndDivergentAims() {
        var validAim = new CubePayloads.ZoomAim(true, 1, 100, 1, 0, -0.1, 1.0, 10.0F, 48, 0.0F, 64.0, 1);
        assertTrue(ZoomAimValidator.validate(validAim, pose(0, 50, 0), 48).ok());

        // Dead / wrong dimension
        assertEquals(ZoomAimValidator.RejectReason.NOT_ALIVE,
                ZoomAimValidator.validate(validAim, new ZoomAimValidator.ServerPose(false, true, 0, 100, 0, 0, 0, 1, 0, 50, 0), 48).rejected());
        assertEquals(ZoomAimValidator.RejectReason.DIMENSION_MISMATCH,
                ZoomAimValidator.validate(validAim, new ZoomAimValidator.ServerPose(true, false, 0, 100, 0, 0, 0, 1, 0, 50, 0), 48).rejected());

        // NaN / Infinity
        var nanEye = new CubePayloads.ZoomAim(true, Double.NaN, 100, 0, 0, 0, 1, 10.0F, 48, 0.0F, 64.0, 2);
        assertEquals(ZoomAimValidator.RejectReason.NON_FINITE, ZoomAimValidator.validate(nanEye, pose(0, 50, 0), 48).rejected());
        var infCurve = new CubePayloads.ZoomAim(true, 0, 100, 0, 0, 0, 1, 10.0F, 48, Float.POSITIVE_INFINITY, 64.0, 3);
        assertEquals(ZoomAimValidator.RejectReason.NON_FINITE, ZoomAimValidator.validate(infCurve, pose(0, 50, 0), 48).rejected());

        // Bad look vector length
        var zeroLook = new CubePayloads.ZoomAim(true, 0, 100, 0, 0, 0, 0, 10.0F, 48, 0.0F, 64.0, 4);
        assertEquals(ZoomAimValidator.RejectReason.BAD_LOOK_LENGTH, ZoomAimValidator.validate(zeroLook, pose(0, 50, 0), 48).rejected());

        // Spoofed eye position far from player (stationary tolerance is 12 blocks)
        var spoofedEye = new CubePayloads.ZoomAim(true, 500, 100, 0, 0, -0.1, 1.0, 10.0F, 48, 0.0F, 64.0, 5);
        assertEquals(ZoomAimValidator.RejectReason.SPOOFED_EYE, ZoomAimValidator.validate(spoofedEye, pose(0, 50, 0), 48).rejected());

        // Moving fast scales latency tolerance up to 36 blocks
        var fastEye = new CubePayloads.ZoomAim(true, 20, 100, 0, 0, -0.1, 1.0, 10.0F, 48, 0.0F, 64.0, 6);
        assertEquals(ZoomAimValidator.RejectReason.SPOOFED_EYE, ZoomAimValidator.validate(fastEye, pose(0, 50, 0), 48).rejected());
        assertTrue(ZoomAimValidator.validate(fastEye, pose(2.5, 50, 0), 48).ok());

        // Wild look divergence (looking backwards)
        var backLook = new CubePayloads.ZoomAim(true, 0, 100, 0, 0, 0, -1, 10.0F, 48, 0.0F, 64.0, 7);
        assertEquals(ZoomAimValidator.RejectReason.LOOK_DIVERGENCE, ZoomAimValidator.validate(backLook, pose(0, 50, 0), 48).rejected());
    }

    @Test void validatorClampsRadiusCurvatureAndServerAuthoritativeNearReachFloor() {
        var extreme = new CubePayloads.ZoomAim(true, 0, 100, 0, 0, -0.1, 1.0, 20.0F, 999, 1.0F, 99999.0, 1);

        // Flat world (blocksPerMetre == 0): curvature always clamped to 0.
        var flat = ZoomAimValidator.validate(extreme, pose(0, 1000, 0), 32);
        assertTrue(flat.ok());
        assertEquals(32, flat.aim().radius());
        assertEquals(0.0F, flat.aim().curvature());
        assertEquals(ZoomAimValidator.MAX_NEAR_REACH, flat.aim().nearReach());

        // Server-authoritative nearReach floor: spoofed client nearReach=0 is raised to server view-distance floor!
        var spoofedNear = new CubePayloads.ZoomAim(true, 0, 100, 0, 0, -0.1, 1.0, 10.0F, 48, 0.0F, 0.0, 2);
        var serverPoseWithFloor = new ZoomAimValidator.ServerPose(true, true, 0, 100, 0, 0, -0.1, 1.0, 0, 50, 0, 192.0);
        var clampedNear = ZoomAimValidator.validate(spoofedNear, serverPoseWithFloor, 48);
        assertTrue(clampedNear.ok());
        assertEquals(192.0, clampedNear.aim().nearReach(), "server floor overrides client nearReach=0");

        // Earth world high altitude: curvature clamped to legitimate Earth curve ceiling (both Web Mercator & Dymaxion).
        double bpm = ZoomRay.blocksPerMetre(1.0, 0.0);
        assertEquals(bpm, ZoomRay.blocksPerMetre(new MercatorGrid(1.0), 0.0, 0.0), 1e-9);
        assertTrue(ZoomRay.blocksPerMetre(new BteDymaxionProjection(1.0), 0.0, 0.0) > 0.0);
        var high = ZoomAimValidator.validate(extreme, pose(0, 2000, bpm), 64);
        assertTrue(high.ok());
        assertTrue(high.aim().curvature() > 0 && high.aim().curvature() < 1.0F);
        assertEquals(ZoomRay.clampCurvature(1.0F, 2016.0, bpm), high.aim().curvature());

        // Below MIN_FOV_FACTOR turns into inactive clear
        var unzoomed = new CubePayloads.ZoomAim(true, 0, 100, 0, 0, -0.1, 1.0, 1.01F, 48, 0.0F, 64.0, 3);
        var res = ZoomAimValidator.validate(unzoomed, pose(0, 50, 0), 48);
        assertTrue(res.ok());
        assertFalse(res.aim().active());
    }

    @Test void zoomRayHitsFlatAndCurvedTerrainAndExitsEarlyOnSky() {
        ZoomRay.SurfaceLookup flat64 = (x, z) -> 64;

        // Looking down at ~5.7 degrees from y=164 -> hits y=64 around distance 1000.
        double len = Math.hypot(1.0, -0.1);
        ZoomRay.Hit flatHit = ZoomRay.march(flat64, 0, 164, 0, 1.0 / len, -0.1 / len, 0, 0.0F, 4000, 320);
        assertNotNull(flatHit);
        assertEquals(1000.0, flatHit.x(), 12.0);
        assertEquals(64.0, flatHit.y(), 2.0);

        float curve = ZoomRay.fullCurvature(1.0);
        ZoomRay.Hit curvedHit = ZoomRay.march(flat64, 0, 164, 0, 1.0 / len, -0.1 / len, 0, curve, 4000, 320);
        assertNotNull(curvedHit);
        assertTrue(curvedHit.x() >= flatHit.x(), "Earth curve drop pushes ray-terrain intersection farther out");

        // Looking up at sky exits early with null.
        assertNull(ZoomRay.march(flat64, 0, 400, 0, 0, 0.5, 0.866, 0.0F, 4000, 320));
    }

    @Test void zoomRayReachesFull400KmRefinesNarrowRidgesAndRespectsCanopy() {
        assertTrue(ZoomRay.MAX_REACH >= 400_000.0);
        ZoomRay.SurfaceLookup flat64 = (x, z) -> 64;

        // 100 km reach: eye Y=1064 looking down at slope -0.01 hits X=100,000.
        double longLen = Math.hypot(1.0, -0.01);
        ZoomRay.Hit longHit = ZoomRay.march(flat64, 0, 1064, 0, 1.0 / longLen, -0.01 / longLen, 0,
                0.0F, ZoomRay.MAX_REACH, 320);
        assertNotNull(longHit, "ray hits flat terrain at 100 km");
        assertEquals(100_000.0, longHit.x(), 2.0, "binary refinement hits within 2 blocks at 100 km");
        assertEquals(64.0, longHit.y(), 1.0);

        // Narrow sloped mountain ridge peaking at Y=300 at X=25,000 (width ~160 blocks at base) is caught, not stepped over.
        ZoomRay.SurfaceLookup ridge = (x, z) -> {
            int d = Math.abs(x - 25_000);
            return d < 80 ? 64 + (80 - d) * 3 : 64;
        };
        ZoomRay.Hit ridgeHit = ZoomRay.march(ridge, 0, 260, 0, 1.0, 0.0, 0.0, 0.0F, 50_000, 320);
        assertNotNull(ridgeHit, "horizontal ray at Y=260 catches narrow ridge at 25 km");
        assertTrue(ridgeHit.x() >= 24_920.0 && ridgeHit.x() <= 25_020.0, "hit lands on front face of ridge: " + ridgeHit.x());

        // Canopy margin: forest canopy (+10 blocks) catches a ray passing at Y=72 above Y=64 ground.
        ZoomRay.SurfaceLookup forest = new ZoomRay.SurfaceLookup() {
            @Override public int topAt(int x, int z) { return 64; }
            @Override public int canopyAt(int x, int z, int baseTop) { return x >= 2000 ? baseTop + 10 : baseTop; }
        };
        ZoomRay.Hit canopyHit = ZoomRay.march(forest, 0, 72, 0, 1.0, 0.0, 0.0, 0.0F, 10_000, 320);
        assertNotNull(canopyHit, "ray grazing forest canopy hits the tree tops");
        assertEquals(2000.0, canopyHit.x(), 2.0);
        assertEquals(72.0, canopyHit.y(), 1.0);

        // Curved Earth hit reports true uncurved world Y (around 64), not curved screen-space Y.
        float curve = ZoomRay.fullCurvature(1.0);
        double len = Math.hypot(1.0, -0.02);
        ZoomRay.Hit curved = ZoomRay.march(flat64, 0, 464, 0, 1.0 / len, -0.02 / len, 0, curve, 50_000, 320);
        assertNotNull(curved);
        assertEquals(64.0, curved.y(), 2.0, "curved hit reports true world Y");
    }

    @Test void reducedHaloLosslesslyPreservesOpacityAndEmissionSimultaneously() {
        PalettedContainer<BlockState> empty = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        assertEquals(0, ZoomReducedHalo.encode(empty).length, "all-air encodes to 0 bytes");
        assertTrue(ZoomReducedHalo.isValid(ZoomReducedHalo.EMPTY));

        PalettedContainer<BlockState> uniformOre = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.DIAMOND_ORE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        byte[] encUniform = ZoomReducedHalo.encode(uniformOre);
        assertEquals(1, encUniform.length, "uniform opaque encodes to 1 byte");
        assertTrue(ZoomReducedHalo.isValid(encUniform));
        byte[] decUniform = ZoomReducedHalo.decode(encUniform);
        assertEquals(15, ZoomReducedHalo.opacity(decUniform[0]));
        assertEquals(0, ZoomReducedHalo.emission(decUniform[0]));

        // Mixed section with opaque non-emitter, transparent emitter, and opaque emitter (simultaneous opacity=15 & emission=15!).
        PalettedContainer<BlockState> mixed = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        mixed.set(1, 2, 3, Blocks.ANCIENT_DEBRIS.defaultBlockState());
        mixed.set(4, 5, 6, Blocks.TORCH.defaultBlockState());
        mixed.set(7, 8, 9, Blocks.GLOWSTONE.defaultBlockState());
        mixed.set(10, 11, 12, Blocks.MAGMA_BLOCK.defaultBlockState()); // opaque (15) AND emitting (3)
        byte[] encMixed = ZoomReducedHalo.encode(mixed);
        assertTrue(ZoomReducedHalo.isValid(encMixed));
        byte[] decMixed = ZoomReducedHalo.decode(encMixed);

        int idxDebris = (2 << 8) | (3 << 4) | 1;
        assertEquals(15, ZoomReducedHalo.opacity(decMixed[idxDebris]));
        assertEquals(0, ZoomReducedHalo.emission(decMixed[idxDebris]));

        int idxTorch = (5 << 8) | (6 << 4) | 4;
        assertEquals(0, ZoomReducedHalo.opacity(decMixed[idxTorch]));
        assertEquals(14, ZoomReducedHalo.emission(decMixed[idxTorch]));

        int idxGlowstone = (8 << 8) | (9 << 4) | 7;
        assertEquals(15, ZoomReducedHalo.opacity(decMixed[idxGlowstone]), "glowstone opacity 15 preserved alongside emission");
        assertEquals(15, ZoomReducedHalo.emission(decMixed[idxGlowstone]), "glowstone emission 15 preserved alongside opacity");

        int idxMagma = (11 << 8) | (12 << 4) | 10;
        assertEquals(15, ZoomReducedHalo.opacity(decMixed[idxMagma]), "magma opacity 15 preserved");
        assertEquals(3, ZoomReducedHalo.emission(decMixed[idxMagma]), "magma emission 3 preserved");

        // Arbitrary packed (op=15, em=10) round-trips losslessly.
        byte[] custom = new byte[ZoomReducedHalo.VOLUME];
        Arrays.fill(custom, ZoomReducedHalo.pack(0, 0));
        custom[123] = ZoomReducedHalo.pack(15, 10);
        byte[] decCustom = ZoomReducedHalo.decode(ZoomReducedHalo.encodeRaw(custom));
        assertEquals(15, ZoomReducedHalo.opacity(decCustom[123]));
        assertEquals(10, ZoomReducedHalo.emission(decCustom[123]));

        // Malformed RLE rejected by isValid
        assertFalse(ZoomReducedHalo.isValid(new byte[] {0, 1, 2})); // odd length
        assertFalse(ZoomReducedHalo.isValid(new byte[] {10, 0})); // sums to 11 != 4096
    }

    @Test void onlyConcreteAuditedGeneratorsOptIntoOffThreadZoomSnapshots() {
        HighlandsGenerator highlands = new HighlandsGenerator(42L, biomes);
        assertTrue(highlands.zoomSnapshotsOffThread(), "HighlandsGenerator explicitly opts in");

        // EarthGenerator also explicitly opts into off-thread zoom snapshots.

        // A custom SurfaceGenerator subclass does NOT silently inherit off-thread opt-in!
        SurfaceGenerator custom = new SurfaceGenerator(42L, biomes, RandomSource.create(42L)) {
            @Override public String id() { return "custom_test"; }
            @Override public int seaLevel() { return 62; }
            @Override protected void ground(int x, int z, int[] out) { out[0] = 64; out[1] = 62; }
            @Override protected Surface surface(int x, int z, int ground, int water, int slope) {
                return new Surface(biomes.getHolderOrThrow(Biomes.PLAINS), Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 3, 0, 0, 0, 0, false);
            }
            @Override protected int shoreLevel() { return 62; }
            @Override protected boolean emeralds(int maxGround) { return false; }
        };
        assertFalse(custom.zoomSnapshotsOffThread(), "abstract SurfaceGenerator must not opt unknown subclasses into off-thread zoom");
    }
}
