package io.earthplatform.minecraft.cubic.earth;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityCurb.*;
import static io.earthplatform.minecraft.cubic.earth.CityGradeTrim.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class CityCurbSolverTest {
    @BeforeAll static void bootstrap() { CityPodiumTest.bootstrap(); }

    private static final Direction[] AXES = {Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH};

    private record Result(int y, byte step) {}

    // Build each result from its owning chunk. Both orientations of the tangent
    // are needed because the distant landing can be on either side of a tread.
    private static final class Street {
        final Map<BlockPos, Input> chunks = new HashMap<>();
        final BlockPos origin;
        final Direction u, v;

        Street(int x, int z, Direction u, Direction v) {
            origin = new BlockPos(x, 0, z);
            this.u = u;
            this.v = v;
            driver(0, 0, 72, 70);
        }

        BlockPos at(int a, int b) { return origin.relative(u, a).relative(v, b); }

        Input chunk(BlockPos p) {
            return chunks.computeIfAbsent(new BlockPos(p.getX() & ~15, 0, p.getZ() & ~15), k -> {
                var c = new Input(k.getX(), k.getZ(), CityPlan.EMPTY, CityPodiumTest.FLAT);
                for (int i = 0; i < 256; i++) {
                    c.kind[i] = STREET;
                    c.height[i] = c.floor[i] = 70;
                    c.role[i] = DRIVER;
                    c.curb[i] = SAFE | FIXED | ELIGIBLE;
                }
                return c;
            });
        }

        int index(BlockPos p) { return (p.getX() & 15) + 16 * (p.getZ() & 15); }

        void put(int x, int z, int h, int f, byte role, int flags, int moves) {
            BlockPos p = at(x, z);
            Input c = chunk(p);
            int i = index(p);
            c.height[i] = h;
            c.floor[i] = f;
            c.kind[i] = role == 0 ? DRY : STREET;
            c.role[i] = role;
            c.curb[i] = (byte)flags;
            c.moves[i] = (byte)moves;
        }

        void driver(int x, int z, int h, int f) { put(x, z, h, f, DRIVER, SAFE | ELIGIBLE, 0); }
        void walk(int x, int z, int h) { put(x, z, h, 70, VERGE, SAFE | SIDE | ELIGIBLE, 0); }
        void level(int x, int z, int h) { put(x, z, h, h, VERGE, SAFE | SIDE | ELIGIBLE | FIXED, 0); }

        void corner() {
            walk(1, 0, 72);
            walk(0, 1, 71);
            walk(1, 1, 72);
            level(2, 1, 71);
            level(1, 2, 71);
        }

        Result result(int x, int z) {
            BlockPos p = at(x, z);
            int i = index(p);
            var inputs = new Inputs(chunk(p), (dx, dz) -> {
                assertTrue(Math.abs(dx) <= 1 && Math.abs(dz) <= 1);
                return chunk(p.offset(16*dx, 0, 16*dz));
            });
            var g = CityGradeTrim.solve(inputs);
            return new Result(g.grade(i), g.halfStep(i, inputs));
        }
    }

    @Test void lastEighthNeedsTwoSupportingDriversAndNoHigherOrLowerDriver() {
        var s = new Street(8, 8, Direction.EAST, Direction.SOUTH);
        assertEquals(new Result(70, (byte)0), s.result(0, 0));
        s.level(-1, 0, 70);
        s.level(0, -1, 70);
        assertEquals(70, s.result(0, 0).y);
        s.level(0, 1, 70);
        assertEquals(71, s.result(0, 0).y);
        s.driver(0, 1, 71, 71);
        assertEquals(71, s.result(0, 0).y);
        s.driver(0, 1, 69, 69);
        assertEquals(70, s.result(0, 0).y); // Ordinary R6 gets there without a tag.
        s.driver(0, 1, 70, 70);
        s.put(1, 0, 70, 69, DRIVER, 0, LOWER);
        assertEquals(70, s.result(0, 0).y); // Frozen H and original role.
        s.put(1, 0, 70, 70, DRIVER, BLOCK_ARM, 0);
        assertEquals(71, s.result(0, 0).y);
        s.driver(1, 0, 70, 70);
        s.walk(0, -1, 71);
        assertEquals(new Result(71, SLAB), s.result(0, -1));
        s.level(0, -2, 69);
        assertEquals(70, s.result(0, 0).y);
        assertEquals(new Result(70, (byte)0), s.result(0, -1));
        s.put(0, -2, 70, 70, VERGE, 0, 0);
        assertEquals(71, s.result(0, 0).y);
        s.level(0, -2, 70);
        assertEquals(70, s.result(0, 0).y);
        // At B3 the outer sidewalk is still at 72. It reaches 71 at B4,
        // too late to authorize a cut even though the final surface looks safe.
        for (int i = 2; i <= 5; i++) s.walk(0, -i, 70 + i);
        assertEquals(71, s.result(0, 0).y);
        assertEquals(71, s.result(0, -2).y);
        s.level(0, -5, 70);
        assertEquals(70, s.result(0, 0).y);
    }

    @Test void exactlyOneEighthAndNotTwoOrAnEarlierWholeBlock() {
        var s = new Street(8, 8, Direction.EAST, Direction.SOUTH);
        for (var d : AXES) {
            int x = d.getStepX(), z = d.getStepZ();
            s.driver(x, z, 71, 70);
            s.level(x*2, z*2, 69);
        }
        // All four drivers fall to 70, but the desired slope is below the floor.
        assertEquals(70, s.result(0, 0).y);
        for (var d : AXES) {
            int x = d.getStepX(), z = d.getStepZ();
            s.level(x*2, z*2, 70);
            s.put(x, z, 70, 70, DRIVER, SAFE, 0);
        }
        s.driver(0, 0, 72, 69);
        assertEquals(71, s.result(0, 0).y);
        s.driver(0, 0, 72, 70);
        assertEquals(70, s.result(0, 0).y);
        s.driver(0, 0, 72, 71);
        assertEquals(71, s.result(0, 0).y);
    }

    @Test void ordinaryTreadsRequireOneBestLandingAndUseOriginalLiftEvidence() {
        var s = new Street(0, -1, Direction.EAST, Direction.SOUTH);
        s.walk(0, 0, 72);
        s.level(1, 0, 71);
        s.level(0, 1, 71);
        assertEquals(SLAB, s.result(0, 0).step);
        s.put(1, 1, 71, 71, PATH, 0, LIFT);
        assertEquals(0, s.result(0, 0).step);
        s.level(0, -1, 70);
        assertEquals(2, s.result(0, 0).step);
        s.put(1, 1, 71, 71, PATH, 0, 0);
        assertEquals(SLAB, s.result(0, 0).step);
        s.walk(1, 1, 72); // Separately queued through neither arm.
        assertEquals(2, s.result(0, 0).step);
        s.walk(1, 0, 72);
        assertEquals(SLAB, s.result(0, 0).step);
    }

    @Test void rotatedAndReflectedGuardsAndRequiredJumpsAcrossFourChunkAndProfileCorners() {
        for (var u : AXES) for (var v : AXES) if (u.getAxis() != v.getAxis())
            for (int x : new int[]{-129,-128,-1,0,15,16}) for (int z : new int[]{-1,0,127,128}) {
                var s = new Street(x, z, u, v);
                s.driver(1, 1, 71, 71);
                assertEquals(71, s.result(0, 0).y);
                s.walk(1, 0, 72);
                s.level(1, 1, 71);
                assertEquals(71, s.result(0, 0).y);
                s.driver(1, 0, 70, 70);
                s.put(1, 1, 70, 70, PATH, 0, LIFT);
                assertEquals(71, s.result(0, 0).y);
                s.driver(1, 1, 70, 70);
                s.walk(1, 0, 71);
                s.put(2, 1, 72, 72, (byte)0, 0, 0);
                assertEquals(70, s.result(0, 0).y);
                checkJump(s, 0, u);
                s.corner();
                assertEquals(SLAB, s.result(1, 1).step);
                s.put(2, 2, 72, 72, (byte)0, 0, 0);
                assertEquals(70, s.result(0, 0).y);
                checkJump(s, 1, u.getAxis() == Direction.Axis.X ? u : v);
                s.level(1, 2, 70);
                checkJump(s, 1, u);
                s.put(1, 2, 72, 72, (byte)0, 0, 0);
                assertEquals(71, s.result(0, 0).y);
            }
    }

    @Test void outsideTreadPrefersBareBankAndRejectsTwoBareOrTwoHighStreets() {
        var s = new Street(-1, -1, Direction.EAST, Direction.SOUTH);
        s.corner();
        s.put(1, 2, 72, 71, (byte)0, BARE, 0);
        s.walk(2, 1, 72);
        // A held bank at 73 keeps both outward repairs at 72.
        s.level(2, 2, 73);
        assertEquals(70, s.result(0, 0).y);
        assertEquals(8, s.result(1, 1).step);
        s.put(2, 1, 72, 71, (byte)0, BARE, 0);
        assertEquals(71, s.result(0, 0).y);
        s.walk(2, 1, 72);
        s.walk(1, 2, 72);
        assertEquals(71, s.result(0, 0).y);
    }

    @Test void fixedStepsRotateAtSignedCornersWithTiesAndLiftedDiagonals() {
        for (var u : AXES) for (var v : AXES) if (u.getAxis() != v.getAxis()) {
            var s = new Street(u.getStepX()+v.getStepX() > 0 ? -1 : 0,
                    u.getStepZ()+v.getStepZ() > 0 ? 127 : 128, u, v);
            s.level(0,0,71);
            s.level(1,0,71);
            s.level(0,1,71);
            s.level(0,-1,70);
            int i = s.index(s.origin);
            var inputs = new Inputs(s.chunk(s.origin), (x,z) -> s.chunk(s.origin.offset(16*x,0,16*z)));
            int uBit = 1 << List.of(AXES).indexOf(u), vBit = 1 << List.of(AXES).indexOf(v);
            int lows = 15 ^ uBit ^ vBit;
            assertEquals(SLAB, fixed(inputs,i,lows));
            s.put(1,1,71,71,PATH,0,LIFT);
            assertEquals(uBit, fixed(inputs,i,lows));
            s.level(-1,0,70);
            assertEquals(0, fixed(inputs,i,lows));
            s.walk(1,1,72);
            assertEquals(0, fixed(inputs,i,lows)); // Always H, even if this repair would fall.
            s.level(1,1,71);
            s.put(1,0,71,71,VERGE,BLOCK_ARM | BLOCK_DIAGONAL,0);
            assertEquals(0, fixed(inputs,i,lows));
        }
    }

    @Test void noNinthRingAndOriginalFloorSurvivesTheWaterGuard() {
        var s = new Street(15,8,Direction.EAST,Direction.SOUTH);
        for (int i = 0; i < 12; i++) s.walk(i,0,72);
        // A one-block source below F pulls B8 to F only from ring eight.
        for (int distance : new int[]{9,8}) {
            s.level(distance,0,69);
            assertEquals(distance == 8 ? 70 : 71,s.result(0,0).y);
        }
        s = new Street(15,8,Direction.EAST,Direction.SOUTH);
        var q = s.at(1,0);
        var chunk = s.chunk(q);
        chunk.water[s.index(q)] = 71;
        chunk.curb[s.index(q)] = BLOCK_ARM | BLOCK_DIAGONAL;
        assertEquals(71,s.result(0,0).y);
        assertEquals(70,s.chunk(s.origin).floor[s.index(s.origin)]);
    }

    @Test void adjacentArmAndCornerBecomeAnInnerStairWithoutBlockingEitherJump() {
        for (var u : AXES) for (var v : AXES) if (u.getAxis() != v.getAxis()) {
            var s = new Street(-1,127,u,v);
            s.corner();
            s.level(2,1,70);
            s.level(2,2,72);
            s.level(2,-1,72);
            var blocks = new HashMap<BlockPos,BlockState>();
            var p = s.origin.atY(70);
            var arm = s.at(1,0).atY(71);
            var corner = s.at(1,1).atY(71);
            var bank = s.at(2,2).atY(72);
            var other = s.at(2,-1).atY(72);
            blocks.put(p,GRAY_CONCRETE.defaultBlockState());
            blocks.put(bank,GRASS_BLOCK.defaultBlockState());
            blocks.put(other,GRASS_BLOCK.defaultBlockState());
            blocks.put(arm,state(POLISHED_ANDESITE,s.result(1,0).step));
            blocks.put(corner,state(SMOOTH_STONE,s.result(1,1).step));
            assertEquals(u,blocks.get(arm).getValue(StairBlock.FACING));
            assertEquals(v,blocks.get(corner).getValue(StairBlock.FACING));
            blocks.put(arm,update(blocks,arm));
            blocks.put(corner,update(blocks,corner));
            var shape = blocks.get(corner).getValue(StairBlock.SHAPE);
            assertTrue(shape == StairsShape.INNER_LEFT || shape == StairsShape.INNER_RIGHT);
            assertTrue(rise(blocks,p,arm) <= .6);
            assertTrue(rise(blocks,p,corner) <= .6);
            assertTrue(rise(blocks,corner,bank) <= 1.25);
            assertTrue(rise(blocks,arm,other) <= 1.25);
        }
    }

    private static BlockState update(Map<BlockPos, BlockState> blocks, BlockPos start) {
        BlockState tread = blocks.get(start);
        var level = (LevelAccessor)Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, (obj, method, args) -> {
                    if (method.getName().equals("getBlockState"))
                        return blocks.getOrDefault(args[0], AIR.defaultBlockState());
                    throw new AssertionError(method);
                });
        for (var d : AXES) {
            BlockPos q = start.relative(d);
            tread = tread.updateShape(d, level.getBlockState(q), level, start, q);
        }
        return tread;
    }

    private static void checkJump(Street s, int b, Direction expected) {
        Result r = s.result(1, b);
        assertEquals(71, r.y);
        BlockState tread = state(b == 0 ? POLISHED_ANDESITE : SMOOTH_STONE, r.step);
        assertTrue(tread.is(b == 0 ? POLISHED_ANDESITE_STAIRS : STONE_STAIRS));
        assertEquals(expected, tread.getValue(StairBlock.FACING));
        BlockPos start = s.at(1, b).atY(71), end = s.at(2, b + 1).atY(72);
        var blocks = new HashMap<BlockPos, BlockState>();
        blocks.put(start, tread);
        blocks.put(end, GRASS_BLOCK.defaultBlockState());
        blocks.put(s.origin.atY(70), GRAY_CONCRETE.defaultBlockState());
        // The arm and corner can have adjacent treads. Let vanilla recompute the shape.
        var side = expected.getClockWise();
        blocks.put(start.relative(side), tread);
        tread = update(blocks,start);
        assertEquals(StairsShape.STRAIGHT, tread.getValue(StairBlock.SHAPE));
        assertEquals(Half.BOTTOM, tread.getValue(StairBlock.HALF));
        assertFalse(tread.getValue(StairBlock.WATERLOGGED));
        blocks.put(start, tread);
        assertTrue(rise(blocks, start, end) <= 1.25);
        blocks.remove(start.relative(side));
        assertTrue(rise(blocks, s.origin.atY(70), start) <= .6);
        var slab = state(b == 0 ? POLISHED_ANDESITE : SMOOTH_STONE, SLAB);
        assertEquals(SlabType.BOTTOM, slab.getValue(SlabBlock.TYPE));
        assertFalse(slab.getValue(SlabBlock.WATERLOGGED));
        blocks.put(start, slab);
        assertEquals(1.5, rise(blocks, start, end));
    }

    static double rise(Map<BlockPos, BlockState> blocks, BlockPos from, BlockPos to) {
        List<AABB> boxes = new ArrayList<>();
        blocks.forEach((pos,state) -> state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos)
                .forAllBoxes((a,b,c,d,e,f) -> boxes.add(new AABB(a,b,c,d,e,f).move(pos))));
        double previous = 0, max = 0;
        for (int k = 0; k <= 4; k++) {
            double x = from.getX() + .5 + (to.getX() - from.getX()) * k / 4.;
            double z = from.getZ() + .5 + (to.getZ() - from.getZ()) * k / 4.;
            double feet = Double.NEGATIVE_INFINITY;
            for (AABB box : boxes) if (box.maxY <= to.getY() + 1 && box.maxX > x-.3 && box.minX < x+.3
                    && box.maxZ > z-.3 && box.minZ < z+.3) feet = Math.max(feet, box.maxY);
            assertTrue(Double.isFinite(feet));
            var body = new AABB(x-.3, feet, z-.3, x+.3, feet+1.8, z+.3);
            for (AABB box : boxes) assertFalse(box.intersects(body));
            if (k > 0) max = Math.max(max, feet - previous);
            previous = feet;
        }
        return max;
    }
}
