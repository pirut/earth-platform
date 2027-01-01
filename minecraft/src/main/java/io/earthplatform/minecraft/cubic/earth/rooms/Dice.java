package io.earthplatform.minecraft.cubic.earth.rooms;

/** A small seeded random stream, so a plan depends on nothing but its shape. */
final class Dice {
    private long state;

    Dice(long seed) { state = seed; }

    private long next() {
        long v = state += 0x9e3779b97f4a7c15L;
        v = (v ^ v >>> 30) * 0xbf58476d1ce4e5b9L;
        v = (v ^ v >>> 27) * 0x94d049bb133111ebL;
        return v ^ v >>> 31;
    }

    /** Spreads a small number over all bits. */
    static long mix(long v) { return new Dice(v).next(); }

    /** From 0 up to but not including the bound. */
    int below(int bound) { return bound <= 1 ? 0 : (int) ((next() >>> 33) * bound >>> 31); }
    float unit() { return (next() >>> 40) * 0x1p-24f; }
    boolean chance(float p) { return unit() < p; }
}
