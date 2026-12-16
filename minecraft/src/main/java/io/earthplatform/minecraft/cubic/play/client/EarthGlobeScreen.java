package io.earthplatform.minecraft.cubic.play.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.play.EarthMap;
import io.earthplatform.minecraft.cubic.play.EarthPlaces;
import io.earthplatform.minecraft.cubic.play.EarthTowns;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * A globe to choose where an Earth world begins: drag to spin it, scroll to zoom from space down to single valleys,
 * click to put the pin down. Famous places are marked and can be clicked too. Close up, the real terrain loads in.
 * In a creative world the same globe is the travel map, and it is also what a trip flies over (see {@link EarthFlight}).
 * Outside creative it is the survival map, which moves nobody but points the player's compass.
 */
public final class EarthGlobeScreen extends Screen {
    /** The generator only covers latitudes up to this far from the equator. */
    private static final double LIMIT = 80;
    private static final double MAX_ZOOM = 17.5;
    private static final int TOP = 24, BOTTOM = 56;
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath("earthplatform", "dynamic/globe_picker");
    /** Translation keys of the survival map. */
    static final String LOOK = "earthplatform.map.look";

    private final Screen parent;
    private final BiConsumer<Double, Double> picked;
    private GlobeImagery imagery;
    private OrbitRenderer orbit;
    private TerrainProfile profile;
    private double profileLat, profileLon, profilePinLat, profilePinLon;
    private boolean gpu = !"false".equals(System.getProperty("earthplatform.map.gpu"));
    private DynamicTexture texture;
    private int textureWidth, textureHeight;
    /** The view: the point at the centre, and the zoom as powers of two over the whole globe fitting the screen. */
    private double centreLat, centreLon, zoom;
    private double pinLat, pinLon;
    private boolean pinned;
    private boolean dirty = true, dragging, moved, refine;
    private long lastChange, lastDraw;
    private double pressX, pressY;
    private Component warning;
    private long warningUntil;
    private Hover hover;
    /** The trip this screen shows, with no controls; null when the globe is for choosing. */
    @Nullable private EarthFlight flight;
    /** Other players on the server, as the server last told when a map opened. */
    private static List<EarthMap.Other> others = List.of();
    /** The player the pin was put on, or null. */
    @Nullable private String pinnedPlayer;
    /** Translation keys (title, button, hint and pin) of a globe that picks a spot for the server rather than a trip; null otherwise. */
    @Nullable private String keys;
    /** The travel map's "you are here", or NaN. */
    private double hereLat = Double.NaN, hereLon = Double.NaN;
    private int top = TOP, bottom = BOTTOM;
    /** Detail tiles a trip will need at both ends, asked for from the start so they are there when the globe gets to them. */
    private List<Long> ahead = List.of();
    /** What the survival map does with a player picked on it rather than a spot: a compass follows them. */
    @Nullable private Consumer<String> pickedPlayer;
    /** Where the survival map's player's compass points now, or NaN. */
    private double targetLat = Double.NaN, targetLon = Double.NaN;
    @Nullable private Button done;
    @Nullable private Button satelliteControl;
    /** The search box, and the places its text could mean, best first. */
    @Nullable private EditBox search;
    private List<EarthTowns.Town> results = List.of();
    /** The name of the place the pin was put on from a search, or null. */
    @Nullable private String pinnedName;
    private static final int RESULTS = 6, SEARCH_WIDTH = 240, ROW = 12;
    /** Whether the mouse is over the compass's target. */
    private boolean overTarget;
    /** Projection chosen on the setup screen when picking a new world's start. */
    private String previewProjection = MercatorGrid.PROJECTION_ID;

    EarthGlobeScreen(Screen parent, double lat, double lon, BiConsumer<Double, Double> picked) {
        this(parent, lat, lon, MercatorGrid.PROJECTION_ID, picked);
    }

    EarthGlobeScreen(Screen parent, double lat, double lon, String projectionId, BiConsumer<Double, Double> picked) {
        this(Component.translatable("earthplatform.globe.title"), parent, lat, lon, picked);
        this.previewProjection = projectionId;
    }

    private EarthGlobeScreen(Component title, @Nullable Screen parent, double lat, double lon, BiConsumer<Double, Double> picked) {
        super(title);
        this.parent = parent;
        this.picked = picked;
        centreLat = Mth.clamp(lat, -LIMIT, LIMIT);
        centreLon = lon;
        pinLat = lat;
        pinLon = lon;
        pinned = true;
        zoom = 1.5;
    }

    /** The creative travel map, opened where the player stands. */
    static EarthGlobeScreen travel(double lat, double lon) {
        EarthGlobeScreen screen = new EarthGlobeScreen(Component.translatable("earthplatform.map.title"), null, lat, lon,
                (toLat, toLon) -> EarthFlight.start(lat, lon, toLat, toLon));
        screen.hereLat = lat;
        screen.hereLon = lon;
        screen.pinned = false;
        screen.zoom = 4;
        return screen;
    }

    /** A globe for picking a spot on a server, such as its spawn, opened where the player stands; {@code keys} name its texts. */
    static EarthGlobeScreen pick(String keys, double lat, double lon, BiConsumer<Double, Double> picked) {
        // NaN: nowhere in particular (a Where on Earth guess), so the whole globe and no dot for the player.
        boolean somewhere = lat == lat && lon == lon;
        EarthGlobeScreen screen = new EarthGlobeScreen(Component.translatable(keys + ".title"), null, somewhere ? lat : 20, somewhere ? lon : 0, picked);
        screen.keys = keys;
        if (somewhere) {
            screen.hereLat = lat;
            screen.hereLon = lon;
            screen.zoom = 4;
        }
        screen.pinned = false;
        return screen;
    }

