package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;
import org.junit.jupiter.api.Test;

/** Where the sea is good for reefs. */
class ReefWatersTest {
    /** A sea of depths in metres, down, whose blocks are ten metres. */
    private static ReefWaters waters(DoubleBinaryOperator depth, AtomicLong lacks, AtomicBoolean waits) { return waters(depth, depth, lacks, waits); }

    /** The same, whose land cover has water where {@code shore} is over 0: the bathymetry's pixels are too wide for a harbour. */
    private static ReefWaters waters(DoubleBinaryOperator depth, DoubleBinaryOperator shore, AtomicLong lacks, AtomicBoolean waits) {
        return waters(depth, shore, lacks, waits, 10, new AtomicLong());
    }

    private static ReefWaters waters(DoubleBinaryOperator depth, DoubleBinaryOperator shore, AtomicLong lacks, AtomicBoolean waits, double metres, AtomicLong reads) {
        return new ReefWaters(new SeaFloor.World() {
            @Override public double coarse(double x, double z) { return -depth.applyAsDouble(x, z); }
            @Override public double fine(double x, double z) { throw new AssertionError("only the bathymetry is asked"); }
            @Override public long[] water(int cx, int cz, boolean roads) {
                reads.incrementAndGet();
                long[] water = new long[4];
                for (int k = 0; k < 256; k++) if (shore.applyAsDouble((cx * 16 + k % 16 + 0.5) * 64, (cz * 16 + k / 16 + 0.5) * 64) > 0) water[k >> 6] |= 1L << (k & 63);
                return water;
            }
            @Override public double cap(int cx, int cz) { throw new AssertionError("no cap is asked"); }
            @Override public boolean deepSea(double x, double z, double half) { return false; }
            @Override public long lackMark() { return lacks.get(); }
            @Override public BooleanSupplier lackedSince(long mark) {
                if (lacks.get() == mark) return null;
                return () -> {
                    if (!waits.get()) return false;
                    lacks.incrementAndGet();
                    return true;
                };
            }
        }, (x, z) -> metres, (x, z) -> 0, metres);
    }

    private static double clear(DoubleBinaryOperator depth, double x, double z) {
        return waters(depth, new AtomicLong(), new AtomicBoolean()).clear(x, z, 27, new ReefWaters.Spot());
    }

    /**
     * A place's sea as the bathymetry has it, within {@link ReefWaters#REACH}, and its climate.
     *
     * @param open  share of it over thirty metres deep
     * @param shelf share over twenty
     * @param sea   share that is sea
     */
    private record Place(String name, double open, double shelf, double sea, double mean, double warmest) {
        double share() { return ReefWaters.mild(mean, warmest) * ReefWaters.clear(open, shelf, sea, warmest); }
    }

    private static final Place[] REEFS = {
            new Place("Great Barrier Reef, Arlington Reef", 0.245, 0.396, 0.999, 24.8, 27.0), new Place("Green Island", 0.045, 0.338, 0.978, 24.6, 26.9),
            new Place("Heron Island", 0.001, 0.563, 0.997, 22.8, 25.6), new Place("Belize, Carrie Bow Cay", 0.468, 0.513, 0.973, 26.4, 27.4),
            new Place("Eilat", 0.262, 0.266, 0.277, 23.9, 31.0), new Place("Hurghada", 0.198, 0.272, 0.526, 24.4, 30.0), new Place("Male", 0.523, 0.659, 0.902, 27.1, 27.7),
            new Place("Bora Bora", 0.816, 0.821, 0.855, 26.1, 26.9), new Place("Bermuda, north", 0.204, 0.255, 0.796, 21.6, 25.9), new Place("Bermuda, south", 0.642, 0.678, 0.803, 21.6, 25.9),
            new Place("Looe Key", 0.465, 0.490, 0.941, 25.0, 27.9), new Place("Molasses Reef", 0.497, 0.523, 0.939, 24.9, 27.8), new Place("Kaneohe", 0.332, 0.352, 0.477, 24.0, 25.5)};
    private static final Place[] NONE = {
            new Place("Tampa Bay", 0, 0, 0.534, 22.5, 27.5), new Place("Clearwater", 0.001, 0.001, 0.597, 22.4, 27.5), new Place("Florida Bay", 0, 0.001, 0.157, 24.6, 27.8),
            new Place("Florida Bay, west", 0, 0, 0.765, 24.6, 27.8), new Place("Biscayne Bay", 0.047, 0.054, 0.835, 24.6, 27.7), new Place("Biscayne Bay, south", 0.012, 0.017, 0.648, 24.6, 27.8),
            new Place("Chesapeake Bay", 0, 0.004, 0.948, 14.7, 24.4), new Place("Persian Gulf", 0.050, 0.842, 1, 26.5, 32.6), new Place("Abu Dhabi", 0, 0.003, 0.821, 27.4, 33.4),
            new Place("Dubai", 0, 0.006, 0.698, 27.5, 33.8), new Place("Amazon mouth", 0, 0, 0.993, 26.6, 27.4), new Place("Mumbai", 0, 0.060, 0.861, 26.6, 27.9)};

    @Test
    void reefsAreWhereTheyAreAndNotInTheBays() {
        for (Place place : REEFS) assertTrue(place.share() > 0.8, place.name + " has its reefs: " + place.share());
        for (Place place : NONE) assertEquals(0, place.share(), place.name + " has none");
    }

    /** The same of places within a harbour or a lagoon: how much of the sea round them is deep, and the share of the ways over the water from them that are free. */
    private record Inside(String name, double open, double way) {
        double share() { double ocean = SeaFloor.ramp(open, 0.6, 0.72); return ocean + (1 - ocean) * ReefWaters.unenclosed(way); }
    }

    @Test
    void harboursByTheDeepHaveNoneAndLagoonsInTheOceanKeepTheirs() {
        for (Inside place : new Inside[] {new Inside("Lake Worth Lagoon", 0.343, 0.11), new Inside("Schottegat", 0.474, 0.04), new Inside("Nassau Harbour", 0.287, 0.12),
                new Inside("Punta Cana's marina", 0.435, 0), new Inside("Havana's harbour", 0.340, 0.07), new Inside("San Juan's harbour", 0.340, 0.12), new Inside("Hamilton's harbour", 0.522, 0.08)})
            assertEquals(0, place.share(), place.name + " has none");
        assertTrue(new Inside("Kingston Harbour", 0.206, 0.26).share() < 0.25, "few in the widest of harbours");
        for (Inside place : new Inside[] {new Inside("Bora Bora's lagoon, east", 0.812, 0.18), new Inside("Bora Bora's lagoon, north", 0.811, 0.14), new Inside("Belize, Carrie Bow Cay", 0.461, 0.92),
                new Inside("Great Barrier Reef, Arlington Reef", 0.222, 1), new Inside("Biscayne's reef line", 0.242, 0.79), new Inside("Male", 0.514, 0.44), new Inside("Eilat", 0.253, 0.45),
                new Inside("Kaneohe", 0.342, 0.50), new Inside("Bermuda, north", 0.207, 0.96), new Inside("Turneffe's lagoon", 0.378, 0.45), new Inside("Off Willemstad", 0.543, 0.56)})
            assertEquals(1, place.share(), 1e-9, place.name + " keeps its reefs");
    }

