package io.earthplatform.minecraft.cubic.earth.rooms;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToDoubleFunction;
import javax.imageio.ImageIO;

/** Draws floor plans, so a person can judge whether they look like homes. */
final class HomePlanPictures {
    private static final int CELL = 13, PAD = 14, HEAD = 34;
    private static final Color OUTER = new Color(0x3a3a3f), INNER = new Color(0x6d6a66), GLASS = new Color(0x7fc4ea);

    private HomePlanPictures() {}

    private static Color floor(Room room) {
        if (room == null) return new Color(0xe9e2d2);
        return switch (room) {
            case HALL, LANDING -> new Color(0xece6d8);
            case LIVING, GREAT_ROOM, STUDIO -> new Color(0xf6dfb4);
            case KITCHEN -> new Color(0xf7cfc0);
            case DINING -> new Color(0xf3e59a);
            case BATHROOM, TOILET -> new Color(0xbfe3ee);
            case BEDROOM -> new Color(0xcfe0bb);
            case STUDY -> new Color(0xdccdea);
            case STORE -> new Color(0xd5d1cb);
        };
    }

    private static Color colour(Furniture kind) {
        return switch (kind) {
            case BED -> new Color(0xb5484a);
            case RUG, BIG_RUG -> new Color(0xc98fa5);
            case SOFA, WIDE_SOFA, ARMCHAIR -> new Color(0x4d7a9c);
            case BATH, TOILET, BASIN -> new Color(0xffffff);
            case SINK -> new Color(0x8fb7c9);
            case STOVE -> new Color(0x444444);
            case FRIDGE -> new Color(0xe4e8ea);
            case COUNTER -> new Color(0xb8b2a6);
            case PLANT -> new Color(0x4b9a4b);
            case FLOOR_LAMP -> new Color(0xf2b705);
            case RAILING -> new Color(0x5a3a1c);
            default -> new Color(0x9a6b3f);
        };
    }

