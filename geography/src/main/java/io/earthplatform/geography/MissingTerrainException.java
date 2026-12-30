package io.earthplatform.geography;

import io.earthplatform.geography.globe.HostBackoff;

/** Missing data is explicit and must not silently become invented terrain or ocean. */
public final class MissingTerrainException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /** The host that did not send the data and why, or null when that is not the reason. */
    private final transient HostBackoff.Trouble trouble;

    public MissingTerrainException(String message) { this(message, null); }

    public MissingTerrainException(String message, HostBackoff.Trouble trouble) {
        super(message);
        this.trouble = trouble;
    }

    public HostBackoff.Trouble trouble() { return trouble; }
}
