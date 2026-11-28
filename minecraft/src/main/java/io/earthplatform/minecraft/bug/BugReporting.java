package io.earthplatform.minecraft.bug;

import io.earthplatform.minecraft.platform.Loader;
import java.net.URI;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;

/**
 * {@code /earth bug}: a prefilled GitHub issue for Earth Platform. Nothing is sent until the player
 * presses Submit on GitHub.
 */
public final class BugReporting {
    private BugReporting() {}

    public static int file(CommandSourceStack source, String summary) {
        URI uri = GithubBugLink.url(BugPlace.capture(source, summary == null ? "" : summary));
        if (Loader.INSTANCE.isClient()) Util.getPlatform().openUri(uri);
        Component link = Component.literal("[Open the prefilled issue]").withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, uri.toString()))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Nothing is sent until you press Submit on GitHub"))));
        source.sendSuccess(() -> Component.literal("This opens a prefilled GitHub issue. Nothing is sent until you press Submit. ").append(link), false);
        return 1;
    }
}
