package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@link FarMesher#evenCover} on a coarse forest: leaves lying on stone, with a grassy clearing; on level 1, the finest far level;
 * and what it leaves alone, the blocks players built.
 */
class FarCoverTest {
    private static Map<TagKey<Block>, List<Holder<Block>>> previous;

    @BeforeAll static void tags() {
        SurfacePacketFixtures.biomes();
        previous = FarCoverShown.bindGround();
    }

    @AfterAll static void restore() { io.earthplatform.minecraft.cubic.TestTags.restore(BuiltInRegistries.BLOCK, previous); }

    @Test void clearingKeepsItsGrassAmongLeavesOnStone() {
        LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
        BlockState stone = Blocks.STONE.defaultBlockState(), grass = Blocks.GRASS_BLOCK.defaultBlockState();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            boolean clearing = x == 7 && z == 7;
            // From 16-block voxels a forest's leaves are its top voxel, on the stone voxel under it.
            section.setBlockState(x, 0, z, clearing ? grass : stone, false);
            if (!clearing) section.setBlockState(x, 1, z, Blocks.JUNGLE_LEAVES.defaultBlockState(), false);
        }
        section.recalcBlockCounts();
        LevelChunkSection[] sections = {section};
        FarMesher.Job job = new FarMesher.Job(1, 1, 5, 0, 0, 0, 0, sections, new char[256], null, null,
                null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
        int[] rows = new int[256];
        for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
        BlockState[] cover = FarMesher.evenCover(job, rows);
        BlockState shown = cover == null || cover[7 * 16 + 7] == null ? grass : cover[7 * 16 + 7];
        assertEquals(grass, shown, "the hidden stone under the leaves turned the clearing to stone");
    }

    @Test void levelOneIsEvenedByDefault() {
        // Level 1 meets the real blocks at the render distance, so a change of this default is meant, not drifted into.
        assertEquals(1, FarMesher.COVER_FROM);
    }

    @Test void aLoneSpeckOnLevelOneTakesItsNeighboursCoverAndTheGroundStaysAsItWas() {
        BlockState stone = Blocks.STONE.defaultBlockState(), grass = Blocks.GRASS_BLOCK.defaultBlockState();
        FarColumnMesh plain = new FarColumnMesh(levelOne(null, stone));
        FarColumnMesh speck = new FarColumnMesh(levelOne(grass, stone));
        int cell = 7 * 16 + 7;
        assertNotNull(speck.cover, "level 1 should be evened out");
        assertEquals(stone, speck.cover[cell], "the grass speck should show the stone around it");
        assertEquals(stone, speck.cover[0]);
        assertEquals(0, speck.groundRows[cell]);
        assertArrayEquals(plain.groundRows, speck.groundRows);
        assertArrayEquals(plain.tops, speck.tops);
        assertArrayEquals(plain.surface, speck.surface);
        assertArrayEquals(plain.normals, speck.normals);
    }

    @Test void aBuiltVoxelOnLevelOneKeepsItsMaterialInsteadOfTakingTheGroundAround() {
        // One aligned voxel of red wool in flat stone: players' paths, floor patterns and markers are a voxel or two wide.
        BlockState stone = Blocks.STONE.defaultBlockState(), wool = Blocks.RED_WOOL.defaultBlockState();
        FarColumnMesh plain = new FarColumnMesh(levelOne(null, stone));
        FarColumnMesh marker = new FarColumnMesh(levelOne(wool, stone));
        int cell = 7 * 16 + 7;
        assertNotNull(marker.cover, "the stone around it is still evened");
        assertNull(marker.cover[cell], "a null cover shows the voxel's own block: the wool");
        assertEquals(stone, marker.cover[0]);
        assertEquals(0, marker.groundRows[cell]);
        assertArrayEquals(plain.groundRows, marker.groundRows);
        assertArrayEquals(plain.tops, marker.tops);
        assertArrayEquals(plain.surface, marker.surface);
        assertArrayEquals(plain.normals, marker.normals);
    }

