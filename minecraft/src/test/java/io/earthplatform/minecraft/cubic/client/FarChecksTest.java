package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the client says of the columns it holds, and what it makes of the answers. */
class FarChecksTest {
    private static final int STAMP = -77;

    private static CubePayloads.FarAsOf said(int stamp, int asOf, int heard) { return new CubePayloads.FarAsOf(stamp, asOf, heard); }

    private static CubePayloads.FarCheck ask(FarChecks checks, int tick, long... keys) {
        return (CubePayloads.FarCheck) checks.ask(LongList.of(keys), key -> key == 0 ? 0 : FarChecks.picture(said(STAMP, (int) key, 0)), tick);
    }

    @Test void eachColumnIsAskedForWithWhatWasSaidOfIt() {
        var checks = new FarChecks(() -> true, false);
        var check = ask(checks, 5, 3, 0, Integer.MAX_VALUE);
        assertEquals(STAMP, check.stamp());
        assertArrayEquals(new int[] {3, 0, Integer.MAX_VALUE}, check.asOf());
        // From two runs of a server: what one said means nothing to the other.
        check = (CubePayloads.FarCheck) checks.ask(LongList.of(1, 2, 3), key -> FarChecks.picture(said(key == 2 ? 8 : 9, 4, 0)), 5);
        assertEquals(9, check.stamp());
        assertArrayEquals(new int[] {4, 0, 4}, check.asOf());
        assertEquals(0, checks.picture());
        assertEquals(0, FarChecks.picture(said(STAMP, 0, 0)), "it cannot say");
    }

    @Test void anOlderServerIsAskedAsForLandThatIsMissing() {
        var request = (CubePayloads.FarRequest) new FarChecks(() -> false, false).ask(LongList.of(1, 2), key -> 5, 1);
        assertArrayEquals(new long[] {1, 2}, request.keys());
    }

    @Test void whileAReplayMayBeRecordedAllIsSentAgain() {
        var checks = new FarChecks(() -> true, true);
        var check = ask(checks, 5, 3, 4);
        assertArrayEquals(new int[2], check.asOf());
        checks.said(said(STAMP, 9, check.serial()));
        assertEquals(5, checks.since(), "but once is enough");
    }

    @Test void theServerNamesColumnsByTheirPlaceInTheQuestion() {
        var checks = new FarChecks(() -> true, false);
        long[] keys = new long[130];
        for (int i = 0; i < keys.length; i++) keys[i] = 1000 + i;
        var check = ask(checks, 40, keys);
        List<String> named = new ArrayList<>();
        checks.same(new CubePayloads.FarSame(check.serial(), new long[] {1L << 63, 2, 2 | 1L << 50}), (key, asked) -> named.add(key + "@" + asked));
        assertEquals(List.of("1063@40", "1065@40", "1129@40"), named);
        checks.same(new CubePayloads.FarSame(check.serial(), new long[1]), (key, asked) -> fail());
        checks.same(new CubePayloads.FarSame(check.serial() + 1, new long[] {-1}), (key, asked) -> fail());
    }

    /** The connection goes on over a respawn, with the server's last words about the world before. */
    @Test void anAnswerToTheWorldBeforeSaysNothingInThisOne() {
        var before = new FarChecks(() -> true, false);
        int serial = ask(before, 900, 1).serial();
        var after = new FarChecks(() -> true, false);
        assertNotEquals(serial, ask(after, 3, 1).serial());
        after.said(said(STAMP, 9, serial));
        assertEquals(FarAsks.NONE, after.since());
        after.same(new CubePayloads.FarSame(serial, new long[] {1}), (key, asked) -> fail());
        assertEquals(FarAsks.NONE, after.since(null));
    }

    @Test void aQuestionIsRememberedForAsLongAsItsAnswerTellsAnything() {
        var checks = new FarChecks(() -> true, false);
        int first = ask(checks, 10, 1).serial(), second = ask(checks, 900, 1).serial();
        ask(checks, 10 + FarAsks.LONGEST, 1);
        assertEquals(10, checks.since(said(STAMP, 1, first)));
        ask(checks, 11 + FarAsks.LONGEST, 1);
        assertEquals(FarAsks.NONE, checks.since(said(STAMP, 1, first)));
        assertEquals(900, checks.since(said(STAMP, 1, second)));
    }
}
