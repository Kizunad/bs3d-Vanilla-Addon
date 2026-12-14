package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.backpack3d.client.InteriorRenderer.Rect;

/**
 * GUI 逻辑像素布局；原版区域始终保留，空间不足时退回原版页面。
 *
 * @param player 左侧人物场景
 * @param interior 右侧三维内景
 * @param simple 简化视图里随身容器栏的起始位置和最小尺寸；内容多了栏在 interior 的范围里往下长。
 *     和 interior 是同一块地方的两种呈现，同一时刻只画其中一种
 */
public record StationLayout(Rect player, Rect interior, Rect simple, boolean visible) {
    public static final int MARGIN_PIXELS = 8;
    public static final int HEADER_PIXELS = 18;
    /** 随身容器栏和原版窗口同宽，窗口矮于这个高度时栏仍取这个高度。 */
    public static final int SIMPLE_WIDTH_PIXELS = 176;
    public static final int SIMPLE_HEIGHT_PIXELS = 166;
    /** 随身容器栏最少要这么大：一列内景加顶行和状态行。小于它就不出栏，右侧照旧是手动内景。 */
    public static final int SIMPLE_MIN_WIDTH_PIXELS = 96;
    public static final int SIMPLE_MIN_HEIGHT_PIXELS = 96;
    /** 「脱掉」列表从这里起算，加上它自己的边距，正好在屏幕左下的界面切换按钮右边。 */
    private static final int MENU_LEFT_PIXELS = 20;
    /** 「脱掉」列表连同左边距最宽占这么多；这个范围里有图标列就得让开。 */
    private static final int MENU_REACH_PIXELS = 218;
    /** 图标列的底板比格子每边宽出这么多，再留一点空。 */
    private static final int RAIL_CLEARANCE_PIXELS = 4;
    /** 原版物品格外框比格子里的物品图标往上多出这么多（7 像素边框加 1 像素格线）。 */
    private static final int SLOT_FRAME_PIXELS = 8;
    /** 往上让过原版格子以后，列表至少要剩这么高（边距、标题、一行、底行）；再矮就不让，免得列表没法用。 */
    private static final int MIN_MENU_HEIGHT_PIXELS = 76;
    private static final int MIN_SCENE_WIDTH_PIXELS = 96;
    private static final int MIN_SCENE_HEIGHT_PIXELS = 160;

    /** 页面没有单独给随身容器栏划地方时，栏贴着内景区域的左上角。 */
    public StationLayout(Rect player, Rect interior, boolean visible) {
        this(player, interior, simpleInside(interior, interior.y(), SIMPLE_HEIGHT_PIXELS), visible);
    }

    public static StationLayout beside(int width, int height, int menuLeft, int menuWidth) {
        // 不知道原版窗口的上沿和高度时，按原版 E 页的高度居中摆。
        return beside(width, height, new Rect(menuLeft, (height - SIMPLE_HEIGHT_PIXELS) / 2, menuWidth, SIMPLE_HEIGHT_PIXELS));
    }

    public static StationLayout beside(int width, int height, Rect menu) {
        // 不移动原版槽位和配方书按钮；两个附属场景只使用两侧剩余空间。
        int sceneHeight = Math.max(0, height - MARGIN_PIXELS * 2 - HEADER_PIXELS);
        int leftWidth = Math.max(0, menu.x() - MARGIN_PIXELS * 2);
        int right = menu.right() + MARGIN_PIXELS;
        int rightWidth = Math.max(0, width - right - MARGIN_PIXELS);
        boolean visible =
                leftWidth >= MIN_SCENE_WIDTH_PIXELS
                        && rightWidth >= MIN_SCENE_WIDTH_PIXELS
                        && sceneHeight >= MIN_SCENE_HEIGHT_PIXELS;
        var interior = new Rect(right, HEADER_PIXELS, rightWidth, sceneHeight);
        // 随身容器栏贴着原版窗口右边、上沿对齐，起始和窗口一样高（至少原版 E 页那么高）。
        var simple = simpleInside(interior, menu.y(), Math.max(SIMPLE_HEIGHT_PIXELS, menu.height()));
        return new StationLayout(new Rect(MARGIN_PIXELS, HEADER_PIXELS, leftWidth, sceneHeight), interior, simple, visible);
    }

    /** 在给定区域里摆随身容器栏：贴左边，上沿尽量取 top，宽高不超过区域也不超过栏的标准宽度。 */
    public static Rect simpleInside(Rect area, int top, int height) {
        int width = Math.min(SIMPLE_WIDTH_PIXELS, area.width());
        int fitted = Math.min(height, area.height());
        int y = Math.max(area.y(), Math.min(top, area.bottom() - fitted));
        return new Rect(area.x(), y, Math.max(0, width), Math.max(0, fitted));
    }

    /**
     * 「脱掉」列表可以用的区域。图标列画在列表上面，玩家还能把它拖到别处：和列表的横向范围重叠时，列表从它右边开始。
     *
     * @param railLeft 图标列格子的左边，没有图标列时和 railRight 都传 0
     */
    public static Rect equipmentMenuArea(int width, int height, int railLeft, int railRight) {
        int left = MENU_LEFT_PIXELS;
        boolean covered = railRight > left && railLeft - RAIL_CLEARANCE_PIXELS < left + MENU_REACH_PIXELS;
        if (covered) {
            // 列表自己还有一道边距，所以从图标列右边往回让出这一段。
            left = Math.max(left, railRight + RAIL_CLEARANCE_PIXELS - MARGIN_PIXELS);
        }
        return new Rect(left, 0, Math.max(1, width - left), height);
    }

    /** 这一页放得下随身容器栏。 */
    public boolean simpleAvailable() {
        return visible && simple.width() >= SIMPLE_MIN_WIDTH_PIXELS && simple.height() >= SIMPLE_MIN_HEIGHT_PIXELS;
    }

    /**
     * 「脱掉」列表不压原版物品格：横向和列表重叠、又在列表下面的格子，从它外框上沿往下不给列表用。
     *
     * @param area {@link #equipmentMenuArea} 给出的区域
     * @param slots 页面上看得见的格子，屏幕坐标、物品图标那 16×16
     */
    public static Rect equipmentMenuAbove(Rect area, java.util.List<Rect> slots) {
        int reach = area.x() + MENU_REACH_PIXELS;
        int bottom = area.bottom();
        for (Rect slot : slots) {
            int top = slot.y() - SLOT_FRAME_PIXELS;
            boolean beside = slot.right() + SLOT_FRAME_PIXELS <= area.x() || slot.x() - SLOT_FRAME_PIXELS >= reach;
            if (beside || top - area.y() < MIN_MENU_HEIGHT_PIXELS) {
                continue;
            }
            bottom = Math.min(bottom, top);
        }
        return new Rect(area.x(), area.y(), area.width(), bottom - area.y());
    }
}
