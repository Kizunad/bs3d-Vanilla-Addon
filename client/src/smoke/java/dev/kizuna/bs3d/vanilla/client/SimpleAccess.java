package dev.kizuna.bs3d.vanilla.client;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;

/**
 * 验收探针看随身容器栏用的窗口：和栏同包，读它排版的结果，不改任何状态。只在冒烟源集里，不进正式包。
 */
public final class SimpleAccess {
    private static final double SLOT_CENTRE_PIXELS = 8;

    private SimpleAccess() {}

    private static StationPanel panel(AbstractContainerScreen<?> screen) {
        return ((StationHost) screen).stationPanel();
    }

    /** 窗口下方那行「已从背包取用」；没在显示时为空串。 */
    public static String bagTakeNotice(AbstractContainerScreen<?> screen) {
        return panel(screen).bagTakeNotice();
    }

    /** 栏里列出的挂件实例号，从上到下。 */
    public static List<String> accessories(AbstractContainerScreen<?> screen) {
        var panel = panel(screen);
        return panel.simple().accessories(panel.place());
    }

    /** 把挂件那一行滚进视口（验收要点它的格子）。 */
    public static void revealAccessory(AbstractContainerScreen<?> screen, String accessory) {
        var panel = panel(screen);
        panel.simple().revealAccessory(panel.place(), accessory);
    }

    /** 挂件某一格的中心（GUI 坐标）；没画出来返回 null。 */
    public static double[] quickPoint(AbstractContainerScreen<?> screen, String accessory, int index) {
        var panel = panel(screen);
        return panel.simple().quickPoint(panel.place(), accessory, index);
    }

    /** 页面左侧画人物预览的那块（GUI 坐标）：x、y、宽、高。 */
    public static int[] playerArea(AbstractContainerScreen<?> screen) {
        var area = ((StationHost) screen).stationLayout().player();
        return new int[] {area.x(), area.y(), area.width(), area.height()};
    }

    /** 这一页的 BS3D 面板接上了（创造页没有简化视图，画的是完整面板）。 */
    public static boolean enabled(AbstractContainerScreen<?> screen) {
        return panel(screen).enabled();
    }

    /** 这一页右侧现在画的是不是随身容器栏。 */
    public static boolean shown(AbstractContainerScreen<?> screen) {
        var panel = panel(screen);
        return panel != null && panel.simpleShown();
    }

    /** 栏里各块的容器实例号，读的顺序（先左后右、先上后下）。 */
    public static List<String> blocks(AbstractContainerScreen<?> screen) {
        var panel = panel(screen);
        return panel.simple().tiles(panel.place()).stream().map(SimpleLayout.Tile::container).toList();
    }

    /** 栏现在排了几列：看有几种不同的左边。 */
    public static int columns(AbstractContainerScreen<?> screen) {
        var panel = panel(screen);
        return (int) panel.simple().tiles(panel.place()).stream().map(SimpleLayout.Tile::left).distinct().count();
    }

    /** 物品在内景里的投影中心（GUI 坐标）；没画出来或被挡住返回 null。 */
    public static double[] itemPoint(AbstractContainerScreen<?> screen, String item) {
        var panel = panel(screen);
        return panel.simple().itemPoint(panel.place(), item);
    }

    /** 某一块标题的中心；没排出来返回 null。 */
    public static double[] titlePoint(AbstractContainerScreen<?> screen, String container) {
        var panel = panel(screen);
        return panel.simple().titlePoint(panel.place(), container);
    }

    /** 物品在内景里露出来、点得到的一个点；一点都没露出来返回 null。 */
    public static double[] visiblePoint(AbstractContainerScreen<?> screen, String item) {
        var panel = panel(screen);
        return panel.simple().visiblePoint(panel.place(), item);
    }

    /** 某一块内景的中心；没排出来返回 null。 */
    public static double[] wellPoint(AbstractContainerScreen<?> screen, String container) {
        var panel = panel(screen);
        return panel.simple().wellPoint(panel.place(), container);
    }

    /** 某一块标题里展开三角的中心；这一块里没有内层容器返回 null。 */
    public static double[] expandPoint(AbstractContainerScreen<?> screen, String container) {
        var panel = panel(screen);
        return panel.simple().expandPoint(panel.place(), container);
    }

