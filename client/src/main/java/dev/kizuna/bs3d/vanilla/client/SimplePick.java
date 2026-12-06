package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;

import java.util.Comparator;
import java.util.List;

/**
 * 简化视图里滚轮在一件容器的物品之间切换高亮：物品排成一个稳定的顺序，滚一下换到下一件，到头绕回去。
 * 只做排序和取下一件，不碰界面和库存。
 */
final class SimplePick {
    /** 层（从下往上）、深、宽，最后按实例号：别的物品进出不会让剩下的换位。 */
    private static final Comparator<Item> ORDER = Comparator.<Item>comparingInt(item -> item.getCell().getY())
            .thenComparingInt(item -> item.getCell().getZ())
            .thenComparingInt(item -> item.getCell().getX())
            .thenComparing(Item::getId);

    private SimplePick() {}

    /** 这件容器里直接装着的物品，按稳定顺序。 */
    static List<Item> ordered(List<Item> items, String container) {
        return items.stream().filter(item -> item.getContainer().equals(container)).sorted(ORDER).toList();
    }

    /**
     * 滚一下之后高亮哪一件。
     *
     * @param ids 这件容器里物品的实例号，已按稳定顺序排好
     * @param current 现在高亮的那一件；空串或已经不在这件容器里表示还没有高亮
     * @param forward true 往后一件，false 往前一件
     * @return 新高亮的实例号；容器是空的返回空串
     */
    static String step(List<String> ids, String current, boolean forward) {
        if (ids.isEmpty()) {
            return "";
        }
        int index = ids.indexOf(current);
        if (index < 0) {
            // 还没有高亮：往后滚从第一件起，往前滚从最后一件起。
            return forward ? ids.getFirst() : ids.getLast();
        }
        int next = Math.floorMod(index + (forward ? 1 : -1), ids.size());
        return ids.get(next);
    }
}
