#!/usr/bin/env python3
"""Compile the actual lake-depth method against a frozen pre-optimization reference.

No Gradle, Minecraft boot, network or data downloads. Requires Python 3 and JDK 21+.
Run from any directory; --generator and --rules support testing individual file copies.
Probe counts include the unchanged pond-size search. Timings use synthetic cover only.
"""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile

BASELINE = r"""
private int lakeDepth(int x, int z, int voxel, double cap, boolean shallowProfile) {
        double scale = Math.max(1, voxel / 6.0), inner = 0, distance = -1;
        for (int radius : RINGS) {
            double r = radius * scale;
            int land = 0;
            for (int k = 0; k < 8; k++) {
                int code = cover(x + RING_X[k] * r, z + RING_Z[k] * r, voxel);
                if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) land++;
            }
            if (land > 0) {
                distance = inner + (r - inner) * (1 - land / 8.0);
                // Resolve only the near bank. No extra source, water-level lookup or recursive generation.
                if (shallowProfile && voxel <= RIVER_VOXEL && radius <= 36) {
                    double nearest = r;
                    for (int k = 0; k < 8; k++) {
                        final double dx = RING_X[k], dz = RING_Z[k];
                        double edge = ShoreRules.edgeDistance(inner, r, d -> {
                            int code = cover(x + dx * d, z + dz * d, voxel);
                            return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA;
                        });
                        nearest = Math.min(nearest, edge);
                    }
                    distance = nearest;
                }
                break;
            }
            inner = r;
        }
        if (distance < 0) distance = inner * 1.4;
        // A small pond, however steep the ground round it, is not a deep basin (#287): bound the depth by the
        // water body's size, read only where the shore distance alone would make it deeper than a pond.
        if (1.2 + distance / 6.0 > POND_DEPTH_FREE) {
            double radius = bodyRadius((px, pz) -> {
                int code = cover(px, pz, voxel);
                return code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA;
            }, x, z, scale);
            cap = Math.min(cap, bodyDepthCap(radius));
        }
        double noise = patches.getValue(x / 23.0, z / 23.0);
        return shallowProfile ? ShoreRules.lakeDepth(distance, noise, cap, MAX_LAKE_DEPTH)
                : cappedLakeDepth(distance, noise, cap);
    }
"""

PRIOR_EDGE = """
    static double priorEdgeDistance(double inner, double outer, java.util.function.DoublePredicate water) {
        if (water.test(outer)) return Double.POSITIVE_INFINITY;
        if (!water.test(inner)) return inner;
        for (int i = 0; i < 4; i++) {
            double middle = (inner + outer) * 0.5;
            if (water.test(middle)) inner = middle; else outer = middle;
        }
        return (inner + outer) * 0.5;
    }
"""


