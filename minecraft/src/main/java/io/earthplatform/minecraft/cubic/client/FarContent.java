package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * What a far column holds: a 64-bit print of it, to tell one sent again unchanged, whose mesh stays, from one that was
 * built on, and about how much of Java's memory it takes. Worked out on the decoder threads.
 */
final class FarContent {
    private FarContent() {}

    static long print(int bottom, @Nullable LevelChunkSection[] sections, char[] drops, @Nullable byte[] depths, @Nullable FarSurfacePacket packet) {
        long print = mix(bottom);
        for (char drop : drops) print = mix(print ^ drop);
        if (depths != null) for (byte depth : depths) print = mix(print ^ depth);
        if (packet != null) return packet.print(mix(~print));
        print = mix(print ^ sections.length);
        for (LevelChunkSection section : sections) {
            if (section == null) {
                print = mix(print);
                continue;
            }
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                print = mix(print ^ Block.getId(section.getBlockState(x, y, z)));
            for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++)
                print = mix(print ^ biome(section.getNoiseBiome(x, y, z)));
        }
        return print;
    }

    /** By name, as the server's biomes, which singleplayer's columns come with, are other objects than the client's. */
    private static int biome(Holder<Biome> biome) { return biome.unwrapKey().map(key -> key.location().hashCode()).orElse(0); }

    /** A bijection, so inputs that differ at one step stay different (Stafford's mix 13, as in SplitMix64). */
    private static long mix(long x) { return FarSurfacePacket.mix(x); }

    /** The column itself, its heights, box, links and drops, and its entries in the tables of the renderer and planner. */
    private static final int COLUMN = 1200, SECTION = 400;

    static int bytes(@Nullable LevelChunkSection[] sections, @Nullable FarSurfacePacket packet) {
        int bytes = COLUMN;
        if (packet != null) bytes += packet.memoryBytes();
        if (sections != null) for (LevelChunkSection section : sections) if (section != null) bytes += SECTION + section.getSerializedSize();
        return bytes;
    }
}
