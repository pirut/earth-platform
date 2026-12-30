package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class FarPrintsTest {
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
        prints.edited(7);
        prints.made(7, 100);
        assertTrue(prints.remadeSame(7, 100));
        prints.edited(7);
        prints.made(7, 101);
        assertFalse(prints.remadeSame(7, 101));
        // A column never made, or no longer remembered, is always sent.
        prints.edited(8);
        prints.made(8, 100);
        assertFalse(prints.remadeSame(8, 100));
    }

    @Test void aRemakeIsComparedWithWhatPlayersHeldAtTheEdit() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7);
        // Someone asking for the column made it with the edit before its remake came round.
        prints.made(7, 101);
        prints.made(7, 101);
        assertFalse(prints.remadeSame(7, 101));
    }

    @Test void aRemakeIsSentWhenSomeoneMayHoldAnotherFormOfIt() {
        FarPrints prints = new FarPrints();
        // Edited and edited back before the remake: one asked in between and has it as it was then.
        prints.made(7, 100);
        prints.edited(7);
        prints.made(7, 101);
        prints.edited(7);
        prints.made(7, 100);
        assertFalse(prints.remadeSame(7, 100));
        prints.edited(7);
        assertTrue(prints.remadeSame(7, 100), "all hold it again");
        // One was given a make from before the edit, after the remake; edits after that do not undo it.
        prints.differ(7);
        prints.edited(7);
        assertFalse(prints.remadeSame(7, 100));
        prints.edited(7);
        // An older make that ends after the remake does not speak for it.
        prints.made(7, 100);
        assertFalse(prints.remadeSame(7, 101));
        // Held by no one at an edit: whoever asks next has a form not noted here.
        prints.edited(7);
        prints.dropped(7);
        prints.edited(7);
        assertFalse(prints.remadeSame(7, 101));
    }

    @Test void anOlderMakeThatEndsAfterTheRemakeIsNotNoted() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7);
        assertFalse(prints.remadeSame(7, 101), "sent");
        prints.madeSince(7, 100);
        prints.edited(7);
        assertFalse(prints.remadeSame(7, 100), "all hold 101, not the 100 of the late make");
    }

    @Test void aRemakeSentAfterAnOlderOneSettledItsEditIsNoted() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7);
        prints.edited(7);
        assertTrue(prints.remadeSame(7, 100), "begun before the second edit");
        assertFalse(prints.remadeSame(7, 101), "the second edit's own: sent");
        prints.edited(7);
        assertFalse(prints.remadeSame(7, 100), "all hold 101");
    }

    @Test void whatSomeoneWasGivenSinceAnEditIsNotForgottenForALaterMake() {
        FarPrints prints = new FarPrints();
        prints.made(7, 100);
        prints.edited(7);
        prints.madeSince(7, 101);
        prints.madeSince(7, 100);
        prints.edited(7);
        assertFalse(prints.remadeSame(7, 100), "one holds 101");
        prints.edited(7);
        prints.madeSince(7, 100);
        prints.edited(7);
        assertTrue(prints.remadeSame(7, 100), "all hold 100");
    }

    @Test void whatIsNotKnownToBeHeldIsNotTakenForAMakeNotedLater() {
        FarPrints prints = new FarPrints();
        prints.edited(7);
        // Asked for by someone between two edits; those who had it before hold a form not noted.
        prints.made(7, 100);
        prints.edited(7);
        prints.made(7, 100);
        assertFalse(prints.remadeSame(7, 100));
        prints.edited(7);
        assertTrue(prints.remadeSame(7, 100), "all hold it now");
    }
}
