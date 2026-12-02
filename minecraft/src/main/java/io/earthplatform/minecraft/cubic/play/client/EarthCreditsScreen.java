package io.earthplatform.minecraft.cubic.play.client;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.play.EarthCredits;
import java.io.Reader;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Credits page of Earth Platform's settings (Mods, Earth Platform, Config, then Credits): the
 * agencies whose open data builds the world, the software and projects the engine learned from,
 * everyone who reported an issue on GitHub, and everyone whose pull request was merged. A plain
 * scrolling page of text, the same on NeoForge and Fabric.
 */
public final class EarthCreditsScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("EarthPlatform/Credits");
    private static final ResourceLocation FILE = ResourceLocation.fromNamespaceAndPath(EarthPlatformMod.MOD_ID, EarthCredits.PATH);
    private static final int TOP = 32, BOTTOM_GAP = 36, SIDE = 20, MAX_WIDTH = 360, LINE = 10, SCROLL_STEP = LINE * 3;
    private static final int GOLD = 0xFFFFD866, WHITE = 0xFFFFFFFF, GRAY = 0xFFB4B4B4, DIM = 0xFF8A8A8A;

    /** The settings screen Earth Platform opened last, which gets the Credits button. */
    private static WeakReference<Screen> settings = new WeakReference<>(null);

    private final Screen parent;
    private final List<Line> lines = new ArrayList<>();
    private double scroll;
    private int contentHeight;

    private record Line(FormattedCharSequence text, int color, int indent, int gapBefore) {}

    public EarthCreditsScreen(Screen parent) {
        super(Component.translatable("earthplatform.credits.title"));
        this.parent = parent;
    }

    /** Marks the mod's own settings screen, made by each loader's config-screen factory, so {@link #addButton} knows it. */
    public static <S extends Screen> S settings(S screen) {
        settings = new WeakReference<>(screen);
        return screen;
    }

    /**
     * After a screen is set up: on Earth Platform's settings screen, add a Credits button as the
     * last entry of its list. The list lays its entries out itself, so the button stays put when
     * the window is resized.
     */
    public static void addButton(Screen screen) {
        if (screen == null || settings.get() != screen) return;
        for (GuiEventListener child : screen.children()) {
            if (child instanceof OptionsList list) {
                list.addSmall(Button.builder(Component.translatable("earthplatform.credits.button"),
                        button -> Minecraft.getInstance().setScreen(new EarthCreditsScreen(screen))).width(310).build(), null);
                return;
            }
        }
    }

    @Override
    protected void init() {
        lines.clear();
        int width = Math.min(MAX_WIDTH, this.width - SIDE * 2);
        EarthCredits credits = load();

        paragraph(Component.translatable("earthplatform.credits.intro"), GRAY, 0, 0, width);

        if (!credits.data().isEmpty()) {
            heading("earthplatform.credits.data", width);
            sources(credits.data(), width);
        }
        if (!credits.software().isEmpty()) {
            heading("earthplatform.credits.software", width);
            sources(credits.software(), width);
        }

        heading("earthplatform.credits.reporters", width);
        people(credits.issueReporters(), "earthplatform.credits.reporters.thanks", width);
        heading("earthplatform.credits.contributors", width);
        people(credits.contributors(), "earthplatform.credits.contributors.thanks", width);

        paragraph(Component.translatable("earthplatform.credits.more"), DIM, 0, LINE + 4, width);

        contentHeight = lines.stream().mapToInt(line -> LINE + line.gapBefore()).sum();
        scroll = Mth.clamp(scroll, 0, maxScroll());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());
    }

    private void heading(String key, int width) {
        paragraph(Component.translatable(key).withStyle(ChatFormatting.BOLD), GOLD, 0, LINE + 6, width);
    }

    private void sources(List<EarthCredits.Source> sources, int width) {
        for (EarthCredits.Source source : sources) {
            paragraph(Component.literal(source.name()), WHITE, 0, 5, width);
            if (!source.thanks().isBlank()) paragraph(Component.literal(source.thanks()), GRAY, 8, 0, width);
        }
    }

    private void people(List<String> names, String thanksKey, int width) {
        if (names.isEmpty()) {
            paragraph(Component.translatable("earthplatform.credits.none"), GRAY, 0, 3, width);
            return;
        }
        paragraph(Component.translatable(names.size() == 1 ? thanksKey + ".one" : thanksKey, names.size()), GRAY, 0, 3, width);
        paragraph(Component.literal(String.join(", ", names)), WHITE, 0, 4, width);
    }

    private void paragraph(Component text, int color, int indent, int gapBefore, int width) {
        boolean first = true;
        for (FormattedCharSequence wrapped : font.split(text, width - indent)) {
            lines.add(new Line(wrapped, color, indent, first ? gapBefore : 0));
            first = false;
        }
    }

    private static EarthCredits load() {
        try {
            Optional<Resource> resource = Minecraft.getInstance().getResourceManager().getResource(FILE);
            if (resource.isPresent()) {
                try (Reader reader = resource.get().openAsReader()) {
                    return EarthCredits.read(reader);
                }
            }
            LOG.warn("Credits file {} is missing", FILE);
        } catch (Exception e) {
            LOG.warn("Credits file {} could not be read", FILE, e);
        }
        return EarthCredits.EMPTY;
    }

    private int viewHeight() { return Math.max(0, height - TOP - BOTTOM_GAP); }
    private double maxScroll() { return Math.max(0, contentHeight - viewHeight() + 8); }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll = Mth.clamp(scroll - scrollY * SCROLL_STEP, 0, maxScroll());
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        double page = viewHeight() - LINE * 2;
        switch (key) {
            case 264 -> scroll += SCROLL_STEP;   // down arrow
            case 265 -> scroll -= SCROLL_STEP;   // up arrow
            case 267 -> scroll += page;          // page down
            case 266 -> scroll -= page;          // page up
            case 268 -> scroll = 0;              // home
            case 269 -> scroll = maxScroll();    // end
            default -> { return super.keyPressed(key, scanCode, modifiers); }
        }
        scroll = Mth.clamp(scroll, 0, maxScroll());
        return true;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 12, WHITE);

        int textWidth = Math.min(MAX_WIDTH, width - SIDE * 2);
        int left = (width - textWidth) / 2, top = TOP, bottom = TOP + viewHeight();
        graphics.enableScissor(0, top, width, bottom);
        int y = top + 4 - (int) scroll;
        for (Line line : lines) {
            y += line.gapBefore();
            if (y + LINE >= top && y <= bottom) graphics.drawString(font, line.text(), left + line.indent(), y, line.color(), false);
            y += LINE;
        }
        graphics.disableScissor();

        double max = maxScroll();
        if (max > 0) {
            int track = bottom - top, thumb = Math.max(16, (int) (track * (double) track / (track + max)));
            int thumbTop = top + (int) ((track - thumb) * (scroll / max));
            int x = Math.min(width - 6, left + textWidth + 8);
            graphics.fill(x, top, x + 4, bottom, 0x40000000);
            graphics.fill(x, thumbTop, x + 4, thumbTop + thumb, 0xFFA0A0A0);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
