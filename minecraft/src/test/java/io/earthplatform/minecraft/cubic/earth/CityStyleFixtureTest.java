package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what each released city style generates. The digests were recorded by running this class on commit
 * 9b3dc591. Released styles are frozen: a mismatch means saved worlds would change, so fix the code, never the digest.
 */
class CityStyleFixtureTest {
    private static Registry<Biome> biomes;
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception {
        EarthShorelineTest.bootRegistries();
        biomes = EarthShorelineTest.biomes;
    }

    private static final Map<String, String> RECORDED = recorded("""
            horizon-v3/compact0 fa22a6bd5c3c444a
            horizon-v3/compact1 2dc5946712c49730
            horizon-v3/compact2 5e62892bcc65a1a7
            horizon-v3/compact3 a253bd8d51c97521
            horizon-v3/compact4 137a1369e975e19e
            horizon-v3/compact5 242028c5228c0966
            horizon-v3/compact6 5b51663328aece3a
            horizon-v3/compact7 f675e1303addcaa7
            horizon-v3/compact8 166406c163ca7f0b
            horizon-v3/far0 b8f1f90fa5460a36
            horizon-v3/far1 ef8eb484725141ae
            horizon-v3/far2 778fe02818c35ad6
            horizon-v3/far3 7306208d587b43a7
            horizon-v3/far4 ebf6e063a1ceeaac
            horizon-v3/far5 328dc7cac6bb34f6
            horizon-v3/far6 9836fbd0fdd26f50
            horizon-v3/far7 e7e57bbb2c2bb20c
            horizon-v3/far8 bde628772174a2d8
            horizon-v3/near 1bd82cb6a4e1b26f
            horizon-v3/preview0 4baf22c9b013b61b
            horizon-v3/preview1 4a9075f17f8eb5f2
            horizon-v3/preview2 6bd48acec7823f02
            horizon-v3/preview3 451439c49b93ad4d
            horizon-v3/preview4 d255cc0af8ca5711
            horizon-v3/preview5 14ab1f52db82dc8a
            horizon-v3/preview6 af65eb765fbebc39
            horizon-v3/preview7 6768bc31487a3d63
            horizon-v3/preview8 58a054b322bef3e2
            horizon-v3/stamp shore=v1,cities=openfreemap-v1,cityLod=2,cityStyle=horizon-v3,cityHeights=city-heights-3dep-v1,roadRules=v1,countries=EPC3,skyline=v1
            horizon-v3/zoom c4187d03b9452425
            v1/compact0 f3bf6334d842df04
            v1/compact1 ef24a6dd88ade269
            v1/compact2 a54225029de4b416
            v1/compact3 d146d49c38581671
            v1/compact4 352b9654ff991e41
            v1/compact5 c25b99355ba29cd7
            v1/compact6 52c67461bc8a3f4d
            v1/compact7 a2e4c2726253c3b8
            v1/compact8 2341367db320ab65
            v1/far0 f2fa37cf1179ecaf
            v1/far1 cd2930fb5ee82e34
            v1/far2 b69b709239c12039
            v1/far3 f9c14dca063134b4
            v1/far4 23bae0441714e4fb
            v1/far5 75e1dc9c42e51f2a
            v1/far6 2be928936d5280f6
            v1/far7 5aa7fe7047f0614e
            v1/far8 b6472f2734f82c5e
            v1/near 52aafe5d35bd4670
            v1/preview0 fb49107066097de8
            v1/preview1 a348fffb632ac39d
            v1/preview2 a752a399efe9ac93
            v1/preview3 0b84cbef64c18fe2
            v1/preview4 2e9d3d8844dca8d8
            v1/preview5 7a08f12648d83e34
            v1/preview6 c65031887e9db225
            v1/preview7 51146f094616efbb
            v1/preview8 a23daee9823d4b12
            v1/stamp shore=v1,cities=openfreemap-v1,cityLod=2
            v1/zoom 617e1a49489d979b
            waterfront-v2/compact0 7e37cd66bce9a659
            waterfront-v2/compact1 7ba2e791f8b5f554
            waterfront-v2/compact2 32c227a9a85767ce
            waterfront-v2/compact3 1025d3e04ee1dcfb
            waterfront-v2/compact4 352b9654ff991e41
            waterfront-v2/compact5 c25b99355ba29cd7
            waterfront-v2/compact6 52c67461bc8a3f4d
            waterfront-v2/compact7 a2e4c2726253c3b8
            waterfront-v2/compact8 2341367db320ab65
            waterfront-v2/far0 c5b79558c5832a3e
            waterfront-v2/far1 82bc139bcab27e86
            waterfront-v2/far2 32c227a9a85767ce
            waterfront-v2/far3 3b67e91f95fa8fc6
            waterfront-v2/far4 23bae0441714e4fb
            waterfront-v2/far5 75e1dc9c42e51f2a
            waterfront-v2/far6 2be928936d5280f6
            waterfront-v2/far7 5aa7fe7047f0614e
            waterfront-v2/far8 b6472f2734f82c5e
            waterfront-v2/near 07530822a03bf328
            waterfront-v2/preview0 fb49107066097de8
            waterfront-v2/preview1 a348fffb632ac39d
            waterfront-v2/preview2 a752a399efe9ac93
            waterfront-v2/preview3 0b84cbef64c18fe2
            waterfront-v2/preview4 2e9d3d8844dca8d8
            waterfront-v2/preview5 7a08f12648d83e34
            waterfront-v2/preview6 c65031887e9db225
            waterfront-v2/preview7 51146f094616efbb
            waterfront-v2/preview8 a23daee9823d4b12
            waterfront-v2/stamp shore=v1,cities=openfreemap-v1,cityLod=2,cityStyle=waterfront-v2,cityHeights=city-heights-3dep-v1
            waterfront-v2/zoom d4745ffa0f9e8951
            """);