    /**
     * The survival map, opened where the player stands: it shows where they are, the other players and
     * where their compass points, and a spot or player picked on it is where the compass points next.
     */
    static EarthGlobeScreen look(double lat, double lon) {
        Minecraft minecraft = Minecraft.getInstance();
        EarthGlobeScreen screen = pick(LOOK, lat, lon,
                (toLat, toLon) -> command(String.format(Locale.ROOT, "earth compass to %.6f %.6f", toLat, toLon)));
        screen.pickedPlayer = name -> command("earth compass player " + name);
        screen.zoom = 6;
        GeoPoint target = minecraft.player == null ? null : EarthCompassHud.carriedTarget(minecraft.player);
        if (target != null) {
            screen.targetLat = target.latitude();
            screen.targetLon = target.longitude();
        }
        return screen;
    }

    private static void command(String command) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.connection.sendCommand(command);
    }

    private boolean look() { return LOOK.equals(keys); }

    /** Whether the player has a compass for the survival map to point. */
    private boolean compass() { return minecraft.player != null && minecraft.player.getInventory().contains(stack -> stack.is(Items.COMPASS)); }

    /** The globe a trip flies over; it fades in over the world and back out again. */
    static EarthGlobeScreen flight(EarthFlight flight) {
        EarthGlobeScreen screen = new EarthGlobeScreen(Component.empty(), null, flight.toLatitude(), flight.toLongitude(), (a, b) -> {});
        screen.flight = flight;
        screen.top = 0;
        screen.bottom = 0;
        return screen;
    }

    @Nullable EarthFlight flying() { return flight; }

    /** The server's list of where the other players are, for the next map that opens. */
    static void others(List<EarthMap.Other> players) { others = List.copyOf(players); }

    // The survival map is looked at while playing, like the inventory: the game goes on.
    @Override public boolean isPauseScreen() { return flight == null && !look() && super.isPauseScreen(); }

    @Override public boolean shouldCloseOnEsc() { return flight == null; }

    @Override protected void init() {
        if (imagery == null) imagery = new GlobeImagery();
        dirty = true;
        if (flight != null) {
            ahead = List.of();
            return;
        }
        satelliteControl = addRenderableWidget(Button.builder(satelliteLabel(), b -> {
            imagery.satellite(!imagery.satellite());
            b.setMessage(satelliteLabel());
            if (orbit != null) orbit.invalidate();
            profile = null;
            changed();
        }).bounds(6, top + 6, 112, 20).tooltip(Tooltip.create(
                Component.translatable("earthplatform.globe.satellite.tooltip"))).build());
        int y = height - 28;
        addRenderableWidget(Button.builder(Component.literal("-"), b -> zoomBy(-1, width / 2.0, centreY())).bounds(width / 2 - 155, y, 20, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> zoomBy(1, width / 2.0, centreY())).bounds(width / 2 - 133, y, 20, 20).build());
        done = addRenderableWidget(Button.builder(Component.translatable(keys != null ? keys + ".button" : hereLat == hereLat ? "earthplatform.map.travel" : "earthplatform.globe.choose"), b -> finish()).bounds(width / 2 - 108, y, 130, 20).build());
        String typed = search == null ? "" : search.getValue();
        search = addRenderableWidget(new EditBox(font, width - SEARCH_WIDTH - 6, 4, SEARCH_WIDTH, 16, Component.translatable("earthplatform.globe.search")));
        search.setHint(Component.translatable("earthplatform.globe.search").withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        search.setMaxLength(60);
        search.setValue(typed);
        search.setResponder(text -> results = searchFor(text));
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose()).bounds(width / 2 + 27, y, 128, 20).build());
        dirty = true;
    }

    private Component satelliteLabel() {
        return Component.translatable("earthplatform.globe.satellite", Component.translatable(
                imagery.satellite() ? "options.on" : "options.off"));
    }

    private int globeHeight() { return height - top - bottom; }
    private double centreY() { return top + globeHeight() / 2.0; }
    /** Globe radius in GUI pixels. */
    private double radius() { return Math.min(width, globeHeight()) * 0.46 * Math.pow(2, zoom); }

    // Drawing ----------------------------------------------------------------------------------------

    @Override public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        if (flight != null) {
            renderBackground(gui, mouseX, mouseY, partialTick);
            return;
        }
        if (done != null && look()) done.active = pinned && compass();
        super.render(gui, mouseX, mouseY, partialTick);
        gui.drawCenteredString(font, title, width / 2, 8, 0xFFFFFF);
        Component stretch = stretch();
        gui.drawCenteredString(font, status(), width / 2, height - (stretch != null ? 51 : 48), 0x9FD7FF);
        if (stretch != null) gui.drawCenteredString(font, stretch, width / 2, height - 40, 0xA0A0A0);
        if (searching()) {
            int x = search.getX(), y = search.getY() + search.getHeight() + 3;
            // Above everything else on the screen, as a tooltip is: the globe's own texts must not show through.
            gui.pose().pushPose();
            gui.pose().translate(0, 0, 300);
            gui.fill(x - 1, y - 1, x + SEARCH_WIDTH + 1, y + results.size() * ROW + 1, 0xFF101018);
            for (int row = 0; row < results.size(); row++) {
                boolean over = mouseX >= x && mouseX < x + SEARCH_WIDTH && mouseY >= y + row * ROW && mouseY < y + (row + 1) * ROW;
                if (over || row == 0) gui.fill(x, y + row * ROW, x + SEARCH_WIDTH, y + (row + 1) * ROW, over ? 0x60FFFFFF : 0x30FFFFFF);
                gui.drawString(font, font.plainSubstrByWidth(results.get(row).label(), SEARCH_WIDTH - 6), x + 3, y + row * ROW + 2, 0xFFFFFF);
            }
            gui.pose().popPose();
            return;
        }
        if (inspect() && overGlobe(mouseY)) return;
        if (hover != null) gui.renderTooltip(font, Component.literal(hover.place.label()), hover.x, hover.y);
        else if (overTarget) gui.renderTooltip(font, Component.translatable(LOOK + ".target"), mouseX, mouseY);
    }

    /** The globe, its markers and the bars behind the buttons; widgets draw over this. */
    @Override public void renderBackground(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        if (flight != null) {
            renderFlight(gui);
            return;
        }
        gui.fill(0, 0, width, height, 0xFF05070D);
        if (imagery.takeChanged()) { dirty = true; profile = null; }
        long now = Util.getMillis();
        boolean settled = !dragging && now - lastChange > 150;
        // Refine tile demand once after motion, then only draw on changes.
        if ((dirty || (refine && settled)) && (gpu || settled || now - lastDraw > 30)) redraw(settled);
        if (texture != null) gui.blit(TEXTURE, 0, top, width, globeHeight(), 0, 0, textureWidth, textureHeight, textureWidth, textureHeight);

        double cx = width / 2.0, cy = centreY(), r = radius();
        hover = null;
        gui.enableScissor(0, top, width, top + globeHeight());
        if (keys == null && pinned && Double.isFinite(hereLat) && !inspect()) drawRoute(gui, hereLat, hereLon, cx, cy, r);
        for (EarthPlaces.Place place : EarthPlaces.all()) {
            double[] at = project(place.latitude(), place.longitude(), cx, cy, r);
            if (at == null) continue;
            int px = (int) Math.round(at[0]), py = (int) Math.round(at[1]);
            boolean over = Math.abs(mouseX - px) <= 4 && Math.abs(mouseY - py) <= 4;
            gui.fill(px - 2, py - 2, px + 2, py + 2, 0xFF000000);
            gui.fill(px - 1, py - 1, px + 1, py + 1, over ? 0xFFFFFFFF : 0xFFFFD34D);
            if (over) hover = new Hover(place, mouseX, mouseY);
            else if (zoom >= 3 && (!imagery.satellite() || zoom < 9)) gui.drawString(font, place.name(), px + 4, py - 4, 0xFFFFE9A8);
        }
        if (keys == null || !keys.endsWith("guess")) for (EarthMap.Other other : others) {
            double[] at = project(other.latitude(), other.longitude(), cx, cy, r);
            if (at == null) continue;
            int px = (int) Math.round(at[0]), py = (int) Math.round(at[1]);
            gui.fill(px - 3, py - 3, px + 3, py + 3, 0xFF000000);
            gui.fill(px - 2, py - 2, px + 2, py + 2, 0xFF5CFF8A);
            gui.drawString(font, other.name(), px + 5, py - 4, 0xFFB8FFC8);
        }
        overTarget = false;
        if (targetLat == targetLat) {
            double[] at = project(targetLat, targetLon, cx, cy, r);
            if (at != null) {
                int px = (int) Math.round(at[0]), py = (int) Math.round(at[1]);
                drawTarget(gui, px, py);
                overTarget = Math.abs(mouseX - px) <= 5 && Math.abs(mouseY - py) <= 5;
            }
        }
        if (hereLat == hereLat) {
            double[] at = project(hereLat, hereLon, cx, cy, r);
            if (at != null) drawHere(gui, (int) Math.round(at[0]), (int) Math.round(at[1]));
        }
        if (pinned) {
            double[] at = project(pinLat, pinLon, cx, cy, r);
            if (at != null) drawPin(gui, (int) Math.round(at[0]), (int) Math.round(at[1]));
        }
        drawCorners(gui, now);
        if (inspect() && overGlobe(mouseY)) drawProfile(gui, mouseX, mouseY, cx, cy, r);
        gui.disableScissor();

        gui.fill(0, 0, width, top, 0xC0000000);
        gui.fill(0, top + globeHeight(), width, height, 0xC0000000);
    }

    /** The globe of a trip in flight, over the world, with the destination pinned and a caption. */
    private void renderFlight(GuiGraphics gui) {
        flight.tick();
        if (flight == null || minecraft.screen != this) return;
        if (ahead.isEmpty()) {
            ahead = flightRequests(around(flight.fromLatitude(), flight.fromLongitude(), EarthFlight.NEAR_ZOOM),
                    around(flight.toLatitude(), flight.toLongitude(), EarthFlight.NEAR_ZOOM));
        }
        float alpha = flight.globeAlpha();
        if (alpha <= 0) {
            imagery.want(ahead);
            return;
        }
        double[] view = flight.view();
        if (view[0] != centreLat || view[1] != centreLon || view[2] != zoom) {
            centreLat = view[0];
            centreLon = view[1];
            zoom = view[2];
            changed();
        }
        if (imagery.takeChanged()) { dirty = true; profile = null; }
        long now = Util.getMillis();
        // Coarse while moving, as when dragging; full detail once it rests on the destination.
        boolean settled = now - lastChange > 150;
        if (dirty || (refine && settled)) redraw(settled);
        if (texture == null) return;
        RenderSystem.enableBlend();
        gui.setColor(1, 1, 1, alpha);
        gui.blit(TEXTURE, 0, 0, width, height, 0, 0, textureWidth, textureHeight, textureWidth, textureHeight);
        drawRoute(gui, flight.fromLatitude(), flight.fromLongitude(), width / 2.0, centreY(), radius());
        double[] at = project(pinLat, pinLon, width / 2.0, centreY(), radius());
        if (at != null) drawPin(gui, (int) Math.round(at[0]), (int) Math.round(at[1]));
        Component caption = EarthPlaces.near(pinLat, pinLon).map(place -> Component.translatable("earthplatform.map.flying", place.label()))
                .orElse(Component.translatable("earthplatform.map.flying", String.format(Locale.ROOT, "%.4f, %.4f", pinLat, pinLon)));
        int w = font.width(caption) + 16;
        gui.fill((width - w) / 2, height - 34, (width + w) / 2, height - 18, 0x90000000);
        gui.drawCenteredString(font, caption, width / 2, height - 30, 0xFFFFFF);
        if (flight.waiting()) {
            Component note = Component.translatable("earthplatform.map.loading", ".".repeat((int) (now / 400 % 3) + 1));
            gui.drawCenteredString(font, note, width / 2, height - 14, 0xC0FFFFFF);
        }
        gui.setColor(1, 1, 1, 1);
        RenderSystem.disableBlend();
    }

    private record Hover(EarthPlaces.Place place, int x, int y) {}

    /**
     * How stretched the map is where the pin stands (see {@link io.earthplatform.minecraft.cubic.play.EarthStretch}),
     * or null with nothing to say: in a world, by that world's scale; for a new world, whose home the
     * pin sets, how the rest of the map stretches from there.
     */
    @Nullable private Component stretch() {
        if (!pinned || look() || warning != null && Util.getMillis() < warningUntil || Math.abs(pinLat) > 80) return null;
        var world = io.earthplatform.minecraft.cubic.client.ClientCubeWorld.current();
        if (world != null) {
            var proj = world.far().projection();
            return EarthPlayClient.stretch(world.far().metresPerBlock(), pinLat, proj != null ? proj.id() : MercatorGrid.PROJECTION_ID);
        }
        return EarthPlayClient.stretch(0, pinLat, previewProjection);
    }

    private Component status() {
        if (warning != null && Util.getMillis() < warningUntil) return warning;
        boolean travel = hereLat == hereLat;
        if (look()) {
            if (!compass()) return Component.translatable(LOOK + ".noCompass");
            if (!pinned) return Component.translatable(LOOK + ".hint");
            return Component.translatable(LOOK + ".at", pinnedPlayer != null ? pinnedPlayer
                    : pinName().orElse(String.format(Locale.ROOT, "%.4f, %.4f", pinLat, pinLon)));
        }
        if (pinned && pinnedPlayer != null && keys == null && travel) return Component.translatable("earthplatform.map.travelTo", pinnedPlayer);
        if (keys != null) return pinned ? Component.translatable(keys + ".at", pinName()
                .orElse(String.format(Locale.ROOT, "%.4f, %.4f", pinLat, pinLon))) : Component.translatable(keys + ".hint");
        if (!pinned) return Component.translatable(travel ? "earthplatform.map.hint" : "earthplatform.globe.hint");
        String point = String.format(Locale.ROOT, "%.4f, %.4f", pinLat, pinLon);
        if (travel) return Component.translatable("earthplatform.map.travelTo",
                pinName().orElse(point));
        return pinName().map(label -> Component.translatable("earthplatform.setup.startAt", label))
                .orElse(Component.translatable("earthplatform.globe.startAt", point));
    }

    /** What the pinned spot is called: the place searched for, or a famous place there. */
    private java.util.Optional<String> pinName() {
        return pinnedName != null ? java.util.Optional.of(pinnedName) : EarthPlaces.near(pinLat, pinLon).map(EarthPlaces.Place::label);
    }

    /** Whether the search box has the keys and results to show. */
    private boolean searching() { return search != null && search.isFocused() && !results.isEmpty(); }

    /** Famous places first, then towns, for what is typed in the search box. */
    private static List<EarthTowns.Town> searchFor(String text) {
        if (text.strip().length() < 2) return List.of();
        List<EarthTowns.Town> found = new java.util.ArrayList<>();
        EarthPlaces.find(text).ifPresent(place -> found.add(new EarthTowns.Town(place.name(), place.region(), place.latitude(), place.longitude())));
        found.addAll(EarthTowns.search(text, RESULTS - found.size()));
        return found;
    }

    /** Puts the pin on a searched place and turns the globe to it, close enough to see the land around it. */
    private void choose(EarthTowns.Town town) {
        pin(town.latitude(), town.longitude());
        if (!pinned || pinLat != town.latitude()) return;
        pinnedName = town.label();
        centreLat = Mth.clamp(town.latitude(), -85, 85);
        centreLon = town.longitude();
        zoom = Math.max(zoom, 7);
        setFocused(null);
        search.setFocused(false);
        changed();
    }

    private void drawCorners(GuiGraphics gui, long now) {
        int bottom = top + globeHeight();
        Component credit = Component.translatable("earthplatform.globe.credit");
        int creditY = drawCredit(gui, credit, top + 4);
        if (imagery.satellite()) {
            creditY = drawCredit(gui, Component.translatable("earthplatform.globe.satellite.credit"), creditY);
            drawCredit(gui, Component.translatable("earthplatform.globe.satellite.streetsCredit"), creditY);
        }
        Component note = null;
        if (imagery.unreachable()) note = Component.translatable("earthplatform.globe.offline");
        else if (imagery.pending() > 0) note = Component.translatable("earthplatform.globe.loading", ".".repeat((int) (now / 400 % 3) + 1));
        if (note == null) note = Component.translatable("earthplatform.globe.controls");
        gui.drawString(font, note, 4, bottom - 10, 0xC0FFFFFF);
        if (canInspect()) {
            Component hint = Component.translatable("earthplatform.globe.profile");
            int x = width - font.width(hint) - 5;
            int y = bottom - (x > font.width(note) + 8 ? 10 : 22);
            gui.fill(x-3,y-2,width-2,y+9,0xB006101B);
            gui.drawString(font, hint, x, y, 0xFF99E6DD);
        }
    }

    private int drawCredit(GuiGraphics gui, Component credit, int y) {
        // Wrap at normal text size rather than shrinking attribution to unreadable pixels.
        for (var line : font.split(credit,Math.max(80,width-132))) {
            int x = width-font.width(line)-5;
            gui.fill(x-2,y-1,width-3,y+9,0x90000000);
            gui.drawString(font,line,x,y,0xDFFFFFFF);
            y += 10;
        }
        return y+2;
    }

    private boolean canInspect() {
        return pinned && !searching() && (keys == null || !keys.endsWith("guess")) && globeHeight() >= 105;
    }

    private boolean inspect() { return canInspect() && hasShiftDown() && !dragging; }

    private void drawProfile(GuiGraphics gui, int mouseX, int mouseY, double cx, double cy, double r) {
        double[] target = unproject(mouseX, mouseY);
        if (target == null) return;
        if (profile == null || profileLat != target[0] || profileLon != target[1]
                || profilePinLat != pinLat || profilePinLon != pinLon) {
            profileLat = target[0];
            profileLon = target[1];
            profilePinLat = pinLat;
            profilePinLon = pinLon;
            profile = imagery.profile(pinLat, pinLon, target[0], target[1]);
        }
        int[] heights = profile.elevation();
        for (int i=2; i<heights.length-1; i+=2) {
            double[] point = profile.points()[i];
            double[] at = project(point[0], point[1], cx, cy, r);
            if (at == null) continue;
            int px = (int) Math.round(at[0]), py = (int) Math.round(at[1]);
            int color = heights[i] == TerrainProfile.UNKNOWN ? 0x90B7C1C8 : 0xFF94FFEC;
            gui.fill(px-1,py-1,px+1,py+1,color);
        }
        int x = mouseX > cx ? 11 : width-132, y = top + 21;
        gui.fill(x-6,y-6,x+127,y+55,0xEB07131F);
        gui.fill(x-6,y-6,x+127,y-5,0xFF68D9CD);
        String distance = profile.kilometres() < 1 ? Math.round(profile.kilometres()*1000) + " m"
                : String.format(Locale.ROOT,"%.1f km",profile.kilometres());
        gui.drawString(font, distance, x, y, 0xFFFFFFFF);
        int end = heights[heights.length-1];
        String altitude = end == TerrainProfile.UNKNOWN ? "—" : "~" + end + " m";
        gui.drawString(font, altitude, x+121-font.width(altitude), y, 0xFF94FFEC);
        if (profile.high() < profile.low()) {
            gui.drawCenteredString(font, Component.translatable("earthplatform.globe.noProfile"),x+60,y+25,0xFFB9CADA);
            return;
        }
        int span = Math.max(10, profile.high()-profile.low());
        for (int i=0; i<heights.length; i++) {
            if (heights[i] == TerrainProfile.UNKNOWN) {
                if (i%3 == 0) gui.fill(x+i,y+37,x+i+1,y+38,0xFF768394);
                continue;
            }
            int h = (heights[i]-profile.low())*25/span;
            gui.fill(x+i,y+37-h,x+i+1,y+39,heights[i] < 0 ? 0xFF215C97 : 0xFF227367);
            gui.fill(x+i,y+36-h,x+i+1,y+37-h,0xFF92EBDD);
        }
        String range = profile.low() + " … " + profile.high() + " m";
        gui.drawCenteredString(font, Component.literal(range), x+60,y+42,0xFFB9CADA);
    }

    /** A blue dot ringed in white where the player is. */
    private void drawHere(GuiGraphics gui, int x, int y) {
        gui.fill(x - 4, y - 4, x + 4, y + 4, 0xFF000000);
        gui.fill(x - 3, y - 3, x + 3, y + 3, 0xFFFFFFFF);
        gui.fill(x - 2, y - 2, x + 2, y + 2, 0xFF2F7DF6);
    }

    /** A red ring with a white heart where the player's compass points now. */
    private void drawTarget(GuiGraphics gui, int x, int y) {
        gui.fill(x - 5, y - 5, x + 5, y + 5, 0xFF000000);
        gui.fill(x - 4, y - 4, x + 4, y + 4, 0xFFE8322E);
        gui.fill(x - 2, y - 2, x + 2, y + 2, 0xFF000000);
        gui.fill(x - 1, y - 1, x + 1, y + 1, 0xFFFFFFFF);
    }

    /** Great-circle markers share the camera path. Hide the far side, including across the date line. */
    private void drawRoute(GuiGraphics gui, double lat, double lon, double cx, double cy, double r) {
        double length = FlightPath.angle(lat, lon, pinLat, pinLon) * r;
        if (length < 14 || length > 2000) return;
        int count = (int) Math.min(200, Math.ceil(length / 5));
        for (int i = 1; i < count; i++) {
            double[] point = FlightPath.along(lat, lon, pinLat, pinLon, i / (double) count);
            double[] at = project(point[0], point[1], cx, cy, r);
            if (at == null || at[0] < 0 || at[0] >= width || at[1] < top || at[1] >= top + globeHeight()) continue;
            int x = (int) Math.round(at[0]), y = (int) Math.round(at[1]);
            gui.fill(x - 1, y - 1, x + 2, y + 2, 0x800A1628);
            gui.fill(x, y, x + 1, y + 1, 0xFFFFDF89);
        }
    }

    private void drawPin(GuiGraphics gui, int x, int y) {
        gui.fill(x - 1, y - 9, x + 2, y, 0xFF000000);
        gui.fill(x, y - 8, x + 1, y, 0xFFFFFFFF);
        gui.fill(x - 3, y - 13, x + 4, y - 6, 0xFF000000);
        gui.fill(x - 2, y - 12, x + 3, y - 7, 0xFFE8322E);
        gui.fill(x - 1, y - 11, x, y - 10, 0xFFFF9A96);
    }

    /** Renders the globe into the texture, one texel per screen pixel at rest. */
    private void redraw(boolean full) {
        lastDraw = Util.getMillis();
        dirty = !full;
        refine = false;
        double guiScale = minecraft.getWindow().getGuiScale();
        double perGui = gpu ? Math.min(guiScale, 1600.0 / width)
                : Math.min(guiScale, 1280.0 / width) * (full ? 1 : 0.5);
        int w = Math.max(1, (int) Math.round(width * perGui)), h = Math.max(1, (int) Math.round(globeHeight() * perGui));
        if (texture == null || textureWidth != w || textureHeight != h) {
            if (texture != null) texture.close();
            texture = new DynamicTexture(w, h, false);
            textureWidth = w;
            textureHeight = h;
            minecraft.getTextureManager().register(TEXTURE, texture);
        }

        double r = radius() * perGui;
        double sinC = Math.sin(Math.toRadians(centreLat)), cosC = Math.cos(Math.toRadians(centreLat));
        // Detail zoom: the tile level whose pixels are about one texel at the centre.
        int requestedLevel = (int) Math.ceil(Math.log(2 * Math.PI * Math.max(0.05, cosC) * r / 256) / Math.log(2));
        int detail = Math.min(imagery.maxDetail(), requestedLevel);
        if (gpu) {
            try {
                if (orbit == null) {
                    var world = imagery.world();
                    orbit = new OrbitRenderer(world.argb(), world.width(), world.height());
                }
                // Keep native pixel density during motion. Fetch coarser pages until settled.
                int level = Math.min(imagery.maxDetail(), full ? requestedLevel : requestedLevel - 1);
                List<Long> visible = level < GlobeImagery.MIN_DETAIL ? List.of()
                        : nearestFirst(OrbitCoverage.visible(w, h, r, centreLat, centreLon, level), level);
                request(visible);
                boolean more = orbit.draw(texture.getId(), w, h, centreLat, centreLon, r, level, visible, imagery::tile);
                dirty = more;
                refine = !full;
                return;
            } catch (RuntimeException failure) {
                if (orbit != null) orbit.close();
                orbit = null;
                gpu = false;
                io.earthplatform.minecraft.EarthPlatformMod.LOGGER.warn("Using CPU globe for this map", failure);
                redraw(full);
                return;
            }
        }
        NativeImage image = texture.getPixels();
        boolean useDetail = detail >= GlobeImagery.MIN_DETAIL;
        int tiles = useDetail ? 1 << detail : 0;
        LinkedHashSet<Long> wanted = new LinkedHashSet<>();
        long lastKey = -1;
        int[] lastTile = null;
        int lastLevel = 0;
        for (int ty = 0; ty < h; ty++) {
            double y = (h / 2.0 - ty - 0.5) / r;
            for (int tx = 0; tx < w; tx++) {
                double x = (tx + 0.5 - w / 2.0) / r;
                double rho2 = x * x + y * y;
                if (rho2 >= 1) {
                    image.setPixelRGBA(tx, ty, abgr(space(Math.sqrt(rho2))));
                    continue;
                }
                double cosAngle = Math.sqrt(1 - rho2);
                double lat = Math.toDegrees(Math.asin(Mth.clamp(cosAngle * sinC + y * cosC, -1, 1)));
                double lon = centreLon + Math.toDegrees(Math.atan2(x, cosAngle * cosC - y * sinC));
                lon = lon - 360 * Math.floor((lon + 180) / 360);
                int colour = -1;
                if (useDetail && Math.abs(lat) < 85) {
                    double mx = (lon + 180) / 360 * tiles * 256;
                    double my = (1 - Math.log(Math.tan(Math.toRadians(lat)) + 1 / Math.cos(Math.toRadians(lat))) / Math.PI) / 2 * tiles * 256;
                    int px = (int) mx, py = Mth.clamp((int) my, 0, tiles * 256 - 1);
                    long key = GlobeImagery.key(detail, px >> 8, py >> 8);
                    if (key != lastKey) {
                        lastKey = key;
                        lastTile = null;
                        // The tile asked for, or the nearest coarser one already loaded.
                        for (int level = detail; level >= GlobeImagery.MIN_DETAIL && lastTile == null; level--) {
                            int shift = detail - level;
                            lastTile = imagery.tile(level, (px >> shift) >> 8, (py >> shift) >> 8);
                            lastLevel = level;
                        }
                        if (lastTile == null || lastLevel != detail) wanted.add(key);
                    }
                    if (lastTile != null) {
                        int shift = detail - lastLevel;
                        colour = io.earthplatform.geography.globe.MapPixels.sample(lastTile,
                                mx / (1 << shift) % 256 - .5, my / (1 << shift) % 256 - .5);
                    }
                }
                if (colour == -1) colour = imagery.base(lat, lon);
                // The edge of the globe darkens a little, and where worlds cannot start is dimmed.
                double light = 0.62 + 0.38 * Math.sqrt(cosAngle);
                if (Math.abs(lat) > LIMIT) light *= 0.55;
                image.setPixelRGBA(tx, ty, abgr(GlobeImagery.scale(colour, light)));
            }
        }
        texture.upload();
        request(useDetail ? nearestFirst(wanted, detail) : List.of());
    }

    private void request(List<Long> visible) {
        if (ahead.isEmpty()) {
            imagery.want(visible);
            return;
        }
        // Reserve the first few transfers for the current view, then warm the
        // centre of both endpoints before working out towards the edges.
        int centre = Math.min(4, visible.size());
        var keys = new ArrayList<>(visible.subList(0, centre));
        keys.addAll(ahead);
        keys.addAll(visible.subList(centre, visible.size()));
        imagery.want(keys);
    }

    // The visible set takes at most 96 slots. Keep the rest of the 192-tile
    // cache for the two endpoints, including their fallback mip levels.
    static List<Long> flightRequests(List<Long> from, List<Long> to) {
        var keys = new LinkedHashSet<Long>();
        for (int i=0; i<Math.max(from.size(), to.size()) && keys.size()<96; i++) {
            if (i<to.size()) keys.add(to.get(i));
            if (i<from.size() && keys.size()<96) keys.add(from.get(i));
        }
        return List.copyOf(keys);
    }

    /**
     * The detail tiles covering the screen around a point at a zoom, at the coarse level used while
     * the view moves and the full one used once it rests.
     */
    private List<Long> around(double lat, double lon, double atZoom) {
        double guiScale = minecraft.getWindow().getGuiScale();
        double cosLat = Math.max(0.05, Math.cos(Math.toRadians(lat)));
        double latR = Math.toRadians(Mth.clamp(lat, -85, 85));
        List<Long> keys = new ArrayList<>();
        // Coarse first: it fills the screen sooner. Each level nearest the destination first.
        for (double share : new double[]{0.5, 1}) {
            double perGui = Math.min(guiScale, (gpu ? 1600.0 : 1280.0) / width) * share;
            double r = Math.min(width, globeHeight()) * 0.46 * Math.pow(2, atZoom) * perGui;
            int detail = Math.min(imagery.maxDetail(), (int) Math.ceil(Math.log(2 * Math.PI * cosLat * r / 256) / Math.log(2)));
            if (detail < GlobeImagery.MIN_DETAIL) continue;
            int n = 1 << detail;
            int cx = (int) Math.floor((lon + 180) / 360 * n);
            int cy = (int) Math.floor((1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n);
            int halfX = (int) Math.ceil(width * perGui / 512) + 1, halfY = (int) Math.ceil(globeHeight() * perGui / 512) + 1;
            List<int[]> steps = new ArrayList<>();
            for (int dy = -halfY; dy <= halfY; dy++) for (int dx = -halfX; dx <= halfX; dx++) steps.add(new int[]{dx, dy});
            steps.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
            int limit = keys.size() + (share < 1 ? 16 : 32);
            for (int[] step : steps) {
                if (keys.size() >= limit) break;
                int y = cy + step[1];
                long key = GlobeImagery.key(detail, Math.floorMod(cx + step[0], n), y);
                if (y >= 0 && y < n && !keys.contains(key)) keys.add(key);
            }
        }
        return keys;
    }

    /** Detail tiles ordered by distance from the middle of the screen, so the centre fills in first. */
    private List<Long> nearestFirst(LinkedHashSet<Long> keys, int detail) {
        double n = 1 << detail;
        double cx = (centreLon + 180) / 360 * n;
        double latR = Math.toRadians(Mth.clamp(centreLat, -85, 85));
        double cy = (1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n;
        List<Long> sorted = new ArrayList<>(keys);
        sorted.sort((a, b) -> Double.compare(distance(a, cx, cy, n), distance(b, cx, cy, n)));
        return sorted.size() > 96 ? sorted.subList(0, 96) : sorted;
    }

    private static double distance(long key, double cx, double cy, double n) {
        double x = (key >>> 29 & 0x1FFFFFFF) + 0.5, y = (key & 0x1FFFFFFF) + 0.5;
        double dx = Math.abs(x - cx);
        dx = Math.min(dx, n - dx);
        return dx * dx + (y - cy) * (y - cy);
    }

    /** Black space with a thin blue glow of atmosphere around the globe. */
    private static int space(double rho) {
        double glow = Math.max(0, 1 - (rho - 1) / 0.035);
        return GlobeImagery.mix(0xFF05070D, 0xFF5D8FD6, glow * glow * 0.8);
    }

    private static int abgr(int argb) {
        return (argb & 0xFF00FF00) | (argb & 0xFF) << 16 | (argb >> 16) & 0xFF;
    }

    /** Where a point appears in GUI pixels, or null if it is on the far side of the globe. */
    private double[] project(double lat, double lon, double cx, double cy, double r) {
        double phi = Math.toRadians(lat), dl = Math.toRadians(lon - centreLon), phi0 = Math.toRadians(centreLat);
        double cosAngle = Math.sin(phi0) * Math.sin(phi) + Math.cos(phi0) * Math.cos(phi) * Math.cos(dl);
        if (cosAngle <= 0) return null;
        double x = r * Math.cos(phi) * Math.sin(dl), y = r * (Math.cos(phi0) * Math.sin(phi) - Math.sin(phi0) * Math.cos(phi) * Math.cos(dl));
        return new double[]{cx + x, cy - y};
    }

    /** The latitude and longitude under a GUI pixel, or null off the globe. */
    private double[] unproject(double mouseX, double mouseY) {
        double r = radius(), x = (mouseX - width / 2.0) / r, y = (centreY() - mouseY) / r;
        double rho2 = x * x + y * y;
        if (rho2 >= 1) return null;
        double cosAngle = Math.sqrt(1 - rho2), sinC = Math.sin(Math.toRadians(centreLat)), cosC = Math.cos(Math.toRadians(centreLat));
        double lat = Math.toDegrees(Math.asin(Mth.clamp(cosAngle * sinC + y * cosC, -1, 1)));
        double lon = centreLon + Math.toDegrees(Math.atan2(x, cosAngle * cosC - y * sinC));
        return new double[]{lat, lon - 360 * Math.floor((lon + 180) / 360)};
    }

    // Input ------------------------------------------------------------------------------------------

    private boolean overGlobe(double mouseY) { return flight == null && mouseY >= top && mouseY < top + globeHeight(); }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (flight != null) return true;
        if (searching()) {
            int x = search.getX(), y = search.getY() + search.getHeight() + 3;
            int row = (int) Math.floor((mouseY - y) / ROW);
            if (mouseX >= x && mouseX < x + SEARCH_WIDTH && mouseY >= y && row < results.size()) {
                choose(results.get(row));
                return true;
            }
        }
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        // A click off the search box gives the keys back to the globe.
        if (search != null && search.isFocused()) { setFocused(null); search.setFocused(false); }
        if (!overGlobe(mouseY)) return false;
        pressX = mouseX;
        pressY = mouseY;
        dragging = true;
        moved = false;
        return true;
    }

    @Override public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!dragging) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        if (Math.abs(mouseX - pressX) + Math.abs(mouseY - pressY) > 3) moved = true;
        if (moved) {
            double r = radius();
            centreLat = Mth.clamp(centreLat + Math.toDegrees(dragY / r), -85, 85);
            centreLon -= Math.toDegrees(dragX / r) / Math.max(0.2, Math.cos(Math.toRadians(centreLat)));
            centreLon = centreLon - 360 * Math.floor((centreLon + 180) / 360);
            changed();
        }
        return true;
    }

    @Override public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (!dragging) return super.mouseReleased(mouseX, mouseY, button);
        dragging = false;
        changed();
        if (!moved && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) click(mouseX, mouseY);
        return true;
    }

    private void click(double mouseX, double mouseY) {
        double cx = width / 2.0, cy = centreY(), r = radius();
        if (keys == null || !keys.endsWith("guess")) for (EarthMap.Other other : others) {
            double[] at = project(other.latitude(), other.longitude(), cx, cy, r);
            if (at != null && Math.abs(mouseX - at[0]) <= 5 && Math.abs(mouseY - at[1]) <= 5) {
                pin(other.latitude(), other.longitude());
                pinnedPlayer = other.name();
                return;
            }
        }
        for (EarthPlaces.Place place : EarthPlaces.all()) {
            double[] at = project(place.latitude(), place.longitude(), cx, cy, r);
            if (at != null && Math.abs(mouseX - at[0]) <= 4 && Math.abs(mouseY - at[1]) <= 4) {
                pin(place.latitude(), place.longitude());
                return;
            }
        }
        double[] point = unproject(mouseX, mouseY);
        if (point != null) pin(point[0], point[1]);
    }

    private void pin(double lat, double lon) {
        if (Math.abs(lat) > LIMIT) {
            warning = Component.translatable("earthplatform.globe.polar");
            warningUntil = Util.getMillis() + 3000;
            return;
        }
        warning = null;
        pinnedPlayer = null;
        pinnedName = null;
        pinLat = lat;
        pinLon = lon;
        pinned = true;
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0 || !overGlobe(mouseY)) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        zoomBy(scrollY > 0 ? 0.5 : -0.5, mouseX, mouseY);
        return true;
    }

    /** Zooms keeping the point under the mouse where it is, as far as the globe allows. */
    private void zoomBy(double steps, double mouseX, double mouseY) {
        double[] before = unproject(mouseX, mouseY);
        double target = Mth.clamp(zoom + steps, 0, MAX_ZOOM);
        if (target == zoom) return;
        zoom = target;
        // Nudge the centre until the point is back under the mouse; a few steps settle it to well under a pixel.
        for (int step = 0; step < 4 && before != null; step++) {
            double[] after = unproject(mouseX, mouseY);
            if (after == null) break;
            centreLat = Mth.clamp(centreLat + before[0] - after[0], -85, 85);
            double dl = before[1] - after[1];
            centreLon += dl - 360 * Math.floor((dl + 180) / 360);
            centreLon = centreLon - 360 * Math.floor((centreLon + 180) / 360);
        }
        changed();
    }

    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (flight != null) {
            // Escape comes straight back down; the trip itself carries on.
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) flight.skip();
            return true;
        }
        if (search != null && search.isFocused()) {
            // Typing: Enter takes the best match, and the globe's own keys stay letters and arrows in the box.
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                if (!results.isEmpty()) choose(results.get(0));
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (getFocused() == satelliteControl && (keyCode == GLFW.GLFW_KEY_ENTER
                || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_SPACE))
            return super.keyPressed(keyCode,scanCode,modifiers);
        double step = Math.toDegrees(40 / radius());
        switch (keyCode) {
            case GLFW.GLFW_KEY_LEFT -> centreLon -= step / Math.max(0.2, Math.cos(Math.toRadians(centreLat)));
            case GLFW.GLFW_KEY_RIGHT -> centreLon += step / Math.max(0.2, Math.cos(Math.toRadians(centreLat)));
            case GLFW.GLFW_KEY_UP -> centreLat = Math.min(85, centreLat + step);
            case GLFW.GLFW_KEY_DOWN -> centreLat = Math.max(-85, centreLat - step);
            case GLFW.GLFW_KEY_EQUAL, GLFW.GLFW_KEY_KP_ADD -> zoomBy(1, width / 2.0, centreY());
            case GLFW.GLFW_KEY_MINUS, GLFW.GLFW_KEY_KP_SUBTRACT -> zoomBy(-1, width / 2.0, centreY());
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> finish();
            default -> { return super.keyPressed(keyCode, scanCode, modifiers); }
        }
        centreLon = centreLon - 360 * Math.floor((centreLon + 180) / 360);
        changed();
        return true;
    }

    private void changed() {
        dirty = true;
        lastChange = Util.getMillis();
    }

    private void finish() {
        if (!pinned || look() && !compass()) return;
        if (pinnedPlayer != null && pickedPlayer != null) pickedPlayer.accept(pinnedPlayer);
        else picked.accept(pinLat, pinLon);
        // The travel map hands over to the trip's own screen.
        if (minecraft.screen == this) onClose();
    }

    @Override public void onClose() { minecraft.setScreen(parent); }

    @Override public void removed() {
        if (flight != null) flight.closed();
        if (orbit != null) orbit.close();
        orbit = null;
        if (texture != null) minecraft.getTextureManager().release(TEXTURE);
        texture = null;
        if (imagery != null) imagery.close();
        imagery = null;
        profile = null;
    }
}
