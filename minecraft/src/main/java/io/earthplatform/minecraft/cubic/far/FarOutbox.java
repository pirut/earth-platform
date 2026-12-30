package io.earthplatform.minecraft.cubic.far;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import javax.annotation.Nullable;

/**
 * One player's far columns asked for and not sent yet, in the order they are to be sent. Finished columns used to
 * leave in the order they were finished, so a remote player who had turned was first sent all that was left of the
 * view before, at 256 KB a tick. The order is the one {@link FarSchedule} makes columns in: a client that has planned
 * again starts a new round, which comes before every older one, and within a round columns keep the order they were
 * asked for in. A column asked for again moves to its new place, finished or not.
 * <p>
 * Every step but {@link #take} costs the same however long the queue is. {@link #take} passes over columns still
 * being made, once each however many it is called for, until something is finished or asked for again. Server thread only.
 */
final class FarOutbox {
    static final class Item {
        final long key;
        /** Asked for by a zoomed view, farther off than the player's own levels reach. */
        final boolean zoomed;
        /** Tells this request from an earlier or later one for the same column. */
        final long request;
        /** The finished column, or null while it is being made. */
        @Nullable FarServer.Entry column;
        /** Whether the client asked for the column itself, and for a stand-in it goes in place of; neither if it is sent unasked. */
        private boolean asked, forStandIn;
        /** Whether its finished column took the place of something that waited to be sent: an edit, or a column made again. */
        private boolean replaced;
        private int round;
        private Item prev, next;

        private Item(long key, boolean zoomed, long request) {
            this.key = key;
            this.zoomed = zoomed;
            this.request = request;
        }
        boolean asked() { return asked; }
        boolean forStandIn() { return forStandIn; }
        boolean replaced() { return replaced; }
    }

    private final Long2ObjectOpenHashMap<Item> items = new Long2ObjectOpenHashMap<>();
    /** Before the first item and after the last. */
    private final Item ends = new Item(FarSchedule.NONE, false, 0);
    /** The last item of the newest round, or {@link #ends} while it has none. */
    private Item tail = ends;
    /** Nothing before this one is finished; null when that is not known. */
    @Nullable private Item from;
    private int round, finished, zoomed;
    private long requests;

    FarOutbox() { ends.prev = ends.next = ends; }

    /** The client has planned again: what it asks for from now on goes before all that is here. */
    void again() {
        round++;
        tail = ends;
    }

    /** Puts a column at the end of the newest round, from its older place if it has one. {@code zoom} counts for a new one only. Returns the {@link Item#request}, the same until the column is sent or let go. */
    long ask(long key, boolean zoom) {
        Item item = place(key, zoom);
        item.asked = true;
        return item.request;
    }

    /** Puts a finished column the client did not ask for itself there (see {@link #forStandIn}). */
    void offer(FarServer.Entry column, boolean zoom) { finish(place(column.key, zoom), column); }

    /** Notes that the client asked for a column here itself. */
    void asked(long key) { items.get(key).asked = true; }

    /** Notes that a column here also goes in place of a stand-in the client asked for. */
    void forStandIn(long key) { items.get(key).forStandIn = true; }

    @Nullable Item item(long key) { return items.get(key); }

    /** Notes {@link Item#replaced} of a column here. */
    void replaced(long key) { items.get(key).replaced = true; }

    private Item place(long key, boolean zoom) {
        Item item = items.get(key);
        if (item == null) {
            items.put(key, item = new Item(key, zoom, ++requests));
            if (zoom) zoomed++;
        } else {
            if (item == tail && item.round == round) return item;
            unlink(item);
        }
        item.round = round;
        item.prev = tail;
        item.next = tail.next;
        item.next.prev = item;
        tail.next = item;
        tail = item;
        from = null;
        return item;
    }

    private void unlink(Item item) {
        item.prev.next = item.next;
        item.next.prev = item.prev;
        if (tail == item) tail = item.prev;
        if (from == item) from = item.next;
    }

    /** Whether a column was still wanted, now that it is made; a newer make of one takes the older one's place. */
    boolean finish(FarServer.Entry column) {
        Item item = items.get(column.key);
        return item != null && finish(item, column);
    }

    /** The same, only if it was made for the request that stands now. */
    boolean finish(FarServer.Entry column, long request) {
        Item item = items.get(column.key);
        return item != null && item.request == request && finish(item, column);
    }

    private boolean finish(Item item, FarServer.Entry column) {
        if (item.column == null) {
            finished++;
            from = null;
        }
        item.column = column;
        return true;
    }

    /** Lets go of a column; false if it was not here. */
    boolean drop(long key) {
        Item item = items.remove(key);
        if (item == null) return false;
        gone(item);
        return true;
    }

    /** Lets go of a column if this request for it still stands. */
    boolean drop(long key, long request) {
        Item item = items.get(key);
        return item != null && item.request == request && drop(key);
    }

    private void gone(Item item) {
        unlink(item);
        if (item.column != null) finished--;
        if (item.zoomed) zoomed--;
    }

    /** Takes out the finished column to be sent first, or null when none is finished. */
    @Nullable Item take() {
        if (finished == 0) return null;
        Item item = from == null ? ends.next : from;
        while (item.column == null) item = item.next;
        items.remove(item.key);
        from = item;
        gone(item);
        return item;
    }

    /** The column that would go last of all, if it is of an older round than the newest; else {@link FarSchedule#NONE}. */
    long outdated() {
        Item last = ends.prev;
        return last == ends || last.round == round ? FarSchedule.NONE : last.key;
    }

    boolean contains(long key) { return items.containsKey(key); }
    /** The column here and made, or null. */
    @Nullable FarServer.Entry column(long key) {
        Item item = items.get(key);
        return item == null ? null : item.column;
    }
    /** Whether a column is here and made. */
    boolean finished(long key) {
        Item item = items.get(key);
        return item != null && item.column != null;
    }
    /** Whether a column here was asked for by a zoomed view (see {@link Item#zoomed}). */
    boolean zoomed(long key) {
        Item item = items.get(key);
        return item != null && item.zoomed;
    }
    int size() { return items.size(); }
    int zoomed() { return zoomed; }
}
