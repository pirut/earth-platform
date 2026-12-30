package io.earthplatform.geography.globe;

import io.earthplatform.geography.MissingTerrainException;
import java.io.IOException;
import java.net.URI;
import java.util.List;

/**
 * Addresses with the same files, for a source whose every file must exist. A file is asked of the address that last sent
 * one; if that refuses it, has it no more, asks to slow down or does not answer, of the next, until one sends it, and that
 * one is asked first for the rest of the session. When none does, the failure is the first asked one's. With one address
 * this is that address. Callers cache by file, not by address, so what one address sent serves for all.
 *
 * <p>Not for sources where a refusal or a 404 is an answer (no such square at sea): each of those would be asked for twice.
 */
final class Mirrors {
    private final RangeFiles files;
    private final String what;
    private final List<URI> bases;
    private volatile int working;

    Mirrors(RangeFiles files, String what, List<URI> bases) {
        if (bases.isEmpty()) throw new IllegalArgumentException("No address for " + what);
        this.files = files;
        this.what = what;
        this.bases = List.copyOf(bases);
    }

    /** Exactly {@code length} bytes of a file, or a {@link MissingTerrainException}. */
    byte[] fetchNeeded(String file, long offset, int length, String message) throws IOException, InterruptedException {
        return fetch(file, offset, length, true, message);
    }

    /** The first {@code length} bytes of a file, fewer if it is shorter, or a {@link MissingTerrainException}. */
    byte[] fetchStart(String file, int length, String message) throws IOException, InterruptedException {
        return fetch(file, 0, length, false, message);
    }

    private byte[] fetch(String file, long offset, int length, boolean exact, String message) throws IOException, InterruptedException {
        int first = working;
        MissingTerrainException failure = null;
        for (int i = 0; i < bases.size(); i++) {
            int at = (first + i) % bases.size();
            URI uri = bases.get(at).resolve(file);
            try {
                RangeFiles.FetchResult sent = files.fetchResult(uri, offset, length);
                if (!sent.isOk() || exact && sent.bytes().length != length) throw files.missing(uri, sent, message);
                if (bases.size() > 1) use(at, failure);
                return sent.bytes();
            } catch (MissingTerrainException missing) {
                if (Thread.currentThread().isInterrupted()) throw missing;
                if (failure == null) failure = missing;
            }
        }
        throw failure;
    }

    private void use(int at, MissingTerrainException failure) {
        // Whoever was asked in vain is asked no more, so must not go on counting as down.
        for (int i = 0; i < bases.size(); i++)
            if (i != at && !HostBackoff.hostKey(bases.get(i)).equals(HostBackoff.hostKey(bases.get(at)))) HostBackoff.replaced(bases.get(i));
        if (failure == null || working == at) return;
        working = at;
        System.getLogger("earthplatform").log(System.Logger.Level.INFO, "{0} now comes from {1} ({2})", what, bases.get(at).getHost(), failure.getMessage());
    }
}