    /** The coast of {@link #shelf}, moved to the deep's edge, with a harbour behind it, two miles wide and open to the sea by a narrow mouth. */
    private static double harbour(double x, double z) { return x > 0 || x > -400 && Math.abs(z) < (x < -130 ? 160 : 64) ? 1 : -1; }

    /** A floor: sand, mud, or some of each. */
    private enum Bed { SAND, MUD, MIXED }

    /** What grows on it: kelp, seagrass alone, next to nothing, or something between. */
    private enum Life { KELP, GRASS, LITTLE, SOME }

    /**
     * What is on the sea's floor at real places, by the water round them as measured in a world.
     *
     * @param way   share of the ways over the water that are free, as {@link ReefWaters#unenclosed} takes it
     * @param close the same by the nearest points
     */
    private record Floor(String name, Bed bed, Life life, double way, double close, ReefWaters.Round round, double mean, double warmest, double rain) {
        private double outside() { return Math.min(ReefWaters.unenclosed(way), ReefWaters.unenclosed(close)); }

        double clean() {
            double clean = Math.max(ReefWaters.clean(round.shelf(), round.sea()), ReefWaters.banks(mean, rain)) * outside();
            return (1 - round.mud()) * Math.max(clean, ReefWaters.sound(round.near(), round.high()) * ReefWaters.roomy(close));
        }

        double sand() { return Math.max(clean(), (1 - round.mud()) * ReefWaters.faces(round.facing()) * outside()); }
        double kelp() { return clean() * ReefWaters.kelp(round, warmest); }
    }

