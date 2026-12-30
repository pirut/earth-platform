package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.Test;

class FarPrintsTest {
    private static final LongConsumer FORGET = key -> {};
    private static final List<byte[]> SECTIONS = List.of(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11}, new byte[0]);

    @Test void printsTellColumnsApart() {
        long print = FarPrints.of(-64, SECTIONS, new short[] {3});
        assertTrue(print == FarPrints.of(-64, List.of(SECTIONS.get(0).clone(), new byte[0]), new short[] {3}));
        assertNotEquals(print, FarPrints.of(-48, SECTIONS, new short[] {3}));
        assertNotEquals(print, FarPrints.of(-64, SECTIONS, new short[] {4}));
        assertNotEquals(print, FarPrints.of(-64, List.of(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12}, new byte[0]), new short[] {3}));
        assertNotEquals(print, FarPrints.of(-64, List.of(new byte[0], SECTIONS.get(0)), new short[] {3}));
    }

    @Test void onlyAChangedRemakeIsSent() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.made(7, 100);
        assertTrue(prints.remadeSame(7, 100, () -> true));
        prints.edited(7, FORGET);
        prints.made(7, 101);
        assertFalse(prints.remadeSame(7, 101, () -> true));
        // A column never made, or no longer remembered, is always sent.
        prints.edited(8, FORGET);
        prints.made(8, 100);
        assertFalse(prints.remadeSame(8, 100, () -> true));
    }

    @Test void aRemakeIsComparedWithWhatPlayersHeldAtTheEdit() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        // Someone asking for the column made it with the edit before its remake came round.
        prints.made(7, 101);
        prints.made(7, 101);
        assertFalse(prints.remadeSame(7, 101, () -> true));
    }

    @Test void aRemakeIsSentWhenSomeoneMayHoldAnotherFormOfIt() {
        FarPrints prints = new FarPrints();
        // Edited and edited back before the remake: one asked in between and has it as it was then.
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.made(7, 101);
        prints.edited(7, FORGET);
        prints.made(7, 100);
        assertFalse(prints.remadeSame(7, 100, () -> true));
        prints.edited(7, FORGET);
        assertTrue(prints.remadeSame(7, 100, () -> true), "all hold it again");
        // One was given a make from before the edit, after the remake; edits after that do not undo it.
        prints.differ(7);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 100, () -> true));
        prints.edited(7, FORGET);
        // An older make that ends after the remake does not speak for it.
        prints.made(7, 100);
        assertFalse(prints.remadeSame(7, 101, () -> true));
        // Held by no one at an edit: whoever asks next has a form not noted here.
        prints.edited(7, FORGET);
        prints.dropped(7);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 101, () -> true));
    }

    @Test void anOlderMakeThatEndsAfterTheRemakeIsNotNoted() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 101, () -> true), "sent");
        prints.madeSince(7, 100);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 100, () -> true), "all hold 101, not the 100 of the late make");
    }

    @Test void aRemakeFromBeforeAnEditDoesNotSettleIt() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.edited(7, FORGET);
        assertTrue(prints.remadeSame(7, 100, () -> false), "the ground has changed since");
        assertTrue(prints.isPending(7), "what is made now is noted");
        prints.madeSince(7, 101);
        // Edited once more, 101 being kept in memory.
        prints.made(7, 101);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 101, () -> true), "the others hold 100");
        // One that came out otherwise is sent, and is not taken back unseen.
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 102, () -> false));
        assertFalse(prints.remadeSame(7, 101, () -> true));
    }

    /** What was made before the edit is let go of only once the edit is noted: a make begun just then is noted too. */
    @Test void aMakeBegunAsAnEditForgetsTheColumnFindsItPending() throws Exception {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        AtomicBoolean pending = new AtomicBoolean();
        Thread make = new Thread(() -> pending.set(prints.isPending(7)));
        prints.edited(7, key -> {
            make.start();
            try { make.join(200); } // it may have to wait for the edit
            catch (InterruptedException stopped) { throw new AssertionError(stopped); }
        });
        make.join();
        assertTrue(pending.get());
    }

    @Test void aGuessLeavesTheRecordOfAnEditThatWaits() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.guessed(7);
        assertTrue(prints.isPending(7));
        prints.madeSince(7, 101);
        prints.made(7, 101);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 101, () -> true), "one holds 100");
        // With no edit waiting there is nothing to keep but the print, and that is not the guess's.
        prints.guessed(7);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 101, () -> true));
    }

    @Test void thePrintsNotedAreBounded() {
        FarPrints prints = new FarPrints();
        for (long key = 0; key < 2L * FarPrints.MOST; key++) prints.remadeSame(key, 1, () -> true);
        assertTrue(prints.noted() <= FarPrints.MOST);
        for (long key = 0; key < 2L * FarPrints.MOST; key++) {
            prints.differ(key);
            prints.madeSince(key, 1);
            prints.dropped(key + 1);
        }
        assertTrue(prints.noted() <= FarPrints.MOST);
    }

    @Test void aRemakeSentAfterAnOlderOneSettledItsEditIsNoted() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.edited(7, FORGET);
        assertTrue(prints.remadeSame(7, 100, () -> false), "begun before the second edit");
        assertFalse(prints.remadeSame(7, 101, () -> true), "the second edit's own: sent");
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 100, () -> true), "all hold 101");
    }

    @Test void whatSomeoneWasGivenSinceAnEditIsNotForgottenForALaterMake() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.madeSince(7, 101);
        prints.madeSince(7, 100);
        prints.edited(7, FORGET);
        assertFalse(prints.remadeSame(7, 100, () -> true), "one holds 101");
        prints.edited(7, FORGET);
        prints.madeSince(7, 100);
        prints.edited(7, FORGET);
        assertTrue(prints.remadeSame(7, 100, () -> true), "all hold 100");
    }

    @Test void whatIsNotKnownToBeHeldIsNotTakenForAMakeNotedLater() {
        FarPrints prints = new FarPrints();
        prints.edited(7, FORGET);
        // Asked for by someone between two edits; those who had it before hold a form not noted.
        prints.made(7, 100);
        prints.edited(7, FORGET);
        prints.made(7, 100);
        assertFalse(prints.remadeSame(7, 100, () -> true));
        prints.edited(7, FORGET);
        assertTrue(prints.remadeSame(7, 100, () -> true), "all hold it now");
    }
}
