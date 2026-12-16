package io.earthplatform.geography.globe;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Client map adapter: EOX 2016 plus real OpenFreeMap geometry in the same Mercator grid.
 * Constructing it does no I/O. Call imagery/streets only from a bounded client worker.
 * The caller supplies a shared client cache, never a world save. No generator uses this class.
 */
public final class SatelliteMapSource implements AutoCloseable {
    public static final int MAX_ZOOM = 19, STREETS_FROM = 15;
    public static final String CACHE = "map-satellite-v1";
    private static final URI PLANET = URI.create("https://tiles.openfreemap.org/planet/");
    private static final Pattern EDITION = Pattern.compile("/planet/([0-9]{8}_[0-9]{6}_pt)/");
    private static final int MAX_BYTES = 8 << 20;
    private static final long STREET_CACHE_BYTES = 48L << 20;
    private final Path path;
    private final boolean online;
    private final URI imageryBase, planet;
    private final LinkedHashMap<Long,CityTile> loaded = new LinkedHashMap<>(32,.75f,true);
    private final Object lifecycle = new Object();
    private ImagerySource imagery;
    private RangeFiles files;
    private String edition;
    private long refreshed;
    private volatile boolean closed;

    public SatelliteMapSource(Path path, boolean online) {
        this(path,online,ImagerySource.EOX_S2_CLOUDLESS_2016,PLANET);
    }

    SatelliteMapSource(Path path, boolean online, URI imageryBase, URI planet) {
        this.path = path;
        this.online = online;
        this.imageryBase = imageryBase;
        this.planet = planet;
    }

    private void checkOpen() {
        if (closed || Thread.currentThread().isInterrupted()) throw new IllegalStateException("Satellite map closed");
    }

    private ImagerySource imagery() throws IOException {
        synchronized (lifecycle) {
            checkOpen();
            if (imagery == null) imagery = new ImagerySource(imageryBase,path.resolve(ImagerySource.DATASET_ID),online,
                    24,4,Duration.ofSeconds(12));
            return imagery;
        }
    }

    /** Null for EOX's ocean/no-data placeholder. Higher zooms enlarge z14, never substitute another year. */
    public int[] imagery(int zoom, int x, int y) throws IOException {
        checkTile(zoom,x,y);
        checkOpen();
        int shift = Math.max(0,zoom-ImagerySource.MAX_ZOOM);
        int[] pixels = imagery().tile(zoom-shift,x>>shift,y>>shift);
        checkOpen();
        return pixels.length == 0 ? null : MapPixels.enlarge(pixels,x,y,shift);
    }

    /** Add streets and footprints to RGB before the caller encodes its elevation byte. */
    public void streets(int[] rgb, int zoom, int x, int y) throws IOException {
        checkTile(zoom,x,y);
        checkOpen();
        if (zoom < STREETS_FROM) return;
        int shift = zoom-14;
        CityTile tile = tile(x>>shift,y>>shift);
        checkOpen();
        rasterize(rgb,tile,zoom,x,y);
    }

    private static void checkTile(int zoom, int x, int y) {
        int n = 1 << zoom;
        if (zoom < 0 || zoom > MAX_ZOOM || x < 0 || x >= n || y < 0 || y >= n)
            throw new IllegalArgumentException("Satellite tile outside map");
    }

    private synchronized CityTile tile(int x, int y) throws IOException {
        checkOpen();
        long key = (long) x << 32 | y;
        CityTile hit = loaded.get(key);
        if (hit != null) return hit;
        Path cache = path.resolve("streets");
        Path file = cache.resolve(x+"-"+y+".pbf");
        CityTile result = null;
        if (Files.isRegularFile(file)) {
            try {
                if (Files.size(file)>MAX_BYTES) throw new IOException("Oversize cached map tile");
                result = CityTile.read(DiskCache.read(file));
            } catch (IOException corrupt) {
                if (!online) throw corrupt;
            }
        }
        if (result == null) {
            if (!online) throw new IOException("Streets unavailable offline");
            if (edition == null) edition = edition();
            byte[] bytes;
            try { bytes = fetch(planet.resolve(edition+"/14/"+x+"/"+y+".pbf"),MAX_BYTES); }
            catch (java.io.FileNotFoundException expired) {
                // One refresh per five minutes, including many missing/ocean tiles in one view.
                long now = System.nanoTime();
                if (refreshed != 0 && now-refreshed < Duration.ofMinutes(5).toNanos()) throw expired;
                refreshed = now;
                String next = edition();
                if (edition.equals(next)) throw expired;
                edition = next;
                bytes = fetch(planet.resolve(edition+"/14/"+x+"/"+y+".pbf"),MAX_BYTES);
            }
            result = CityTile.read(bytes);
            checkOpen();
            if (DiskCache.save(file,bytes)) trim(cache);
            DiskCache.save(cache.resolve("NOTICE.txt"),(CitySource.CREDIT+"\nhttps://openfreemap.org/\n"
                    +"Open Database License 1.0 https://opendatacommons.org/licenses/odbl/1-0/\n"
                    +"Client map cache; no world-generation snapshots.\n").getBytes(StandardCharsets.UTF_8));
        }
        loaded.put(key,result);
        while (loaded.size()>24) loaded.pollFirstEntry();
        return result;
    }