    private static final Floor[] FLOORS = {
            new Floor("Scheveningen", Bed.SAND, Life.LITTLE, 0.69, 1, new ReefWaters.Round(0, 0.07f, 0.69f, 1, 0, 0, 0), 10.45, 16.74, 945),
            new Floor("Ostend", Bed.SAND, Life.LITTLE, 0.72, 1, new ReefWaters.Round(0, 0, 0.62f, 0.99f, 0, 0, 0), 10.85, 16.95, 869),
            new Floor("Sylt", Bed.SAND, Life.LITTLE, 0.77, 1, new ReefWaters.Round(0, 0, 0.84f, 1, 0, 0, 0), 9.25, 16.05, 768),
            new Floor("Den Helder", Bed.SAND, Life.SOME, 0.56, 1, new ReefWaters.Round(0, 0.12f, 0.83f, 0.97f, 0, 0, 0), 10.35, 16.45, 853),
            new Floor("Blackpool", Bed.SAND, Life.LITTLE, 0.63, 1, new ReefWaters.Round(0.02f, 0.05f, 0.57f, 1, 0, 0, 0), 10.35, 15.25, 990),
            new Floor("Sopot", Bed.MIXED, Life.SOME, 0.54, 1, new ReefWaters.Round(0.03f, 0.1f, 0.41f, 0.81f, 0, 0, 0), 8.35, 17.03, 584),
            new Floor("Coney Island", Bed.SAND, Life.LITTLE, 0.55, 1, new ReefWaters.Round(0, 0.02f, 0.6f, 0.94f, 0.01f, 0, 0), 12.25, 22.95, 1177),
            new Floor("Atlantic City", Bed.SAND, Life.LITTLE, 0.69, 1, new ReefWaters.Round(0, 0.01f, 0.62f, 1, 0, 0, 0), 13.05, 22.75, 1111),
            new Floor("Ocean City", Bed.SAND, Life.LITTLE, 0.66, 1, new ReefWaters.Round(0, 0.06f, 0.67f, 1, 0.01f, 0, 0), 13.96, 23.47, 1096),
            new Floor("Virginia Beach", Bed.SAND, Life.LITTLE, 0.69, 1, new ReefWaters.Round(0, 0.02f, 0.62f, 1, 0, 0, 0), 15.35, 24.51, 1215),
            new Floor("Myrtle Beach", Bed.SAND, Life.LITTLE, 0.7, 1, new ReefWaters.Round(0, 0, 0.65f, 0.98f, 0, 0, 0), 18.35, 26.14, 1350),
            new Floor("Nantucket Sound", Bed.SAND, Life.LITTLE, 1, 1, new ReefWaters.Round(0, 0, 0.99f, 1, 0, 0, 0), 10.15, 19.15, 1118),
            new Floor("Biloxi", Bed.SAND, Life.SOME, 0.82, 1, new ReefWaters.Round(0, 0, 0.68f, 0.99f, 0, 0, 0), 20.15, 27.25, 1673),
            new Floor("Galveston's beach", Bed.SAND, Life.GRASS, 0.77, 1, new ReefWaters.Round(0, 0, 0.8f, 1, 0, 0, 0), 21.25, 27.75, 1307),
            new Floor("Clearwater", Bed.SAND, Life.GRASS, 0.81, 1, new ReefWaters.Round(0, 0, 0.71f, 1, 0, 0, 0), 22.35, 27.45, 1298),
            new Floor("Naples, Florida", Bed.SAND, Life.GRASS, 0.88, 1, new ReefWaters.Round(0, 0, 0.72f, 1, 0, 0, 0), 23.65, 27.55, 1370),
            new Floor("Santa Monica", Bed.SAND, Life.SOME, 0.57, 0.93, new ReefWaters.Round(0.32f, 0.36f, 0.45f, 0.88f, 0.34f, 0.11f, 0), 17.34, 21.64, 360),
            new Floor("San Francisco, Ocean Beach", Bed.SAND, Life.SOME, 0.65, 1, new ReefWaters.Round(0.08f, 0.3f, 0.63f, 0.94f, 0.15f, 0, 0), 13.05, 15.27, 721),
            new Floor("Copacabana", Bed.SAND, Life.GRASS, 0.59, 1, new ReefWaters.Round(0.07f, 0.25f, 0.54f, 0.9f, 0.25f, 0.06f, 0), 23.95, 26.59, 1233),
            new Floor("Venice, the Lido", Bed.SAND, Life.LITTLE, 0.59, 1, new ReefWaters.Round(0, 0.02f, 0.85f, 0.98f, 0, 0, 0), 14.55, 23.05, 894),
            new Floor("Rimini", Bed.SAND, Life.LITTLE, 0.64, 0.98, new ReefWaters.Round(0, 0, 0.55f, 1, 0, 0, 0), 15.45, 24.05, 704),
            new Floor("Tel Aviv", Bed.SAND, Life.GRASS, 0.64, 1, new ReefWaters.Round(0.4f, 0.46f, 0.53f, 0.99f, 0.41f, 0, 0), 20.65, 26.15, 655),
            new Floor("Goa", Bed.SAND, Life.SOME, 0.66, 0.99, new ReefWaters.Round(0.01f, 0.13f, 0.56f, 0.97f, 0, 0, 0), 26.84, 28.02, 3160),
            new Floor("Chennai", Bed.SAND, Life.GRASS, 0.62, 1, new ReefWaters.Round(0.17f, 0.27f, 0.53f, 0.97f, 0.11f, 0, 0), 27.95, 30.25, 1377),
            new Floor("Perth, Cottesloe", Bed.SAND, Life.SOME, 0.62, 1, new ReefWaters.Round(0.02f, 0.03f, 0.49f, 0.95f, 0.07f, 0, 0), 18.65, 23.45, 725),
            new Floor("Elbe's mouth", Bed.SAND, Life.LITTLE, 0.79, 1, new ReefWaters.Round(0, 0, 0.89f, 0.94f, 0, 0, 0), 9.25, 16.45, 900),
            new Floor("Wadden Sea", Bed.SAND, Life.LITTLE, 0.85, 1, new ReefWaters.Round(0, 0.01f, 0.86f, 0.99f, 0, 0, 0), 10.24, 16.45, 865),
            new Floor("Sognefjord", Bed.SAND, Life.KELP, 0.52, 1, new ReefWaters.Round(0, 0, 0, 0, 0, 0.62f, 0), 6.84, 16.95, 1395),
            new Floor("Geiranger", Bed.SAND, Life.KELP, 0.13, 0.47, new ReefWaters.Round(0, 0, 0, 0, 0, 0.88f, 0), 6.7, 16.01, 1655),
            new Floor("Hardanger", Bed.SAND, Life.KELP, 0.33, 0.41, new ReefWaters.Round(0, 0, 0, 0, 0, 0.55f, 0), 7.18, 16.46, 2621),
            new Floor("Bergen", Bed.MIXED, Life.SOME, 0.31, 1, new ReefWaters.Round(0, 0, 0, 0, 0, 0.12f, 0), 7.88, 14.29, 2613),
            new Floor("Oslo fjord", Bed.SAND, Life.KELP, 0.43, 1, new ReefWaters.Round(0, 0, 0, 0, 0, 0.07f, 0), 6.75, 16.95, 978),
            new Floor("Trondheim fjord", Bed.SAND, Life.KELP, 0.56, 1, new ReefWaters.Round(0, 0, 0, 0, 0, 0.07f, 0), 6.35, 14.8, 895),
            new Floor("Milford Sound", Bed.SAND, Life.KELP, 0.14, 0.45, new ReefWaters.Round(0.09f, 0.1f, 0.12f, 0.25f, 0.03f, 0.7f, 0), 11.35, 15.11, 5765),
            new Floor("Howe Sound", Bed.SAND, Life.KELP, 0.45, 1, new ReefWaters.Round(0, 0, 0.03f, 0.05f, 0, 0.43f, 0), 11.15, 17.96, 2587),
            new Floor("Vancouver, Burrard Inlet", Bed.MIXED, Life.SOME, 0.11, 0.29, new ReefWaters.Round(0, 0, 0.02f, 0.03f, 0, 0.22f, 0), 10.74, 17.46, 2380),
            new Floor("Killary Harbour", Bed.SAND, Life.KELP, 0.1, 0.36, new ReefWaters.Round(0, 0, 0.08f, 0.16f, 0, 0.17f, 0), 10.29, 14.39, 1908),
            new Floor("Aysen", Bed.SAND, Life.KELP, 0.43, 1, new ReefWaters.Round(0.02f, 0.04f, 0.13f, 0.21f, 0.06f, 0.56f, 0), 9.45, 14.15, 2831),
            new Floor("Chiloe, Castro", Bed.MIXED, Life.SOME, 0.19, 0.57, new ReefWaters.Round(0, 0, 0.1f, 0.18f, 0.01f, 0.12f, 0), 11.23, 14.86, 1286),
            new Floor("Chaiten", Bed.SAND, Life.KELP, 0.66, 1, new ReefWaters.Round(0.43f, 0.46f, 0.52f, 0.89f, 0.59f, 0.16f, 0), 11.05, 14.45, 4193),
            new Floor("Hood Canal", Bed.SAND, Life.KELP, 0.26, 0.71, new ReefWaters.Round(0.15f, 0.16f, 0.17f, 0.25f, 0.26f, 0.23f, 0), 11.75, 18.45, 1513),
            new Floor("Seattle, Elliott Bay", Bed.SAND, Life.KELP, 0.35, 0.93, new ReefWaters.Round(0.28f, 0.29f, 0.32f, 0.63f, 0.31f, 0, 0), 11.39, 17.5, 1051),
            new Floor("Saronic Gulf", Bed.SAND, Life.GRASS, 0.94, 1, new ReefWaters.Round(0.62f, 0.66f, 0.74f, 0.88f, 0.92f, 0.01f, 0), 18.35, 26.31, 384),
            new Floor("Gulf of Corinth", Bed.SAND, Life.GRASS, 1, 1, new ReefWaters.Round(0.88f, 0.89f, 0.89f, 0.96f, 1, 0.03f, 0), 17.75, 25.75, 458),
            new Floor("Paros, Naousa", Bed.SAND, Life.GRASS, 0.32, 0.63, new ReefWaters.Round(0.35f, 0.4f, 0.66f, 0.96f, 0.2f, 0.03f, 0), 17.93, 23.55, 389),
            new Floor("Bodrum", Bed.SAND, Life.GRASS, 0.48, 1, new ReefWaters.Round(0.28f, 0.32f, 0.44f, 0.8f, 0.29f, 0.05f, 0), 18.55, 24.45, 662),
            new Floor("Hiroshima Bay", Bed.SAND, Life.GRASS, 0.5, 1, new ReefWaters.Round(0.14f, 0.41f, 0.62f, 0.81f, 0.44f, 0.02f, 0), 16.75, 25.86, 1495),
            new Floor("Seto Inland Sea, a narrow strait", Bed.MIXED, Life.SOME, 0.12, 0.32, new ReefWaters.Round(0.08f, 0.2f, 0.48f, 0.69f, 0.1f, 0.01f, 0), 17.08, 26.48, 1295),
            new Floor("Plymouth Sound", Bed.SAND, Life.SOME, 0.32, 0.96, new ReefWaters.Round(0.24f, 0.28f, 0.34f, 0.69f, 0.13f, 0, 0), 11.27, 15.95, 1287),
            new Floor("Rade de Brest", Bed.SAND, Life.SOME, 0.41, 1, new ReefWaters.Round(0.01f, 0.04f, 0.21f, 0.35f, 0.1f, 0, 0), 12.15, 16.35, 995),
            new Floor("New York, Upper Bay", Bed.MUD, Life.LITTLE, 0.35, 1, new ReefWaters.Round(0, 0.01f, 0.24f, 0.35f, 0.01f, 0, 0), 12.35, 23.39, 1186),
            new Floor("Boston", Bed.MUD, Life.LITTLE, 0.13, 0.37, new ReefWaters.Round(0, 0.04f, 0.31f, 0.62f, 0, 0, 0), 10.25, 20.85, 1229),
            new Floor("New Haven", Bed.MUD, Life.LITTLE, 0.22, 0.52, new ReefWaters.Round(0, 0.01f, 0.31f, 0.64f, 0, 0, 0), 11.15, 21.45, 1264),
            new Floor("Baltimore", Bed.MUD, Life.LITTLE, 0.26, 0.66, new ReefWaters.Round(0, 0, 0.28f, 0.46f, 0, 0, 0), 13.45, 24.25, 1182),
            new Floor("Halifax", Bed.MUD, Life.LITTLE, 0.19, 0.55, new ReefWaters.Round(0, 0, 0.02f, 0.02f, 0, 0, 0), 7.15, 17.25, 1436),
            new Floor("San Francisco Bay", Bed.MUD, Life.LITTLE, 0.78, 1, new ReefWaters.Round(0, 0.01f, 0.52f, 0.68f, 0, 0.01f, 0), 13.99, 17.15, 539),
            new Floor("San Diego Bay", Bed.MUD, Life.LITTLE, 0.19, 0.47, new ReefWaters.Round(0.13f, 0.19f, 0.38f, 0.73f, 0.03f, 0, 0), 16.85, 20.25, 254),
            new Floor("Thames at Southend", Bed.MUD, Life.LITTLE, 0.63, 1, new ReefWaters.Round(0, 0, 0.37f, 0.59f, 0, 0, 0), 10.85, 16.55, 616),
            new Floor("Rotterdam", Bed.MUD, Life.LITTLE, 0.06, 0.23, new ReefWaters.Round(0, 0, 0.64f, 0.7f, 0, 0, 0), 10.27, 16.97, 921),
            new Floor("Hamburg", Bed.MUD, Life.LITTLE, 0.08, 0.26, new ReefWaters.Round(0, 0, 0.13f, 0.24f, 0, 0, 0), 9.27, 16.97, 816),
            new Floor("Lisbon, Tagus", Bed.MUD, Life.LITTLE, 0.45, 1, new ReefWaters.Round(0, 0, 0.25f, 0.35f, 0, 0, 0), 16.55, 21.17, 679),
            new Floor("Arcachon", Bed.MUD, Life.LITTLE, 0.58, 1, new ReefWaters.Round(0, 0.07f, 0.39f, 0.53f, 0, 0, 0), 14.25, 20.45, 890),
            new Floor("Mumbai", Bed.MUD, Life.LITTLE, 0.68, 1, new ReefWaters.Round(0, 0, 0.57f, 0.75f, 0, 0, 0), 26.55, 28.06, 2622),
            new Floor("Hong Kong", Bed.MUD, Life.LITTLE, 0.18, 0.37, new ReefWaters.Round(0, 0.01f, 0.28f, 0.47f, 0, 0.07f, 0), 23.16, 28.27, 2191),
            new Floor("Shanghai", Bed.MUD, Life.LITTLE, 0.05, 0.15, new ReefWaters.Round(0, 0, 0.01f, 0.02f, 0, 0, 1), 16.6, 26.76, 1408),
            new Floor("Yangtze mouth", Bed.MUD, Life.LITTLE, 0.48, 0.72, new ReefWaters.Round(0, 0, 0.54f, 0.62f, 0, 0, 1), 16.35, 26.35, 1266),
            new Floor("Tokyo Bay", Bed.MUD, Life.LITTLE, 0.36, 0.54, new ReefWaters.Round(0, 0.09f, 0.43f, 0.8f, 0.01f, 0, 0), 15.69, 24.88, 1533),
            new Floor("Sydney, inner harbour", Bed.MUD, Life.LITTLE, 0.12, 0.35, new ReefWaters.Round(0.13f, 0.15f, 0.26f, 0.51f, 0.01f, 0, 0), 18.02, 21.73, 1131),
            new Floor("Mississippi", Bed.MUD, Life.LITTLE, 0.29, 0.45, new ReefWaters.Round(0.02f, 0.04f, 0.47f, 0.67f, 0.06f, 0, 1), 21.95, 27.55, 1506),
            new Floor("Barataria Bay", Bed.MUD, Life.LITTLE, 0.84, 1, new ReefWaters.Round(0, 0, 0.74f, 0.84f, 0, 0, 1), 21.55, 27.65, 1582),
            new Floor("Galveston Bay", Bed.MUD, Life.LITTLE, 0.91, 1, new ReefWaters.Round(0, 0, 0.77f, 0.94f, 0, 0, 1), 20.85, 27.85, 1319),
            new Floor("Mobile Bay", Bed.MUD, Life.LITTLE, 0.95, 1, new ReefWaters.Round(0, 0, 0.73f, 0.82f, 0, 0, 1), 20.5, 27.45, 1629),
            new Floor("Nile, Rosetta", Bed.MUD, Life.LITTLE, 0.78, 1, new ReefWaters.Round(0.08f, 0.11f, 0.81f, 1, 0, 0, 1), 20.45, 25.85, 197),
            new Floor("Lake Manzala", Bed.MUD, Life.LITTLE, 0.26, 0.63, new ReefWaters.Round(0, 0, 0.59f, 0.77f, 0, 0, 1), 20.56, 25.9, 80),
            new Floor("Niger", Bed.MUD, Life.LITTLE, 0, 0, new ReefWaters.Round(0, 0, 0.02f, 0.04f, 0, 0, 1), 26.28, 27.48, 2344),
            new Floor("Indus", Bed.MUD, Life.LITTLE, 0.8, 1, new ReefWaters.Round(0, 0, 0.72f, 1, 0, 0, 1), 26.15, 29.39, 205),
            new Floor("Ganges", Bed.MUD, Life.LITTLE, 0.67, 1, new ReefWaters.Round(0, 0, 0.41f, 0.54f, 0, 0, 1), 26.45, 28.74, 2709),
            new Floor("Irrawaddy", Bed.MUD, Life.LITTLE, 0.47, 0.52, new ReefWaters.Round(0, 0, 0.46f, 0.75f, 0, 0, 1), 27.08, 28.48, 3309),
            new Floor("Chao Phraya", Bed.MUD, Life.LITTLE, 0.98, 1, new ReefWaters.Round(0, 0, 0.79f, 1, 0, 0, 1), 28.15, 29.45, 1302),
            new Floor("Mekong", Bed.MUD, Life.LITTLE, 0.63, 0.75, new ReefWaters.Round(0, 0, 0.62f, 1, 0, 0, 1), 26.85, 27.95, 1709),
            new Floor("Red River", Bed.MUD, Life.LITTLE, 0.6, 0.73, new ReefWaters.Round(0, 0.31f, 0.69f, 1, 0.09f, 0, 1), 24.25, 29.09, 1765),
            new Floor("Pearl River", Bed.MUD, Life.LITTLE, 0.96, 1, new ReefWaters.Round(0, 0, 0.9f, 0.95f, 0, 0, 1), 22.75, 27.75, 1925),
            new Floor("Orinoco", Bed.MUD, Life.LITTLE, 0.05, 0.15, new ReefWaters.Round(0, 0, 0, 0.01f, 0, 0, 1), 25.95, 26.74, 2192),
            new Floor("Danube", Bed.MUD, Life.LITTLE, 0.92, 1, new ReefWaters.Round(0.3f, 0.54f, 0.83f, 1, 0.57f, 0, 1), 12.55, 22.45, 280),
            new Floor("Po", Bed.MUD, Life.LITTLE, 0.65, 1, new ReefWaters.Round(0.03f, 0.47f, 0.96f, 1, 0.26f, 0, 1), 15.35, 23.45, 714),
            new Floor("Karachi", Bed.MIXED, Life.SOME, 0.68, 1, new ReefWaters.Round(0, 0, 0.58f, 0.98f, 0, 0, 0.29f), 26.05, 29.54, 174),
            new Floor("Monterey", Bed.SAND, Life.KELP, 0.5, 0.68, new ReefWaters.Round(0.54f, 0.57f, 0.61f, 0.97f, 0.58f, 0.01f, 0), 12.85, 14.75, 517),
            new Floor("Cape Town", Bed.SAND, Life.KELP, 0.68, 1, new ReefWaters.Round(0.45f, 0.52f, 0.62f, 0.98f, 0.57f, 0.07f, 0), 16.25, 18.86, 910),
            new Floor("Kommetjie", Bed.SAND, Life.KELP, 0.76, 1, new ReefWaters.Round(0.55f, 0.62f, 0.67f, 1, 0.62f, 0.05f, 0), 16.35, 18.55, 797),
            new Floor("Orkney", Bed.SAND, Life.KELP, 0.51, 0.65, new ReefWaters.Round(0.41f, 0.45f, 0.51f, 0.95f, 0.31f, 0, 0), 8.75, 12.26, 1141),
            new Floor("Norway, Runde", Bed.SAND, Life.KELP, 0.44, 0.65, new ReefWaters.Round(0.01f, 0.01f, 0.02f, 0.03f, 0, 0.03f, 0), 7.48, 12.56, 1644),
            new Floor("Froya", Bed.SAND, Life.KELP, 0.47, 0.77, new ReefWaters.Round(0, 0, 0, 0, 0, 0, 0), 7.15, 12.15, 1091),
            new Floor("Tasmania", Bed.SAND, Life.KELP, 0.38, 0.59, new ReefWaters.Round(0.54f, 0.57f, 0.63f, 0.98f, 0.48f, 0.06f, 0), 12.71, 15.16, 904),
            new Floor("Sydney, off the Heads", Bed.SAND, Life.SOME, 0.61, 1, new ReefWaters.Round(0.37f, 0.41f, 0.53f, 0.96f, 0.28f, 0, 0), 18.15, 21.65, 1162),
            new Floor("Florida Bay", Bed.SAND, Life.GRASS, 0.9, 1, new ReefWaters.Round(0, 0, 0.16f, 0.32f, 0, 0, 0), 24.55, 27.75, 1191),
            new Floor("Florida Keys", Bed.SAND, Life.GRASS, 0.59, 0.96, new ReefWaters.Round(0.14f, 0.16f, 0.94f, 0.99f, 0.01f, 0, 0), 24.85, 27.75, 1117),
            new Floor("Tampa Bay", Bed.SAND, Life.GRASS, 0.77, 1, new ReefWaters.Round(0, 0, 0.58f, 0.77f, 0, 0, 0), 22.55, 27.45, 1383),
            new Floor("Apalachicola", Bed.SAND, Life.GRASS, 0.55, 0.67, new ReefWaters.Round(0, 0, 0.89f, 0.99f, 0, 0, 0), 21.15, 27.15, 1428),
            new Floor("Corpus Christi", Bed.SAND, Life.GRASS, 0.83, 1, new ReefWaters.Round(0, 0, 0.54f, 0.81f, 0, 0, 0), 22.15, 27.75, 847),
            new Floor("Shark Bay", Bed.SAND, Life.GRASS, 0.85, 1, new ReefWaters.Round(0, 0, 0.65f, 0.8f, 0, 0, 0), 22.35, 26.75, 208),
            new Floor("Moreton Bay", Bed.SAND, Life.GRASS, 0.93, 1, new ReefWaters.Round(0.01f, 0.06f, 0.9f, 0.96f, 0.01f, 0, 0), 21.05, 24.35, 1225),
            new Floor("Banc d'Arguin", Bed.SAND, Life.GRASS, 0.63, 0.72, new ReefWaters.Round(0, 0, 0.74f, 0.99f, 0.01f, 0, 0), 23.45, 26.71, 38),
            new Floor("Kerkennah", Bed.SAND, Life.SOME, 0.53, 0.67, new ReefWaters.Round(0, 0.04f, 0.85f, 0.97f, 0, 0, 0), 19.55, 25.87, 279),
            new Floor("Bahamas", Bed.SAND, Life.GRASS, 0.69, 1, new ReefWaters.Round(0.34f, 0.38f, 0.51f, 0.93f, 0.35f, 0, 0), 24.95, 27.75, 1300),
            new Floor("Mallorca", Bed.SAND, Life.GRASS, 0.42, 0.62, new ReefWaters.Round(0.3f, 0.35f, 0.41f, 0.79f, 0.26f, 0, 0), 18.25, 24.66, 424),
            new Floor("Bay of Palma", Bed.SAND, Life.GRASS, 0.72, 1, new ReefWaters.Round(0.18f, 0.23f, 0.43f, 0.72f, 0.21f, 0.03f, 0), 18.25, 24.95, 482),
            new Floor("Nahant", Bed.SAND, Life.SOME, 0.25, 0.54, new ReefWaters.Round(0.08f, 0.2f, 0.45f, 0.85f, 0.13f, 0, 0), 9.92, 20.04, 1274)};

