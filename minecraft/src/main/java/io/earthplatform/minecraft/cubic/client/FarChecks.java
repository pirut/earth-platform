package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongFunction;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Asks again for columns that are held, saying which picture of the ground each is, so a server that knows how to ({@link
 * CubePayloads.FarCheck}) sends only what has changed and names the rest. Its answers also tell which of these questions
 * it had read before it gave them, so when it can have given them at the earliest. Any other server is asked as for land
 * that is missing. Render thread only.
 */
final class FarChecks {
    /** One count for all worlds, as a server may still have the last question of the one before. */
    private static int serials;

    interface Same { void column(long key, int asked); }

    private record Question(int tick, long[] keys) {}

    private final BooleanSupplier known;
    private final boolean recorded;
    /** Those of the last {@link FarAsks#LONGEST} ticks: an older one says nothing that is not known without it. */
    private final Int2ObjectLinkedOpenHashMap<Question> questions = new Int2ObjectLinkedOpenHashMap<>();
    @Nullable private CubePayloads.FarAsOf said;

    /**
     * @param known    whether the server knows these questions
     * @param recorded whether a replay may be recorded: it has only what is sent, and may have let go of what is held
     *                 here, so everything asked for again is to be sent
     */
    FarChecks(BooleanSupplier known, boolean recorded) {
        this.known = known;
        this.recorded = recorded;
    }

    /** The server says this of the columns it sends next. */
    void said(CubePayloads.FarAsOf payload) { said = payload; }

    /** Which picture of the ground a column is that comes now, or 0 if that is not known. */
    long picture() { return picture(said); }

    /** The tick from which on a column that comes now was sent, or {@link FarAsks#NONE}. */
    int since() { return since(said); }

    static long picture(@Nullable CubePayloads.FarAsOf said) { return said == null || said.asOf() <= 0 ? 0 : (long) said.stamp() << 32 | said.asOf(); }

    int since(@Nullable CubePayloads.FarAsOf said) {
        Question last = said == null ? null : questions.get(said.heard());
        return last == null ? FarAsks.NONE : last.tick;
    }

    /** The packet that asks for these again at tick {@code now}; {@code pictures} gives what each held is. */
    CustomPacketPayload ask(LongList held, Long2LongFunction pictures, int now) {
        long[] keys = held.toLongArray();
        if (!known.getAsBoolean()) return new CubePayloads.FarRequest(keys);
        while (!questions.isEmpty() && now - questions.get(questions.firstIntKey()).tick > FarAsks.LONGEST) questions.removeFirst();
        int[] asOf = new int[keys.length];
        int stamp = 0;
        boolean any = false;
        for (int i = 0; i < keys.length && !recorded; i++) {
            long picture = pictures.get(keys[i]);
            if (picture == 0) continue;
            if (!any) stamp = (int) (picture >> 32);
            any = true;
            // Of another server, and so of no use to this one: that is only told if none is of this one.
            if ((int) (picture >> 32) == stamp) asOf[i] = (int) picture;
        }
        questions.put(++serials, new Question(now, keys));
        return new CubePayloads.FarCheck(serials, stamp, keys, asOf);
    }

    /** Tells {@code out} of each column the server names, with the tick it was asked about at. */
    void same(CubePayloads.FarSame payload, Same out) {
        Question question = questions.get(payload.serial());
        if (question == null) return;
        long[] same = payload.same();
        for (int i = 0; i < question.keys.length && i >> 6 < same.length; i++)
            if ((same[i >> 6] >>> i & 1) != 0) out.column(question.keys[i], question.tick);
    }
}
