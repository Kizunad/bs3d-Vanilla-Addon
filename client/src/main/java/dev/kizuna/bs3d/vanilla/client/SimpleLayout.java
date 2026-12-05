package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.backpack3d.client.InteriorRenderer.Rect;
import dev.kizuna.backpack3d.protocol.CarriedOrder;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;

import java.util.ArrayList;
import java.util.List;

/**
 * 随身容器栏的排版，纯计算：每件容器一块（标题加一小块固定镜头的内景），按顺序从左到右、从上到下流式排开。
 * 坐标都是 GUI 逻辑像素，相对栏内容区的左上角（横向从栏的内边起，纵向从滚动内容的顶起）。
 */
public final class SimpleLayout {
    /** 内景里每格画多大。所有容器同一个比例，大小能互相比。 */
    public static final int CELL_PIXELS = 16;
    /** 内景四周的留白，线框和物品不贴着块的边。 */
    public static final int PAD_PIXELS = 6;
    public static final int TITLE_PIXELS = 12;
    /** 块和块之间的空，横竖一样。 */
    public static final int GAP_PIXELS = 4;
    /** 排两列时每列至少这么宽：放得下四格宽的容器和一个带重量的短标题。 */
    public static final int COLUMN_PIXELS = 79;
    /** 滚轮一格走多少像素。 */
    public static final int SCROLL_STEP_PIXELS = 24;

    private SimpleLayout() {}

    /**
     * 一件要排的容器。
     *
     * @param depth 嵌套层数，身上和地面的容器是 0
     * @param widthCells 固定镜头下外框投影的宽，单位是格
     * @param heightCells 固定镜头下外框投影的高，单位是格
     */
    public record Entry(String container, int depth, float widthCells, float heightCells) {}

    /**
     * 排好的一块：最上面一条标题，下面整块是内景的视口。
     *
     * @param cellPixels 这一块内景每格实际画多大；容器比整栏还宽时小于 {@link #CELL_PIXELS}
     */
    public record Tile(String container, int depth, int left, int top, int width, int height, float cellPixels) {
        public int right() {
            return left + width;
        }

        public int bottom() {
            return top + height;
        }

        public int viewTop() {
            return top + TITLE_PIXELS;
        }

        public int viewHeight() {
            return height - TITLE_PIXELS;
        }

        public boolean contains(int x, int y) {
            return x >= left && x < right() && y >= top && y < bottom();
        }

        public boolean titleContains(int x, int y) {
            return contains(x, y) && y < viewTop();
        }
    }

    /** 内容区这么宽时排几列。 */
    public static int columns(int innerWidth) {
        return innerWidth >= COLUMN_PIXELS * 2 + GAP_PIXELS ? 2 : 1;
    }

    /**
     * 按给定顺序排块。投影放得进一列的占一列；放不进的独占一行；比整栏还宽的按栏宽缩小比例。
     * 一行的高度取这一行里最高的那块。顺序不变：读的顺序（先左后右、先上后下）就是传进来的顺序。
     */
    public static List<Tile> arrange(int innerWidth, List<Entry> entries) {
        int columns = columns(innerWidth);
        int columnWidth = columns == 1 ? innerWidth : (innerWidth - GAP_PIXELS * (columns - 1)) / columns;
        var tiles = new ArrayList<Tile>();
        int rowTop = 0;
        int rowHeight = 0;
        int column = 0;
        for (Entry entry : entries) {
            int natural = pixels(entry.widthCells(), CELL_PIXELS) + PAD_PIXELS * 2;
            boolean wide = natural > columnWidth;
            if (wide && column > 0) {
                // 前面那一行没排满也收掉：宽的这块要从行首起独占一行。
                rowTop += rowHeight + GAP_PIXELS;
                rowHeight = 0;
                column = 0;
            }
            int width = wide ? innerWidth : columnWidth;
            float cell = CELL_PIXELS;
            if (natural > width) {
                cell = Math.max(1, (width - PAD_PIXELS * 2) / entry.widthCells());
            }
            int height = TITLE_PIXELS + pixels(entry.heightCells(), cell) + PAD_PIXELS * 2;
            int left = wide ? 0 : column * (columnWidth + GAP_PIXELS);
            tiles.add(new Tile(entry.container(), entry.depth(), left, rowTop, width, height, cell));
            rowHeight = Math.max(rowHeight, height);
            column = wide ? columns : column + 1;
            if (column >= columns) {
                rowTop += rowHeight + GAP_PIXELS;
                rowHeight = 0;
                column = 0;
            }
        }
        return List.copyOf(tiles);
    }

    private static int pixels(float cells, float cellPixels) {
        return (int) Math.ceil(cells * cellPixels);
    }

    /** 所有块排完的总高，不含最后一行下面的空。 */
    public static int height(List<Tile> tiles) {
        int bottom = 0;
        for (Tile tile : tiles) {
            bottom = Math.max(bottom, tile.bottom());
        }
        return bottom;
    }

    public static int clampScroll(int scroll, int contentHeight, int viewportHeight) {
        int max = Math.max(0, contentHeight - viewportHeight);
        return Math.max(0, Math.min(max, scroll));
    }

    /**
     * 栏的外框。上沿尽量取 base 的上沿、至少和 base 一样高；内容多了往下长，长到 bounds 的下沿为止，
     * 还不够就整体往上挪，最多占满 bounds 的高。
     *
     * @param base 页面给栏定的位置和最小尺寸（贴着原版窗口、和窗口一样高）
     * @param bounds 栏能占的最大范围
     * @param wantedHeight 把内容全画出来要多高（含顶行和状态行）
     */
    public static Rect frame(Rect base, Rect bounds, int wantedHeight) {
        int height = Math.min(Math.max(base.height(), wantedHeight), Math.max(base.height(), bounds.height()));
        int y = Math.max(Math.min(bounds.y(), base.y()), Math.min(base.y(), bounds.bottom() - height));
        return new Rect(base.x(), y, base.width(), height);
    }

    /**
     * 栏里从上到下排哪些根容器：身上的按自动寻位的顺序（腰挂从正前起按腰角，再胸前，再背后），然后是附近地面上的。
     * 同一件容器的位置只跟它挂在哪有关，别的容器进出不会让它跳动。
     */
    public static List<Container> roots(List<Container> containers) {
        var worn = new ArrayList<Container>();
        var ground = new ArrayList<Container>();
        for (Container container : containers) {
            if (container.getWorn()) {
                worn.add(container);
            } else if (container.getGrounded()) {
                ground.add(container);
            }
        }
        worn.sort(CarriedOrder.comparing(Container::getMount, Container::getWaistAngleDegrees));
        worn.addAll(ground);
        return worn;
    }
}