    @Test
    void openCoastsAndFjordsHaveSandAndHarboursAndRiverMouthsMud() {
        for (Floor at : FLOORS) {
            double sand = at.sand();
            switch (at.bed) {
                case SAND -> assertTrue(sand > 0.8, at.name + " is sand: " + sand);
                case MUD -> assertTrue(sand < 0.06, at.name + " is mud: " + sand);
                case MIXED -> assertTrue(sand > 0.1 && sand < 0.9, at.name + " is some of each: " + sand);
            }
            double clean = at.clean(), kelp = at.kelp();
            switch (at.life) {
                case KELP -> assertTrue(kelp > 0.8, at.name + " has kelp: " + kelp);
                case GRASS -> assertTrue(clean > 0.8 && kelp < 0.01, at.name + " has seagrass alone: " + clean + ", " + kelp);
                case LITTLE -> assertTrue(clean < 0.06, at.name + " has hardly a plant: " + clean);
                case SOME -> assertTrue(clean <= sand, at.name);
            }
        }
    }

    /** As much of what lies round Mumbai, the mouth of the Yangtze and San Francisco Bay is sea as off Rimini and Cottesloe. What tells a coast is that one side of it is all sea. */
    @Test
    void aCoastIsToldFromABayByTheSideThatIsAllSea() {
        ReefWaters.Spot spot = new ReefWaters.Spot();
        for (double turn = 0; turn < Math.PI; turn += 0.2) {
            double east = Math.cos(turn), south = Math.sin(turn);
            // No deeper than twelve metres: nothing but its side says that it is no bay.
            DoubleBinaryOperator coast = (x, z) -> x * east + z * south > 0 ? 12 : -5;
            ReefWaters straight = waters(coast, new AtomicLong(), new AtomicBoolean());
            assertEquals(0, straight.clean(60 * east, 60 * south, () -> 0, spot), 1e-6, "few plants");
            assertEquals(1, straight.sand(60 * east, 60 * south, 0, spot), 0.02, "but sand, turned by " + turn);
            // A bay of two thirds as much water, with land to every side but a quarter.
            DoubleBinaryOperator bay = (x, z) -> {
                double out = x * east + z * south, along = Math.abs(z * east - x * south);
                return out > 0 && along < 250 + out ? 12 : -5;
            };
            ReefWaters shut = waters(bay, new AtomicLong(), new AtomicBoolean());
            assertTrue(shut.sand(200 * east, 200 * south, shut.clean(200 * east, 200 * south, () -> 0, spot), spot) < 0.1, "mud in the bay, turned by " + turn);
        }
    }