    @Test void aLineTwoVoxelsWideOfBuiltBlocksKeepsItsMaterialAlongItsWholeLength() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState[] ground = new BlockState[256];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) ground[z * 16 + x] = z == 7 || z == 8 ? planks : grass;
        FarColumnMesh path = new FarColumnMesh(levelOne(ground));
        assertNotNull(path.cover);
        for (int x = 0; x < 16; x++) {
            assertNull(path.cover[7 * 16 + x], "the path was evened to grass at x " + x);
            assertNull(path.cover[8 * 16 + x], "the path was evened to grass at x " + x);
            assertEquals(grass, path.cover[6 * 16 + x]);
            assertEquals(grass, path.cover[9 * 16 + x]);
        }
    }

    @Test void builtBlocksDoNotVoteOnTheirNeighbours() {
        // A 2x2 patch of wool with a stone voxel beside two of its sides, nothing else standing. Were the
        // wool to vote, the stone (no stone neighbours, two wool ones) would take the wool's cover.
        BlockState stone = Blocks.STONE.defaultBlockState(), wool = Blocks.WHITE_WOOL.defaultBlockState();
        BlockState[] ground = new BlockState[256];
        for (int z = 7; z <= 8; z++) for (int x = 7; x <= 8; x++) ground[z * 16 + x] = wool;
        ground[7 * 16 + 6] = stone;
        ground[8 * 16 + 9] = stone;
        FarMesher.Job job = levelOne(ground);
        int[] rows = new int[256];
        for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
        BlockState[] cover = FarMesher.evenCover(job, rows);
        assertNotNull(cover);
        assertEquals(stone, cover[7 * 16 + 6], "the stone took the wool's cover");
        assertEquals(stone, cover[8 * 16 + 9], "the stone took the wool's cover");
        for (int z = 7; z <= 8; z++) for (int x = 7; x <= 8; x++) assertNull(cover[z * 16 + x], "the wool is not evened");
    }

    /** Natural ground, a mix of what the generator lays, one letter a voxel; G grass, S stone, N snow, D sand, T terracotta, V gravel, M mud, I ice, C coarse dirt. */
    private static final String[] MIXED = {
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGSGGGGGGGGGGNG",
            "GGGGGGGGGDDDGGGG",
            "GGGGGSSSSDDDDGGG",
            "GGGGGSSSSDDVDGGG",
            "GGGGGSSNSDDDDGGG",
            "GGGGGSSSSGGGGGGG",
            "GGTTTGGGGGGGGMMM",
            "GGTTSTGGGGGGGMMM",
            "GGTTTTGGGGGGGGMG",
            "GGGGGGGGCCCGGGGG",
            "GGGGGGGGCGCGGGGG",
            "GIIIGGGGCCCGGGGG",
            "GIIIGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG"};
    /** What {@link #MIXED} came out as on bc8266a8, before built blocks were exempted: the evening of every ground block. */
    private static final String[] MIXED_EVENED = {
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGDDDGGGG",
            "GGGGGGSSSDDDDGGG",
            "GGGGGSSSSDDDDGGG",
            "GGGGGSSSSDDDGGGG",
            "GGGGGSSSGGGGGGGG",
            "GGGTTGGGGGGGGGMM",
            "GGGTTGGGGGGGGGMM",
            "GGGTTGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGCGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG"};

    @Test void naturalGroundIsEvenedExactlyAsBeforeAtEveryLevel() {
        BlockState[] ground = parse(MIXED);
        for (int level : new int[] {1, 2, 4}) {
            FarMesher.Job job = new FarMesher.Job(1, 1, level, 0, 0, 0, 0, new LevelChunkSection[] {section(ground)}, new char[256], null, null,
                    null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
            int[] rows = new int[256];
            for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
            BlockState[] cover = FarMesher.evenCover(job, rows);
            assertNotNull(cover);
            assertEquals(String.join("\n", MIXED_EVENED), String.join("\n", render(cover)), "level " + level);
        }
    }

    @Test void aBuiltVoxelAtLevelTwoIsStillEvenedToTheGroundAroundIt() {
        // From level 2 up every ground block takes part, built or not, as before the exemption; it is left for later.
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState[] ground = new BlockState[256];
        java.util.Arrays.fill(ground, stone);
        ground[7 * 16 + 7] = Blocks.RED_WOOL.defaultBlockState();
        assertEquals(stone, evenCover(2, ground)[7 * 16 + 7], "the wool should be evened to stone at level 2");
        assertEquals(stone, evenCover(4, ground)[7 * 16 + 7], "the wool should be evened to stone at level 4");
        assertNull(evenCover(1, ground)[7 * 16 + 7], "level 1 keeps the wool");
    }

    /** Planks at the foot of a cliff take the look of the meadow beside them, and then not that of the cliff. */
    @Test void whatIsBuiltIsToldFromTheGroundBeforeAnythingIsEvened() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), rock = Blocks.STONE.defaultBlockState();
        BlockState[] ground = new BlockState[256];
        for (int cell = 0; cell < 256; cell++) ground[cell] = cell >> 4 < 6 ? rock : grass;
        int planks = 5 * 16 + 5;
        ground[planks] = Blocks.OAK_PLANKS.defaultBlockState();
        LevelChunkSection section = section(ground);
        for (int cell = 0; cell < 6 * 16; cell++) if (cell != planks) for (int y = 1; y <= 3; y++) section.setBlockState(cell & 15, y, cell >> 4, rock, false);
        section.recalcBlockCounts();
        for (int level : new int[] {2, 3, 5}) for (BlockState[] cover : both(level, section, new char[256]))
            assertEquals(grass, cover[planks], "level " + level);
    }

    /** A statue on a pedestal in a walled yard, a voxel wide, and beside it the same block lying on the yard. */
    @Test void whatStandsHighOverTheGroundRoundItKeepsItsOwnMaterial() {
        BlockState yard = Blocks.STONE_BRICKS.defaultBlockState(), statue = Blocks.WAXED_OXIDIZED_COPPER.defaultBlockState();
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), stone = Blocks.STONE.defaultBlockState();
        int tall = 4 * 16 + 4, flat = 11 * 16 + 11, rock = 4 * 16 + 11;
        for (int level : new int[] {2, 3, 5}) {
            BlockState[] ground = new BlockState[256];
            java.util.Arrays.fill(ground, yard);
            ground[tall] = ground[flat] = statue;
            LevelChunkSection section = section(ground);
            for (int y = 1; y <= 3; y++) section.setBlockState(4, y, 4, statue, false);
            section.recalcBlockCounts();
            for (BlockState[] cover : both(level, section, new char[256])) {
                assertEquals(statue, cover[tall], "a statue three voxels over the yard, at level " + level);
                assertEquals(yard, cover[flat], "one that lies in the yard is still a speck, at level " + level);
            }
            // One voxel up, but hanging down all but two blocks of it: about level with the yard again, as a road on a slope is.
            section = section(ground);
            section.setBlockState(4, 1, 4, statue, false);
            section.recalcBlockCounts();
            char[] drops = new char[256];
            for (BlockState[] cover : both(level, section, drops)) assertEquals(statue, cover[tall], "level " + level);
            drops[tall] = (char) ((Far.DROP_UNIT << level) - 2 * Far.DROP_UNIT);
            for (BlockState[] cover : both(level, section, drops)) assertEquals(yard, cover[tall], "level " + level);
            // Natural ground is evened as before, however steep.
            java.util.Arrays.fill(ground, grass);
            ground[rock] = stone;
            section = section(ground);
            for (int y = 1; y <= 3; y++) section.setBlockState(11, y, 4, stone, false);
            section.recalcBlockCounts();
            for (BlockState[] cover : both(level, section, new char[256])) assertEquals(grass, cover[rock], "level " + level);
        }
    }

    /** Houses of one storey, a voxel each, on paving, in a yard and round a yard: lower than a coarse voxel, and no specks all the same. */
    @Test void aLowRoofKeepsItsColourOverTheStreetAndAYardBetweenRoofs() {
        BlockState paving = Blocks.SMOOTH_STONE.defaultBlockState(), grass = Blocks.GRASS_BLOCK.defaultBlockState(), planks = Blocks.OAK_PLANKS.defaultBlockState();
        int house = 4 * 16 + 4, edge = 9 * 16, speck = 11 * 16 + 11;
        // Mud and terracotta count as natural ground, and make roofs as well.
        for (Block roof : new Block[] {Blocks.BRICKS, Blocks.PACKED_MUD, Blocks.WHITE_TERRACOTTA}) for (int level : new int[] {2, 3, 4}) for (int storey : new int[] {3, 4}) {
            if (level == 4 && storey == 3) continue; // under a quarter of a voxel
            BlockState tiles = roof.defaultBlockState();
            BlockState[] ground = new BlockState[256];
            int[] height = new int[256];
            java.util.Arrays.fill(ground, paving);
            ground[house] = ground[edge] = ground[speck] = tiles;
            height[house] = height[edge] = storey;
            for (BlockState[] cover : at(level, ground, height)) {
                assertEquals(tiles, cover[house], roof + " at level " + level);
                assertEquals(tiles, cover[edge], roof + " at the column's edge, level " + level);
                assertEquals(paving, cover[speck], roof + " lying in the paving, level " + level);
                assertEquals(paving, cover[house + 1]);
            }
            if (FarMesher.natural(tiles)) continue; // against grass that is one natural ground over another
            java.util.Arrays.fill(ground, tiles);
            java.util.Arrays.fill(height, storey);
            ground[house] = ground[speck] = grass;
            height[house] = 0;
            for (BlockState[] cover : at(level, ground, height)) {
                assertEquals(grass, cover[house], "a yard among " + roof + " at level " + level);
                assertEquals(tiles, cover[speck], "a green roof is a speck, level " + level);
            }
        }
        // In the grass it is the same for what is built.
        BlockState[] ground = new BlockState[256];
        int[] height = new int[256];
        java.util.Arrays.fill(ground, grass);
        ground[house] = ground[speck] = planks;
        height[house] = 4;
        for (BlockState[] cover : at(3, ground, height)) { assertEquals(planks, cover[house]); assertEquals(grass, cover[speck]); }
        for (BlockState[] cover : at(5, ground, height)) assertEquals(grass, cover[house], "over 32 blocks ground varies by more than a storey");
    }

    /** What the evening is for stays: specks of natural ground go however steep it is, and so do those of a road up a slope. */
    @Test void aSlopeIsNoStorey() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), stone = Blocks.STONE.defaultBlockState(), gravel = Blocks.GRAVEL.defaultBlockState(), cobble = Blocks.COBBLESTONE.defaultBlockState();
        int road = 7 * 16 + 7, ledge = 3 * 16 + 10, hollow = 11 * 16 + 4;
        for (int level : new int[] {2, 3, 4, 5}) for (int[] rise : new int[][] {{1, 0}, {0, 1}, {1, 1}}) {
            // As steep as a stair of half blocks.
            int step = (1 << level) / 2;
            BlockState[] ground = new BlockState[256];
            int[] height = new int[256];
            for (int cell = 0; cell < 256; cell++) { ground[cell] = grass; height[cell] = step * (rise[0] * (cell & 15) + rise[1] * (cell >> 4)); }
            ground[road] = cobble;
            ground[ledge] = stone;
            height[ledge] += 2 << level;
            ground[hollow] = gravel;
            height[hollow] = Math.max(0, height[hollow] - (2 << level));
            for (BlockState[] cover : at(level, ground, height)) for (int cell : new int[] {road, ledge, hollow}) assertEquals(grass, cover[cell], "level " + level + ", cell " + cell);
        }
    }

    /** What a yard shows after the first pass does not make a roof of mud in it, which counts as natural ground, lie on natural ground. */
    @Test void aRoofOverASmallYardOutlastsBothPasses() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), paving = Blocks.SMOOTH_STONE.defaultBlockState(), mud = Blocks.PACKED_MUD.defaultBlockState();
        for (int level : new int[] {3, 4}) for (int roof : new int[] {7 * 16 + 7, 1 * 16 + 1, 14 * 16 + 14}) {
            BlockState[] ground = new BlockState[256];
            int[] height = new int[256];
            java.util.Arrays.fill(ground, grass);
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) ground[roof + dz * 16 + dx] = paving;
            ground[roof] = mud;
            height[roof] = 4;
            for (BlockState[] cover : at(level, ground, height)) assertEquals(mud, cover[roof], "level " + level + ", cell " + roof);
        }
    }

    /** With two blocks nothing is ever a draw, so a town turned round has to come out as the same town turned round. */
    @Test void aTownComesOutTheSameWhicheverWayItIsTurned() {
        java.util.Random random = new java.util.Random(7);
        BlockState[][] pairs = {{Blocks.PACKED_MUD.defaultBlockState(), Blocks.SMOOTH_STONE.defaultBlockState()}, {Blocks.BRICKS.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState()},
                {Blocks.BRICKS.defaultBlockState(), Blocks.SMOOTH_STONE.defaultBlockState()}};
        for (int town = 0; town < 60; town++) for (BlockState[] pair : pairs) {
            BlockState[] ground = new BlockState[256];
            int[] height = new int[256];
            for (int cell = 0; cell < 256; cell++) {
                boolean house = random.nextInt(3) == 0;
                ground[cell] = pair[house ? 0 : 1];
                height[cell] = house ? random.nextInt(3) * 2 : 0;
            }
            for (int turn = 1; turn < 4; turn++) {
                BlockState[] turned = new BlockState[256];
                int[] high = new int[256];
                for (int cell = 0; cell < 256; cell++) { turned[turn(cell, turn)] = ground[cell]; high[turn(cell, turn)] = height[cell]; }
                var plain = at(3, ground, height);
                var round = at(3, turned, high);
                for (int i = 0; i < 2; i++) for (int cell = 0; cell < 256; cell++)
                    assertEquals(plain.get(i)[cell], round.get(i)[turn(cell, turn)], "town " + town + " turned " + 90 * turn + " degrees, cell " + cell);
            }
        }
    }

    private static int turn(int cell, int quarters) {
        for (int i = 0; i < quarters; i++) cell = (cell & 15) << 4 | 15 - (cell >> 4);
        return cell;
    }

    /** Five of its neighbours are a terrace's height below, which alone keeps them out of the count; they are not taken off it a second time. */
    @Test void aSpeckAtTheCornerOfATerraceGoes() {
        BlockState paving = Blocks.SMOOTH_STONE.defaultBlockState(), brick = Blocks.BRICKS.defaultBlockState();
        for (int level : new int[] {2, 3}) {
            BlockState[] ground = new BlockState[256];
            int[] height = new int[256];
            java.util.Arrays.fill(ground, paving);
            for (int z = 5; z < 11; z++) for (int x = 5; x < 11; x++) height[z * 16 + x] = 8;
            int[] corners = {5 * 16 + 5, 5 * 16 + 10, 10 * 16 + 5, 10 * 16 + 10};
            for (int corner : corners) ground[corner] = brick;
            for (BlockState[] cover : at(level, ground, height)) for (int corner : corners) assertEquals(paving, cover[corner], "level " + level + ", cell " + corner);
        }
    }

    /** Where a column ends its neighbours' ground says whether there is a slope, and nothing else. Without them it goes on as it came. */
    @Test void aSlopeIsNoStoreyAtTheEdgeOfAColumnEither() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), cobble = Blocks.COBBLESTONE.defaultBlockState();
        int[] edges = {0, 7, 15, 7 * 16, 7 * 16 + 15, 15 * 16, 15 * 16 + 7, 15 * 16 + 15};
        // Some three in ten, and a storey from one voxel to the next.
        for (int[] steep : new int[][] {{3, 3}, {4, 5}, {5, 10}}) for (int[] rise : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}}) for (int speck : edges) for (boolean known : new boolean[] {true, false})
            for (BlockState[] cover : among(steep[0], (x, z) -> x == (speck & 15) && z == speck >> 4 ? cobble : grass, (x, z) -> steep[1] * (rise[0] * x + rise[1] * z), known))
                assertEquals(grass, cover[speck], "level " + steep[0] + ", rising " + rise[0] + " " + rise[1] + ", cell " + speck + ", neighbours " + known);
    }

    /** On level streets a low roof keeps its colour at the edges and corners of a column too. */
    @Test void aLowRoofKeepsItsColourAtTheEdgeOfAColumn() {
        BlockState paving = Blocks.SMOOTH_STONE.defaultBlockState(), tiles = Blocks.BRICKS.defaultBlockState();
        for (int level : new int[] {3, 4}) for (boolean known : new boolean[] {true, false}) for (int roof : new int[] {0, 7, 15, 7 * 16, 7 * 16 + 15, 15 * 16, 15 * 16 + 7, 15 * 16 + 15}) {
            for (BlockState[] cover : among(level, (x, z) -> x == (roof & 15) && z == roof >> 4 ? tiles : paving, (x, z) -> x == (roof & 15) && z == roof >> 4 ? 4 : 0, known))
                assertEquals(tiles, cover[roof], "level " + level + ", cell " + roof + ", neighbours " + known);
        }
    }

    /** On level ground a house at the edge looks the same before the columns beside it come as after. */
    @Test void aTownOnLevelGroundDoesNotChangeWhenItsNeighboursCome() {
        BlockState paving = Blocks.SMOOTH_STONE.defaultBlockState(), tiles = Blocks.BRICKS.defaultBlockState();
        for (int town = 0; town < 60; town++) {
            int seed = town, houses = 4 + town % 3 * 6;
            java.util.function.IntBinaryOperator height = (x, z) -> {
                var random = new java.util.Random((seed * 31L + x * 7919L + z * 104729L) * 0x9E3779B97F4A7C15L);
                return random.nextInt(houses) == 0 ? 3 + random.nextInt(4) : 0;
            };
            Blocks2D ground = (x, z) -> height.applyAsInt(x, z) > 0 ? tiles : paving;
            var alone = among(3, ground, height, false);
            var among = among(3, ground, height, true);
            for (int i = 0; i < 2; i++) for (int cell = 0; cell < 256; cell++) {
                assertEquals(among.get(i)[cell], alone.get(i)[cell], "town " + town + ", cell " + cell);
                if (ground.at(cell & 15, cell >> 4) == tiles) assertEquals(tiles, alone.get(i)[cell], "town " + town + ", roof " + cell);
            }
        }
    }

    /** What a voxel column holds: ground that ends at {@code top}, in {@link Far#DROP_UNIT}, and what lies on it, water so deep or a tree top. */
    private record Spot(BlockState ground, int top, BlockState above, int depth) {
        Spot(BlockState ground, int blocks) { this(ground, blocks * Far.DROP_UNIT, null, 0); }
    }

    /**
     * Something 16 blocks high with a wall of four paving stones 20 high round three of its sides, and the spots all along its west. What it shows
     * comes out the same in the middle of a column as at each of its edges, with the west in the next column.
     */
    private static void sameAtTheEdge(String what, BlockState own, BlockState shown, Spot west) {
        BlockState paving = Blocks.SMOOTH_STONE.defaultBlockState();
        Spot street = new Spot(paving, 16), wall = new Spot(paving, 20), middle = new Spot(own, 16);
        for (int turn = 0; turn < 4; turn++) for (int at : new int[] {8 * 16 + 8, turn(8 * 16, turn)}) for (String sent : List.of("sections", "runs", "runs and edits")) {
            int quarters = turn;
            java.util.function.IntFunction<java.util.function.IntFunction<Spot>> spots = x -> z -> {
                int dx = x - (at & 15), dz = z - (at >> 4);
                for (int i = quarters; i < 4; i++) { int was = dx; dx = -dz; dz = was; }
                if (dx < 0) return west;
                return dx > 1 || Math.abs(dz) > 1 ? street : dz != 0 ? wall : dx == 0 ? middle : street;
            };
            FarMesher.Side here = column(spots, 0, 0, sent.equals("sections") ? sent : "runs");
            FarMesher.Side[] sides = {column(spots, 0, -16, sent), column(spots, 0, 16, sent), column(spots, -16, 0, sent), column(spots, 16, 0, sent)};
            FarMesher.Job job = new FarMesher.Job(1, 1, 3, 0, 0, 0, 0, here.sections(), here.drops(), sides, null, null, false, new FarLooks(), new FarFaces(), null,
                    new float[6], new float[4], here.packet(), Integer.MAX_VALUE, false, here.depths());
            int[] rows = new int[256];
            for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
            String where = what + ", cell " + at + ", turned " + 90 * turn + " degrees, sent as " + sent;
            assertEquals(shown, FarMesher.evenCover(job, rows)[at], where + ", the helper");
            assertEquals(shown, new FarColumnMesh(job).cover[at], where);
        }
    }

    /** One column of them at level 3, as sections or as the runs the server sends, with its water's depths, and with a block someone changed under the ground. */
    private static FarMesher.Side column(java.util.function.IntFunction<java.util.function.IntFunction<Spot>> spots, int x0, int z0, String sent) {
        LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
        char[] drops = new char[256];
        byte[] depths = new byte[256];
        int voxel = Far.DROP_UNIT << 3;
        for (int cell = 0; cell < 256; cell++) {
            Spot spot = spots.apply(x0 + (cell & 15)).apply(z0 + (cell >> 4));
            int row = (spot.top - 1) / voxel;
            for (int y = 0; y <= row; y++) section.setBlockState(cell & 15, y, cell >> 4, spot.ground, false);
            if (spot.above != null) section.setBlockState(cell & 15, row + 1, cell >> 4, spot.above, false);
            drops[cell] = (char) ((row + 1) * voxel - spot.top);
            depths[cell] = (byte) spot.depth;
        }
        section.recalcBlockCounts();
        LevelChunkSection[] sections = {section};
        if (sent.equals("sections")) return new FarMesher.Side(sections, 0, drops);
        var packet = java.util.Objects.requireNonNull(io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.fromDense(3, 0, sections, drops));
        if (!sent.equals("runs")) packet = packet.withEdits(0, 1, List.of(new io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Edit(5, 0, 5, Blocks.GOLD_BLOCK.defaultBlockState())));
        return new FarMesher.Side(null, 0, drops, packet, null, depths);
    }

    /** A bed lies as low by its voxels past the edge as inside, where the cover has always gone by those, though the mesh draws it where it is. */
    @Test void shallowWaterPastTheEdgeCountsAsItDoesInside() {
        var fluids = BuiltInRegistries.FLUID;
        var before = fluids.getTags().collect(java.util.stream.Collectors.toMap(tag -> tag.getFirst(), tag -> tag.getSecond().stream().toList()));
        var tags = new java.util.HashMap<>(before);
        tags.put(net.minecraft.tags.FluidTags.WATER, List.of(fluids.wrapAsHolder(net.minecraft.world.level.material.Fluids.WATER)));
        fluids.bindTags(tags);
        try {
            // A block of water over sand, whose voxel ends eight blocks further down.
            Spot bed = new Spot(Blocks.SAND.defaultBlockState(), 8 * Far.DROP_UNIT - Math.round((1 - Far.WATER_SURFACE) * Far.DROP_UNIT), Blocks.WATER.defaultBlockState(), 1);
            var sea = column(x -> z -> bed, 0, 0, "runs");
            assertEquals(15 * Far.DROP_UNIT, FarMesher.floor(sea.packet(), sea.drops(), sea.depths(), 0, 0, Far.DROP_UNIT << 3), "where the bed is drawn");
            sameAtTheEdge("beside water", Blocks.BRICKS.defaultBlockState(), Blocks.SMOOTH_STONE.defaultBlockState(), bed);
        } finally {
            fluids.bindTags(before);
        }
    }

    /** One natural ground over another is no storey, nor does ground under a tree top have a say, past the edge as inside. */
    @Test void naturalGroundPastTheEdgeCountsAsItDoesInside() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), brick = Blocks.BRICKS.defaultBlockState();
        sameAtTheEdge("over sand", grass, grass, new Spot(Blocks.SAND.defaultBlockState(), 12));
        sameAtTheEdge("over bricks", grass, Blocks.SMOOTH_STONE.defaultBlockState(), new Spot(brick, 12));
        sameAtTheEdge("beside trees", brick, brick, new Spot(Blocks.STONE.defaultBlockState(), 8 * Far.DROP_UNIT, Blocks.JUNGLE_LEAVES.defaultBlockState(), 0));
    }

    private interface Blocks2D { BlockState at(int x, int z); }

    /** One column of a wider ground, with its four neighbours or without. Heights are in blocks and may be below zero. */
    private static List<BlockState[]> among(int level, Blocks2D ground, java.util.function.IntBinaryOperator height, boolean known) {
        FarMesher.Side own = piece(level, ground, height, 0, 0);
        FarMesher.Side[] sides = !known ? null : new FarMesher.Side[] {piece(level, ground, height, 0, -16), piece(level, ground, height, 0, 16), piece(level, ground, height, -16, 0), piece(level, ground, height, 16, 0)};
        FarMesher.Job job = new FarMesher.Job(1, 1, level, 0, 0, 0, own.bottom(), own.sections(), own.drops(), sides, null,
                null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
        int[] rows = new int[256];
        for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
        return List.of(FarMesher.evenCover(job, rows), new FarColumnMesh(job).cover);
    }

    private static FarMesher.Side piece(int level, Blocks2D ground, java.util.function.IntBinaryOperator height, int x0, int z0) {
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int cell = 0; cell < 256; cell++) {
            int h = height.applyAsInt(x0 + (cell & 15), z0 + (cell >> 4));
            low = Math.min(low, h);
            high = Math.max(high, h);
        }
        int bottom = low >> level + 4;
        LevelChunkSection[] sections = new LevelChunkSection[(high >> level + 4) - bottom + 1];
        for (int i = 0; i < sections.length; i++) sections[i] = new LevelChunkSection(SurfacePacketFixtures.biomes());
        char[] drops = new char[256];
        for (int cell = 0; cell < 256; cell++) {
            int x = x0 + (cell & 15), z = z0 + (cell >> 4), h = height.applyAsInt(x, z), row = (h >> level) - bottom * 16;
            for (int y = 0; y <= row; y++) sections[y >> 4].setBlockState(cell & 15, y & 15, cell >> 4, ground.at(x, z), false);
            drops[cell] = (char) ((((h >> level) + 1 << level) - 1 - h) * Far.DROP_UNIT);
        }
        for (LevelChunkSection section : sections) section.recalcBlockCounts();
        return new FarMesher.Side(sections, bottom, drops);
    }

    /** A column whose ground ends this many blocks over its foot, through the helper and the mesh. */
    private static List<BlockState[]> at(int level, BlockState[] ground, int[] height) {
        LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
        char[] drops = new char[256];
        for (int cell = 0; cell < 256; cell++) {
            int row = height[cell] >> level;
            for (int y = 0; y <= row; y++) section.setBlockState(cell & 15, y, cell >> 4, ground[cell], false);
            drops[cell] = (char) (((row + 1 << level) - 1 - height[cell]) * Far.DROP_UNIT);
        }
        section.recalcBlockCounts();
        return both(level, section, drops);
    }

    /** What the helper gives, and the mesh itself. */
    private static List<BlockState[]> both(int level, LevelChunkSection section, char[] drops) {
        FarMesher.Job job = new FarMesher.Job(1, 1, level, 0, 0, 0, 0, new LevelChunkSection[] {section}, drops, null, null,
                null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
        int[] rows = new int[256];
        for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
        return List.of(FarMesher.evenCover(job, rows), new FarColumnMesh(job).cover);
    }

    /** Grass and stone with generated blocks that are not natural ground: pumpkins, bone, cobblestone. */
    private static final String[] SPECKLED = {
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGPGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGKKGGGGGG",
            "GGGGGGGGKKGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGBGGG",
            "GGGGGGGGGGGGGGGG",
            "SSSSSSGGGGGGGGGG",
            "SSSSSSGGGGGGGGGG",
            "SSBSSSGGGGGGGGGG",
            "SSSSSSGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG"};
    /** What {@link #SPECKLED} comes out as at level 2 and up, as it did on main: the specks are gone. */
    private static final String[] SPECKLED_EVENED = {
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG",
            "SSSSSGGGGGGGGGGG",
            "SSSSSSGGGGGGGGGG",
            "SSSSSSGGGGGGGGGG",
            "SSSSSGGGGGGGGGGG",
            "GGGGGGGGGGGGGGGG"};

    @Test void generatedBlocksThatAreNotNaturalAreEvenedAtLevelTwoAsBefore() {
        BlockState[] ground = parse(SPECKLED);
        for (int level : new int[] {2, 3, 5})
            assertEquals(String.join("\n", SPECKLED_EVENED), String.join("\n", render(evenCover(level, ground))), "level " + level);
        String[] one = render(evenCover(1, ground));
        assertEquals('.', one[2].charAt(3), "level 1 keeps the pumpkin");
        assertEquals('.', one[5].charAt(8), "level 1 keeps the cobblestone");
        assertEquals('.', one[6].charAt(9), "level 1 keeps the cobblestone");
        assertEquals('.', one[9].charAt(12), "level 1 keeps the bone");
        assertEquals('.', one[13].charAt(2), "level 1 keeps the bone among the stone");
        assertEquals('G', one[2].charAt(4));
    }

    private static BlockState[] evenCover(int level, BlockState[] ground) {
        FarMesher.Job job = new FarMesher.Job(1, 1, level, 0, 0, 0, 0, new LevelChunkSection[] {section(ground)}, new char[256], null, null,
                null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
        int[] rows = new int[256];
        for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
        BlockState[] cover = FarMesher.evenCover(job, rows);
        assertNotNull(cover);
        return cover;
    }

    @Test void everyBlockTheGeneratorLaysAsGroundIsNatural() {
        for (var ground : io.earthplatform.geography.globe.GroundPalette.Ground.values()) {
            Block block = BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.withDefaultNamespace(ground.id()));
            assertTrue(FarMesher.natural(block.defaultBlockState()), ground.id());
        }
        for (Block block : List.of(Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.PODZOL, Blocks.MUD, Blocks.MOSS_BLOCK, Blocks.CLAY, Blocks.SNOW_BLOCK,
                Blocks.POWDER_SNOW, Blocks.ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.BLACKSTONE, Blocks.GRANITE, Blocks.GREEN_TERRACOTTA,
                Blocks.CYAN_TERRACOTTA, Blocks.PINK_TERRACOTTA, Blocks.PURPLE_TERRACOTTA, Blocks.RED_MUSHROOM_BLOCK, Blocks.BROWN_MUSHROOM_BLOCK))
            assertTrue(FarMesher.natural(block.defaultBlockState()), block.getDescriptionId());
        for (Block block : List.of(Blocks.RED_WOOL, Blocks.OAK_PLANKS, Blocks.BRICKS, Blocks.WHITE_CONCRETE, Blocks.GLASS, Blocks.COBBLESTONE,
                Blocks.STONE_BRICKS, Blocks.GOLD_BLOCK, Blocks.WHITE_GLAZED_TERRACOTTA))
            assertFalse(FarMesher.natural(block.defaultBlockState()), block.getDescriptionId());
    }

    private static BlockState[] parse(String[] rows) {
        BlockState[] ground = new BlockState[256];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) ground[z * 16 + x] = switch (rows[z].charAt(x)) {
            case 'G' -> Blocks.GRASS_BLOCK.defaultBlockState();
            case 'S' -> Blocks.STONE.defaultBlockState();
            case 'N' -> Blocks.SNOW_BLOCK.defaultBlockState();
            case 'D' -> Blocks.SAND.defaultBlockState();
            case 'T' -> Blocks.TERRACOTTA.defaultBlockState();
            case 'V' -> Blocks.GRAVEL.defaultBlockState();
            case 'M' -> Blocks.MUD.defaultBlockState();
            case 'I' -> Blocks.PACKED_ICE.defaultBlockState();
            case 'C' -> Blocks.COARSE_DIRT.defaultBlockState();
            case 'W' -> Blocks.RED_WOOL.defaultBlockState();
            case 'P' -> Blocks.PUMPKIN.defaultBlockState();
            case 'B' -> Blocks.BONE_BLOCK.defaultBlockState();
            case 'K' -> Blocks.COBBLESTONE.defaultBlockState();
            default -> throw new IllegalArgumentException(rows[z]);
        };
        return ground;
    }

    private static String[] render(BlockState[] cover) {
        String[] rows = new String[16];
        for (int z = 0; z < 16; z++) {
            StringBuilder row = new StringBuilder();
            for (int x = 0; x < 16; x++) {
                BlockState state = cover[z * 16 + x];
                row.append(state == null ? '.' : state.is(Blocks.GRASS_BLOCK) ? 'G' : state.is(Blocks.STONE) ? 'S' : state.is(Blocks.SNOW_BLOCK) ? 'N'
                        : state.is(Blocks.SAND) ? 'D' : state.is(Blocks.TERRACOTTA) ? 'T' : state.is(Blocks.GRAVEL) ? 'V' : state.is(Blocks.MUD) ? 'M'
                        : state.is(Blocks.PACKED_ICE) ? 'I' : state.is(Blocks.COARSE_DIRT) ? 'C' : '?');
            }
            rows[z] = row.toString();
        }
        return rows;
    }

    /** A 16 by 16 level 1 column of {@code ground} one voxel deep, with {@code speck} (if any) at voxel 7, 7. */
    private static FarMesher.Job levelOne(BlockState speck, BlockState ground) {
        BlockState[] cells = new BlockState[256];
        for (int cell = 0; cell < 256; cell++) cells[cell] = speck != null && cell == 7 * 16 + 7 ? speck : ground;
        return levelOne(cells);
    }

    /** A 16 by 16 level 1 column one voxel deep, a block a voxel, null for none. */
    private static FarMesher.Job levelOne(BlockState[] cells) {
        return new FarMesher.Job(1, 1, 1, 0, 0, 0, 0, new LevelChunkSection[] {section(cells)}, new char[256], null, null,
                null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
    }

    private static LevelChunkSection section(BlockState[] cells) {
        LevelChunkSection section = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
            if (cells[z * 16 + x] != null) section.setBlockState(x, 0, z, cells[z * 16 + x], false);
        section.recalcBlockCounts();
        return section;
    }
}
