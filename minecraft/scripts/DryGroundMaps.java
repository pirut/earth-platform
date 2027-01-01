import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import javax.imageio.ImageIO;

/**
 * Bakes relief v3's maps of dry country that ship in the jar for DryMaps.java. Needs nothing but a JDK:
 *
 *   java -Xmx4g minecraft/scripts/DryGroundMaps.java <inputs> minecraft/src/main/resources/earthplatform
 *
 * Outputs:
 *   bedrock.png   7200 x 3600, what the hills are made of: 1 pale beds, 2 tan beds, 3 red beds, 4 old volcanic rock, 5 granite and its kin,
 *                 6 gneiss and schist, 7 young lava; 0 at sea, in green country and north of 60 and south of 56 degrees, where the colours end
 *   drytint.png   3600 x 1800, how red bare ground is from orbit, as redground.png but with water and its shores left out
 *   drylight.png  3600 x 1800, how bright the ground is from orbit, in steps of 16
 *
 * Inputs, in one folder (download them yourself; none is fetched while the game runs):
 *   geology/{z}-{x}-{y}.mvt    Macrostrat's map tiles (CC BY 4.0), https://tiles.macrostrat.org/carto/{z}/{x}/{y}.mvt: all of zoom 2, and zoom 5 for
 *                              x 0-12, y 5-15. Only two of their sources are read: 154, the Generalized Geology of the World (Geological Survey of
 *                              Canada Open File 5529, https://doi.org/10.4095/223767, Open Government Licence - Canada), and where that has nothing 7, the
 *                              Geologic Map of North America (USGS Data Series 424, public domain)
 *   sgmc/SGMC_Geology.{shp,shx,dbf}  State Geologic Map Compilation, USGS Data Series 1052 (public domain), https://doi.org/10.5066/F7WH2N65
 *   marble/{lat}_{lon}.png     NASA Blue Marble: Next Generation in squares of 20 degrees and 1600 pixels by their south-west corner, lat -60 to 40, from
 *                              https://gibs.earthdata.nasa.gov/wms/epsg4326/best/wms.cgi, layer BlueMarble_NextGeneration
 *   water/{lat}_{lon}.png      the same squares of layer MODIS_Water_Mask, transparent over land
 * and rock.png, GLiM's classes, which earthmaps.py bakes, from the output folder.
 *
 * How a kind is told. The geology says whether rock is volcanic, plutonic, metamorphic or sedimentary; GLiM's volcanic cells stay volcanic, and GLiM
 * fills what the geology leaves out. It also has the finer outlines: its granite stands in a lava field as the Brandberg does, its schist is none of the
 * geology's Precambrian sediments, as round Windhoek, and its sediments win over old lava, gneiss and undivided basement where the land is red, as the
 * West MacDonnell Ranges and the south of the Tassili are. Volcanic rock of the Cenozoic that is dark from orbit is lava. No map says what colour sediments have, so orbit does: the
 * red over green that the reddest tenth of the land within about 8 km reaches. Old sandstones of the continents are red beds at a lower
 * tint than the limestones of young seas, whose soil is ruddy too, so the line goes by age. In the United States, where the map has each
 * formation, sediments count as red beds at the lower tint where a seventh of the rock within 40 km is clastic and from the Permian to the Jurassic, when
 * the Southwest's red beds were laid down; elsewhere, as in Death Valley, only where they are redder than any varnished desert hill.
 */
final class DryGroundMaps {
    private static final int W = 7200, H = 3600, NORTH = 600, SOUTH = 2920;
    /** Classes of the geology: bedded, carbonate, volcanic, plutonic, metamorphic, loose, young lava, undivided lava and granite, and one that mixes sediments and volcanic rock. */
    private static final int BEDS = 1, CARBONATE = 2, VOLCANIC = 3, PLUTONIC = 4, METAMORPHIC = 5, LOOSE = 6, LAVA = 7, BASEMENT = 8, MIXED = 9;
    /** Ages: Precambrian, from then to the Permian, Permian to Jurassic, Cretaceous, Paleocene to Pliocene, Quaternary. */
    private static final int OLDEST = 1, OLD = 2, MIDDLE = 3, CRETACEOUS = 4, YOUNG = 5, NEW = 6;