    /** Where hardly any of what lies round a place is water, the way one sees from it fades out. */
    @Test
    void aNarrowInletHasNoLineAcrossIt() {
        // An inlet one to three of the floor's points wide, off a wide water, bending from one row of points to the next.
        DoubleBinaryOperator sea = (x, z) -> x > 0 || Math.abs(z - 24 * Math.sin(x / 90)) < 14 ? 1 : -1;
        ReefWaters waters = waters((x, z) -> x > 0 ? 60 : -5, sea, new AtomicLong(), new AtomicBoolean());
        ReefWaters.Spot spot = new ReefWaters.Spot();
        double steepest = 0;
        for (double off = -24; off <= 24; off += 4) {
            double last = -1;
            for (double x = 40; x > -500; x -= 0.5) {
                double now = waters.clean(x, 24 * Math.sin(x / 90) + off, () -> 1, spot);
                if (last >= 0) steepest = Math.max(steepest, Math.abs(now - last));
                last = now;
            }
        }
        assertTrue(steepest < 0.08, "half a block on it is another floor: " + steepest);
    }

    @Test
    void greatRiversMudTheirCoastsAndNoOthers() {
        for (double[] at : new double[][] {{29.55, -94.85}, {29.35, -89.95}, {29.0, -89.3}, {30.5, -88.0}, {31.45, 30.35}, {31.35, 32.0}, {24.0, 67.3}, {21.8, 89.7}, {9.6, 106.5}, {13.4, 100.6}, {31.3, 122.1}, {0.5, -50.0}, {45.0, 12.5}})
            assertEquals(1, MuddyCoasts.at(at[0], at[1]), 1e-9, "mud at " + at[0] + ", " + at[1]);
        // Galveston's beach and Corpus Christi, Tampa Bay, Florida Bay, Apalachicola, Shark Bay, Arguin, Rimini, Chennai, Goa, the Lido.
        for (double[] at : new double[][] {{29.25, -94.8}, {27.75, -97.3}, {27.7, -82.55}, {24.95, -80.9}, {29.65, -85.0}, {-25.8, 113.8}, {19.8, -16.4}, {44.07, 12.6}, {13.05, 80.3}, {15.55, 73.74}, {45.41, 12.39}})
            assertTrue(MuddyCoasts.at(at[0], at[1]) < 0.35, "none at " + at[0] + ", " + at[1] + ": " + MuddyCoasts.at(at[0], at[1]));
        // The beaches by the towns beside those rivers: Alexandria's, Port Said and Ras El Bar, Vung Tau and Ho Coc, Dauphin Island and Crystal Beach, Mayaro,
        // Mafia, Hong Kong's and Macau's, Do Son, Bang Saen, Ngwesaung and Chaung Tha, Kuakata, Suryalanka, Mandvi, Rosolina Mare and Lido di Volano.
        for (double[] at : new double[][] {{31.235, 29.95}, {31.1, 29.76}, {31.29, 30.02}, {31.27, 32.3}, {31.52, 31.84}, {10.33, 107.09}, {10.5, 107.47}, {30.25, -88.11}, {29.45, -94.64}, {10.27, -61.0},
                {-7.91, 39.65}, {-7.97, 39.77}, {22.236, 114.197}, {22.23, 113.95}, {22.12, 113.57}, {20.7, 106.79}, {13.28, 100.92}, {16.85, 94.39}, {16.97, 94.45}, {21.81, 90.12}, {15.84, 80.5},
                {22.82, 69.35}, {45.13, 12.33}, {44.8, 12.28}})
            assertTrue(MuddyCoasts.at(at[0], at[1]) < 0.12, "a beach at " + at[0] + ", " + at[1] + ": " + MuddyCoasts.at(at[0], at[1]));
        double last = MuddyCoasts.at(-17, 178);
        assertEquals(0, last);
        // No line at its edge, nor where the degrees of longitude begin again.
        last = MuddyCoasts.at(24, 64);
        for (double east = 64; east < 71; east += 0.01) {
            double now = MuddyCoasts.at(24, east);
            assertTrue(Math.abs(now - last) < 0.05, "at " + east);
            last = now;
        }
        for (double north = -90; north <= 90; north += 7.5) assertEquals(MuddyCoasts.at(north, -180), MuddyCoasts.at(north, 180), 1e-9);
    }

