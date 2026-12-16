package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SatelliteMapSourceTest {
    @TempDir Path cache;

    @Test void constructionCoarseStreetsAndCloseMakeNoRequestsOrCacheFiles() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> { requests.incrementAndGet(); exchange.sendResponseHeaders(500,-1); exchange.close(); });
        server.start();
        URI base = URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/");
        Path path = cache.resolve("untouched");
        try (var map = new SatelliteMapSource(path,true,base,base)) {
            map.streets(new int[65536],14,8192,8192);
            assertFalse(Files.exists(path));
            assertEquals(0,requests.get());
            map.close();
            assertThrows(IllegalStateException.class,() -> map.imagery(14,8192,8192));
            assertThrows(IllegalStateException.class,() -> map.streets(new int[65536],19,262144,262144));
            assertEquals(0,requests.get());
        } finally { server.stop(0); }
    }

    @Test void realImageryPathOverzoomOceanAndOfflineStreetsUseOnlyTheClientCache() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        var photo = new BufferedImage(256,256,BufferedImage.TYPE_INT_RGB);
        var pen = photo.createGraphics(); pen.setColor(new Color(90,120,70)); pen.fillRect(0,0,256,256); pen.dispose();
        var output = new ByteArrayOutputStream(); ImageIO.write(photo,"jpg",output);
        byte[] jpeg = output.toByteArray();
        byte[] building = CityFixture.building(8,new int[]{0,0,1600,0,1600,1600,0,1600});
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            requests.incrementAndGet();
            String p = exchange.getRequestURI().getPath();
            byte[] bytes;
            if (p.equals("/imagery/14/8192/8192.jpg")) bytes=jpeg;
            else if (p.equals("/imagery/14/8192/8193.jpg")) bytes=new byte[0];
            else if (p.equals("/planet/latest")) bytes="{\"tiles\":[\"/planet/20260101_000000_pt/{z}/{x}/{y}.pbf\"]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            else if (p.equals("/planet/20260101_000000_pt/14/8192/8192.pbf")) bytes=building;
            else { exchange.sendResponseHeaders(404,-1); exchange.close(); return; }
            exchange.sendResponseHeaders(200,bytes.length==0 ? -1 : bytes.length);
            if (bytes.length>0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/");
        try {
            int[] photograph;
            try (var map = new SatelliteMapSource(cache,true,base.resolve("imagery/"),base.resolve("planet/"))) {
                photograph=map.imagery(19,262144,262144);
                for (int shift : new int[]{0,8,16}) assertEquals((0x5A7846>>shift)&255,(photograph[0]>>shift)&255,2);
                int[] rgb=photograph.clone();
                map.streets(rgb,19,262144,262144);
                assertNotEquals(photograph[128*256+128],rgb[128*256+128]);
                assertNull(map.imagery(14,8193,8192));
                assertEquals(4,requests.get());
                assertTrue(Files.exists(cache.resolve("streets/8192-8192.pbf")));
                assertTrue(Files.readString(cache.resolve("streets/NOTICE.txt")).contains("ODbL"));
            }
            int before = requests.get();
            try (var offline = new SatelliteMapSource(cache,false,base.resolve("imagery/"),base.resolve("planet/"))) {
                assertArrayEquals(photograph,offline.imagery(19,262144,262144));
                offline.streets(photograph.clone(),19,262144,262144);
                assertThrows(IOException.class,() -> offline.streets(new int[65536],19,262176,262144));
                assertNull(offline.imagery(14,8193,8192));
                assertEquals(before,requests.get());
            }
        } finally { server.stop(0); }
    }

    @Test void rasterHasRealFootprintCourtyardAndStreetGeometryAcrossChildSeams() throws Exception {
        CityTile tile = CityTile.read(CityFixture.building(8,
                new int[]{400,400,1600,400,1600,1600,400,1600},
                new int[]{800,800,800,1200,1200,1200,1200,800}));
        tile.roads.add(new CityTile.Road(new int[]{-64,2000,4160,2000},"minor",false,false,false,0));
        int background = 0xFF506048;
        int[] left = new int[65536], right = new int[65536];
        Arrays.fill(left,background); Arrays.fill(right,background);
        SatelliteMapSource.rasterize(left,tile,16,0,0);
        SatelliteMapSource.rasterize(right,tile,16,1,0);
        assertNotEquals(background,left[150*256+150]);
        assertEquals(background,left[250*256+250]); // mapped courtyard
        assertEquals(background,left[40*256+40]); // no fabricated blocks
        // Continuous road at source y2000, z16 y500: lies in child row1.
        Arrays.fill(left,background); Arrays.fill(right,background);
        SatelliteMapSource.rasterize(left,tile,16,0,1);
        SatelliteMapSource.rasterize(right,tile,16,1,1);
        assertNotEquals(background,left[244*256+255]);
        assertEquals(left[244*256+255],right[244*256]);
    }
}