    private String edition() throws IOException {
        String json = new String(fetch(planet.resolve("latest"),512*1024),StandardCharsets.UTF_8);
        var match = EDITION.matcher(json);
        if (!match.find()) throw new IOException("Unrecognized OpenFreeMap edition");
        return match.group(1);
    }

    private byte[] fetch(URI uri, int max) throws IOException {
        checkOpen();
        RangeFiles transport;
        synchronized (lifecycle) {
            checkOpen();
            if (files == null) files = new RangeFiles("Satellite streets","satellite-map-v1",
                    "earth-map-streets",1,Duration.ofSeconds(12),MAX_BYTES+1);
            transport = files;
        }
        try {
            RangeFiles.FetchResult result = transport.fetchResult(uri,0,max+1);
            checkOpen();
            if (result.isNotFound()) throw new java.io.FileNotFoundException(uri.toString());
            if (!result.isOk()) throw new IOException("Map host refused request");
            byte[] bytes = result.bytes();
            if (bytes.length>max) throw new IOException("Oversize map response");
            if (bytes.length>=2 && bytes[0]==(byte)0x1f && bytes[1]==(byte)0x8b) {
                try (var gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                    bytes = gzip.readNBytes(max+1);
                    if (bytes.length>max) throw new IOException("Oversize decoded map response");
                }
            }
            return bytes;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Satellite map interrupted",interrupted);
        }
    }

    private static void trim(Path cache) {
        // Incremental browsing only, no region prefetch. Keep raw street data below 50 MB.
        try (var stream = Files.list(cache)) {
            var files = stream.filter(p -> p.toString().endsWith(".pbf")).sorted(Comparator.comparingLong(p -> {
                try { return Files.getLastModifiedTime(p).toMillis(); }
                catch (IOException gone) { return 0; }
            })).toList();
            long total = 0;
            for (Path file : files) total += Files.size(file);
            for (Path file : files) {
                if (total <= STREET_CACHE_BYTES) break;
                long size = Files.size(file);
                if (Files.deleteIfExists(file)) total -= size;
            }
        } catch (IOException ignored) { /* Cache maintenance must not blank a valid tile. */ }
    }

    /** Real z14 geometry overzoomed in tile coordinates: no projection or world-scale dependence. */
    static void rasterize(int[] rgb, CityTile tile, int zoom, int x, int y) {
        var image = new BufferedImage(256,256,BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,256,256,rgb,0,256);
        var pen = image.createGraphics();
        try {
            pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            pen.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,RenderingHints.VALUE_STROKE_PURE);
            double scale = (1 << (zoom-14)) / 16.0;
            double ox = (x & ((1 << (zoom-14))-1))*256.0;
            double oy = (y & ((1 << (zoom-14))-1))*256.0;
            // Footprints fade in above z15. Courtyards remain holes; nothing is extruded or invented.
            if (zoom >= 16) for (var building : tile.buildings) {
                Path2D shape = new Path2D.Double(Path2D.WIND_EVEN_ODD);
                for (int[] ring : building.rings()) append(shape,ring,scale,ox,oy,true);
                pen.setColor(new Color(180,174,157,zoom==16 ? 48 : 72));
                pen.fill(shape);
                pen.setColor(new Color(48,48,43,zoom==16 ? 60 : 96));
                pen.setStroke(new BasicStroke(.65f));
                pen.draw(shape);
            }
            double latitude = Math.toDegrees(Math.atan(Math.sinh(Math.PI*(1-2*(y+.5)/(1<<zoom)))));
            double metresPerPixel = 40_075_016.686*Math.cos(Math.toRadians(latitude))/(256*(1<<zoom));
            for (var road : tile.roads) {
                boolean path = road.kind().equals("path") || road.kind().equals("track") || road.kind().equals("pedestrian");
                if (path && zoom<17) continue;
                double width = road.tags().width()>0 ? road.tags().width() : switch (road.kind()) {
                    case "motorway", "trunk" -> 12;
                    case "primary", "secondary" -> 9;
                    case "tertiary" -> 7;
                    case "service" -> 4;
                    case "path", "track", "pedestrian" -> 2;
                    default -> 5.5;
                };
                float pixels = (float) Math.clamp(width/metresPerPixel,.65,48);
                Path2D line = new Path2D.Double();
                append(line,road.line(),scale,ox,oy,false);
                pen.setColor(new Color(38,41,37,path ? 40 : 72));
                pen.setStroke(new BasicStroke(pixels+.8f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
                pen.draw(line);
                pen.setColor(new Color(200,197,178,path ? 76 : 112));
                pen.setStroke(new BasicStroke(pixels,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
                pen.draw(line);
            }
            image.getRGB(0,0,256,256,rgb,0,256);
        } finally { pen.dispose(); }
    }

    private static void append(Path2D path, int[] line, double scale, double ox, double oy, boolean close) {
        if (line.length<4) return;
        path.moveTo(line[0]*scale-ox,line[1]*scale-oy);
        for (int i=2;i<line.length;i+=2) path.lineTo(line[i]*scale-ox,line[i+1]*scale-oy);
        if (close) path.closePath();
    }

    @Override public void close() {
        // Do not wait for a worker's disk/network lock on the render thread.
        synchronized (lifecycle) {
            closed = true;
            if (imagery != null) imagery.close();
            if (files != null) files.close();
        }
    }
}
