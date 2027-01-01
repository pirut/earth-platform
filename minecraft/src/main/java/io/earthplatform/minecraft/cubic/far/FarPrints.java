package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Fingerprints of the far columns last made, so a column remade after a save that came out the
 * same is not sent and remeshed again. Sharded across 16 stripes so concurrent far workers never
 * contend on a single global monitor, and tracks pending edits so unedited exploration skips
 * full-column hashing completely.
 */
final class FarPrints {
    /** Most prints kept; past it they are forgotten, and remade columns are sent as before. */
    static final int MOST = 1 << 18;
    private static final int STRIPES = 16;
    private static final int STRIPE_MASK = STRIPES - 1;
    private static final int STRIPE_MOST = MOST / STRIPES;
    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private static final class Stripe {
        /** The print of each column as last made. */
        final Long2LongOpenHashMap made = new Long2LongOpenHashMap();
        /** The print of each edited column as players held it, until it is remade. */
        final Long2LongOpenHashMap before = new Long2LongOpenHashMap();
        /** Those of {@link #before} that players may hold in more than one form: their remake is sent whatever it looks like. */
        final LongOpenHashSet differ = new LongOpenHashSet();

        /** Notes a print, the only way one gets into {@link #made}: past the limit all are forgotten. */
        void note(long key, long print) {
            if (made.size() >= STRIPE_MOST && !made.containsKey(key)) made.clear();
            made.put(key, print);
        }
    }

    private final Stripe[] stripes = new Stripe[STRIPES];
    /** Total entries across all {@code before} maps; lets unedited columns skip stripe locking. */
    private final AtomicInteger pendingEdits = new AtomicInteger();

    FarPrints() {
        for (int i = 0; i < STRIPES; i++) stripes[i] = new Stripe();
    }

    private Stripe stripe(long key) {
        return stripes[(int) HashCommon.mix(key) & STRIPE_MASK];
    }

    /** A column was made. */
    void made(long key, long print) {
        Stripe s = stripe(key);
        synchronized (s) {
            s.note(key, print);
        }
    }

    /**
     * A column was made for someone while an edit of it waits for its remake. One that ends after the remake is not noted:
     * it may show the ground from before the edit, and a later edit back to that would then come out "unchanged". One that
     * looks unlike the column before the edit is in someone's hands now, whatever is noted after it.
     */
    void madeSince(long key, long print) {
        Stripe s = stripe(key);
        synchronized (s) {
            if (!s.before.containsKey(key)) return;
            if (print != s.before.get(key)) s.differ.add(key);
            s.note(key, print);
        }
    }

    /**
     * A column's saved cubes changed: remember how it looked, to tell whether its remake differs. {@code forget} then lets
     * go of what was made of it, under the lock: a make begun after that finds the edit noted, and one from before it is
     * out of date by the time it can settle anything.
     */
    void edited(long key, LongConsumer forget) {
        Stripe s = stripe(key);
        synchronized (s) {
            if (s.before.containsKey(key)) {
                // Edited again before it was remade: someone may have been given it as it was between the two edits.
                if (!s.made.containsKey(key) || s.made.get(key) != s.before.get(key)) s.differ.add(key);
            } else if (s.before.size() < STRIPE_MOST) {
                // How players hold one not noted, or no longer, is not known: a make noted before its remake does not tell.
                if (!s.made.containsKey(key)) s.differ.add(key);
                s.before.put(key, s.made.get(key));
                pendingEdits.incrementAndGet();
            }
            forget.accept(key);
        }
    }

    /** Whether {@code key} has a recorded pre-edit print waiting to be compared against its remake. */
    boolean isPending(long key) {
        if (pendingEdits.get() == 0) return false;
        Stripe s = stripe(key);
        synchronized (s) {
            return s.before.containsKey(key);
        }
    }

    /**
     * An edited column was remade and has this print: whether it came out as all who hold it already have it. The print
     * is the remake's own, not the last noted, which may be from an older make of the column that ended after it.
     * Only one of the ground as it is now settles the edit: if the ground changed again since it was begun, not
     * {@code current}, that edit's own remake does, and until then what is made is noted as before it. {@code current} is
     * asked under the lock, which an edit holds while it is noted and makes older remakes out of date.
     */
    boolean remadeSame(long key, long print, BooleanSupplier current) {
        Stripe s = stripe(key);
        synchronized (s) {
            s.note(key, print);
            if (s.before.containsKey(key) && !current.getAsBoolean()) {
                if (print != s.before.get(key)) s.differ.add(key);
                return !s.differ.contains(key);
            }
            if (!s.before.containsKey(key)) return false;
            long was = s.before.remove(key);
            pendingEdits.decrementAndGet();
            return !s.differ.remove(key) && print == was;
        }
    }

