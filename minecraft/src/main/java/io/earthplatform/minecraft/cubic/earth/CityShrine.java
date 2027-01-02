package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Faith;
import io.earthplatform.minecraft.cubic.earth.rooms.Sanctuary.Zone;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The blocks inside a place of worship, by the {@link Sanctuary} that {@link CityWorship} has for it. All its parts share one, kept with the
 * {@link CityRooms} of the whole place. There are no pictures of persons, no writing and nothing of value.
 */
final class CityShrine {
    /** What the room is made of. */
    private record Look(Block floor, Block way, Block chancel, Block vault, Block rib, Block pillar, Block seat, Block wood) { }
    private static final Look[] STONE = {
        new Look(POLISHED_ANDESITE, STONE_BRICKS, POLISHED_DIORITE, CALCITE, SMOOTH_SANDSTONE, SMOOTH_SANDSTONE, SPRUCE_STAIRS, SPRUCE_PLANKS),
        new Look(DEEPSLATE_TILES, POLISHED_ANDESITE, SMOOTH_STONE, SMOOTH_SANDSTONE, CUT_SANDSTONE, CUT_SANDSTONE, DARK_OAK_STAIRS, DARK_OAK_PLANKS),
        new Look(STONE_BRICKS, POLISHED_DEEPSLATE, POLISHED_ANDESITE, WHITE_TERRACOTTA, POLISHED_ANDESITE, POLISHED_ANDESITE, OAK_STAIRS, OAK_PLANKS)
    };
    /** Chapels have a roof of boards and beams. */
    private static final Look[] WOOD = {
        new Look(STONE_BRICKS, POLISHED_ANDESITE, SMOOTH_STONE, SPRUCE_PLANKS, DARK_OAK_PLANKS, DARK_OAK_LOG, DARK_OAK_STAIRS, DARK_OAK_PLANKS),
        new Look(SPRUCE_PLANKS, POLISHED_ANDESITE, SMOOTH_STONE, OAK_PLANKS, SPRUCE_PLANKS, SPRUCE_LOG, SPRUCE_STAIRS, SPRUCE_PLANKS)
    };
    private static final Look MOSQUE = new Look(POLISHED_ANDESITE, POLISHED_ANDESITE, POLISHED_ANDESITE, WHITE_CONCRETE, LIGHT_BLUE_TERRACOTTA, SMOOTH_QUARTZ, OAK_STAIRS, OAK_PLANKS);
    private static final Look TEMPLE = new Look(SPRUCE_PLANKS, POLISHED_ANDESITE, POLISHED_GRANITE, DARK_OAK_PLANKS, MANGROVE_PLANKS, MANGROVE_PLANKS, SPRUCE_STAIRS, DARK_OAK_PLANKS);
    private static final Block[][] CARPETS = {{RED_CARPET, BROWN_CARPET}, {GREEN_CARPET, WHITE_CARPET}, {BLUE_CARPET, LIGHT_BLUE_CARPET}, {RED_CARPET, BLUE_CARPET}};
    /** Coloured windows, each of a few colours. */
    private static final Block[][] PANES = {
        {BLUE_STAINED_GLASS, RED_STAINED_GLASS, LIGHT_BLUE_STAINED_GLASS}, {RED_STAINED_GLASS, YELLOW_STAINED_GLASS, BLUE_STAINED_GLASS},
        {BLUE_STAINED_GLASS, YELLOW_STAINED_GLASS, PURPLE_STAINED_GLASS}, {GREEN_STAINED_GLASS, YELLOW_STAINED_GLASS, LIGHT_BLUE_STAINED_GLASS}
    };

    private final CityBuilding building;
    @Nullable private final Sanctuary plan;
    private final byte[] inner;
    private final Look look;
    private final Block[] carpet;
    private final Block filling, flowers;

    private static long seed(CityBuilding b) { return CityBuilding.mix((b.place() == null ? b.id : b.place().id) ^ b.seed ^ 0x576f7273686970L); }

    /** @param place the room, or null for a part that has none of its own, as a belfry: that is filled, and asks for nothing */
    CityShrine(CityBuilding building, CityDecor decor, @Nullable CityWorship place) {
        this.building = building;
        plan = place == null ? null : place.plan;
        inner = plan == null ? new byte[0] : place.inner;
        long seed = seed(building);
        int pick = (int) (seed >>> 1 & 0xffff);
        Faith faith = plan == null ? Faith.PLAIN : plan.faith;
        look = faith == Faith.MOSQUE ? MOSQUE : faith == Faith.TEMPLE ? TEMPLE : plan != null && plan.small ? WOOD[pick % WOOD.length] : STONE[pick % STONE.length];
        carpet = CARPETS[pick % CARPETS.length];
        filling = decor.wall();
        flowers = decor.flowers();
    }

