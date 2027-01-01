package io.earthplatform.geography.globe;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Hand-written test geometry, in z14 tile units. No external map or network needed. */
public final class CityFixture {
    private CityFixture() {}

    private static final class Message extends ByteArrayOutputStream {
        Message number(int n) {
            while ((n & ~127) != 0) {
                write(128 | n & 127);
                n >>>= 7;
            }
            write(n);
            return this;
        }
        Message delta(int d) { return number((d << 1) ^ (d >> 31)); }
        Message field(int tag, byte[] bytes) {
            number(tag).number(bytes.length);
            writeBytes(bytes);
            return this;
        }
        Message field(int tag, Message m) { return field(tag, m.toByteArray()); }
        Message text(int tag, String s) { return field(tag, s.getBytes(UTF_8)); }
    }

    public static byte[] building(int height, int[]... paths) { return building(height, 0, paths); }

    /** A part that starts {@code base} metres up, as a tower over a hall. */
    public static byte[] building(int height, int base, int[][] paths) {
        Message points = new Message();
        int x = 0, z = 0;
        for (int[] path : paths) {
            points.number(9).delta(path[0]-x).delta(path[1]-z).number(((path.length/2-1)<<3) | 2);
            x = path[0];
            z = path[1];
            for (int i = 2; i < path.length; i += 2) {
                points.delta(path[i]-x).delta(path[i+1]-z);
                x = path[i];
                z = path[i+1];
            }
            points.number(15);
        }
        Message feature = new Message().field(18, base == 0 ? new byte[]{0,0} : new byte[]{0,0,1,1}).number(24).number(3).field(34, points);
        Message layer = new Message().text(10, "building").field(18, feature).text(26, "render_height");
        if (base != 0) layer.text(26, "render_min_height");
        layer.field(34, new Message().number(40).number(height));
        if (base != 0) layer.field(34, new Message().number(40).number(base));
        layer.number(40).number(4096).number(120).number(2);
        return new Message().field(26, layer).toByteArray();
    }

    /**
     * One layer holding one feature of string attributes. Type 1 is points (one path of x, z pairs), 2 a line and
     * 3 a polygon, clockwise. A tile may repeat a layer, so {@link #join} builds larger ones.
     */
    public static byte[] layer(String name, int type, String[] attributes, int[]... paths) {
        Message shape = new Message(), tags = new Message();
        int x = 0, z = 0;
        for (int[] path : paths) {
            if (type == 1) shape.number(path.length/2 << 3 | 1);
            for (int i = 0; i < path.length; i += 2) {
                if (type != 1 && i == 0) shape.number(9);
                if (type != 1 && i == 2) shape.number(path.length/2-1 << 3 | 2);
                shape.delta(path[i]-x).delta(path[i+1]-z);
                x = path[i];
                z = path[i+1];
            }
            if (type == 3) shape.number(15);
        }
        for (int i = 0; i < attributes.length; i++) tags.number(i/2);
        Message layer = new Message().text(10, name)
                .field(18, new Message().field(18, tags).number(24).number(type).field(34, shape));
        for (int i = 0; i < attributes.length; i += 2) layer.text(26, attributes[i]);
        for (int i = 1; i < attributes.length; i += 2) layer.field(34, new Message().text(10, attributes[i]));
        return new Message().field(26, layer.number(40).number(4096).number(120).number(2)).toByteArray();
    }

    /** A sea ({@code ocean}) or a {@code lake} with its number, as one ring. */
    public static byte[] water(String kind, int id, int... ring) {
        Message shape = new Message().number(9).delta(ring[0]).delta(ring[1]).number(ring.length / 2 - 1 << 3 | 2);
        for (int i = 2; i < ring.length; i += 2) shape.delta(ring[i] - ring[i - 2]).delta(ring[i + 1] - ring[i - 1]);
        Message feature = new Message().field(18, new byte[] {0, 0, 1, 1}).number(24).number(3).field(34, shape.number(15));
        Message layer = new Message().text(10, "water").field(18, feature).text(26, "class").text(26, "id")
                .field(34, new Message().text(10, kind)).field(34, new Message().number(40).number(id)).number(40).number(4096);
        return new Message().field(26, layer).toByteArray();
    }

