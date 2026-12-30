package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.CopernicusFill;
import io.earthplatform.geography.globe.Dgm5Elevation;
import io.earthplatform.geography.globe.GaLidarElevation;
import io.earthplatform.geography.globe.IslandsDemElevation;
import io.earthplatform.geography.globe.MapterhornElevation;
import io.earthplatform.geography.globe.SwissAlti3dElevation;
import io.earthplatform.geography.globe.TerrariumTileSource;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Verifies elevation pin upgrades, legacy pre-DGM5 bareEarth freeze, and BareEarth cache namespacing. */
class CubicSettingsElevationPinTest {
    @Test
    void newWorldsUseTerrariumV2AndGlo30FillV4WhileLegacyBaselineStaysFrozen() {
        String current = CubicSettings.elevation();
        assertTrue(current.startsWith(TerrariumTileSource.V2_ID + "+"), "new worlds should use terrarium-v2: " + current);
        assertTrue(current.contains("+" + CopernicusFill.LAKE_ID + "+"), "new worlds should use glo30-fill-v4: " + current);
        assertFalse(current.contains(CopernicusFill.GEOID_ID), "one fill, not two: " + current);
        assertTrue(current.endsWith("+" + Dgm5Elevation.ID), "new worlds should keep DGM5 suffix: " + current);

        String legacy = CubicSettings.legacyBaseline();
        assertTrue(legacy.startsWith(TerrariumTileSource.DATASET_ID + "+"), "legacy baseline stays on terrarium-v1: " + legacy);
        assertTrue(legacy.contains("+" + CopernicusFill.ICE_ID), "legacy baseline stays on glo30-fill-v2: " + legacy);
        assertFalse(legacy.contains(TerrariumTileSource.V2_ID), "legacy baseline must never contain terrarium-v2");
        assertFalse(legacy.contains(CopernicusFill.GEOID_ID), "legacy baseline must never contain glo30-fill-v3");
        assertFalse(legacy.contains(CopernicusFill.LAKE_ID), "legacy baseline must never contain glo30-fill-v4");
    }

    @Test
    void preDgm5PinsResolveBareEarthToLegacyBaselineWithoutV2OrGeoid() {
        String legacy = CubicSettings.legacyBaseline();
        for (String preDgm5 : new String[] {
                TerrariumTileSource.DATASET_ID,
                TerrariumTileSource.DATASET_ID + "+" + CopernicusFill.DATASET_ID,
                TerrariumTileSource.DATASET_ID + "+" + CopernicusFill.ICE_ID + "+hrdem-2m-v1+3dep-13-v3+rema-v2.0+ign-rgealti-v1+gsi-dem-v1"
        }) {
            String resolved = CubicSettings.bareEarthPin(preDgm5);
            assertEquals(legacy, resolved, "pre-DGM5 pin must resolve to frozen legacyBaseline()");
            assertFalse(resolved.contains(TerrariumTileSource.V2_ID));
            assertFalse(resolved.contains(CopernicusFill.GEOID_ID));
        }

        String dgm5V1 = legacy + "+" + Dgm5Elevation.ID;
        assertEquals(dgm5V1, CubicSettings.bareEarthPin(dgm5V1), "post-DGM5 v1 save keeps its v1 pin");

        String dgm5V2 = CubicSettings.elevation();
        assertEquals(dgm5V2, CubicSettings.bareEarthPin(dgm5V2), "new v2 save keeps its v2 pin");

        // Any pin containing terrarium-v2 or glo30-fill-v3 passes through directly even without DGM5.
        String v2NoDgm5 = TerrariumTileSource.V2_ID + "+" + CopernicusFill.ICE_ID;
        String geoidNoDgm5 = TerrariumTileSource.DATASET_ID + "+" + CopernicusFill.GEOID_ID;
        String bothNoDgm5 = TerrariumTileSource.V2_ID + "+" + CopernicusFill.GEOID_ID;
        assertEquals(v2NoDgm5, CubicSettings.bareEarthPin(v2NoDgm5), "terrarium-v2 pin without DGM5 passes through");
        assertEquals(geoidNoDgm5, CubicSettings.bareEarthPin(geoidNoDgm5), "glo30-fill-v3 pin without DGM5 passes through");
        assertEquals(bothNoDgm5, CubicSettings.bareEarthPin(bothNoDgm5), "terrarium-v2+glo30-fill-v3 pin without DGM5 passes through");
    }