    /** A harbour behind a cool, steep coast: kelp off it, mud in it, and no edge between them. */
    @Test
    void theFloorTurnsToMudGraduallyOnTheWayIntoAHarbour() {
        // Land from z 0 north but for a channel that widens to a basin; the sea falls away to the south.
        DoubleBinaryOperator sea = (x, z) -> z > 0 ? Math.min(400, 8 + z / 4) : Math.abs(x) < (z > -1500 ? 150 : 500) && z > -2500 ? 9 : -5;
        ReefWaters waters = waters(sea, sea, new AtomicLong(), new AtomicBoolean());
        ReefWaters.Spot spot = new ReefWaters.Spot();
        double last = waters.clean(0.5, 1200.5, () -> 0, spot);
        assertTrue(last * waters.kelp(0.5, 1200.5, 15, spot) > 0.95, "off the coast " + last);
        for (int z = 1200; z > -2300; z -= 4) {
            double now = waters.clean(0.5, z + 0.5, () -> 0, spot);
            assertTrue(Math.abs(now - last) < 0.05, "from " + last + " to " + now + " at " + z);
            last = now;
        }
        assertTrue(last < 0.02, "in the basin " + last);
    }

    @Test
    void aHarbourIsShutInAndTheWaterOffItsMouthIsNot() {
        ReefWaters waters = waters((x, z) -> x > -500 ? 400 : -5, ReefWatersTest::harbour, new AtomicLong(), new AtomicBoolean());
        ReefWaters.Spot spot = new ReefWaters.Spot();
        for (int z = -150; z <= 150; z += 50) for (int x = -390; x <= -270; x += 30)
            assertTrue(waters.clear(x, z, 27, spot) < 0.35, "in the harbour at " + x + ", " + z + ": " + waters.clear(x, z, 27, spot));
        double before = 1, steepest = 0;
        for (int x = 1200; x > -390; x -= 5) {
            double now = waters.clear(x, 0, 27, spot);
            steepest = Math.max(steepest, Math.abs(now - before));
            before = now;
        }
        assertTrue(steepest < 0.12, "and no line at which reefs end: " + steepest);
        assertEquals(1, waters.clear(900, 0, 27, spot), 0.02, "the coast outside has its reefs");
    }

