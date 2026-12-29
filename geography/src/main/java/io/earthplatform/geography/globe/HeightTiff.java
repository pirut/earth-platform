package io.earthplatform.geography.globe;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * The layout of a tiled single-band integer GeoTIFF of heights, for {@link BuildingHeightSource}:
 * classic TIFF or BigTIFF, signed 16-bit or unsigned 8-bit samples, stored or LZW, in latitude and
 * longitude (EPSG:4326). Only the first (full-resolution) directory is read. The block offset and
 * size tables are never read whole: this records where they are, so one entry can be fetched.
 */
record HeightTiff(ByteOrder order, int width, int height, int tileWidth, int tileHeight, int bytesPerSample,
                  boolean lzw, double west, double north, double cellWidth, double cellHeight,
                  double scale, double shift, double noData, Table offsets, Table counts) {

    /** Largest tile side accepted. */
    static final int MAX_TILE = 1024;
    /** Heights outside 0 to this many metres are not believed and read as no data. */
    static final float MAX_METRES = 2000;

    /** A table of one value per tile: where its first entry is, and how many bytes each takes. */
    record Table(long position, int entryBytes) {
        long position(long index) { return position + index * entryBytes; }

        long value(byte[] entry, ByteOrder order) {
            ByteBuffer in = ByteBuffer.wrap(entry).order(order);
            return switch (entryBytes) {
                case 2 -> Short.toUnsignedLong(in.getShort());
                case 4 -> Integer.toUnsignedLong(in.getInt());
                default -> in.getLong();
            };
        }
    }

    /** The bytes of the file read so far. */
    interface Bytes {
        /** {@code length} bytes from {@code offset}; fewer only at the file's end. */
        byte[] read(long offset, int length) throws IOException, InterruptedException;
    }

    int tilesAcross() { return Math.ceilDiv(width, tileWidth); }

    int tilesDown() { return Math.ceilDiv(height, tileHeight); }

    int tileBytes() { return tileWidth * tileHeight * bytesPerSample; }

    /** Reads the header through {@code bytes}, which is asked only for the parts it needs. */
    static HeightTiff read(Bytes bytes) throws IOException, InterruptedException {
        byte[] start = exact(bytes, 0, 16);
        ByteOrder order;
        if (start[0] == 'I' && start[1] == 'I') order = ByteOrder.LITTLE_ENDIAN;
        else if (start[0] == 'M' && start[1] == 'M') order = ByteOrder.BIG_ENDIAN;
        else throw new IOException("Not a TIFF");
        ByteBuffer head = ByteBuffer.wrap(start).order(order);
        int magic = head.getShort(2);
        boolean big = magic == 43;
        if (!big && magic != 42) throw new IOException("Not a TIFF");
        if (big && (head.getShort(4) != 8 || head.getShort(6) != 0)) throw new IOException("Unsupported BigTIFF");
        long directory = big ? head.getLong(8) : Integer.toUnsignedLong(head.getInt(4));
        int countBytes = big ? 8 : 2, entryBytes = big ? 20 : 12, valueBytes = big ? 8 : 4;
        ByteBuffer counted = ByteBuffer.wrap(exact(bytes, directory, countBytes)).order(order);
        long entries = big ? counted.getLong() : Short.toUnsignedLong(counted.getShort());
        if (entries < 1 || entries > 256) throw new IOException("Unreadable TIFF directory");
        ByteBuffer list = ByteBuffer.wrap(exact(bytes, directory + countBytes, (int) entries * entryBytes)).order(order);
        Map<Integer, Field> fields = new HashMap<>();
        for (int e = 0; e < entries; e++) {
            int at = e * entryBytes;
            int tag = Short.toUnsignedInt(list.getShort(at)), type = Short.toUnsignedInt(list.getShort(at + 2));
            long count = big ? list.getLong(at + 4) : Integer.toUnsignedLong(list.getInt(at + 4));
            int size = typeBytes(type);
            long inline = directory + countBytes + at + (big ? 12 : 8);
            int field = at + (big ? 12 : 8);
            // A tag of an unknown type or an absurd count is kept, so that reading it fails.
            long position = size > 0 && count >= 0 && count <= valueBytes / size ? inline
                    : big ? list.getLong(field) : Integer.toUnsignedLong(list.getInt(field));
            fields.put(tag, new Field(type, count, position));
        }
        Values values = new Values(bytes, order, fields);

        int width = dimension(values.integer(256, 0)), height = dimension(values.integer(257, 0));
        long bits = values.integer(258, 1), compression = values.integer(259, 1);
        long samples = values.integer(277, 1), predictor = values.integer(317, 1);
        long format = values.integer(339, 1);
        long across = values.integer(322, 0), down = values.integer(323, 0);
        if (samples != 1) throw new IOException("Height raster has " + samples + " bands");
        if (!(bits == 16 && format == 2) && !(bits == 8 && format == 1))
            throw new IOException("Unsupported height samples: " + bits + " bits, format " + format);
        if (compression != 1 && compression != 5 || predictor != 1)
            throw new IOException("Unsupported height compression " + compression + ", predictor " + predictor);
        if (across < 1 || down < 1 || across > MAX_TILE || down > MAX_TILE)
            throw new IOException("Unsupported height tiling " + across + "x" + down);
        int tileWidth = (int) across, tileHeight = (int) down;

        long tiles = (long) Math.ceilDiv(width, tileWidth) * Math.ceilDiv(height, tileHeight);
        Table offsets = table(fields.get(324), tiles), counts = table(fields.get(325), tiles);

        double[] pixel = values.doubles(33550, 3), tie = values.doubles(33922, 6);
        if (pixel == null || tie == null || !(pixel[0] > 0) || !(pixel[1] > 0) || tie[0] != 0 || tie[1] != 0)
            throw new IOException("Height raster is not georeferenced by one corner and a pixel size");
        double west = tie[3], north = tie[4];
        long[] keys = values.integers(34735, 512);
        boolean model = false, geographic = false, pixelIsPoint = false;
        if (keys != null) {
            if (keys.length < 4 || keys[3] < 0 || keys[3] > (keys.length - 4) / 4)
                throw new IOException("Height raster's geographic keys are cut off");
            for (int k = 4; k < 4 + 4 * (int) keys[3]; k += 4) {
                if (keys[k] == 1024) model = keys[k + 3] == 2;
                if (keys[k] == 1025) pixelIsPoint = keys[k + 3] == 2;
                if (keys[k] == 2048) geographic = keys[k + 3] == 4326;
            }
        }
        if (!model || !geographic) throw new IOException("Height raster is not in WGS 84 latitude and longitude");
        if (pixelIsPoint) {
            west -= pixel[0] / 2;
            north += pixel[1] / 2;
        }
        if (!(west >= -181 && west <= 180 && north >= -91 && north <= 91))
            throw new IOException("Height raster corner is off the globe");

        Document metadata = parse(values.text(42112));
        String none = values.text(42113);
        double scale = item(metadata, "scale", 1), shift = item(metadata, "offset", 0);
        double noData = Double.NaN;
        if (none != null && !none.trim().equalsIgnoreCase("nan")) {
            try { noData = Double.parseDouble(none.trim()); }
            catch (NumberFormatException bad) { throw new IOException("Unreadable no-data value " + none, bad); }
        }
        return new HeightTiff(order, width, height, tileWidth, tileHeight, (int) bits / 8, compression == 5,
                west, north, pixel[0], pixel[1], scale, shift, noData, offsets, counts);
    }

    /** One tile's heights in metres from its stored bytes, NaN where there is no data. */
    float[] decode(byte[] stored) throws IOException {
        int size = tileBytes();
        byte[] raw;
        if (lzw) raw = CogBlocks.lzw(stored, size);
        else if (stored.length == size) raw = stored;
        else throw new IOException("Height tile is " + stored.length + " bytes, not " + size);
        float[] out = new float[tileWidth * tileHeight];
        ByteBuffer in = ByteBuffer.wrap(raw).order(order);
        for (int i = 0; i < out.length; i++) {
            int sample = bytesPerSample == 2 ? in.getShort(i * 2) : raw[i] & 0xFF;
            float metres = (float) (sample * scale + shift);
            out[i] = sample == noData || !(metres >= 0 && metres <= MAX_METRES) ? Float.NaN : metres;
        }
        return out;
    }

    private record Field(int type, long count, long position) {}

    private record Values(Bytes bytes, ByteOrder order, Map<Integer, Field> fields) {
        private ByteBuffer load(Field field, int count) throws IOException, InterruptedException {
            return ByteBuffer.wrap(exact(bytes, field.position, count * typeBytes(field.type))).order(order);
        }

        long integer(int tag, long otherwise) throws IOException, InterruptedException {
            Field field = fields.get(tag);
            if (field == null) return otherwise;
            if (field.count != 1) throw new IOException("Unreadable TIFF tag " + tag);
            return integers(tag, 1)[0];
        }

        /** Up to {@code most} whole numbers of a tag, or null when the file has none. */
        long[] integers(int tag, int most) throws IOException, InterruptedException {
            Field field = fields.get(tag);
            if (field == null) return null;
            if (field.type != 3 && field.type != 4 && field.type != 16 || field.count < 1)
                throw new IOException("Unreadable TIFF tag " + tag);
            int count = (int) Math.min(field.count, most);
            ByteBuffer in = load(field, count);
            long[] out = new long[count];
            for (int i = 0; i < count; i++) {
                out[i] = field.type == 3 ? Short.toUnsignedLong(in.getShort())
                        : field.type == 4 ? Integer.toUnsignedLong(in.getInt()) : in.getLong();
            }
            return out;
        }

        double[] doubles(int tag, int count) throws IOException, InterruptedException {
            Field field = fields.get(tag);
            if (field == null || field.type != 12 || field.count < count) return null;
            ByteBuffer in = load(field, count);
            double[] out = new double[count];
            for (int i = 0; i < count; i++) {
                out[i] = in.getDouble();
                if (!Double.isFinite(out[i])) return null;
            }
            return out;
        }

        String text(int tag) throws IOException, InterruptedException {
            Field field = fields.get(tag);
            if (field == null) return null;
            if (field.type != 2 || field.count < 1 || field.count > 8192) throw new IOException("Unreadable TIFF text tag " + tag);
            ByteBuffer in = load(field, (int) field.count);
            String text = StandardCharsets.UTF_8.decode(in).toString();
            int end = text.indexOf('\0');
            if (end < 0) throw new IOException("TIFF text tag " + tag + " is cut off");
            return text.substring(0, end);
        }
    }

    /** GDAL's metadata as XML, or null when the file has none. */
    private static Document parse(String metadata) throws IOException {
        if (metadata == null) return null;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            // Throws what is fatal without printing it.
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new InputSource(new StringReader(metadata)));
        } catch (ParserConfigurationException | SAXException bad) {
            throw new IOException("Unreadable height metadata", bad);
        }
    }

    /** The number in the metadata item with this role, or {@code otherwise} when no item has it. */
    private static double item(Document metadata, String role, double otherwise) throws IOException {
        if (metadata == null) return otherwise;
        NodeList items = metadata.getElementsByTagName("Item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            if (!item.getAttribute("role").equals(role)) continue;
            // A number has no elements inside it, and reading text out of many nested ones overflows the stack.
            for (Node child = item.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element) throw new IOException("Unreadable height " + role);
            }
            try {
                double value = Double.parseDouble(item.getTextContent().trim());
                if (Double.isFinite(value) && (value > 0 || !role.equals("scale"))) return value;
            } catch (NumberFormatException bad) {
                // Refused below.
            }
            throw new IOException("Unreadable height " + role);
        }
        return otherwise;
    }

    private static Table table(Field field, long tiles) throws IOException {
        if (field == null || field.count != tiles || field.type != 3 && field.type != 4 && field.type != 16)
            throw new IOException("Unreadable height tile table");
        if (field.position < 0 || field.position > Long.MAX_VALUE - tiles * typeBytes(field.type))
            throw new IOException("Height tile table is off the file");
        return new Table(field.position, typeBytes(field.type));
    }

    private static int dimension(long value) throws IOException {
        if (value < 1 || value > 1 << 24) throw new IOException("Unreasonable height raster size " + value);
        return (int) value;
    }

    private static int typeBytes(int type) {
        return switch (type) {
            case 1, 2, 6, 7 -> 1;
            case 3, 8 -> 2;
            case 4, 9, 11 -> 4;
            case 5, 10, 12, 16, 17 -> 8;
            default -> 0;
        };
    }

    private static byte[] exact(Bytes bytes, long offset, int length) throws IOException, InterruptedException {
        if (offset < 0 || length < 0) throw new IOException("Unreadable TIFF offset");
        byte[] read = bytes.read(offset, length);
        if (read.length != length) throw new IOException("Truncated TIFF header");
        return read;
    }
}