    /** 滚轮高亮的那件物品的实例号；没有高亮为空串。 */
    public static String picked(AbstractContainerScreen<?> screen) {
        return panel(screen).simple().picked();
    }

    /** 滚轮在这一块里换高亮时走的顺序。 */
    public static List<String> pickOrder(AbstractContainerScreen<?> screen, String container) {
        return panel(screen).simple().pickOrder(container);
    }

    /** 数量条开着没有。 */
    public static boolean takeOpen(AbstractContainerScreen<?> screen) {
        return panel(screen).simple().take() != null;
    }

    /** 数量条是对哪件物品开的；没开为空串。 */
    public static String takeItem(AbstractContainerScreen<?> screen) {
        var take = panel(screen).simple().take();
        return take == null ? "" : take.item();
    }

    /** 数量条上现在选的数量；数字框删空了是 0，没开是 -1。 */
    public static int takeValue(AbstractContainerScreen<?> screen) {
        var take = panel(screen).simple().take();
        return take == null ? -1 : take.quantity().value();
    }

    /** 数量条最多能选多少；没开是 -1。 */
    public static int takeMax(AbstractContainerScreen<?> screen) {
        var take = panel(screen).simple().take();
        return take == null ? -1 : take.quantity().max();
    }

    /** 数量条最上面写的物品名；数量条没开时是空串。 */
    public static String takeName(AbstractContainerScreen<?> screen) {
        return panel(screen).simple().takeName();
    }

    /** 悬停清单上一次画到的下沿（GUI 像素）。 */
    public static int listBottom(AbstractContainerScreen<?> screen) {
        return panel(screen).simple().listBottom();
    }

    /** 状态行的上沿（GUI 像素）。 */
    public static int statusTop(AbstractContainerScreen<?> screen) {
        return panel(screen).simple().statusTop();
    }

    /** 数量条是不是只能整组取（容器本身、地面背包里的物品）。 */
    public static boolean takeFixed(AbstractContainerScreen<?> screen) {
        var take = panel(screen).simple().take();
        return take != null && take.whole() && take.quantity().fixed();
    }

    /** 数量条滑槽上数量占 fraction（0 到 1）时滑块中心的位置。 */
    public static double[] takeSliderPoint(AbstractContainerScreen<?> screen, double fraction) {
        var panel = panel(screen);
        return panel.simple().takeSliderPoint(panel.place(), fraction);
    }

    /** 数量条上「取出」（confirm 为 true）或「取消」按钮的中心。 */
    public static double[] takeButtonPoint(AbstractContainerScreen<?> screen, boolean confirm) {
        var panel = panel(screen);
        return panel.simple().takeButtonPoint(panel.place(), confirm);
    }

    /** 栏上「改用完整视图」按钮的中心。 */
    public static double[] fullViewPoint(AbstractContainerScreen<?> screen) {
        var panel = panel(screen);
        return panel.simple().fullViewPoint(panel.place());
    }

    /** 栏现在占的地方（GUI 坐标）：左、上、宽、高。 */
    public static int[] frame(AbstractContainerScreen<?> screen) {
        var panel = panel(screen);
        var frame = panel.simple().frame(panel.place());
        return new int[] {frame.x(), frame.y(), frame.width(), frame.height()};
    }

    /** 状态行上现在写着的原因；没有为空串。 */
    public static String status(AbstractContainerScreen<?> screen) {
        return panel(screen).simple().status();
    }

    /** 玩家物品栏第 inventorySlot 格在这一页上的中心（GUI 坐标）；这一页上没有这一格返回 null。 */
    public static double[] slotPoint(AbstractContainerScreen<?> screen, int inventorySlot) {
        var host = (StationHost) screen;
        var inventory = Minecraft.getInstance().player.getInventory();
        for (Slot slot : screen.getMenu().slots) {
            if (slot.container == inventory && slot.getContainerSlot() == inventorySlot) {
                return new double[] {
                    host.stationLeft() + slot.x + SLOT_CENTRE_PIXELS, host.stationTop() + slot.y + SLOT_CENTRE_PIXELS
                };
            }
        }
        return null;
    }

    /** 语言验收用：开或收说明卡，和点右上角那个按钮一样。这是本类唯一改状态的入口。 */
    public static void toggleHelp(AbstractContainerScreen<?> screen) {
        panel(screen).simple().toggleHelp();
    }
}
