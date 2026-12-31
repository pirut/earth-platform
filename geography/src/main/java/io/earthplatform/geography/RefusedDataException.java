package io.earthplatform.geography;

import io.earthplatform.geography.globe.HostBackoff;

/**
 * A server refused a file (403), as a filtered network does for files that are there. Told from other missing data, which is
 * soon asked for again and worth waiting for: a refusal may last as long as the network does.
 */
public final class RefusedDataException extends MissingTerrainException {
    private static final long serialVersionUID = 1L;
    public RefusedDataException(String message) { super(message); }

    public RefusedDataException(String message, HostBackoff.Trouble trouble) { super(message, trouble); }
}
