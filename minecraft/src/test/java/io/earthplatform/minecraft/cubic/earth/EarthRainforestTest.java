package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

/** The lattice that parts a lowland rainforest's canopy into crowns. */
class EarthRainforestTest {
    private static final IntBinaryOperator ROLL = (x, z) -> (int) (it.unimi.dsi.fastutil.HashCommon.mix((long) x << 32 | z & 0xFFFFFFFFL) >>> 48);

    @Test void cellsHoldOneCrownEachWithHeightsAndGreensThatVary() {
        Map<Long, EarthRainforest.Cell> points = new HashMap<>();
        var crowns = new EnumMap<EarthRainforest.Crown, Integer>(EarthRainforest.Crown.class);
        var greens = new EnumMap<Tree, Integer>(Tree.class);
        for (int z = -270; z < 270; z++) for (int x = -270; x < 270; x++) {
            EarthRainforest.Cell cell = EarthRainforest.at(1234L, x, z, ROLL);
            // A column's cell is near it, and the same from every column that shares it.
            assertTrue(Math.abs(cell.x() - x) <= 2 * EarthRainforest.CELL && Math.abs(cell.z() - z) <= 2 * EarthRainforest.CELL);
            assertEquals(cell, points.computeIfAbsent((long) cell.x() << 32 | cell.z() & 0xFFFFFFFFL, k -> cell));
        }
        for (EarthRainforest.Cell cell : points.values()) {
            crowns.merge(cell.crown(), 1, Integer::sum);
            greens.merge(cell.leaves(), 1, Integer::sum);
        }
        assertTrue(points.size() > 3000 && points.size() < 4200, "about one crown a cell: " + points.size());
        for (EarthRainforest.Crown crown : EarthRainforest.Crown.values()) assertTrue(crowns.containsKey(crown), crown.toString());
        assertTrue(crowns.get(EarthRainforest.Crown.EMERGENT) < points.size() / 8, "emergents are scattered");
        assertTrue(crowns.get(EarthRainforest.Crown.GAP) < points.size() / 8, "gaps are small");
        assertTrue(greens.size() >= 5 && greens.values().stream().mapToInt(Integer::intValue).max().orElseThrow() < points.size() / 2, greens.toString());
    }

    @Test void farCrownsStandAsTallAsTheTreesUpClose() {
        for (int roll = 0; roll < 100; roll++) {
            assertTrue(EarthRainforest.height(EarthRainforest.Crown.GAP, roll) < 12);
            assertTrue(EarthRainforest.height(EarthRainforest.Crown.SMALL, roll) <= 16);
            int canopy = EarthRainforest.height(EarthRainforest.Crown.CANOPY, roll);
            assertTrue(canopy >= 18 && canopy <= 24);
            assertTrue(EarthRainforest.height(EarthRainforest.Crown.EMERGENT, roll) > canopy + 3);
        }
    }
}
