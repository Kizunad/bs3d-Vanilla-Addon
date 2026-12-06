package dev.kizuna.bs3d.vanilla.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Cell;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;

import java.util.List;
import org.junit.jupiter.api.Test;

class SimplePickTest {
    private static Item item(String id, String container, int x, int y, int z) {
        return Item.newBuilder().setId(id).setContainer(container)
                .setCell(Cell.newBuilder().setX(x).setY(y).setZ(z)).build();
    }

    private static List<String> ids(List<Item> items) {
        return items.stream().map(Item::getId).toList();
    }

    @Test
    void ordersByLayerThenDepthThenWidthThenId() {
        // 层最优先，其次深，再次宽；同一格（不该出现，但顺序仍要确定）按实例号。别的容器里的物品不算。
        var items = List.of(
                item("upper", "bag", 0, 1, 0),
                item("right", "bag", 1, 0, 0),
                item("back", "bag", 0, 0, 1),
                item("b-same", "bag", 0, 0, 0),
                item("a-same", "bag", 0, 0, 0),
                item("elsewhere", "other", 0, 0, 0));
        assertEquals(List.of("a-same", "b-same", "right", "back", "upper"), ids(SimplePick.ordered(items, "bag")));
    }

    @Test
    void orderDoesNotDependOnSnapshotOrder() {
        var one = List.of(item("a", "bag", 1, 0, 0), item("b", "bag", 0, 0, 0), item("c", "bag", 0, 2, 0));
        var other = List.of(one.get(2), one.get(0), one.get(1));
        assertEquals(ids(SimplePick.ordered(one, "bag")), ids(SimplePick.ordered(other, "bag")));
    }

    @Test
    void stepsForwardAndBackwardAndWrapsAround() {
        var ids = List.of("a", "b", "c");
        assertEquals("b", SimplePick.step(ids, "a", true));
        assertEquals("a", SimplePick.step(ids, "c", true), "到头往后绕回第一件");
        assertEquals("c", SimplePick.step(ids, "a", false), "到头往前绕到最后一件");
        assertEquals("a", SimplePick.step(ids, "b", false));
    }

    @Test
    void firstStepStartsFromTheNearEnd() {
        var ids = List.of("a", "b", "c");
        assertEquals("a", SimplePick.step(ids, "", true), "还没有高亮时往后滚从第一件起");
        assertEquals("c", SimplePick.step(ids, "", false), "还没有高亮时往前滚从最后一件起");
        assertEquals("a", SimplePick.step(ids, "gone", true), "高亮的那件已经不在了，当成还没有高亮");
    }

    @Test
    void emptyContainerHasNothingToPickAndSingleItemStaysPicked() {
        assertEquals("", SimplePick.step(List.of(), "", true));
        assertEquals("only", SimplePick.step(List.of("only"), "only", true));
    }
}
