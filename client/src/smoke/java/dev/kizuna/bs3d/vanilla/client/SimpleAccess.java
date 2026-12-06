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
}
