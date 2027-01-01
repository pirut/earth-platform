package io.earthplatform.geography;

/**
 * Data that is on its way and was not waited for, as the asking thread must not wait: to be asked for again in a moment.
 * Anything else that is missing is a plain {@link MissingTerrainException}.
 */
public final class TerrainNotYetException extends MissingTerrainException {
    private static final long serialVersionUID = 1L;

    public TerrainNotYetException(String message) { super(message); }
}
