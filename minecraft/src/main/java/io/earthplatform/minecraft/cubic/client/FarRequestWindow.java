package io.earthplatform.minecraft.cubic.client;

/**
 * How many far columns may be asked of the server and not yet back: about a second of what the server has lately
 * been sending. It was a fixed 192, kept short so the server's queue holds what the player wants most now; but a
 * server with ten workers finishes 192 columns before the next tick's requests reach it, and then sits idle. On a
 * fourteen-core machine that left half the cores unused while the far view filled, and the view in sight took
 * twice as long as with a long queue. A second of the server's own pace keeps its workers fed and the queue no
 * staler than a second, whatever the machine.
 */
final class FarRequestWindow {
    /** Ticks counted: a second. */
    static final int TICKS = 20;
    private final int least, most;
    private final int[] received = new int[TICKS];
    private int at, sum;

    FarRequestWindow(int least, int most) {
        this.least = least;
        this.most = Math.max(least, most);
    }

    /** A real column came from the server. */
    void received() {
        received[at]++;
        sum++;
    }

    /** A tick passed. */
    void tick() {
        at = (at + 1) % TICKS;
        sum -= received[at];
        received[at] = 0;
    }

    /** Columns to keep asked for now. */
    int size() { return Math.clamp(sum, least, most); }
}