    /** Basins of a few hundred blocks by the open sea, smaller than the points looked from are apart: wherever those lie, none is taken for the sea outside. */
    @Test
    void aSmallMarinaByTheOpenSeaHasNoReef() {
        DoubleBinaryOperator round = (x, z) -> x > 320 || Math.hypot(x - 32, z - 32) < 170 || x > 32 && Math.abs(z - 32) < 32 ? 1 : -1;
        // Behind a wall 60 blocks thick, and open to the sea by a gap of 30.
        DoubleBinaryOperator walled = (x, z) -> x > 220 || x > 0 && x < 160 && Math.abs(z) < 50 || x > 0 && Math.abs(z) < 15 ? 1 : -1;
        int inside = 0, outside = 0;
        double sum = 0;
        for (int phase = 0; phase < 64; phase++) {
            double dx = phase % 8 * 32, dz = phase / 8 * 32;
            for (boolean wall : new boolean[] {false, true}) {
                DoubleBinaryOperator shore = wall ? walled : round;
                ReefWaters waters = waters((x, z) -> x > 300 ? 400 : -5, (x, z) -> shore.applyAsDouble(x - dx, z - dz), new AtomicLong(), new AtomicBoolean(), 1, new AtomicLong());
                ReefWaters.Spot spot = new ReefWaters.Spot();
                for (double[] at : wall ? new double[][] {{20, 0}, {80, -40}, {80, 0}, {140, 30}} : new double[][] {{-1, 32}, {0, 32}, {32, 32}, {32, -100}, {-100, 60}, {120, 120}}) {
                    double clear = waters.clear(at[0] + dx, at[1] + dz, 27, spot);
                    sum += clear;
                    // By the gap one does see some of the sea.
                    assertTrue(clear < 0.45, (wall ? "in the walled basin at " : "in the round harbour at ") + at[0] + ", " + at[1] + ", moved by " + dx + ", " + dz + ": " + clear);
                    inside++;
                }
                for (int x = 400; x <= 1500; x += 100) {
                    assertEquals(1, waters.clear(x + dx, 700 + dz, 27, spot), 0.02, "the coast outside has its reefs, " + x);
                    outside++;
                }
            }
        }
        assertEquals(64 * 10, inside);
        assertTrue(sum / inside < 0.03, "hardly any on the whole: " + sum / inside);
        assertEquals(64 * 24, outside);
    }