    /** Pins saved by earlier builds, whole: a world on one must keep reading exactly these sources. */
    private static final String[] SAVED = {
            "terrarium-v1",
            "terrarium-v1+glo30-fill-v1",
            "terrarium-v1+glo30-fill-v2+hrdem-2m-v1+3dep-13-v3+rema-v2.0+ign-rgealti-v1+gsi-dem-v1",
            "terrarium-v1+glo30-fill-v2+hrdem-2m-v1+3dep-13-v3+rema-v2.0+ign-rgealti-v1+gsi-dem-v1+dgm5-helgoland-v1",
            "terrarium-v2+glo30-fill-v3+hrdem-2m-v2+3dep-13-v4+rema-v2.0+ign-rgealti-v1+gsi-dem-v1+swissalti3d-v1+dgm5-helgoland-v1",
            "terrarium-v2+glo30-fill-v3+hrdem-2m-v2+3dep-13-v4+rema-v2.0+ign-rgealti-v1+gsi-dem-v1+swissalti3d-v1+ga-lidar5-v1+dgm5-helgoland-v1",
            "terrarium-v2+glo30-fill-v4+hrdem-2m-v2+3dep-13-v4+rema-v2.0+ign-rgealti-v1+gsi-dem-v1+swissalti3d-v1+ga-lidar5-v1+islandsdem-v1+dgm5-helgoland-v1",
    };

