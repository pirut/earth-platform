package io.earthplatform.minecraft.cubic.play.client;

import io.earthplatform.minecraft.cubic.play.EarthMissing;
import io.earthplatform.minecraft.cubic.play.EarthStatus;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.network.chat.Component;

/** Shown while the server fetches the Earth around the world's home, before the first arrival. */
public final class EarthArrivalScreen extends Screen {
    private EarthStatus.Payload status;

    EarthArrivalScreen(EarthStatus.Payload status) {
        super(Component.translatable("earthplatform.arrival.title"));
        this.status = status;
    }

    void update(EarthStatus.Payload status) { this.status = status; }

    @Override protected void init() {
        addRenderableWidget(Button.builder(Component.translatable("earthplatform.arrival.leave"), button -> leave())
                .bounds(width / 2 - 100, height - 40, 200, 20).build());
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }

    @Override public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        super.render(gui, mouseX, mouseY, partialTick);
        int y = Math.max(8, height / 2 - 62);
        gui.drawCenteredString(font, title, width / 2, y, 0xFFFFFF);
        if (!status.place().isEmpty()) gui.drawCenteredString(font, Component.literal(status.place()), width / 2, y + 16, 0x9FD7FF);
        Component line, detail;
        int colour = 0xCCCCCC;
        EarthMissing.Payload missing = EarthPlayClient.missing();
        boolean named = missing.any() && status.problem() != EarthStatus.OFFLINE_MODE;
        if (named) {
            line = missing.line();
            detail = missing.hint();
            colour = 0xFFCC55;
        } else switch (status.problem()) {
            case EarthStatus.UNREACHABLE -> {
                line = Component.translatable("earthplatform.arrival.unreachable");
                detail = Component.translatable("earthplatform.arrival.unreachable.hint");
                colour = 0xFFCC55;
            }
            case EarthStatus.OFFLINE_MODE -> {
                line = Component.translatable("earthplatform.arrival.offlineMode");
                detail = Component.translatable("earthplatform.arrival.offlineMode.hint");
                colour = 0xFFCC55;
            }
            default -> {
                boolean transfer = status.downloading() > 0 || status.recent() > 0;
                line = Component.translatable(transfer ? "earthplatform.arrival.downloading" : "earthplatform.arrival.survey",
                        ".".repeat((int) (Util.getMillis() / 400 % 4)));
                detail = status.waitedSeconds() >= 20 ? Component.translatable("earthplatform.arrival.slow")
                        : Component.translatable("earthplatform.arrival.firstVisit");
            }
        }
        int lineY = y + 40;
        // A host's name can make this longer than the screen is wide.
        for (var text : font.split(line, Math.max(100, width - 16))) { gui.drawCenteredString(font, text, width / 2, lineY, colour); lineY += 11; }
        lineY += 5;
        if (!named && status.problem() == EarthStatus.OK && (status.downloading() > 0 || status.recent() > 0)) {
            Component activity = Component.translatable("earthplatform.arrival.activity", status.downloading(), status.recent());
            gui.drawCenteredString(font, activity, width / 2, lineY, 0x79DABB);
            lineY += 16;
        }
        for (var text : font.split(detail, Math.min(width - 16, 300))) { gui.drawCenteredString(font, text, width / 2, lineY, 0xAAAAAA); lineY += 11; }
        if (status.waitedSeconds() > 0 && lineY + 18 < height - 40)
            gui.drawCenteredString(font, Component.translatable("earthplatform.arrival.waited", status.waitedSeconds()), width / 2, lineY + 8, 0x777777);
    }

    private void leave() {
        boolean local = minecraft.isLocalServer();
        var server = minecraft.getCurrentServer();
        if (minecraft.level != null) minecraft.level.disconnect();
        if (local) minecraft.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
        else minecraft.disconnect();
        TitleScreen title = new TitleScreen();
        minecraft.setScreen(local || server == null ? title : new JoinMultiplayerScreen(title));
    }
}
