package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A surface water file the server refuses, as a filtered network does, is not one that is not there. */
@Timeout(60)
class SurfaceWaterRefusalTest {
    private static final double LATITUDE = 46.3, LONGITUDE = 12.1;

    private static double river(int blocks) { return SurfaceWaterServer.river(LONGITUDE, blocks); }

    private static boolean anySaved(Path folder) throws Exception {
        if (!Files.exists(folder)) return false;
        try (var files = Files.walk(folder)) { return files.anyMatch(Files::isRegularFile); }
    }

    /** What a source knows to be refused. */
    private static int noted(Object source) throws Exception {
        var refusals = source.getClass().getDeclaredField("refusals");
        refusals.setAccessible(true);
        for (var field : Refusals.class.getDeclaredFields()) if (field.getType() == Map.class) {
            field.setAccessible(true);
            return ((Map<?, ?>) field.get(refusals.get(source))).size();
        }
        throw new AssertionError("no table");
    }

    @Test
    void aRefusalIsNoAnswerAndIsAskedAgainWhileAnAbsentFileIsKept(@TempDir Path folder) throws Exception {
        double longitude = river(0);
        try (var server = new SurfaceWaterServer(); var other = Executors.newSingleThreadExecutor()) {
            try (var source = server.source(folder.resolve("water"), true)) {
                for (int k = 0; k < 3; k++) {
                    assertEquals(0, source.occurrence(LATITUDE, longitude), "as before for all who only look");
                    assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, longitude));
                    assertThrows(ExecutionException.class, () -> other.submit(() -> source.certainOccurrence(LATITUDE, longitude)).get());
                }
                assertEquals(1, server.asked.get(), "asked once, then left alone until the wait is over");
                server.status = 206;
                source.forgetRefusals();
                assertEquals(90, source.certainOccurrence(LATITUDE, longitude));
                assertEquals(90, other.submit(() -> source.occurrence(LATITUDE, longitude)).get(), "another thread remembers no refusal");
            }
            server.status = 404;
            try (var source = server.source(folder.resolve("absent"), true)) {
                assertEquals(0, source.certainOccurrence(LATITUDE, longitude), "no file is an answer: water was never seen");
                server.status = 403;
                source.forgetRefusals();
                assertEquals(0, source.certainOccurrence(LATITUDE, longitude), "and is kept");
            }
        }
    }

    @Test
    void whoWaitedForAFileThatIsThenRefusedWaitsNoLongerAndIsToldTheHost(@TempDir Path folder) throws Exception {
        for (boolean asksAgain : new boolean[] {true, false}) try (var server = new SurfaceWaterServer(); var source = server.source(folder.resolve("water" + asksAgain), asksAgain)) {
            GroundWaits waits = GroundWaits.begin();
            server.status = 500;
            var failed = assertThrows(MissingTerrainException.class, () -> source.certainOccurrence(LATITUDE, river(0)));
            assertFalse(failed instanceof RefusedDataException);
            HostBackoff.clear(failed.trouble().uri());
            waits.needed("cube", failed, () -> true);
            assertEquals(HostBackoff.Why.ERROR, waits.lacking().getFirst().why());
            server.status = 403;
            var refused = assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, river(0)));
            assertEquals(403, refused.trouble().status());
            assertEquals(failed.trouble().uri(), refused.trouble().uri());
            assertEquals(0, waits.lacking().size(), "the ground is made without it");
        } finally { GroundWaits.begin(); }
    }

    @Test
    void aSourceThatDoesNotAskAgainKeepsItsRefusalForTheSessionAndSavesNoRiver(@TempDir Path folder) throws Exception {
        double longitude = river(0);
        Path saved = folder.resolve("rivers");
        try (var server = new SurfaceWaterServer()) {
            try (var source = server.source(folder.resolve("water"), false)) {
                RiverMap rivers = new RiverMap(source, null, 16, true, saved, "refusal");
                assertEquals(0, rivers.strength(LATITUDE, longitude));
                assertEquals(0, noted(source), "nobody is to ask for it");
                server.status = 206;
                for (int k = 0; k < 2; k++) {
                    source.forgetRefusals();
                    source.askRefused();
                    assertEquals(0, rivers.strength(LATITUDE, longitude), "no river comes up beside ground made without it");
                    assertEquals(0, rivers.strength(LATITUDE, river(9)), "nor the rest of it farther on");
                    assertEquals(0, source.occurrence(LATITUDE, longitude));
                }
                assertEquals(1, server.asked.get());
                assertFalse(anySaved(saved), "and the next session does not find it dry");
            }
            try (var source = server.source(folder.resolve("water"), false)) {
                assertTrue(new RiverMap(source, null, 16, true, saved, "refusal").strength(LATITUDE, longitude) > 0.5);
                assertTrue(anySaved(saved), "whole, it is saved");
            }
        }
    }

    /** The river map of a world with hydrology v4 and the record it goes by, as {@code CubicSettings} makes them for one session. */
    private record Session(SurfaceWaterSource traced, SurfaceWaterSource record, Path saved) implements AutoCloseable {
        static Session open(SurfaceWaterServer server, Path folder) throws Exception {
            return new Session(server.source(folder.resolve("water"), false), server.source(folder.resolve("water"), true), folder.resolve("rivers"));
        }
        RiverMap newest() { return new RiverMap(traced, null, 16, true, saved, "refusal"); }
        RiverMap older() { return new RiverMap(traced, null, 16, true, saved, "refusal"); }
        @Override public void close() {
            traced.close();
            record.close();
        }
    }

    @Test
    void aRiverThatWasRefusedStaysAwayForTheSessionInEveryWorld(@TempDir Path folder) throws Exception {
        try (var server = new SurfaceWaterServer()) {
            try (Session session = Session.open(server, folder)) {
                RiverMap newest = session.newest(), older = session.older();
                for (RiverMap rivers : new RiverMap[] {older, newest}) assertEquals(0, rivers.strength(LATITUDE, river(0)));
                assertThrows(RefusedDataException.class, () -> session.record.certainOccurrence(LATITUDE, river(0)));
                server.status = 206;
                session.traced.forgetRefusals();
                session.record.forgetRefusals();
                assertEquals(90, session.record.certainOccurrence(LATITUDE, river(0)), "water is judged by the file once it came");
                for (int blocks : new int[] {0, 9}) {
                    assertEquals(0, newest.strength(LATITUDE, river(blocks)), blocks + " blocks east");
                    // One that has not traced the place yet, or no longer remembers it, looks among the saved traces first.
                    for (RiverMap rivers : new RiverMap[] {older, session.older()}) assertEquals(0, rivers.strength(LATITUDE, river(blocks)));
                }
                assertFalse(anySaved(session.saved), "nothing of it is saved");
            }
            try (Session session = Session.open(server, folder)) {
                for (RiverMap rivers : new RiverMap[] {session.newest(), session.older()}) for (int blocks : new int[] {0, 9})
                    assertTrue(rivers.strength(LATITUDE, river(blocks)) > 0.5, "the next session has it");
            }
        }
    }

    @Test
    void whoWaitsForARefusedFileHasItAskedForAndIsTold(@TempDir Path folder) throws Exception {
        try (var server = new SurfaceWaterServer(); var source = server.source(folder.resolve("water"), true)) {
            var arrived = source.arrivalCounter();
            source.askRefused();
            assertEquals(0, server.asked.get(), "nothing was refused yet");
            assertEquals(0, source.occurrence(LATITUDE, river(0)));
            source.pass(RangeFiles.FORBIDDEN_TTL_NANOS / 2);
            source.askRefused();
            Thread.sleep(100);
            assertEquals(1, server.asked.get(), "its wait goes on");
            assertEquals(0, arrived.getAsInt());
            server.status = 206;
            source.pass(RangeFiles.FORBIDDEN_TTL_NANOS / 2 + 1);
            source.askRefused();
            for (int wait = 0; wait < 1000 && arrived.getAsInt() == 0; wait++) Thread.sleep(10);
            assertEquals(1, arrived.getAsInt());
            assertEquals(90, source.occurrence(LATITUDE, river(0)));
        }
    }

    @Test
    void aRefusedPartOfAFileIsARefusalToo(@TempDir Path folder) throws Exception {
        try (var server = new SurfaceWaterServer(); var source = server.source(folder.resolve("water"), true); var other = Executors.newSingleThreadExecutor()) {
            server.status = 206;
            server.blocks = 403;
            var refused = assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, river(0)));
            assertEquals(403, refused.trouble().status());
            int asked = server.asked.get();
            for (int blocks = 0; blocks < 3; blocks++) {
                double at = river(blocks);
                assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, at));
                assertThrows(ExecutionException.class, () -> other.submit(() -> source.certainOccurrence(LATITUDE, at)).get());
            }
            assertEquals(1, noted(source));
            assertEquals(asked, server.asked.get(), "left alone until the wait is over");
            var arrived = source.arrivalCounter();
            source.forgetRefusals();
            source.askRefused();
            for (int wait = 0; wait < 500 && server.asked.get() == asked; wait++) Thread.sleep(10);
            assertEquals(asked + 1, server.asked.get(), "then it is asked for");
            Thread.sleep(100);
            assertEquals(0, arrived.getAsInt(), "and refused once more");
            server.blocks = 206;
            source.forgetRefusals();
            SurfaceWaterServer.fetch(source);
            assertEquals(1, arrived.getAsInt());
            for (int blocks = 0; blocks < 3; blocks++) assertEquals(90, source.certainOccurrence(LATITUDE, river(blocks)));
            assertEquals(0, noted(source));
        }
    }

    @Test
    void aRefusedPartOfALandCoverFileIsARefusalToo(@TempDir Path folder) throws Exception {
        byte[] tiff = GlobeTest.syntheticCover();
        double latitude = 39 - 2148.5 / 12000, wet = -119.70;
        int[] status = {403};
        var parts = new AtomicInteger();
        var server = LocalServers.create();
        server.createContext("/", exchange -> {
            String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
            int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
            if (from > 0) parts.incrementAndGet();
            if (from > 0 && status[0] != 206) exchange.sendResponseHeaders(status[0], -1);
            else {
                exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
                exchange.sendResponseHeaders(206, to + 1 - from);
                exchange.getResponseBody().write(tiff, from, to + 1 - from);
            }
            exchange.close();
        });
        server.start();
        var base = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var cover = new WorldCoverSource(base, folder.resolve("cover"), true, 16, 2, Duration.ofSeconds(5))) {
            for (int k = 0; k < 3; k++) assertThrows(RefusedDataException.class, () -> cover.certainCode(latitude, wet, 0));
            assertEquals(1, parts.get());
            var arrived = cover.arrivalCounter();
            status[0] = 206;
            cover.askRefused();
            Thread.sleep(100);
            assertEquals(1, parts.get(), "its wait goes on");
            cover.forgetRefusals();
            cover.askRefused();
            for (int wait = 0; wait < 1000 && arrived.getAsInt() == 0; wait++) Thread.sleep(10);
            assertEquals(1, arrived.getAsInt());
            assertEquals(2, parts.get(), "the very part that was refused");
            assertEquals(WorldCoverSource.WATER, cover.certainCode(latitude, wet, 0));
            assertEquals(2, parts.get());
        } finally { server.stop(0); }
    }

    private static final long MINUTE = TimeUnit.MINUTES.toNanos(1), SECOND = TimeUnit.SECONDS.toNanos(1);

    @Test
    void aSlowServerHasOneQuestionAFileAtATime() throws Exception {
        Refusals refusals = new Refusals();
        for (int file : new int[] {7, 8}) refusals.refused(file, Refusals.HEAD);
        refusals.pass(RangeFiles.FORBIDDEN_TTL_NANOS + 1);
        var asked = new AtomicInteger();
        var answer = new CountDownLatch(1);
        Refusals.Read slow = (file, piece) -> {
            asked.incrementAndGet();
            try { answer.await(); } catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            refusals.answered(file, piece);
        };
        for (int second = 0; second < 120; second++) {
            refusals.ask(slow);
            refusals.pass(SECOND);
        }
        Thread.sleep(300);
        assertEquals(2, asked.get());
        answer.countDown();
        for (int wait = 0; wait < 1000 && refusals.arrivalCounter().getAsInt() < 2; wait++) Thread.sleep(10);
        assertEquals(2, refusals.arrivalCounter().getAsInt());
    }

    @Test
    void aServerThatFailsIsAskedEverLessOften() throws Exception {
        Refusals refusals = new Refusals();
        refusals.refused(7, Refusals.HEAD);
        long began = refusals.now();
        List<Long> asked = new CopyOnWriteArrayList<>();
        Refusals.Read failing = (file, piece) -> {
            asked.add(refusals.now() - began);
            throw refusals.failed(file, piece, new MissingTerrainException("no answer"));
        };
        for (int second = 0; second < 3600; second += 15) {
            refusals.ask(failing);
            Thread.sleep(5);
            refusals.pass(15 * SECOND);
        }
        assertTrue(asked.getFirst() >= RangeFiles.FORBIDDEN_TTL_NANOS, "left alone at first as after any refusal");
        long[] waits = {1, 2, 4, 8, 10, 10, 10, 10};
        for (int k = 1; k < asked.size(); k++) {
            assertTrue(asked.get(k) - asked.get(k - 1) >= waits[k - 1] * MINUTE, "question " + k + " after " + (asked.get(k) - asked.get(k - 1)) / SECOND + " s");
        }
        assertTrue(asked.size() >= 6, asked.size() + " questions in an hour");
    }

    /** How often a server has been asked once it has not been for a while. */
    private static int quiet(SurfaceWaterServer server) throws InterruptedException {
        for (int before = -1; before != server.asked.get(); Thread.sleep(2500)) before = server.asked.get();
        return server.asked.get();
    }

    @Test
    void aFileAskedForInVainIsLeftAloneForAMinute(@TempDir Path folder) throws Exception {
        try (var server = new SurfaceWaterServer(); var source = server.source(folder.resolve("water"), true)) {
            assertEquals(0, source.occurrence(LATITUDE, river(0)));
            server.status = 500;
            source.forgetRefusals();
            source.askRefused();
            int asked = quiet(server);
            assertTrue(asked > 1);
            HostBackoff.clear(server.base());
            for (int k = 0; k < 5; k++) {
                source.pass(10 * SECOND);
                source.askRefused();
                assertEquals(0, source.occurrence(LATITUDE, river(0)));
                assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, river(0)), "the ground is made without it meanwhile");
            }
            assertEquals(asked, quiet(server));
            server.status = 206;
            source.pass(11 * SECOND);
            SurfaceWaterServer.fetch(source);
            assertEquals(90, source.certainOccurrence(LATITUDE, river(0)));
        }
    }

    @Test
    void aLandCoverFileAskedForInVainIsLeftAloneForAMinute(@TempDir Path folder) throws Exception {
        byte[] tiff = GlobeTest.syntheticCover();
        double latitude = 39 - 2148.5 / 12000, wet = -119.70;
        int[] status = {403};
        var asked = new AtomicInteger();
        var server = LocalServers.create();
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            if (status[0] != 206) exchange.sendResponseHeaders(status[0], -1);
            else {
                String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
                int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
                exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
                exchange.sendResponseHeaders(206, to + 1 - from);
                exchange.getResponseBody().write(tiff, from, to + 1 - from);
            }
            exchange.close();
        });
        server.start();
        var base = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var older = new WorldCoverSource(base, folder.resolve("cover"), true, 16, 2, Duration.ofSeconds(5))) {
            WorldCoverSource cover = older.patient();
            assertEquals(WorldCoverSource.NO_DATA, cover.code(latitude, wet, 0));
            status[0] = 500;
            older.forgetRefusals();
            assertThrows(MissingTerrainException.class, () -> cover.code(latitude, wet, 0), "whoever asks is not told");
            int before = asked.get();
            HostBackoff.clear(base);
            for (int k = 0; k < 5; k++) {
                cover.askRefused();
                assertEquals(WorldCoverSource.NO_DATA, cover.code(latitude, wet, 0));
                assertThrows(RefusedDataException.class, () -> cover.certainCode(latitude, wet, 0), "the ground is made without it meanwhile");
            }
            Thread.sleep(300);
            assertEquals(before, asked.get());
            // A world older than v4 waits for the failing server, as it always has, also beside a v4 world in the same session.
            var failed = assertThrows(MissingTerrainException.class, () -> older.code(latitude, wet, 0));
            assertFalse(failed instanceof RefusedDataException);
            assertTrue(asked.get() > before);
            HostBackoff.clear(base);
            status[0] = 206;
            older.forgetRefusals();
            var arrived = cover.arrivalCounter();
            cover.askRefused();
            for (int wait = 0; wait < 1000 && arrived.getAsInt() == 0; wait++) Thread.sleep(10);
            assertEquals(1, arrived.getAsInt());
            for (WorldCoverSource source : new WorldCoverSource[] {cover, older}) assertEquals(WorldCoverSource.WATER, source.certainCode(latitude, wet, 0));
        } finally { server.stop(0); }
    }

    @Test
    void aRiverFileRefusedInPartAndThenWholeIsSettledOnce(@TempDir Path folder) throws Exception {
        try (var server = new SurfaceWaterServer(); var source = server.source(folder.resolve("water"), false)) {
            RiverMap rivers = new RiverMap(source, null, 16, true, folder.resolve("rivers"), "refusal");
            server.status = 206;
            server.tables = 403;
            assertThrows(RefusedDataException.class, () -> rivers.strength(LATITUDE, river(0)), "waits for the rest of the file");
            assertEquals(1, noted(source));
            var arrived = source.arrivalCounter();
            assertEquals(0, arrived.getAsInt());
            server.status = 403;
            source.forgetRefusals();
            SurfaceWaterServer.fetch(source);
            int asked = server.asked.get();
            assertEquals(0, noted(source), "nobody is to ask for it any more");
            server.status = server.tables = 206;
            for (int k = 0; k < 3; k++) {
                source.forgetRefusals();
                source.askRefused();
                assertEquals(0, rivers.strength(LATITUDE, river(0)), "dry for the session");
            }
            Thread.sleep(100);
            assertEquals(asked, server.asked.get());
            assertEquals(1, arrived.getAsInt(), "made anew once");
            assertFalse(anySaved(folder.resolve("rivers")));
        }
    }

    @Test
    void anyRefusedPartThatComesIsToldOf(@TempDir Path folder) throws Exception {
        // The second is refused by the server itself, or not asked for because the first was.
        for (boolean asked : new boolean[] {true, false}) try (var server = new SurfaceWaterServer(); var source = server.source(folder.resolve("water" + asked), true)) {
            server.status = 206;
            server.blocks = 403;
            assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, river(0)));
            if (asked) assertThrows(RefusedDataException.class, () -> source.occurrence(LATITUDE, river(1)));
            else assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, river(1)));
            var arrived = source.arrivalCounter();
            server.blocks = 206;
            source.forgetRefusals();
            assertEquals(90, source.certainOccurrence(LATITUDE, river(2)));
            assertEquals(0, arrived.getAsInt(), "never refused");
            assertEquals(90, source.certainOccurrence(LATITUDE, river(1)));
            assertEquals(1, arrived.getAsInt());
            assertEquals(1, noted(source), "the first is still asked for");
            SurfaceWaterServer.fetch(source);
            assertEquals(2, arrived.getAsInt());
            assertEquals(0, noted(source));
        }
    }
}