    /** Someone was given a column as it was before an edit: its next remake is sent whatever it looks like. */
    void differ(long key) {
        Stripe s = stripe(key);
        synchronized (s) {
            if (!s.before.containsKey(key)) {
                if (s.before.size() >= STRIPE_MOST) return;
                s.before.put(key, 0);
                pendingEdits.incrementAndGet();
            }
            s.differ.add(key);
        }
    }

    /**
     * A column was made with a guess in it, which has no print of its own. While an edit waits for its remake, what the
     * others held before it stays noted, and the remake is sent whatever it looks like.
     */
    void guessed(long key) {
        Stripe s = stripe(key);
        synchronized (s) {
            if (s.before.containsKey(key)) s.differ.add(key);
            else s.made.remove(key);
        }
    }

    /** An edited column no one holds is not remade; what it looked like before tells nothing about who asks for it next. */
    void dropped(long key) {
        Stripe s = stripe(key);
        synchronized (s) {
            s.made.remove(key);
            if (!s.before.containsKey(key)) return;
            s.before.remove(key);
            s.differ.remove(key);
            pendingEdits.decrementAndGet();
        }
    }

    /** For tests: how many prints are noted. */
    int noted() {
        int total = 0;
        for (Stripe s : stripes) synchronized (s) { total += s.made.size(); }
        return total;
    }

    /** A 64-bit fingerprint of a column's contents, in whichever form it is sent. */
    static long of(io.earthplatform.minecraft.cubic.net.CubePayloads.FarColumnData column) {
        return withDepths(column.compact() ? of(column.bottom(), List.of(column.packet()), column.drops()) ^ 0x52554E53L
                : of(column.bottom(), column.sections(), column.drops()), column.deep() ? column.depths() : null);
    }

    /** A column's fingerprint carried on with its water's depths, which can change where no voxel does. */
    static long withDepths(long print, @Nullable byte[] depths) {
        if (depths == null) return print;
        for (int i = 0; i + 8 <= depths.length; i += 8) print = mix(print ^ (long) LONGS.get(depths, i));
        return print;
    }

    /** Direct structural fingerprint of an in-memory column without forcing wire byte serialization. */
    static long ofDirect(int bottom, @Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections, short[] drops) {
        long h = mix(0x9E3779B97F4A7C15L ^ bottom);
        if (packet != null) {
            h = mix(h ^ 0x52554E53L ^ packet.height());
            for (int cell = 0; cell < 256; cell++) {
                int first = packet.firstRun(cell), after = packet.afterLastRun(cell);
                h = mix(h ^ (after - first));
                for (int r = first; r < after; r++) {
                    h = mix(h ^ ((long) packet.runEnd(r) << 32 | (packet.runStateId(r) & 0xFFFFFFFFL)));
                }
            }
        } else if (sections != null) {
            h = mix(h ^ sections.length);
            for (LevelChunkSection section : sections) {
                if (section == null || section.hasOnlyAir()) {
                    h = mix(h ^ 0xA1B2C3D4E5F60718L);
                    continue;
                }
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            h = mix(h ^ Block.getId(section.getBlockState(x, y, z)));
                        }
                    }
                }
            }
        }
        h = mix(h ^ drops.length);
        for (short drop : drops) h = mix(h ^ drop);
        return h;
    }

    static long of(int bottom, List<byte[]> sections, short[] drops) {
        long h = mix(0x9E3779B97F4A7C15L ^ bottom);
        h = mix(h ^ sections.size());
        for (byte[] section : sections) {
            h = mix(h ^ section.length);
            int i = 0;
            for (; i + 8 <= section.length; i += 8) h = mix(h ^ (long) LONGS.get(section, i));
            for (; i < section.length; i++) h = mix(h ^ (section[i] & 0xFF) ^ ((long) i << 32));
        }
        h = mix(h ^ drops.length);
        for (short drop : drops) h = mix(h ^ drop);
        return h;
    }

    /** SplitMix64's finalizer: a bijection, so different inputs at one step stay different. */
    private static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        return x ^ (x >>> 31);
    }
}