    private static Map<String, String> recorded(String lines) {
        Map<String, String> out = new TreeMap<>();
        lines.lines().forEach(line -> out.put(line.substring(0, line.indexOf(' ')), line.substring(line.indexOf(' ') + 1)));
        return out;
    }

    /** A low lot, a mid-rise with a courtyard, a tower on a tile edge, a street, a bridge, a park, sea and a pier. */
    static void writeTown(Path save) throws Exception {
        CityFixture.write(save, 8192, 8192, CityFixture.join(
                CityFixture.building(8, new int[]{30,30, 58,30, 58,52, 30,52}),
                CityFixture.building(21, new int[]{70,30, 190,30, 190,110, 70,110},
                        new int[]{100,55, 100,85, 160,85, 160,55}),
                CityFixture.building(96, new int[]{-40,130, 50,130, 50,200, -40,200}),
                CityFixture.road("", "primary", 0, 120, 260, 120),
                CityFixture.road("bridge", "minor", 60, 10, 60, 260),
                CityFixture.layer("landuse", 3, new String[]{"class", "park"}, new int[]{200,30, 260,30, 260,100, 200,100})));
        CityFixture.write(save, 8191, 8192, CityFixture.join(
                CityFixture.building(96, new int[]{4056,130, 4146,130, 4146,200, 4056,200}),
                CityFixture.layer("water", 3, new String[]{"class", "ocean"}, new int[]{3700,0, 4000,0, 4000,300, 3700,300}),
                CityFixture.layer("transportation", 3, new String[]{"class", "pier"}, new int[]{3960,60, 4020,60, 4020,72, 3960,72})));
        CityFixture.write(save, 8192, 8191, new byte[0]);
        CityFixture.write(save, 8191, 8191, new byte[0]);
    }

    static CityEarthGenerator city(EarthShorelineTest.SyntheticWorld map, Path save, CityEarthGenerator.Style style) {
        CityEarthGenerator city = new CityEarthGenerator(1234L, biomes, EarthSettings.at(0, 0), map.tiles,
                map.cover, null, null, null, null, save, false, style);
        city.customTrees(true);
        city.enableShoreV1();
        return city;
    }

    static EarthShorelineTest.SyntheticWorld land() throws Exception {
        // The fixture serves one land cover square. This home puts the town in it; the town's own origin is 22264 blocks away.
        return new EarthShorelineTest.SyntheticWorld(biomes, -.2, .2,
                (x, z) -> x + 22264 < -60 ? -6 : 16 + Math.floorMod((int) Math.floor((x + 22264) / 48), 3),
                (x, z) -> x + 22264 < -60 ? WorldCoverSource.WATER : z + 22264 > 250 && z + 22264 < 700 ? WorldCoverSource.TREE_COVER : WorldCoverSource.BUILT_UP);
    }