    /** Red cliffs that no map tells from the grey and tan beds of their age, and that are too small to be seen from orbit, in the Gobi and at Turpan: latitude, longitude, degrees round them. */
    private static final double[][] RED_CLIFFS = {{44.14, 103.71, 0.12}, {43.47, 99.80, 0.12}, {42.94, 89.35, 0.09}, {42.95, 89.60, 0.12}, {42.93, 89.85, 0.09}};

    /** Where all beds are pale limestone, and red from orbit by the earth of other rock beside them, as round Socotra's Haggier: latitude, longitude, degrees round them. */
    private static final double[][] PALE_BEDS = {{12.50, 53.90, 0.75}};

    /** Dunes that one map or the other takes for the rock beside them: Morocco's Erg Chebbi, and the Singing Sands south of Dunhuang, granite by the map of the world. */
    private static final double[][] DUNES = {{31.11, -3.985, 0.07}, {31.19, -3.975, 0.07}, {40.03, 94.60, 0.09}, {40.02, 94.42, 0.08}, {40.05, 94.76, 0.07}};

    /** The Namib's sand sea, half of it red and half not: what is red and loose there is its dunes, and not rock. */
    private static final double[][] NAMIB = {{-24.20, 15.10, 0.70}, {-25.20, 15.20, 0.60}, {-26.00, 15.30, 0.50}};

