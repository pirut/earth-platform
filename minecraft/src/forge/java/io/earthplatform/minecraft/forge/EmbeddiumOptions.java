package io.earthplatform.minecraft.forge;

import io.earthplatform.minecraft.cubic.play.client.SodiumOptions;
import org.embeddedt.embeddium.api.OptionGUIConstructionEvent;

/**
 * Adds the Earth Platform page to Embeddium's video settings. Forge-only: Embeddium's event API is on
 * the Forge compile class path only, and this class loads only after a check that Embeddium is installed.
 */
final class EmbeddiumOptions {
    private EmbeddiumOptions() {}

    static void register() { OptionGUIConstructionEvent.BUS.addListener(event -> SodiumOptions.addPage(event.getPages())); }
}