    /** One digest per entry point: near cubes with their tags, zoom, dense and compact far levels, previews and the stamp. */
    static Map<String, String> digests(CityEarthGenerator city) throws Exception {
        Map<String, String> out = distant(city);
        MessageDigest near = MessageDigest.getInstance("SHA-256");
        for (int[] cube : cubes()) {
            List<CompoundTag> blocks = new ArrayList<>(), entities = new ArrayList<>();
            section(near, city.generate(cube[0], cube[1], cube[2], blocks, entities, new ArrayList<>(), new ArrayList<>()));
            near.update((blocks.toString() + entities).getBytes(StandardCharsets.UTF_8));
        }
        out.put("near", hex(near));
        out.put("stamp", city.farFingerprint());
        return out;
    }

    static List<int[]> cubes() {
        List<int[]> out = new ArrayList<>();
        for (int cx = -5; cx <= 6; cx++) for (int cz = -1; cz <= 6; cz++) for (int cy = 3; cy <= 11; cy++)
            if ((cx + cz & 1) == 0) out.add(new int[]{cx, cy, cz});
        return out;
    }

    /** Everything seen from away: zoomed cubes, every far level and previews. */
    private static Map<String, String> distant(CityEarthGenerator city) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        MessageDigest zoom = MessageDigest.getInstance("SHA-256");
        for (int[] cube : cubes()) section(zoom, city.generateZoom(cube[0], cube[1], cube[2]));
        out.put("zoom", hex(zoom));
        for (int level = 0; level <= 8; level++) {
            MessageDigest dense = MessageDigest.getInstance("SHA-256"), compact = MessageDigest.getInstance("SHA-256"),
                    preview = MessageDigest.getInstance("SHA-256");
            int reach = Math.max(1, 4 >> level);
            for (int cx = -reach; cx <= reach; cx++) for (int cz = 0; cz <= reach; cz++) {
                FarColumn a = new FarColumn(), b = new FarColumn(), c = new FarColumn();
                city.farColumn(level, cx, cz, a);
                city.farColumnCompact(level, cx, cz, b);
                city.farPreview(level, cx, cz, c);
                column(dense, a);
                column(compact, b);
                column(preview, c);
            }
            out.put("far" + level, hex(dense));
            out.put("compact" + level, hex(compact));
            out.put("preview" + level, hex(preview));
        }
        return out;
    }

    private static String hex(MessageDigest digest) { return HexFormat.of().formatHex(digest.digest(), 0, 8); }

    private static void column(MessageDigest digest, FarColumn column) {
        digest.update(("bottom " + column.bottom + " packet " + (column.packet != null)).getBytes(StandardCharsets.UTF_8));
        for (short drop : column.drops) { digest.update((byte) drop); digest.update((byte) (drop >> 8)); }
        var sections = column.packet != null && column.sections.isEmpty()
                ? column.packet.materialize(biomes.asHolderIdMap()) : column.sections;
        for (LevelChunkSection section : sections) {
            if (section == null) digest.update((byte) 1);
            else section(digest, section);
        }
    }

    /** Whole states, not just block kinds, so a changed facing or half shows too. */
    private static void section(MessageDigest digest, LevelChunkSection section) {
        for (int i = 0; i < 4096; i++) {
            int id = net.minecraft.world.level.block.Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
            digest.update((byte) id);
            digest.update((byte) (id >> 8));
        }
        for (int i = 0; i < 64; i++) digest.update(section.getNoiseBiome(i & 3, i >> 4, i >> 2 & 3).unwrapKey()
                .orElseThrow().location().toString().getBytes(StandardCharsets.UTF_8));
    }

    @Test void releasedStylesKeepTheirRecordedOutputAndStamps() throws Exception {
        writeTown(save);
        Map<String, String> actual = new TreeMap<>();
        try (var map = land()) {
            for (String pin : new String[]{"", "waterfront-v2", "horizon-v3"}) {
                String name = pin.isEmpty() ? "v1" : pin;
                digests(city(map, save, CityEarthGenerator.Style.parse(pin)))
                        .forEach((key, value) -> actual.put(name + "/" + key, value));
            }
        }
        for (String part : new String[]{"near", "zoom", "far0", "stamp"})
            assertEquals(3, java.util.stream.Stream.of("v1/", "waterfront-v2/", "horizon-v3/")
                    .map(style -> actual.get(style + part)).distinct().count(), "the fixture must tell styles apart in " + part);
        for (int level = 4; level <= 8; level++)
            assertNotEquals(actual.get("waterfront-v2/far" + level), actual.get("horizon-v3/far" + level), "a skyline at level " + level);
        assertEquals(RECORDED, actual);
    }

    /** The town with everything streets-v4 reads and older styles don't: points of interest and all of land use. */
    private static void writeFurnishedTown(Path save) throws Exception {
        writeTown(save);
        CityFixture.write(save, 8192, 8192, CityFixture.join(
                CityFixture.building(8, new int[]{30,30, 58,30, 58,52, 30,52}),
                CityFixture.building(21, new int[]{70,30, 190,30, 190,110, 70,110},
                        new int[]{100,55, 100,85, 160,85, 160,55}),
                CityFixture.building(96, new int[]{-40,130, 50,130, 50,200, -40,200}),
                CityFixture.road("", "primary", 0, 120, 260, 120),
                CityFixture.layer("landuse", 3, new String[]{"class", "park"}, new int[]{200,30, 260,30, 260,100, 200,100}),
                CityFixture.layer("landuse", 3, new String[]{"class", "residential"}, new int[]{0,0, 300,0, 300,300, 0,300}),
                CityFixture.layer("poi", 1, new String[]{"class", "lodging", "subclass", "hotel"}, new int[]{20,160}),
                CityFixture.layer("poi", 1, new String[]{"class", "school", "subclass", "school"}, new int[]{80,40})));
    }

    /** The views that show front doors, see CityHomeTest for what may differ in them. */
    private static final List<String> WITH_DOORS = List.of("near", "zoom", "far0", "compact0");
    /** The views that show streets. Previews and the levels beyond are made without them. */
    private static final List<String> WITH_STREETS = List.of("near", "zoom", "far0", "far1", "far2", "far3", "compact0", "compact1", "compact2", "compact3");

    /** A streets-v4 city with the streets of horizon-v3. */
    static CityEarthGenerator withoutStreets(CityEarthGenerator city) throws Exception {
        field(CityEarthGenerator.class, "streets").set(city, null);
        return city;
    }

    @Test void streetsV4IsHorizonV3ButForItsHomesAndStreets() throws Exception {
        try (var map = land()) {
            for (boolean furnished : new boolean[]{false, true}) {
                Path town = save.resolve("town-" + furnished);
                if (furnished) writeFurnishedTown(town);
                else writeTown(town);
                CityEarthGenerator horizon = city(map, town, CityEarthGenerator.Style.HORIZON_V3);
                var v3 = digests(horizon);
                CityEarthGenerator streets = city(map, town, CityEarthGenerator.Style.STREETS_V4);
                // CityRoofTest has those.
                streets.regionalRoofs = false;
                var v4 = digests(streets);
                assertEquals(v3.remove("stamp").replace("cityStyle=horizon-v3", "cityStyle=streets-v4").replace(",skyline=", ",homes=v2,roofs=v1,fronts=v1,interiors=v1,kinds=v1,looks=v1,turbines=v1,skyline=") + ",streets=v2,infill=v1,far=v1", v4.remove("stamp"));
                assertEquals(2 + 3 * 9, v3.size());
                // Homes and the other buildings change the views that show their doors, with the old streets.
                CityEarthGenerator homes = withoutStreets(city(map, town, CityEarthGenerator.Style.STREETS_V4));
                homes.regionalRoofs = false;
                var doors = digests(homes);
                doors.remove("stamp");
                assertEquals(1, buildings(homes).stream().filter(b -> b.home).count(), "the low lot");
                for (String part : WITH_DOORS) assertNotEquals(v3.get(part), doors.get(part), part);
                // With its home and all that people can enter made ordinary buildings nothing at all is different.
                var without = asBefore(withoutStreets(city(map, town, CityEarthGenerator.Style.STREETS_V4)), horizon, true);
                without.remove("stamp");
                assertEquals(v3, without, "furnished " + furnished);
                // From afar the only thing to see is that windows are in rows four blocks apart, as the storeys behind them are.
                v3.keySet().removeAll(WITH_DOORS);
                var rows = asBefore(withoutStreets(city(map, town, CityEarthGenerator.Style.STREETS_V4)), horizon, false);
                rows.remove("stamp");
                rows.keySet().removeAll(WITH_DOORS);
                assertEquals(v3, rows, "windows, furnished " + furnished);
                // The streets change every mapped level, their plots the plain ground of a town in a quick look at it, and nothing else.
                v3 = doors;
                for (String part : WITH_STREETS) assertNotEquals(v3.remove(part), v4.remove(part), part);
                for (int level = 0; level < 4; level++) assertNotEquals(v3.remove("preview" + level), v4.remove("preview" + level), "preview" + level);
                assertEquals(3 * 5, v3.size());
                assertEquals(v3, v4, "furnished " + furnished);
                Set<CityUse> uses = new TreeSet<>();
                for (CityBuilding b : buildings(streets)) uses.add(b.use);
                assertEquals(furnished ? Set.of(CityUse.EDUCATION, CityUse.LODGING, CityUse.HOME) : Set.of(CityUse.HOME, CityUse.UNKNOWN), uses);
            }
        }
    }

    /** The views of a town whose buildings all have the height of storeys they had before, and with nothing in them or with their rooms. */
    private static Map<String, String> asBefore(CityEarthGenerator city, CityEarthGenerator horizon, boolean bare) throws Exception {
        city.regionalRoofs = false;
        digests(city);
        for (CityBuilding b : buildings(city)) if (b.home || b.entered) {
            CityBuilding was = buildings(horizon).stream().filter(o -> o.id == b.id && o.minX == b.minX).findFirst().orElseThrow();
            field(CityBuilding.class, "storey").set(b, was.storey);
            if (bare) {
                HOME.set(b, false);
                field(CityBuilding.class, "entered").set(b, false);
            }
        }
        for (CityBuilding b : buildings(city)) for (Field rooms : List.of(ROOMS, OWN)) rooms.set(b, null);
        field(CityEarthGenerator.class, "plans").set(city, new io.earthplatform.geography.globe.RotatingCache<Long, CityPlan>(4096));
        return digests(city);
    }

    /** Near and far, a bridge of streets-v4 is block for block the bridge of horizon-v3, also over uneven ground. */
    @Test void bridgesDoNotKnowAboutStreets() throws Exception {
        writeTown(save);
        CityFixture.write(save, 8192, 8192, CityFixture.join(CityFixture.road("", "primary", 0, 120, 260, 120),
                CityFixture.road("bridge", "primary", 60, 10, 60, 260)));
        var make = CityEarthGenerator.class.getDeclaredMethod("make", int.class, int.class, int.class);
        make.setAccessible(true);
        Field cells = field(CityPlan.class, "cells"), bridge = field(CityPlan.Cell.class, "bridge"), deck = field(CityPlan.Cell.class, "deck");
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, -.2, .2,
                (x, z) -> 40 + 14 * Math.sin((x + 22264) / 7.0) + 14 * Math.sin((z + 22264) / 9.0), (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator streets = city(map, save, CityEarthGenerator.Style.STREETS_V4), old = withoutStreets(city(map, save, CityEarthGenerator.Style.STREETS_V4));
            for (int level = 0; level <= 3; level++) {
                int seen = 0;
                for (int cx = 0; cx <= 4 >> level; cx++) for (int cz = -1; cz <= 10 >> level; cz++) {
                    CityPlan now = (CityPlan) make.invoke(streets, cx, cz, level), then = (CityPlan) make.invoke(old, cx, cz, level);
                    for (int i = 0; i < 256; i++) {
                        Object a = now == null ? null : ((Object[]) cells.get(now))[i], b = then == null ? null : ((Object[]) cells.get(then))[i];
                        boolean bridged = b != null && bridge.get(b) != null;
                        assertEquals(bridged, a != null && bridge.get(a) != null, level + ": " + cx + " " + cz + " " + i);
                        if (!bridged) continue;
                        seen++;
                        assertEquals(deck.getInt(b), deck.getInt(a), level + ": " + cx + " " + cz + " " + i);
                    }
                }
                assertTrue(seen > 15, "level " + level + ": " + seen);
            }
        }
    }

    /** {@link EarthShoreV2Test} has what shore v2 changes, and that it leaves inland ground alone; this town lies by the sea. */
    @Test void shoreV2HasItsOwnStamp() throws Exception {
        writeTown(save);
        try (var map = land()) {
            for (var style : new CityEarthGenerator.Style[]{CityEarthGenerator.Style.HORIZON_V3, CityEarthGenerator.Style.STREETS_V4}) {
                CityEarthGenerator city = city(map, save, style);
                String v1 = city.farFingerprint();
                city.enableShoreV2();
                assertTrue(v1.contains("shore=v1"), v1);
                assertEquals(v1.replace("shore=v1", "shore=v2.7"), city.farFingerprint());
            }
        }
    }

    /** Puts a chest in every seventh empty block, facing into the room, and signs its data with where it was asked for. */
    private static final class Chests extends CityRooms {
        final AtomicInteger asked;
        Chests(CityBuilding building, AtomicInteger asked) { super(building); this.asked = asked; }
        private static boolean here(int x, int y, int z) { return Math.floorMod(x + 3 * y + 5 * z, 7) == 0; }
        @Override BlockState state(CityBuilding.Slice s, int y) {
            asked.incrementAndGet();
            assertTrue(y >= s.building().bottom() && s.inset() >= 0);
            BlockState shell = s.shell(y);
            return shell.isAir() && here(s.x(), y, s.z())
                    ? Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, s.wall().getOpposite()) : shell;
        }
        @Override CompoundTag blockEntity(int x, int y, int z, BlockState placed) {
            asked.incrementAndGet();
            assertTrue(placed.is(Blocks.CHEST));
            if (Math.floorMod(y, 5) == 1) return null;
            CompoundTag tag = new CompoundTag();
            // A tag of the wrong kind must never be saved beside a chest.
            tag.putString("id", Math.floorMod(y, 5) == 0 ? "minecraft:sign" : "minecraft:chest");
            tag.putString("asked", x + "," + y + "," + z);
            return tag;
        }
    }

    @Test void onlyNearCubesAskForRooms() throws Exception {
        writeFurnishedTown(save);
        try (var map = land()) {
            CityEarthGenerator city = city(map, save, CityEarthGenerator.Style.STREETS_V4);
            distant(city);
            for (int cx = -5; cx <= 6; cx++) for (int cz = -1; cz <= 6; cz++) {
                city.skyTopsColumn(cx, cz);
                city.skyTopY(cx * 16, cz * 16);
                city.zoomRayTopY(cx * 16, cz * 16);
                city.allowsLanding(cx * 16, cz * 16);
            }
            var before = buildings(city);
            assertTrue(before.size() >= 3, "the distant views must have built the town");
            for (CityBuilding b : before) for (Field rooms : List.of(ROOMS, OWN)) assertNull(rooms.get(b), "a distant view made rooms for " + b.id);

            var plain = distant(city);
            AtomicInteger asked = new AtomicInteger();
            for (CityBuilding b : before) OWN.set(b, new Chests(b, asked));
            assertEquals(plain, distant(city), "rooms must not show in zoomed or far views");
            assertEquals(0, asked.get());

            int chests = 0, tagged = 0;
            Set<Direction> facings = new HashSet<>();
            for (int[] c : cubes()) {
                List<CompoundTag> tags = new ArrayList<>();
                var cube = city.generate(c[0], c[1], c[2], tags, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
                Map<String, CompoundTag> at = new HashMap<>();
                for (CompoundTag tag : tags) if (tag.getString("id").equals("minecraft:chest"))
                    assertNull(at.put(tag.getInt("x") + "," + tag.getInt("y") + "," + tag.getInt("z"), tag));
                for (int i = 0; i < 4096; i++) {
                    BlockState state = cube.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                    int x = c[0] * 16 + (i & 15), y = c[1] * 16 + (i >> 8), z = c[2] * 16 + (i >> 4 & 15);
                    if (!state.is(Blocks.CHEST) || !Chests.here(x, y, z)) continue;
                    chests++;
                    facings.add(state.getValue(ChestBlock.FACING));
                    CompoundTag tag = at.remove(x + "," + y + "," + z);
                    assertNotNull(tag, "a chest without a tag is invisible");
                    if (Math.floorMod(y, 5) <= 1) assertEquals(Set.of("id", "x", "y", "z"), tag.getAllKeys());
                    else {
                        tagged++;
                        assertEquals(x + "," + y + "," + z, tag.getString("asked"));
                    }
                }
                assertTrue(at.isEmpty(), "data without its block");
            }
            assertTrue(asked.get() > 0 && tagged > 100 && chests > tagged, chests + " chests, " + tagged + " with data");
            assertEquals(4, facings.size(), "oriented states reach the cube");
        }
    }

    @Test void everyRoomBlockGetsATagOfItsOwnKind() {
        BlockPos pos = new BlockPos(-5, 70, 900);
        Map.of(Blocks.RED_BED, "bed", Blocks.CHEST, "chest", Blocks.TRAPPED_CHEST, "trapped_chest", Blocks.OAK_SIGN, "sign",
                Blocks.WHITE_BANNER, "banner", Blocks.FURNACE, "furnace", Blocks.BARREL, "barrel").forEach((block, id) -> {
            CompoundTag wrong = new CompoundTag();
            wrong.putString("id", "minecraft:beacon");
            for (CompoundTag made : List.of(new CompoundTag(), wrong)) {
                CompoundTag tag = CityEarthGenerator.blockEntityTag(block.defaultBlockState(), made, pos);
                assertEquals("minecraft:" + id, tag.getString("id"));
                assertEquals(List.of(-5, 70, 900), List.of(tag.getInt("x"), tag.getInt("y"), tag.getInt("z")));
            }
        });
        assertNull(CityEarthGenerator.blockEntityTag(Blocks.STONE.defaultBlockState(), new CompoundTag(), pos));
    }

    @Test void olderStylesNeverMakeRoomsOrUses() throws Exception {
        writeFurnishedTown(save);
        try (var map = land()) {
            for (String pin : new String[]{"", "waterfront-v2", "horizon-v3"}) {
                CityEarthGenerator city = city(map, save, CityEarthGenerator.Style.parse(pin));
                digests(city);
                assertFalse(city.streetCities());
                for (CityBuilding b : buildings(city)) {
                    for (Field rooms : List.of(ROOMS, OWN)) assertNull(rooms.get(b));
                    assertNull(b.rooms());
                    assertEquals(CityUse.UNKNOWN, b.use);
                }
            }
        }
    }

    @Test void aHeightSourceDecidesTheRaisedSkyline() throws Exception {
        try (var map = land()) {
            for (int level = 0; level <= 8; level++) {
                int[] inferred = {0, EarthGenerator.DRY}, fixed = {0, EarthGenerator.DRY};
                var asked = new ArrayList<Integer>();
                int voxel = 1 << level, x = 1200 / voxel * voxel + (voxel >> 1), z = x, c = x / (16 * voxel);
                var streets = new CityEarthGenerator(1234L, biomes, EarthSettings.at(0, 0), map.tiles,
                        map.cover, null, null, null, null, save, false, CityEarthGenerator.Style.STREETS_V4);
                new CityHorizon(streets, level, c, c).raise(x, z, inferred);
                new CityHorizon(streets, level, c, c, (hx, hz, v, lift) -> {
                    asked.addAll(List.of(hx, hz, v, lift));
                    return 123;
                }).raise(x, z, fixed);
                assertTrue(inferred[0] > 0, "the fixture is built up at level " + level);
                assertEquals(List.of(x, z, voxel, inferred[0]), asked);
                assertEquals(123, fixed[0]);
                // No lift, no building: the ground keeps its own surface.
                var ground = streets.surface(x, z, 0, EarthGenerator.DRY, 0);
                for (int none : new int[]{0, -4}) {
                    int[] flat = {0, EarthGenerator.DRY};
                    CityHorizon horizon = new CityHorizon(streets, level, c, c, (hx, hz, v, lift) -> none);
                    horizon.raise(x, z, flat);
                    assertEquals(0, flat[0]);
                    assertSame(ground, horizon.surface(x, z, 0, EarthGenerator.DRY, 0, ground));
                }
            }
        }
    }

    private static final Field ROOMS = field(CityBuilding.class, "rooms"), OWN = field(CityBuilding.class, "own"), HOME = field(CityBuilding.class, "home");

    private static Field field(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException missing) { throw new AssertionError(missing); }
    }

    /** Every building the generator has made for any view: near plans, zoom, far overlays and tree probes share one cache. */
    static List<CityBuilding> buildings(CityEarthGenerator city) throws Exception {
        Object cache = field(CityEarthGenerator.class, "buildings").get(city);
        Set<CityBuilding> out = new LinkedHashSet<>();
        for (String generation : new String[]{"current", "previous"})
            for (Object b : ((Map<?, ?>) field(cache.getClass(), generation).get(cache)).values()) out.add((CityBuilding) b);
        return new ArrayList<>(out);
    }
}