def method(source, signature):
    start = source.index(signature)
    opening = source.index("{", start)
    depth = 1
    end = opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def harness(generator):
    declarations = []
    for name in ["RING_X", "RINGS", "BODY_RAYS", "POND_DEPTH_FREE", "MAX_LAKE_DEPTH", "RIVER_VOXEL"]:
        line = next(line.strip() for line in generator.splitlines()
                    if re.search(r"\b" + name + r"\s*=", line) and "static final" in line)
        declarations.append(line.replace("private ", ""))
    shared = "\n".join(declarations)
    for signature in ["static double bodyRadius(", "static double bodyDepthCap(", "static int cappedLakeDepth("]:
        shared += "\n" + method(generator, signature)
    signature = "private int lakeDepth(int x, int z, int voxel, double cap, boolean shallowProfile)"
    versions = []
    for name, source in [("Prior", BASELINE), ("Current", method(generator, signature))]:
        source = source.replace(signature, "int depth(int x, int z, int voxel, double cap, boolean shallowProfile)")
        source = source.replace("double noise = patches.getValue", "lastDistance = distance; lastCap = cap;\n        double noise = patches.getValue")
        if name == "Prior":
            source = source.replace("ShoreRules.edgeDistance", "priorEdgeDistance")
        versions.append("static final class " + name + " extends Probe {\n" + source + "\n}")
    return r"""
package io.earthplatform.minecraft.cubic.earth;
import java.util.Random;
import java.util.function.DoubleBinaryOperator;
public class ShoreSearchRegression {
    static final class WorldCoverSource { static final int WATER = 80, NO_DATA = 0; }
    static final class Mth { static int clamp(int n, int low, int high) { return Math.max(low, Math.min(high, n)); } }
    @FunctionalInterface interface WaterProbe { boolean water(double x, double z); }
""" + shared + PRIOR_EDGE + r"""
    static abstract class Probe {
        DoubleBinaryOperator source;
        long calls;
        double lastDistance, lastCap, noise;
        final Noise patches = new Noise();
        final class Noise { double getValue(double x, double z) { return noise; } }
        int cover(double x, double z, int voxel) { calls++; return (int) source.applyAsDouble(x, z); }
        abstract int depth(int x, int z, int voxel, double cap, boolean shallow);
        void reset(DoubleBinaryOperator source, double noise) { this.source = source; this.noise = noise; calls = 0; }
    }
""" + "\n".join(versions) + r"""
    static final Prior prior = new Prior();
    static final Current current = new Current();
    static long cases, before, after;
    static void check(String label, DoubleBinaryOperator source, int x, int z, int voxel,
                      double cap, double noise, boolean shallow, long saved) {
        prior.reset(source, noise); current.reset(source, noise);
        int a = prior.depth(x, z, voxel, cap, shallow), b = current.depth(x, z, voxel, cap, shallow);
        if (a != b || Double.doubleToLongBits(prior.lastDistance) != Double.doubleToLongBits(current.lastDistance)
                || Double.doubleToLongBits(prior.lastCap) != Double.doubleToLongBits(current.lastCap))
            throw new AssertionError(label + " output/distance/cap differ: " + a + "/" + b + " distances "
                    + prior.lastDistance + "/" + current.lastDistance);
        if (current.calls > prior.calls || saved >= 0 && prior.calls - current.calls != saved)
            throw new AssertionError(label + " probes " + prior.calls + "/" + current.calls + " expected saving " + saved);
        cases++; before += prior.calls; after += current.calls;
    }
    // Coordinate-exact endpoints plus deliberately nonmonotone interiors: no assumption of a convex lake.
    static DoubleBinaryOperator rays(int ring, int mask, int centre, int x, int z, int voxel, long salt) {
        double scale = Math.max(1, voxel / 6.0);
        return (px, pz) -> {
            if (px == x && pz == z) return centre;
            for (int j = 0; j < RINGS.length; j++) for (int k = 0; k < 8; k++) {
                double r = RINGS[j] * scale;
                if (px == x + RING_X[k] * r && pz == z + RING_Z[k] * r)
                    return j == ring && (mask & 1 << k) != 0 ? 30 : (k % 2 == 0 ? 80 : 0);
            }
            long h = Double.doubleToLongBits(px) ^ Long.rotateLeft(Double.doubleToLongBits(pz), 23) ^ salt;
            h = (h ^ h >>> 30) * 0xbf58476d1ce4e5b9L;
            return (h & 3) == 0 ? 30 : (h & 1) == 0 ? 80 : 0;
        };
    }
    static void exhaustive() {
        for (int ring = 0; ring < 4; ring++) for (int mask = 0; mask < 256; mask++)
            for (int centre : new int[]{0, 80, 30}) for (int voxel : new int[]{1, 6, 8, 9, 64}) {
                boolean refines = mask != 0 && ring < 3 && voxel <= RIVER_VOXEL;
                int land = Integer.bitCount(mask);
                long saved = !refines ? 0 : ring > 0 ? 8 + land : 7 + land;
                // Dry centre skips all four midpoints on every land ray in both versions.
                check("ray ring=" + ring + " mask=" + mask + " centre=" + centre + " voxel=" + voxel,
                        rays(ring, mask, centre, 37, -61, voxel, mask * 31L), 37, -61, voxel, 40, 0.73, true, saved);
                check("legacy", rays(ring, mask, centre, 37, -61, voxel, 0), 37, -61, voxel, 40, -0.51, false, 0);
            }
    }
    static DoubleBinaryOperator[] shapes() {
        return new DoubleBinaryOperator[]{
            (x,z) -> x < 0 ? 80 : 30, // straight bank
            (x,z) -> x*x + z*z < 25*25 ? 80 : 30, // pond
            (x,z) -> x*x/400 + z*z/6400 < 1 ? 80 : 30, // elongated lake
            (x,z) -> Math.abs(z - 8*Math.sin(x/20)) < 6 ? 80 : 30, // winding channel
            (x,z) -> Math.abs(z) < 2 || Math.abs(x) < 2 ? 80 : 30, // narrow cross
            (x,z) -> x*x + z*z < 4 || x*x + z*z > 900 ? 30 : 80, // central islet
            (x,z) -> Math.abs(x) % 12 < 5 ? 80 : 30, // disconnected bands
            (x,z) -> x < -10 ? 0 : x < 10 ? 80 : 30, // no-data water boundary
            (x,z) -> 0, (x,z) -> 80, (x,z) -> 30
        };
    }
    static void varied() {
        Random random = new Random(0x51a0beefL);
        int[] voxels = {-1,0,1,2,4,6,8,9,16,64,Integer.MAX_VALUE,Integer.MIN_VALUE};
        double[] caps = {-3,0,1,2,4,17.5,40,100,Double.NaN,Double.POSITIVE_INFINITY};
        double[] noises = {-3,-1,-0.0,0,0.15,1,3,Double.NaN};
        var shapes = shapes();
        for (int i = 0; i < 24000; i++) {
            int x = i % 29 == 0 ? Integer.MAX_VALUE : i % 31 == 0 ? Integer.MIN_VALUE : random.nextInt(151)-75;
            int z = i % 37 == 0 ? Integer.MIN_VALUE : random.nextInt(151)-75;
            DoubleBinaryOperator shape = shapes[i % shapes.length];
            int voxel = voxels[i % voxels.length];
            DoubleBinaryOperator source = i % 3 == 0 ? rays(i % 4, random.nextInt(256), i % 7 == 0 ? 30 : 0,
                    x, z, voxel, i) : shape;
            boolean shallow = (i & 1) == 0;
            check("varied " + i, source, x, z, voxel, caps[i % caps.length], noises[i % noises.length], shallow,
                    !shallow || voxel > RIVER_VOXEL ? 0 : -1);
        }
    }
    static void realistic() {
        long a = before, b = after, count = cases;
        for (var shape : shapes()) for (int voxel : new int[]{1,4,8,16})
            for (int x = -45; x <= 45; x += 3) for (int z = -45; z <= 45; z += 3)
                for (boolean shallow : new boolean[]{false,true})
                    check("shape at " + x + "," + z, shape, x,z,voxel,40,0.3,shallow,
                            !shallow || voxel > RIVER_VOXEL ? 0 : -1);
        System.out.printf("Realistic fixtures: %,d cases; probes %,d -> %,d (%.2f%% fewer)%n",
                cases-count,before-a,after-b,100.0*((before-a)-(after-b))/(before-a));
    }
    static volatile long sink;
    static long bench(Probe probe, DoubleBinaryOperator[] shapes, int rounds, boolean shallow) {
        long sum = 0, start = System.nanoTime();
        for (int r = 0; r < rounds; r++) for (var shape : shapes) {
            probe.source = shape; probe.noise = 0.3;
            for (int x = -24; x <= 24; x += 3) for (int z = -24; z <= 24; z += 3)
                sum += probe.depth(x, z, 1, 40, shallow);
        }
        sink = sum;
        return System.nanoTime() - start;
    }
    public static void main(String[] args) {
        exhaustive(); varied(); realistic();
        System.out.printf("PASS %,d cases; exact depth, distance and cap; probes %,d -> %,d (%.2f%% fewer)%n",
                cases, before, after, 100.0 * (before-after)/before);
        for (int ring = 0; ring < 3; ring++) for (int mask : new int[]{1,15,255}) {
            var source = rays(ring,mask,80,0,0,1,42);
            prior.reset(source,0); current.reset(source,0);
            prior.depth(0,0,1,40,true); current.depth(0,0,1,40,true);
            System.out.printf("ring %d land %d: %d -> %d probes%n", RINGS[ring],Integer.bitCount(mask),prior.calls,current.calls);
        }
        if (args.length == 0) return;
        var shapes = shapes();
        for (boolean shallow : new boolean[]{false,true}) {
            for (int i = 0; i < 5; i++) { bench(prior,shapes,20,shallow); bench(current,shapes,20,shallow); }
            for (int i = 0; i < 5; i++) {
                long a,b;
                if ((i & 1) == 0) { a=bench(prior,shapes,100,shallow); b=bench(current,shapes,100,shallow); }
                else { b=bench(current,shapes,100,shallow); a=bench(prior,shapes,100,shallow); }
                System.out.printf("synthetic timing shallow=%s %d: %.2f -> %.2f ms (%.2fx)%n",shallow,i+1,a/1e6,b/1e6,(double)a/b);
            }
        }
    }
}
"""


def main():
    root = Path(__file__).resolve().parents[1] / "src/main/java/io/earthplatform/minecraft/cubic/earth"
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--generator", type=Path, default=root / "EarthGenerator.java")
    parser.add_argument("--rules", type=Path, default=root / "ShoreRules.java")
    parser.add_argument("--benchmark", action="store_true", help="also print synthetic CPU timings")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="shore-search-") as directory:
        work = Path(directory)
        (work / "ShoreRules.java").write_text(args.rules.read_text())
        (work / "ShoreSearchRegression.java").write_text(harness(args.generator.read_text()))
        subprocess.run(["javac", "--release", "21", "-d", str(work),
                        str(work / "ShoreRules.java"), str(work / "ShoreSearchRegression.java")], check=True)
        subprocess.run(["java", "-cp", str(work),
                        "io.earthplatform.minecraft.cubic.earth.ShoreSearchRegression"]
                       + (["benchmark"] if args.benchmark else []), check=True)


if __name__ == "__main__":
    main()