    static void draw(List<HomeFixture> homes, int columns, Path file) throws IOException {
        int rows = (homes.size() + columns - 1) / columns;
        int[] widths = new int[columns], heights = new int[rows];
        for (int i = 0; i < homes.size(); i++) {
            HomeShape s = homes.get(i).shape();
            widths[i % columns] = Math.max(widths[i % columns], s.floors() * (s.width * CELL + PAD) + PAD);
            heights[i / columns] = Math.max(heights[i / columns], s.depth * CELL + HEAD + PAD);
        }
        BufferedImage image = new BufferedImage(java.util.Arrays.stream(widths).sum(), java.util.Arrays.stream(heights).sum() + 22, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        for (int i = 0, x = 0, y = 0; i < homes.size(); i++) {
            home(g, homes.get(i), x + PAD, y + PAD);
            x += widths[i % columns];
            if (i % columns == columns - 1) {
                x = 0;
                y += heights[i / columns];
            }
        }
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        int x = PAD, y = image.getHeight() - 8;
        for (Room room : new Room[]{Room.HALL, Room.LIVING, Room.KITCHEN, Room.DINING, Room.BATHROOM, Room.BEDROOM, Room.STUDY, Room.STORE}) {
            g.setColor(floor(room));
            g.fillRect(x, y - 10, 12, 12);
            g.setColor(Color.DARK_GRAY);
            String text = room == Room.HALL ? "hall" : room.name().toLowerCase(java.util.Locale.ROOT);
            g.drawString(text, x + 16, y);
            x += 26 + g.getFontMetrics().stringWidth(text);
        }
        g.drawString("blue: window   arrow: stairs up   black: floor opening   yellow dot: light   thin bar: railing", x + 6, y);
        g.dispose();
        Files.createDirectories(file.toAbsolutePath().getParent());
        ImageIO.write(image, "png", file.toFile());
    }

    private static void home(Graphics2D g, HomeFixture home, int left, int top) {
        HomeShape s = home.shape();
        HomePlan plan = HomePlanner.plan(s);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
        g.drawString(home.name() + (plan.furnished() ? "" : " open-plan: " + plan.reason()), left, top + 8);
        for (int f = 0; f < s.floors(); f++) {
            int ox = left + f * (s.width * CELL + PAD), oy = top + 14;
            for (int z = 0; z < s.depth; z++) for (int x = 0; x < s.width; x++)
                block(g, s, plan, s.minX + x, f, s.minZ + z, ox + x * CELL, oy + z * CELL);
        }
    }

    private static void block(Graphics2D g, HomeShape s, HomePlan plan, int x, int f, int z, int px, int py) {
        int low = plan.at(x, f, 1, z), high = plan.at(x, f, 2, z), slab = plan.at(x, f, 0, z);
        boolean inside = s.inside(x, z);
        if (!inside && !s.outerWall(x, z)) return;
        g.setColor(inside ? floor(plan.room(x, f, z)) : s.window(x, f, z) ? GLASS : OUTER);
        g.fillRect(px, py, CELL, CELL);
        Element e = HomeCell.element(low);
        if (HomeCell.element(slab) == Element.OPENING) {
            g.setColor(new Color(0x24211e));
            g.fillRect(px, py, CELL, CELL);
        }
        int stair = 0;
        for (int h = 0; h < plan.floorHeight(f); h++) if (HomeCell.element(plan.at(x, f, h, z)) == Element.STAIR) stair = plan.at(x, f, h, z);
        if (stair != 0) {
            g.setColor(new Color(0xa9845a));
            g.fillRect(px, py, CELL, CELL);
            g.setColor(new Color(0x4a3520));
            arrow(g, px, py, HomeCell.facing(stair));
        } else if (e == Element.GLASS) {
            g.setColor(GLASS);
            g.fillRect(px, py, CELL, CELL);
        } else if (e == Element.WALL) {
            g.setColor(INNER);
            g.fillRect(px, py, CELL, CELL);
        } else if (e == Element.DOOR || e == Element.PASSAGE) {
            g.setColor(new Color(0xe9e2d2));
            g.fillRect(px, py, CELL, CELL);
            if (e == Element.DOOR) {
                g.setColor(HomeCell.frontDoor(low) ? new Color(0xc0261c) : new Color(0x8a5a2b));
                Side side = HomeCell.facing(low).opposite();
                // The game hangs a closed door on the edge it is entered from.
                g.fillRect(px + (side == Side.EAST ? CELL - 4 : 0), py + (side == Side.SOUTH ? CELL - 4 : 0),
                        side.dx != 0 ? 4 : CELL, side.dz != 0 ? 4 : CELL);
            }
        } else if (e == Element.FURNITURE) piece(g, low, px, py);
        for (int h = 1; h < plan.floorHeight(f); h++) if (HomeCell.element(plan.at(x, f, h, z)) == Element.LIGHT) {
            g.setColor(new Color(0xffc400));
            g.fillOval(px + CELL / 2 - 3, py + CELL / 2 - 3, 6, 6);
            g.setColor(new Color(0x8a6500));
            g.drawOval(px + CELL / 2 - 3, py + CELL / 2 - 3, 6, 6);
        }
    }

    private static void arrow(Graphics2D g, int px, int py, Side side) {
        int cx = px + CELL / 2, cy = py + CELL / 2;
        g.setStroke(new BasicStroke(1.5f));
        for (int turn = -1; turn <= 1; turn += 2)
            g.drawLine(cx + side.dx * 3, cy + side.dz * 3, cx - side.dx * 2 + side.dz * 4 * turn, cy - side.dz * 2 + side.dx * 4 * turn);
        g.setStroke(new BasicStroke(1));
    }

    private static void piece(Graphics2D g, int cell, int px, int py) {
        Furniture kind = HomeCell.furniture(cell);
        Side side = HomeCell.facing(cell);
        int part = HomeCell.part(cell), x = kind.partX(side, part), z = kind.partZ(side, part);
        // Leave a gap only at the piece's own edge, so its blocks read as one thing.
        boolean[] joined = new boolean[4];
        for (int other = 0; other < kind.width * kind.depth; other++) for (Side s : Side.values())
            if (kind.partX(side, other) == x + s.dx && kind.partZ(side, other) == z + s.dz) joined[s.ordinal()] = true;
        int gap = kind.walkable() ? 0 : kind == Furniture.CHAIR || kind == Furniture.COFFEE_TABLE || kind == Furniture.PLANT || kind == Furniture.TOILET ? 3 : 1;
        int l = joined[3] ? 0 : gap, r = joined[1] ? 0 : gap, t = joined[0] ? 0 : gap, b = joined[2] ? 0 : gap;
        g.setColor(colour(kind));
        if (kind == Furniture.RAILING) {
            g.fillRect(px + (side == Side.EAST ? CELL - 4 : 0), py + (side == Side.SOUTH ? CELL - 4 : 0), side.dx != 0 ? 4 : CELL, side.dz != 0 ? 4 : CELL);
            return;
        }
        if (kind == Furniture.PLANT || kind == Furniture.TOILET || kind == Furniture.FLOOR_LAMP) g.fillOval(px + l, py + t, CELL - l - r, CELL - t - b);
        else g.fillRect(px + l, py + t, CELL - l - r, CELL - t - b);
        Side back = side.opposite();
        boolean seat = kind == Furniture.SOFA || kind == Furniture.WIDE_SOFA || kind == Furniture.ARMCHAIR || kind == Furniture.CHAIR;
        if (seat || kind == Furniture.BED && part == 0) {
            g.setColor(seat ? colour(kind).darker() : Color.WHITE);
            int thick = seat ? 3 : 5;
            g.fillRect(px + (back == Side.EAST ? CELL - gap - thick : gap), py + (back == Side.SOUTH ? CELL - gap - thick : gap),
                    back.dx != 0 ? thick : CELL - 2 * gap, back.dz != 0 ? thick : CELL - 2 * gap);
        }
        if (kind == Furniture.BATH || kind == Furniture.BASIN || kind == Furniture.SINK || kind == Furniture.TOILET) {
            g.setColor(new Color(0x4f93b8));
            g.fillOval(px + 4, py + 4, CELL - 8, CELL - 8);
        }
        if (kind == Furniture.STOVE) {
            g.setColor(new Color(0xe0662a));
            g.drawOval(px + 3, py + 3, CELL - 7, CELL - 7);
        }
        if (kind == Furniture.BOOKSHELF) {
            g.setColor(new Color(0x7a2f2f));
            g.fillRect(px + 3, py + 3, 3, CELL - 6);
            g.setColor(new Color(0x2f5a7a));
            g.fillRect(px + 7, py + 3, 3, CELL - 6);
        }
        if (kind == Furniture.WARDROBE || kind == Furniture.WIDE_WARDROBE) {
            g.setColor(new Color(0x5b3c1f));
            g.drawLine(px + l, py + t, px + CELL - r - 1, py + CELL - b - 1);
        }
    }

    /** Twelve homes picked by kind before looking at them, not chosen for their looks. */
    static List<HomeFixture> samples() {
        return List.of(
                HomeFixture.of("detached 13x10", HomeFixture.rectangle(13, 10), 0, 1, false, 3, 11, 3, 3),
                HomeFixture.of("detached 11x9", HomeFixture.rectangle(11, 9), 0, 1, false, 4, 12, 3, 3),
                HomeFixture.of("bungalow 15x11", HomeFixture.rectangle(15, 11), 0, 1, false, 3, 13, 3),
                HomeFixture.of("L shape 16x13", HomeFixture.ell(16, 13, 7, 5), 0, 1, false, 3, 14, 4, 3),
                HomeFixture.of("terrace 7x12", HomeFixture.rectangle(7, 12), 0, 1, true, 3, 15, 3, 3),
                HomeFixture.of("terrace 7x12", HomeFixture.rectangle(7, 12), 0, 1, true, 3, 16, 3, 3),
                HomeFixture.of("terrace 8x13", HomeFixture.rectangle(8, 13), 0, 1, true, 4, 17, 3, 3, 3),
                HomeFixture.of("detached 14x11", HomeFixture.rectangle(14, 11), 20, 1, false, 3, 18, 3, 3),
                HomeFixture.of("detached 13x11", HomeFixture.rectangle(13, 11), 45, 1, false, 4, 19, 3, 3),
                HomeFixture.of("L shape 15x13", HomeFixture.ell(15, 13, 6, 5), 30, 1, false, 3, 20, 3, 3),
                HomeFixture.of("cottage 8x7", HomeFixture.rectangle(8, 7), 0, 1, false, 3, 21, 3),
                HomeFixture.of("town house 12x10", HomeFixture.rectangle(12, 10), 0, 1, false, 3, 22, 4, 3, 3, 3));
    }

    /** The five homes of the measured set that fare worst, found afresh each time. */
    static List<HomeFixture> worst(ToDoubleFunction<HomeSurvey> measure) {
        record Rated(HomeFixture home, double worst) {}
        List<Rated> all = new ArrayList<>();
        for (HomeFixture home : HomeFixture.homes(720)) {
            HomePlan plan = HomePlanner.plan(home.shape());
            if (!plan.furnished()) continue;
            double most = 0;
            for (int f = 0; f < plan.floors(); f++) most = Math.max(most, measure.applyAsDouble(new HomeSurvey(home.shape(), plan, f)));
            all.add(new Rated(home, most));
        }
        return all.stream().sorted(Comparator.comparingDouble(Rated::worst).reversed()).limit(5).map(Rated::home).toList();
    }

    public static void main(String[] args) throws IOException {
        Path folder = Path.of(args[0]);
        List<HomeFixture> all = samples();
        for (int i = 0; i < 3; i++) draw(all.subList(i * 4, i * 4 + 4), 2, folder.resolve("home-plans-" + (i + 1) + ".png"));
        // By floor filled in with wall, then by bedrooms and studies behind a private room, then by those with a bath or store there.
        List<HomeFixture> bad = new ArrayList<>(worst(s -> s.buried / (double) s.inside));
        bad.addAll(worst(s -> s.bedroomsBehindBedrooms() * 100 + s.misplaced() * 50 + s.behind(null).size()));
        // Homes that earlier versions got wrong stay in the picture.
        for (int index : new int[]{1417514, 3413102, 4458410, 1187863}) {
            HomeFixture home = HomeFixture.homes(720).get(index / 7919);
            if (bad.stream().noneMatch(b -> b.index() == home.index())) bad.add(home);
        }
        draw(bad, 2, folder.resolve("home-plans-4.png"));
    }
}