    /** A round marina built out into the sea: the points wide apart all lie in the water, inside its wall or outside. */
    @Test
    void aWalledMarinaInTheSeaHasNoReefThoughNoPointFindsItsWall() {
        // Six metres of water off a coast at x = 32, and the deep from x = 900; the wall is 68 blocks thick, with a gap of 32 to the east.
        DoubleBinaryOperator shore = (x, z) -> {
            double out = Math.hypot(x - 224, z - 160);
            return out < 144 || x > 224 && Math.abs(z - 160) < 16 || out > 212 && x > 32 ? 1 : -1;
        };
        ReefWaters marina = waters((x, z) -> x > 900 ? 400 : -6, shore, new AtomicLong(), new AtomicBoolean(), 1, new AtomicLong());
        double there = marina.clear(272.5, 136.5, 27, new ReefWaters.Spot());
        assertTrue(there < 0.1, "in the marina: " + there);
        // The same wherever it lies to the points, and one a little wider and farther out with its gap to the north.
        for (int phase = 0; phase < 64; phase++) {
            double dx = phase % 8 * 32, dz = phase / 8 * 32;
            ReefWaters waters = waters((x, z) -> x > 900 ? 400 : -6, (x, z) -> {
                double out = Math.hypot(x - dx - 600, z - dz);
                return x > 32 && (out < 160 || out > 224 || z < dz && Math.abs(x - dx - 600) < 16) ? 1 : -1;
            }, new AtomicLong(), new AtomicBoolean(), 1, new AtomicLong());
            ReefWaters.Spot spot = new ReefWaters.Spot();
            for (double[] at : new double[][] {{0, 0}, {60, 60}, {-60, 60}, {0, 110}, {110, 0}, {-110, 0}}) {
                double clear = waters.clear(600 + dx + at[0], dz + at[1], 27, spot);
                assertTrue(clear < 0.3, "at " + at[0] + ", " + at[1] + ", moved by " + dx + ", " + dz + ": " + clear);
            }
            assertEquals(1, waters.clear(1500, 900, 27, spot), 0.02, "the open coast by it");
        }
    }

    /** Land, then a bay four metres deep behind a shelf, whose edge is at x = 0 with deep sea to the east. */
    private static double shelf(double x, double z) { return x < -6000 ? -5 : x < 0 ? 4 : 400; }

    @Test
    void aReefLineFollowsTheShelfsEdgeAndTheBayBehindHasNone() {
        assertEquals(1, clear(ReefWatersTest::shelf, -200, 0), "two kilometres from the deep");
        assertEquals(0, clear(ReefWatersTest::shelf, -2500, 0), "twenty-five from it");
        double before = 1, steepest = 0;
        for (int x = -200; x > -2500; x -= 5) {
            double now = clear(ReefWatersTest::shelf, x, 0);
            assertTrue(now <= before + 1e-9, "ever less towards the bay");
            steepest = Math.max(steepest, before - now);
            before = now;
        }
        assertTrue(steepest < 0.03, "and no line at which it ends: " + steepest);
    }

    @Test
    void theAnswerIsOneInWhateverOrderItIsAskedFor() {
        ReefWaters waters = waters(ReefWatersTest::shelf, new AtomicLong(), new AtomicBoolean());
        double[] there = new double[400], back = new double[400];
        ReefWaters.Spot spot = new ReefWaters.Spot();
        for (int k = 0; k < 400; k++) there[k] = waters.clear(-3000 + k * 9, k * 7, 27, spot);
        for (int k = 399; k >= 0; k--) back[k] = waters(ReefWatersTest::shelf, new AtomicLong(), new AtomicBoolean()).clear(-3000 + k * 9, k * 7, 27, new ReefWaters.Spot());
        org.junit.jupiter.api.Assertions.assertArrayEquals(back, there);
    }

    @Test
    void whatWasMadeAnewOnceItsDataCameIsKept() {
        AtomicLong lacks = new AtomicLong(), reads = new AtomicLong();
        AtomicBoolean refused = new AtomicBoolean(true);
        ReefWaters waters = waters((x, z) -> {
            if (refused.get()) lacks.incrementAndGet();
            return shelf(x, z);
        }, (x, z) -> {
            if (refused.get()) lacks.incrementAndGet();
            return shelf(x, z);
        }, lacks, refused, 10, reads);
        for (int k = 0; k < 20; k++) waters.clear(-700 - 40 * k, 300 * k, 27, new ReefWaters.Spot());
        refused.set(false);
        double[] first = new double[20];
        long before = reads.get();
        for (int k = 0; k < 20; k++) first[k] = waters.clear(-700 - 40 * k, 300 * k, 27, new ReefWaters.Spot());
        assertTrue(reads.get() > before, "made anew with the data");
        before = reads.get();
        for (int k = 0; k < 20; k++) assertEquals(first[k], waters.clear(-700 - 40 * k, 300 * k, 27, new ReefWaters.Spot()));
        assertEquals(before, reads.get(), "and not made once more at every asking");
    }

    @Test
    void anAnswerMadeWithoutItsDataIsMadeAgain() {
        AtomicLong lacks = new AtomicLong();
        AtomicBoolean refused = new AtomicBoolean(true);
        ReefWaters waters = waters((x, z) -> {
            if (!refused.get()) return shelf(x, z);
            lacks.incrementAndGet();
            return 0;
        }, lacks, refused);
        ReefWaters.Spot spot = new ReefWaters.Spot();
        assertEquals(0, waters.clear(-200, 0, 27, spot));
        long mark = lacks.get();
        assertEquals(0, waters.clear(-200, 0, 27, spot));
        assertTrue(lacks.get() > mark, "ground made from what is kept is known to lack it too");
        refused.set(false);
        assertEquals(1, waters.clear(-200, 0, 27, spot), "as if nothing had ever been refused");
    }

    /** How shut in a place is counts for less the more of the sea round it is open: said without the depths, it was kept when they came. */
    @Test
    void whatWasSaidWithoutTheDepthsIsNotKeptWhenTheyCome() {
        AtomicLong lacks = new AtomicLong();
        AtomicBoolean refused = new AtomicBoolean(true);
        // A basin with walls round it, with more than half its round in the deep sea.
        ReefWaters waters = waters((x, z) -> {
            if (!refused.get()) return x > -360 ? 400 : 5;
            lacks.incrementAndGet();
            return 25;
        }, (x, z) -> Math.max(Math.abs(x), Math.abs(z)) < 220 ? 1 : -1, lacks, refused);
        ReefWaters.Spot spot = new ReefWaters.Spot();
        double without = waters.clean(8, 8, () -> 1, spot);
        assertEquals(without, waters.clean(8, 8, () -> 1, spot));
        refused.set(false);
        double with = waters.clean(8, 8, () -> 1, new ReefWaters.Spot());
        assertTrue(with > 0.05 && with < 0.95 && Math.abs(with - without) > 0.05, "what this is about: " + without + ", then " + with);
        assertEquals(with, waters.clean(8, 8, () -> 1, spot), "the thread that asked before");
        double[] other = new double[1];
        Thread fresh = new Thread(() -> other[0] = waters.clean(8, 8, () -> 1, new ReefWaters.Spot()));
        fresh.start();
        try { fresh.join(); } catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        assertEquals(with, other[0]);
    }
}