    public static void main(String[] args) throws Exception {
        Path in = Path.of(args[0]), out = Path.of(args[1]);
        var drawn = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return states(in.resolve("sgmc")); } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });
        byte[] world = world(in.resolve("geology")), states = drawn.join();
        for (int round = 0; round < 4; round++) world = spread(world);
        byte[] ratio = new byte[W * H * 16];
        int[] red = new int[W * H], light = new int[W * H];
        colours(in, ratio, red, light);
        int[] glim = ImageIO.read(out.resolve("rock.png").toFile()).getRaster().getSamples(0, 0, W, H, 0, (int[]) null);
        bedrock(world, states, glim, ratio, light, out);
        int w = W / 2, h = H / 2;
        int[] tint = new int[w * h], bright = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int r = 0, l = 0, n = 0;
            for (int q = 0; q < 4; q++) {
                int i = (y * 2 + q / 2) * W + x * 2 + q % 2;
                if (red[i] > 0) { r += red[i]; l += light[i]; n++; }
            }
            // Red over green from 1.15 to 1.65 in sixteen steps, as earthmaps.py has it.
            tint[y * w + x] = n == 0 ? -1 : (int) Math.round(Math.max(0, Math.min(1, (r / (1000.0 * n) - 1.15) / 0.5)) * 15) * 17;
            bright[y * w + x] = n == 0 ? -1 : Math.min(240, (l / n + 8) / 16 * 16);
        }
        write(filled(tint, w, h), w, h, out.resolve("drytint.png"));
        write(filled(bright, w, h), w, h, out.resolve("drylight.png"));
    }

    // What the hills are made of -----------------------------------------------------------------------------------------------------

    private static void bedrock(byte[] world, byte[] states, int[] glim, byte[] ratio, int[] light, Path out) throws IOException {
        int uw = SW / 5, uh = SH / 5;
        int[][] redBeds = new int[uh + 1][uw + 1], solid = new int[uh + 1][uw + 1];
        for (int y = 0; y < uh; y++) for (int x = 0; x < uw; x++) {
            int b = 0, s = 0;
            for (int q = 0; q < 25; q++) {
                int v = states[(y * 5 + q / 5) * SW + x * 5 + q % 5] & 255;
                if ((v & 15) != 0 && (v & 15) != LOOSE) s++;
                if ((v & 15) == BEDS && v >> 4 == MIDDLE) b++;
            }
            redBeds[y + 1][x + 1] = redBeds[y][x + 1] + redBeds[y + 1][x] - redBeds[y][x] + b;
            solid[y + 1][x + 1] = solid[y][x + 1] + solid[y + 1][x] - solid[y][x] + s;
        }
        byte[] kinds = new byte[W * H];
        int[] reddest = new int[W * H];
        IntStream.range(NORTH, SOUTH).parallel().forEach(y -> {
            for (int x = 0; x < W; x++) {
                int i = y * W + x, rock = world[i] & 15, age = world[i] >> 4 & 7, g = glim[i];
                boolean mapped = false, redCountry = false;
                int ux = (x - 1100) * 5, uy = (y - 800) * 5;
                if (ux >= 0 && uy >= 0 && ux + 5 <= SW && uy + 5 <= SH) {
                    int[] count = new int[16], ages = new int[8];
                    int hard = 0, all = 0;
                    for (int q = 0; q < 25; q++) {
                        int v = states[(uy + q / 5) * SW + ux + q % 5] & 15;
                        if (v == 0) continue;
                        all++;
                        count[v]++;
                        if (v != LOOSE) hard++;
                    }
                    if (all >= 8) {
                        mapped = true;
                        int cx = ux / 5, cy = uy / 5, west = Math.max(0, cx - 7), east = Math.min(uw, cx + 8), north = Math.max(0, cy - 7), south = Math.min(uh, cy + 8);
                        int b = sum(redBeds, west, north, east, south), s = sum(solid, west, north, east, south);
                        redCountry = b * 100 >= 15 * s && b > 300;
                        // Hills stand out of the valley fill, so their rock counts where a sixth of a cell is rock.
                        rock = LOOSE;
                        age = NEW;
                        if (hard * 6 >= all) {
                            rock = 0;
                            for (int k = 1; k < 8; k++) if (k != LOOSE && count[k] > (rock == 0 ? 0 : count[rock])) rock = k;
                            for (int q = 0; q < 25; q++) {
                                int v = states[(uy + q / 5) * SW + ux + q % 5] & 255;
                                if ((v & 15) == rock) ages[v >> 4 & 7]++;
                            }
                            age = 0;
                            for (int k = 1; k < 8; k++) if (ages[k] > ages[age]) age = k;
                        }
                    }
                }
                boolean lavaCell = g == 2 || g == 10 || g == 12, limeCell = g == 6 || g == 14;
                // Beds with lava between them, as in Morocco's Middle Atlas, weather to red soil on grey rock.
                boolean between = !mapped && rock == MIXED && age >= MIDDLE;
                if (!mapped) {
                    if (rock == MIXED || rock == 0) {
                        if (rock == 0) age = 0;
                        rock = lavaCell || g == 7 ? VOLCANIC : g == 9 || g == 13 || g == 4 ? PLUTONIC : g == 8 ? METAMORPHIC : limeCell && age == 0 ? CARBONATE
                                : g == 1 || g == 3 || g == 5 || limeCell ? BEDS : 0;
                    } else if ((rock == BEDS || rock == CARBONATE) && lavaCell) rock = g == 2 && age >= YOUNG ? LAVA : VOLCANIC;
                    else if (rock == BEDS && limeCell) rock = CARBONATE;
                    else if ((rock == LAVA || rock == VOLCANIC) && (g == 9 || g == 13)) rock = PLUTONIC;
                }
                int r = reddest[i] = reddest(ratio, x, y), kind;
                boolean layered = !mapped && age <= OLD && (g == 1 || g == 3 || g == 5 || limeCell);
                if (layered && ((rock == VOLCANIC || rock == METAMORPHIC) && r >= (g == 1 ? 1450 : 1300) || rock == BASEMENT && g != 1 && r >= 1250)) rock = BEDS;
                // Red earth on old schist is no red bed.
                else if (!mapped && rock == BEDS && age == OLDEST && g == 8 && r >= 1220 && r < 1400) rock = METAMORPHIC;
                if (rock == 0) kind = 0;
                else if (r == 0 && rock < 3) kind = 0;
                else if (rock == VOLCANIC || rock == LAVA) kind = rock == LAVA && round(light, x, y) <= 100 ? 7 : 4;
                else if (rock == PLUTONIC || rock == BASEMENT) kind = 5;
                else if (rock == METAMORPHIC) kind = 6;
                else {
                    int line = mapped ? redCountry ? 1200 : 1330 : age == OLDEST || age == OLD ? 1220 : age == 0 ? rock == CARBONATE ? 1280 : 1250 : rock == CARBONATE || age > MIDDLE ? 1310 : 1270;
                    kind = r >= (between ? 1400 : line) ? 3 : rock == CARBONATE || (age == CRETACEOUS || age == YOUNG) && rock == BEDS ? 1 : 2;
                    if (within(RED_CLIFFS, x, y)) kind = 3;
                    if (within(PALE_BEDS, x, y)) kind = 1;
                }
                if (within(DUNES, x, y) || kind == 3 && g == 1 && within(NAMIB, x, y)) kind = 8;
                kinds[i] = (byte) kind;
            }
        });
        // Green country never asks: leaving it out keeps the file small.
        for (int by = 0; by < H; by += 10) for (int bx = 0; bx < W; bx += 10) {
            int most = 0;
            for (int j = -5; j < 15; j++) for (int i = -5; i < 15; i++) most = Math.max(most, reddest[Math.min(H - 1, Math.max(0, by + j)) * W + Math.floorMod(bx + i, W)]);
            if (most < 1100) for (int j = 0; j < 10; j++) for (int i = 0; i < 10; i++) kinds[(by + j) * W + bx + i] = 0;
        }
        write(kinds, W, H, out.resolve("bedrock.png"));
    }

    /** Whether a cell lies in one of a list of circles. */
    private static boolean within(double[][] circles, int x, int y) {
        double lat = 90 - (y + 0.5) / 20, lon = (x + 0.5) / 20 - 180;
        for (double[] c : circles) if (Math.hypot(lat - c[0], (lon - c[1]) * Math.cos(Math.toRadians(c[0]))) < c[2]) return true;
        return false;
    }

    private static int sum(int[][] s, int west, int north, int east, int south) { return s[south][east] - s[north][east] - s[south][west] + s[north][west]; }

    /** A map whose empty cells take a neighbour's class, for its coasts lie a few kilometres off. */
    private static byte[] spread(byte[] map) {
        byte[] out = map.clone();
        for (int y = 1; y < H - 1; y++) for (int x = 0; x < W; x++) {
            if (out[y * W + x] != 0) continue;
            byte east = map[y * W + Math.floorMod(x + 1, W)], west = map[y * W + Math.floorMod(x - 1, W)], south = map[(y + 1) * W + x], north = map[(y - 1) * W + x];
            out[y * W + x] = east != 0 ? east : west != 0 ? west : south != 0 ? south : north;
        }
        return out;
    }

    // Colour from orbit --------------------------------------------------------------------------------------------------------------

    /** Per cell of 4 x 4 pixels: each pixel's red over green, and the cell's mean red over green in thousandths and brightness. Water and a pixel round it are left out. */
    private static void colours(Path in, byte[] ratio, int[] red, int[] light) {
        int n = 1600;
        IntStream.range(0, 108).parallel().forEach(k -> {
            int lon = -180 + 20 * (k % 18), lat = -60 + 20 * (k / 18);
            try {
                int[] marble = ImageIO.read(in.resolve("marble/" + lat + "_" + lon + ".png").toFile()).getRGB(0, 0, n, n, null, 0, n);
                int[] water = ImageIO.read(in.resolve("water/" + lat + "_" + lon + ".png").toFile()).getRGB(0, 0, n, n, null, 0, n);
                for (int cy = 0; cy < n / 4; cy++) for (int cx = 0; cx < n / 4; cx++) {
                    int cell = ((90 - lat - 20) * 20 + cy) * W + (lon + 180) * 20 + cx, r = 0, g = 0, b = 0, dry = 0;
                    for (int q = 0; q < 16; q++) {
                        int x = cx * 4 + q % 4, y = cy * 4 + q / 4, p = marble[y * n + x], pr = p >> 16 & 255, pg = p >> 8 & 255, pb = p & 255;
                        if (pb > pr && pb > pg || pr + pg + pb < 45 || wet(water, n, x, y)) continue;
                        r += pr; g += pg; b += pb; dry++;
                        ratio[cell * 16 + q] = (byte) Math.max(1, Math.min(255, Math.round((pr / (double) pg - 0.8) * 200)));
                    }
                    if (dry >= 3) { red[cell] = (int) Math.round(1000.0 * r / Math.max(1, g)); light[cell] = (r + g + b) / (3 * dry); }
                }
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });
    }

    private static boolean wet(int[] water, int n, int x, int y) {
        for (int j = Math.max(0, y - 1); j <= Math.min(n - 1, y + 1); j++) for (int i = Math.max(0, x - 1); i <= Math.min(n - 1, x + 1); i++) if (water[j * n + i] >>> 24 > 0) return true;
        return false;
    }

    /** The red over green, in thousandths, that a tenth of the dry pixels within a cell round a cell reach; 0 where there are hardly any. */
    private static int reddest(byte[] ratio, int x, int y) {
        int[] count = new int[256];
        int n = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (int q = 0; q < 16; q++) {
            int v = ratio[((y + j) * W + Math.floorMod(x + i, W)) * 16 + q] & 255;
            if (v > 0) { count[v]++; n++; }
        }
        if (n < 16) return 0;
        for (int v = 255, seen = 0; v > 0; v--) if ((seen += count[v]) >= n - n * 90 / 100) return 800 + v * 5;
        return 0;
    }

    private static int round(int[] light, int x, int y) {
        int sum = 0, n = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) { int v = light[(y + j) * W + Math.floorMod(x + i, W)]; if (v > 0) { sum += v; n++; } }
        return n == 0 ? 0 : sum / n;
    }

    /** Cells of water take the mean of the land beside them, three cells out. */
    private static byte[] filled(int[] map, int w, int h) {
        for (int round = 0; round < 3; round++) {
            int[] next = map.clone();
            for (int y = 1; y < h - 1; y++) for (int x = 0; x < w; x++) {
                if (map[y * w + x] >= 0) continue;
                int sum = 0, n = 0;
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) { int v = map[(y + j) * w + Math.floorMod(x + i, w)]; if (v >= 0) { sum += v; n++; } }
                if (n > 0) next[y * w + x] = sum / n;
            }
            map = next;
        }
        byte[] out = new byte[w * h];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Math.max(0, map[i]);
        return out;
    }

    // Geology of the world ----------------------------------------------------------------------------------------------------------

    private static byte[] world(Path tiles) throws IOException {
        byte[] first = new byte[W * H], second = new byte[W * H];
        List<Path> files;
        try (var list = Files.list(tiles)) { files = list.sorted().toList(); }
        for (Path file : files) {
            String[] name = file.getFileName().toString().replace(".mvt", "").split("-");
            int zoom = Integer.parseInt(name[0]), tx = Integer.parseInt(name[1]), ty = Integer.parseInt(name[2]);
            if (zoom != 2 && zoom != 5) continue;
            for (Feature f : units(Files.readAllBytes(file))) {
                if (!f.tags().getOrDefault("source_id", "").equals(zoom == 2 ? "154" : "7")) continue;
                String title = f.tags().getOrDefault("name", ""), lith = f.tags().getOrDefault("lith", ""), all = (title + lith).toLowerCase(Locale.ROOT);
                int kind = kind(f.tags()), age = all.contains("tectonic") ? 0 : age(title + " " + f.tags().getOrDefault("age", ""));
                if (kind == VOLCANIC && age >= YOUNG && !all.contains("felsic") && !all.contains("ignimbrite")) kind = LAVA;
                var path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
                double n = 1 << zoom;
                for (int[] ring : f.rings()) {
                    for (int i = 0; i < ring.length; i += 2) {
                        double lon = (tx + ring[i] / f.extent()) / n * 360, lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (ty + ring[i + 1] / f.extent()) / n))));
                        if (i == 0) path.moveTo(lon * 20, (90 - lat) * 20); else path.lineTo(lon * 20, (90 - lat) * 20);
                    }
                    path.closePath();
                }
                fill(path, zoom == 2 ? first : second, W, H, kind | age << 4);
            }
        }
        for (int i = 0; i < first.length; i++) if (first[i] == 0) first[i] = second[i];
        return first;
    }

    private static int kind(Map<String, String> tags) {
        String text = (tags.getOrDefault("name", "") + " " + tags.getOrDefault("lith", "") + " " + tags.getOrDefault("descrip", "")).toLowerCase(Locale.ROOT), group = tags.getOrDefault("lith_class1", "");
        boolean volcanic = has(text, "volcanic|basalt|andesit|rhyolit|ignimbrit|trachyt|dacit|pyroclast|tephra") && !text.contains("volcaniclastic");
        boolean plutonic = has(text, "intrusive|plutonic|granit|ophiolit|gabbro|serpentin|diorit|ultramafic");
        // Metavolcanic gneiss is no lava.
        if (group.equals("metamorphic")) return plutonic ? PLUTONIC : METAMORPHIC;
        boolean beds = has(text, "sediment|sandstone|limestone|shale|carbonate|conglomerate|siltstone|clastic|regolith|alluvi|colluvi|dune|sand |gravel");
        if (group.equals("sedimentary") && !volcanic) return text.contains("carbonate") && !text.contains("sandstone") ? CARBONATE : BEDS;
        if (volcanic && beds) return MIXED;
        if (volcanic) return text.contains("volcanic and intrusive") ? BASEMENT : plutonic ? PLUTONIC : VOLCANIC;
        if (plutonic) return PLUTONIC;
        if (has(text, "gneiss|schist|crystalline metamorphic")) return METAMORPHIC;
        return beds ? BEDS : MIXED;
    }

    private static boolean has(String text, String words) { return java.util.regex.Pattern.compile(words).matcher(text).find(); }

    private static int age(String text) {
        text = text.toLowerCase(Locale.ROOT);
        if (has(text, "quaternary|holocene|pleistocene")) return NEW;
        if (has(text, "permian|triassic|jurassic")) return MIDDLE;
        if (text.contains("cretaceous")) return CRETACEOUS;
        if (has(text, "cenozoic|tertiary|paleogene|neogene|miocene|eocene|oligocene|pliocene|paleocene")) return YOUNG;
        if (has(text, "paleozoic|(?<!pre)cambrian|ordovician|silurian|devonian|carboniferous")) return OLD;
        return has(text, "precambrian|proterozoic|archean") ? OLDEST : 0;
    }

    // The United States ---------------------------------------------------------------------------------------------------------------

    /** The grid of the state maps: cells of 0.01 degrees from 125 to 96 W and 50 to 25 N. */
    private static final int SW = 2900, SH = 2500;

    private static byte[] states(Path folder) throws IOException {
        byte[] out = new byte[SW * SH];
        try (var sf = new RandomAccessFile(folder.resolve("SGMC_Geology.shp").toFile(), "r"); var bf = new RandomAccessFile(folder.resolve("SGMC_Geology.dbf").toFile(), "r")) {
            ByteBuffer shp = sf.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, sf.length()).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer dbf = bf.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, bf.length()).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer shx = ByteBuffer.wrap(Files.readAllBytes(folder.resolve("SGMC_Geology.shx")));
            int head = dbf.getShort(8) & 0xFFFF, row = dbf.getShort(10) & 0xFFFF;
            var fields = new TreeMap<String, int[]>();
            for (int at = 32, off = 1; dbf.get(at) != 13; at += 32) {
                int size = dbf.get(at + 16) & 255;
                fields.put(text(dbf, at, 11).replace("\0", ""), new int[] {off, size});
                off += size;
            }
            double[] place = new double[2];
            for (int i = 0, n = (shx.capacity() - 100) / 8; i < n; i++) {
                int p = shx.getInt(100 + i * 8) * 2 + 8;
                if (shp.getInt(p) != 5) continue;
                double width = shp.getDouble(p + 20) - shp.getDouble(p + 4), height = shp.getDouble(p + 28) - shp.getDouble(p + 12);
                // East of 96 W, or too small to hold the middle of a cell.
                if (shp.getDouble(p + 4) > 0 || Math.max(width, height) < 400) continue;
                int parts = shp.getInt(p + 36), points = shp.getInt(p + 40), from = p + 44 + parts * 4, k = 0;
                var path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
                for (int j = 0; j < parts; j++) {
                    int end = j + 1 < parts ? shp.getInt(p + 44 + (j + 1) * 4) : points;
                    double lastX = 0, lastY = 0;
                    for (boolean start = true; k < end; k++) {
                        double x = shp.getDouble(from + k * 16), y = shp.getDouble(from + k * 16 + 8);
                        if (!start && k < end - 1 && Math.abs(x - lastX) + Math.abs(y - lastY) < 300) continue;
                        lastX = x;
                        lastY = y;
                        albers(x, y, place);
                        if (start) path.moveTo((place[0] + 125) * 100, (50 - place[1]) * 100); else path.lineTo((place[0] + 125) * 100, (50 - place[1]) * 100);
                        start = false;
                    }
                    path.closePath();
                }
                int at = head + i * row;
                String kind = field(dbf, at, fields, "GENERALIZE").toLowerCase(Locale.ROOT), youngest = field(dbf, at, fields, "AGE_MIN");
                String rocks = (field(dbf, at, fields, "MAJOR1") + field(dbf, at, fields, "MAJOR2") + field(dbf, at, fields, "MAJOR3")).toLowerCase(Locale.ROOT);
                int age = age(field(dbf, at, fields, "AGE_MAX")), last = age(youngest);
                if (age == NEW || last == 0) age = Math.max(age, last);
                fill(path, out, SW, SH, state(kind, rocks, last == NEW || youngest.contains("Pliocene")) | age << 4);
            }
        }
        return out;
    }

    private static int state(String kind, String rocks, boolean young) {
        if (kind.contains("volcanic")) return young && rocks.contains("basalt") ? LAVA : VOLCANIC;
        if (kind.contains("water") || kind.equals("ice")) return 0;
        if (kind.contains("intrusive")) return PLUTONIC;
        if (kind.startsWith("metamorphic")) return kind.contains("sedimentary") || kind.contains("carbonate") ? BEDS : METAMORPHIC;
        if (kind.contains("unconsolidated")) return LOOSE;
        if (kind.contains("carbonate")) return CARBONATE;
        return kind.contains("sedimentary") ? BEDS : kind.startsWith("igneous") ? PLUTONIC : 0;
    }

    private static String field(ByteBuffer dbf, int row, Map<String, int[]> fields, String name) { int[] f = fields.get(name); return text(dbf, row + f[0], f[1]); }

    private static String text(ByteBuffer from, int at, int size) {
        byte[] b = new byte[size];
        from.get(at, b);
        return new String(b, StandardCharsets.ISO_8859_1).trim();
    }

    /** The USGS' Albers projection of the lower 48 states (standard parallels 29.5 and 45.5, origin 23 N 96 W, GRS 80) undone: longitude and latitude. */
    private static void albers(double x, double y, double[] out) {
        double r = Math.hypot(x, R0 - y), q = (C - r * r * N * N / (AXIS * AXIS)) / N, b = Math.asin(Math.min(1, q / q(1))), e4 = E2 * E2, e6 = e4 * E2;
        out[0] = -96 + Math.toDegrees(Math.atan2(x, R0 - y) / N);
        out[1] = Math.toDegrees(b + (E2 / 3 + 31 * e4 / 180 + 517 * e6 / 5040) * Math.sin(2 * b) + (23 * e4 / 360 + 251 * e6 / 3780) * Math.sin(4 * b) + 761 * e6 / 45360 * Math.sin(6 * b));
    }

    private static final double AXIS = 6378137, E2 = 0.00669438002290, E = Math.sqrt(E2), N, C, R0;
    static {
        double a = Math.toRadians(29.5), b = Math.toRadians(45.5);
        N = (m(a) * m(a) - m(b) * m(b)) / (q(Math.sin(b)) - q(Math.sin(a)));
        C = m(a) * m(a) + N * q(Math.sin(a));
        R0 = AXIS * Math.sqrt(C - N * q(Math.sin(Math.toRadians(23)))) / N;
    }

    private static double q(double s) { return (1 - E2) * (s / (1 - E2 * s * s) - Math.log((1 - E * s) / (1 + E * s)) / (2 * E)); }
    private static double m(double lat) { double s = Math.sin(lat); return Math.cos(lat) / Math.sqrt(1 - E2 * s * s); }

    // Drawing and files ----------------------------------------------------------------------------------------------------------------

    private static void fill(Shape shape, byte[] map, int w, int h, int value) {
        Rectangle b = shape.getBounds().intersection(new Rectangle(0, 0, w, h));
        if (b.isEmpty()) return;
        var mask = new BufferedImage(b.width + 1, b.height + 1, BufferedImage.TYPE_BYTE_BINARY);
        Graphics2D g = mask.createGraphics();
        g.translate(-b.x, -b.y);
        g.setColor(Color.WHITE);
        g.fill(shape);
        g.dispose();
        Raster raster = mask.getRaster();
        int[] row = new int[b.width + 1];
        for (int y = 0; y <= b.height && b.y + y < h; y++) {
            raster.getSamples(0, y, b.width + 1, 1, 0, row);
            for (int x = 0; x <= b.width && b.x + x < w; x++) if (row[x] != 0) map[(b.y + y) * w + b.x + x] = (byte) value;
        }
    }

    private static void write(byte[] map, int w, int h, Path to) throws IOException {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setDataElements(0, 0, w, h, map);
        ImageIO.write(image, "png", to.toFile());
        System.out.println(to + ": " + Files.size(to) + " bytes");
    }

    private record Feature(Map<String, String> tags, List<int[]> rings, double extent) {}

    /** Polygons of a vector tile's layer "units" (Mapbox Vector Tile specification 2.1). */
    private static List<Feature> units(byte[] tile) throws IOException {
        if (tile.length > 2 && tile[0] == 0x1f && (tile[1] & 255) == 0x8b) tile = new GZIPInputStream(new ByteArrayInputStream(tile)).readAllBytes();
        var out = new ArrayList<Feature>();
        for (Wire file = new Wire(tile, 0, tile.length); file.more(); ) {
            int field = (int) file.number();
            if (field >> 3 != 3) { file.skip(field & 7); continue; }
            Wire layer = file.part();
            String name = "";
            var keys = new ArrayList<String>();
            var values = new ArrayList<String>();
            var features = new ArrayList<Wire>();
            double extent = 4096;
            while (layer.more()) {
                int f = (int) layer.number();
                switch (f >> 3) {
                    case 1 -> name = layer.part().text();
                    case 2 -> features.add(layer.part());
                    case 3 -> keys.add(layer.part().text());
                    case 4 -> values.add(value(layer.part()));
                    case 5 -> extent = layer.number();
                    default -> layer.skip(f & 7);
                }
            }
            if (name.equals("units")) for (Wire feature : features) {
                var tags = new TreeMap<String, String>();
                var rings = new ArrayList<int[]>();
                long type = 0;
                while (feature.more()) {
                    int f = (int) feature.number();
                    switch (f >> 3) {
                        case 2 -> { for (Wire t = feature.part(); t.more(); ) { String key = keys.get((int) t.number()); tags.put(key, values.get((int) t.number())); } }
                        case 3 -> type = feature.number();
                        case 4 -> rings(feature.part(), rings);
                        default -> feature.skip(f & 7);
                    }
                }
                if (type == 3) out.add(new Feature(tags, rings, extent));
            }
        }
        return out;
    }

    private static void rings(Wire shape, List<int[]> rings) {
        int x = 0, y = 0;
        var ring = new ArrayList<Integer>();
        while (shape.more()) {
            long command = shape.number();
            if ((command & 7) == 7) {
                rings.add(ring.stream().mapToInt(i -> i).toArray());
                ring.clear();
                continue;
            }
            for (long k = command >> 3; k > 0; k--) { x += (int) shape.signed(); y += (int) shape.signed(); ring.add(x); ring.add(y); }
        }
    }

    private static String value(Wire v) {
        int f = (int) v.number();
        return switch (f >> 3) { case 1 -> v.part().text(); case 4, 5 -> Long.toString(v.number()); case 6 -> Long.toString(v.signed()); default -> ""; };
    }

    /** Protocol buffers' wire format. */
    private static final class Wire {
        private final byte[] b;
        private int at;
        private final int end;

        Wire(byte[] b, int at, int end) { this.b = b; this.at = at; this.end = end; }

        boolean more() { return at < end; }
        long number() { long n = 0; for (int shift = 0; ; shift += 7) { byte v = b[at++]; n |= (long) (v & 127) << shift; if (v >= 0) return n; } }
        long signed() { long n = number(); return n >>> 1 ^ -(n & 1); }
        Wire part() { int size = (int) number(); at += size; return new Wire(b, at - size, at); }
        String text() { return new String(b, at, end - at, StandardCharsets.UTF_8); }
        void skip(int type) { switch (type) { case 0 -> number(); case 1 -> at += 8; case 2 -> part(); default -> at += 4; } }
    }
}