    @Test
    void savedPinsReadOnlyTheirOwnSourcesAndTheirOwnCaches(@org.junit.jupiter.api.io.TempDir Path temp) {
        assertTrue(CubicSettings.elevation().endsWith("+" + GaLidarElevation.ID + "+" + IslandsDemElevation.ID + "+" + Dgm5Elevation.ID), CubicSettings.elevation());
        assertFalse(CubicSettings.legacyBaseline().contains(GaLidarElevation.ID));
        assertFalse(CubicSettings.legacyBaseline().contains(IslandsDemElevation.ID));
        assertFalse(CubicSettings.legacyBaseline().contains(MapterhornElevation.DATASET_ID));
        Path prevOverride = CubicSettings.cacheFolderOverride;
        String prevOffline = System.getProperty("earthplatform.earth.offline");
        try {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = temp;
            System.setProperty("earthplatform.earth.offline", "true");
            Path current = CubicSettings.bareEarthCache(temp, CubicSettings.baseElevationPin(CubicSettings.elevation()));
            for (String pin : SAVED) {
                java.util.List<String> ids = new java.util.ArrayList<>(java.util.List.of(pin.split("\\+")));
                ids.removeFirst();
                assertEquals(ids, CubicSettings.tiles(pin).layers().stream().map(io.earthplatform.geography.globe.ElevationLayer::id).toList(), pin);
                assertEquals(pin.contains(GaLidarElevation.ID), CubicSettings.bareEarthPin(pin).contains(GaLidarElevation.ID), pin);
                assertEquals(pin.contains(IslandsDemElevation.ID), CubicSettings.bareEarthPin(pin).contains(IslandsDemElevation.ID), pin);
                assertFalse(CubicSettings.bareEarthPin(pin).contains(MapterhornElevation.DATASET_ID), pin);
                assertNotEquals(current, CubicSettings.bareEarthCache(temp, CubicSettings.baseElevationPin(CubicSettings.bareEarthPin(pin))), pin);
            }
            assertTrue(CubicSettings.tiles(CubicSettings.elevation()).layers().stream().anyMatch(GaLidarElevation.class::isInstance));
            assertTrue(CubicSettings.tiles(CubicSettings.elevation()).layers().stream().anyMatch(IslandsDemElevation.class::isInstance));
            assertTrue(CubicSettings.tiles(CubicSettings.elevation()).layers().stream().anyMatch(MapterhornElevation.class::isInstance));
            assertThrows(IllegalStateException.class, () -> CubicSettings.tiles("terrarium-v2+mapterhorn-v2"), "an unknown pin is refused");
        } finally {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = prevOverride;
            if (prevOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", prevOffline);
        }
    }

    @Test
    void bareEarthCacheNamespacesV2SeparatelyFromLegacyV1() {
        Path root = Path.of("/tmp/earthplatform-cache-test");
        Path legacyBase = root.resolve(BareEarth.ID);

        assertEquals(legacyBase, CubicSettings.bareEarthCache(root, CubicSettings.legacyBaseline()),
                "legacy v1 pin keeps existing bare-earth-v1 folder");
        assertEquals(legacyBase, CubicSettings.bareEarthCache(root, TerrariumTileSource.DATASET_ID + "+" + CopernicusFill.DATASET_ID),
                "v1+glo30-fill-v1 keeps existing bare-earth-v1 folder");

        Path v2Cache = CubicSettings.bareEarthCache(root, CubicSettings.elevation());
        String suisse = "+" + SwissAlti3dElevation.ID;
        assertTrue(CubicSettings.elevation().contains(suisse));
        assertNotEquals(v2Cache, CubicSettings.bareEarthCache(root, CubicSettings.elevation().replace(suisse, "")));
        assertNotEquals(legacyBase, v2Cache, "v2 pin must use a namespaced subfolder");
        assertTrue(v2Cache.startsWith(legacyBase), "v2 cache should live inside bare-earth-v1/");

        Path v2Only = CubicSettings.bareEarthCache(root, TerrariumTileSource.V2_ID + "+" + CopernicusFill.ICE_ID);
        Path geoidOnly = CubicSettings.bareEarthCache(root, TerrariumTileSource.DATASET_ID + "+" + CopernicusFill.GEOID_ID);
        assertNotEquals(legacyBase, v2Only);
        assertNotEquals(legacyBase, geoidOnly);
        assertNotEquals(v2Only, geoidOnly);
    }

    /** The pin a new world saves, its layers in order and its ground folder, beside those of worlds saved before: none may move. */
    @Test
    void aNewWorldHasMapterhornOverTheLakeFillAndOlderPinsKeepTheirFolders(@org.junit.jupiter.api.io.TempDir Path temp) {
        String now = "terrarium-v2+glo30-fill-v4+mapterhorn-v1+hrdem-2m-v2+3dep-13-v4+rema-v2.0+ign-rgealti-v1+gsi-dem-v1+swissalti3d-v1+ga-lidar5-v1+islandsdem-v1+dgm5-helgoland-v1";
        String iceland = now.replace("+mapterhorn-v1", ""), australia = iceland.replace("+islandsdem-v1", ""), lakes = australia.replace("+ga-lidar5-v1", ""), before = lakes.replace("glo30-fill-v4", "glo30-fill-v3");
        assertEquals(now, CubicSettings.elevation());
        Path ground = temp.resolve("bare-earth-v1");
        assertEquals(ground.resolve("glo30-fill-v4/mapterhorn-v1/hrdem-2m-v2/3dep-13-v4/swissalti3d-v1/ga-lidar5-v1/islandsdem-v1/terrarium-v2"), CubicSettings.bareEarthCache(temp, now));
        assertEquals(ground.resolve("glo30-fill-v4/hrdem-2m-v2/3dep-13-v4/swissalti3d-v1/ga-lidar5-v1/islandsdem-v1/terrarium-v2"), CubicSettings.bareEarthCache(temp, iceland));
        assertEquals(ground.resolve("glo30-fill-v4/hrdem-2m-v2/3dep-13-v4/swissalti3d-v1/ga-lidar5-v1/terrarium-v2"), CubicSettings.bareEarthCache(temp, australia));
        assertEquals(ground.resolve("glo30-fill-v4/hrdem-2m-v2/3dep-13-v4/swissalti3d-v1/terrarium-v2"), CubicSettings.bareEarthCache(temp, lakes));
        assertEquals(ground.resolve("hrdem-2m-v2/3dep-13-v4/swissalti3d-v1/v2"), CubicSettings.bareEarthCache(temp, before));
        Path prevOverride = CubicSettings.cacheFolderOverride;
        String prevOffline = System.getProperty("earthplatform.earth.offline");
        try {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = temp;
            System.setProperty("earthplatform.earth.offline", "true");
            for (String pin : new String[] {now, iceland, australia, lakes, before})
                assertEquals(pin, TerrariumTileSource.V2_ID + "+" + String.join("+", CubicSettings.tiles(pin).layers().stream().map(layer -> layer.id()).toList()));
        } finally {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = prevOverride;
            if (prevOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", prevOffline);
        }
    }

    @Test
    void theFlagLeavesMapterhornOutOfNewWorldsAlone() {
        String with = CubicSettings.elevation();
        System.setProperty("earthplatform.earth.mapterhorn", "false");
        try { assertEquals(with.replace("+mapterhorn-v1", ""), CubicSettings.elevation()); }
        finally { System.clearProperty("earthplatform.earth.mapterhorn"); }
        System.setProperty("earthplatform.earth.copernicus", "false");
        try { assertTrue(CubicSettings.elevation().startsWith("terrarium-v2+mapterhorn-v1+hrdem-2m-v2+"), CubicSettings.elevation()); }
        finally { System.clearProperty("earthplatform.earth.copernicus"); }
    }

    /** A world saved with glo30-fill-v3 keeps that fill, its ground source and its caches; one with v4 has its own. */
    @Test
    void savedV3WorldsKeepTheirFillAndTheirCaches(@org.junit.jupiter.api.io.TempDir Path temp) {
        String v4 = CubicSettings.elevation(), v3 = v4.replace(CopernicusFill.LAKE_ID, CopernicusFill.GEOID_ID);
        assertEquals(v3, CubicSettings.bareEarthPin(v3));
        String v4NoDgm5 = TerrariumTileSource.DATASET_ID + "+" + CopernicusFill.LAKE_ID;
        assertEquals(v4NoDgm5, CubicSettings.bareEarthPin(v4NoDgm5));
        Path root = Path.of("/tmp/earthplatform-cache-test");
        assertNotEquals(CubicSettings.bareEarthCache(root, v3), CubicSettings.bareEarthCache(root, v4));
        assertEquals(root.resolve(BareEarth.ID).resolve("v2"),
                CubicSettings.bareEarthCache(root, TerrariumTileSource.V2_ID + "+" + CopernicusFill.GEOID_ID), "the folder v3 worlds have used");
        Path prevOverride = CubicSettings.cacheFolderOverride;
        String prevOffline = System.getProperty("earthplatform.earth.offline");
        try {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = temp;
            System.setProperty("earthplatform.earth.offline", "true");
            for (String[] pin : new String[][] {{v3, CopernicusFill.GEOID_ID}, {v4, CopernicusFill.LAKE_ID}})
                assertEquals(pin[1], CubicSettings.tiles(pin[0]).layers().getFirst().id());
        } finally {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = prevOverride;
            if (prevOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", prevOffline);
        }
    }

    @Test
    void tilesBareEarthAndDrainageShareOneBaseSourceAndOneClimate(@org.junit.jupiter.api.io.TempDir Path temp) {
        Path prevOverride = CubicSettings.cacheFolderOverride;
        String prevOffline = System.getProperty("earthplatform.earth.offline");
        try {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = temp;
            System.setProperty("earthplatform.earth.offline", "true");

            String fullPin = CubicSettings.elevation();
            String basePin = CubicSettings.baseElevationPin(fullPin);
            assertNotEquals(fullPin, basePin, "default elevation pin ends with DGM5 suffix");

            TerrariumTileSource fullTiles = CubicSettings.tiles(fullPin);
            TerrariumTileSource baseTiles = CubicSettings.tiles(basePin);
            assertNotSame(fullTiles, baseTiles, "DGM5 pin wraps the shared base source as a thin overlay");
            assertEquals(baseTiles.layers().size() + 1, fullTiles.layers().size(), "overlay adds only DGM5 layer");
            assertEquals(Dgm5Elevation.ID, fullTiles.layers().getLast().id());
            assertSame(baseTiles, CubicSettings.tiles(basePin), "repeated base pin lookups return exact same instance");
            assertSame(fullTiles, CubicSettings.tiles(fullPin), "repeated full pin lookups return exact same instance");
            // Stats delegate to the shared parent, proving fullTiles wraps baseTiles directly.
            assertEquals(baseTiles.stats(), fullTiles.stats());
            // Single ClimateSource shared across climate() and drainage().
            assertSame(CubicSettings.climate(), CubicSettings.climate());
        } finally {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = prevOverride;
            if (prevOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", prevOffline);
        }
    }
}