    /** One layer of points with a class and a subclass each. */
    public static byte[] points(String[][] tags, int[][] points) {
        Message layer = new Message().text(10, "poi");
        for (int i = 0; i < tags.length; i++) {
            Message at = new Message().number(points[i].length * 4 | 1);
            for (int c : points[i]) at.delta(c);
            layer.field(18, new Message().field(18, new byte[]{0, (byte) (i * 2), 1, (byte) (i * 2 + 1)}).number(24).number(1).field(34, at));
        }
        layer.text(26, "class").text(26, "subclass");
        for (String[] tag : tags) for (String value : tag) layer.field(34, new Message().text(10, value));
        return new Message().field(26, layer.number(40).number(4096).number(120).number(2)).toByteArray();
    }

    public static byte[] join(byte[]... layers) {
        Message all = new Message();
        for (byte[] layer : layers) all.writeBytes(layer);
        return all.toByteArray();
    }

    public static byte[] road(String brunnel, String kind) {
        return road(brunnel, kind, 70,64,-50,104);
    }

    public static byte[] road(String brunnel, String kind, int x, int z, int endX, int endZ) {
        Message line = new Message().number(9).delta(x).delta(z).number(10).delta(endX-x).delta(endZ-z);
        Message feature = new Message().field(18, new byte[]{0,0,1,1}).number(24).number(2).field(34,line);
        Message layer = new Message().text(10,"transportation").field(18,feature).text(26,"class").text(26,"brunnel")
                .field(34,new Message().text(10,kind)).field(34,new Message().text(10,brunnel));
        return new Message().field(26,layer).toByteArray();
    }

    public static void write(Path world, int x, int y, byte[] bytes) throws IOException { write(world, x, y, bytes, "20260101_000000_pt"); }

    /** A tile saved from a given edition of the map. A world explored over months has several. */
    public static void write(Path world, int x, int y, byte[] bytes, String edition) throws IOException {
        write(world.resolve("cities"), x, y, edition, bytes);
        // Ground that is not built up, so that only the buildings drawn stand there.
        Path survey = world.resolve("cities").resolve("infill-" + CityInfill.ID).resolve(Integer.toString(x)).resolve(y + ".bin.gz");
        Files.createDirectories(survey.getParent());
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(survey)))) {
            out.write(new byte[CityInfill.COVER * CityInfill.COVER / 8]);
            out.writeBoolean(false);
        }
    }

    /** Lets {@link CityInfill} ask the world itself what is built up, and fill the streets that were drawn. */
    public static void fillIn(Path world) throws IOException {
        Path folder = world.resolve("cities").resolve("infill-" + CityInfill.ID);
        if (!Files.exists(folder)) return;
        try (var all = Files.walk(folder)) { for (Path file : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file); }
    }

    /** Has houses laid at once with what data there is, and looks for the rest whenever asked. */
    public static void hurry(CityInfill infill) {
        infill.patience = -1_000_000_000L;
        infill.every = 0;
    }

    /** Has a tile far from everything laid for now, and then again: one more of {@link CityInfill#laid}. */
    public static void move(CityInfill infill) {
        int laid = infill.laid();
        for (int seen = -2; infill.laid() == laid; seen--) infill.lack(0, 0, true, seen);
    }

    /** A tile of {@link RoadMap}, at its zoom, for worlds that have their roads taken out of the ground. */
    public static void writeRoads(Path world, int x, int y, byte[] bytes) throws IOException {
        write(world.resolve("roads"), x, y, "20260101_000000_pt", bytes);
    }

    /**
     * The buildings of all the fine tiles in a tile of {@link RoadMap}: houses at places given in the units of that tile. A
     * world without them has a map that lacks them.
     */
    static void writeHouses(Path world, int x, int y, int[]... places) throws IOException {
        for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) {
            byte[] all = new byte[0];
            for (int[] at : places) {
                int px = at[0] * 4 - i * 4096, py = at[1] * 4 - j * 4096;
                if (px >= -64 && py >= -64 && px < 4160 && py < 4160)
                    all = join(all, layer("building", 3, new String[] {"class", "house"}, new int[] {px - 12, py - 12, px + 12, py - 12, px + 12, py + 12, px - 12, py + 12}));
            }
            file(world.resolve("roads").resolve(CitySource.ID).resolve("buildings"), x * 4 + i, y * 4 + j, "20260101_000000_pt", all);
        }
    }

    private static void write(Path folder, int x, int y, String edition, byte[] bytes) throws IOException { file(folder.resolve(CitySource.ID), x, y, edition, bytes); }

    private static void file(Path folder, int x, int y, String edition, byte[] bytes) throws IOException {
        Path dir = Files.createDirectories(folder.resolve(Integer.toString(x)));
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(dir.resolve(y + ".mvt.gz"))))) {
            out.writeUTF(edition);
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }
}