    long bytes() { return 100L + inner.length + (plan == null ? 0 : plan.bytes()); }

    /** The plan, for tests. */
    @Nullable Sanctuary plan() { return plan; }

    BlockState state(CityBuilding.Slice s, int y) {
        int h = y - building.bottom(), i = plan == null ? -1 : plan.index(s.x(), s.z());
        // The door has its own say in the two blocks it fills.
        if (h < 0 || s.door() != 0 && h < 3) return s.shell(y);
        int top = i < 0 ? 0 : plan.top(i);
        if (top > 0 && h == 0) return floor(i).defaultBlockState();
        if (top > 0 && h <= top) return inside(i, h, top);
        BlockState shell = s.shell(y);
        if (y >= s.roof()) return shell;
        boolean rib = top > 0 && Math.floorMod(plan.along(s.x(), s.z()), 5) == 2;
        if (top > 0 && h == top + 1) return (rib ? look.rib : look.vault).defaultBlockState();
        if (s.inset() >= 1.05) return shell.isAir() ? filling.defaultBlockState() : shell;
        if (!shell.is(building.glazing()) && !shell.is(s.building().glazing())) return shell;
        // There is no window in a wall with the room on both sides, and none into what is closed.
        if (i >= 0 && inner[i] != 0 && h <= inner[i]) return filling.defaultBlockState();
        return building.stained() ? pane(s, y).defaultBlockState() : shell;
    }

    private Block floor(int i) {
        return switch (plan.zone(i)) { case WAY -> look.way; case CHANCEL -> look.chancel; default -> look.floor; };
    }

    /** Bands of colour, other ones in each window. The same from near and far, as it goes by the wall alone. */
    static Block pane(CityBuilding.Slice s, int y) {
        int h = y - s.building().bottom();
        long seed = seed(s.building());
        Block[] colours = PANES[(int) Math.floorMod(seed >>> 20, (long) PANES.length)];
        long window = CityBuilding.mix(seed + s.face() * 31L + s.along() / 3);
        return colours[(int) Math.floorMod((window >>> 8) + h / 2, (long) colours.length)];
    }

    private BlockState inside(int i, int h, int top) {
        int lamp = plan.lamp(i);
        if (lamp > 0 && h >= lamp) return h == lamp ? LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true) : CHAIN.defaultBlockState();
        Direction toward = Direction.from2DDataValue(switch (plan.toward) { case SOUTH -> 0; case WEST -> 1; case NORTH -> 2; case EAST -> 3; });
        Block block = switch (plan.thing(i)) {
            case NONE -> h == 1 && plan.faith == Faith.MOSQUE ? carpet[plan.zone(i) == Zone.LINE ? 1 : 0] : AIR;
            case SEAT -> h == 1 ? look.seat : AIR;
            case PILLAR -> look.pillar;
            case ALTAR -> h == 1 ? SMOOTH_QUARTZ : AIR;
            case ALTAR_END -> h == 1 ? SMOOTH_QUARTZ : h == 2 ? CANDLE : AIR;
            case STAND -> h == 1 ? POLISHED_ANDESITE : h == 2 ? LANTERN : AIR;
            case FONT -> h == 1 ? WATER_CAULDRON : AIR;
            // A niche in blue between white posts, under a white lintel.
            case NICHE -> h < 4 ? CYAN_TERRACOTTA : h == 4 ? SMOOTH_QUARTZ : AIR;
            case NICHE_SIDE -> h < 5 ? SMOOTH_QUARTZ : AIR;
            // A cabinet with a curtain.
            case ARK -> h < 3 ? BLUE_WOOL : h == 3 ? look.wood : AIR;
            case ARK_SIDE -> h < 4 ? look.wood : AIR;
            case TABLE -> h == 1 ? look.wood : AIR;
            case TABLE_END -> h == 1 ? look.wood : h == 2 ? CANDLE : AIR;
            case SHRINE -> h == 1 ? POLISHED_GRANITE : h == 2 ? CANDLE : AIR;
            case SHRINE_END -> h == 1 ? POLISHED_GRANITE : h == 2 ? flowers : AIR;
        };
        BlockState state = block.defaultBlockState();
        if (block == look.seat) return state.setValue(BlockStateProperties.HORIZONTAL_FACING, toward.getOpposite());
        if (block == CANDLE) return state.setValue(BlockStateProperties.CANDLES, 3).setValue(BlockStateProperties.LIT, true);
        if (block == WATER_CAULDRON) return state.setValue(LayeredCauldronBlock.LEVEL, 3);
        return state;
    }
}
