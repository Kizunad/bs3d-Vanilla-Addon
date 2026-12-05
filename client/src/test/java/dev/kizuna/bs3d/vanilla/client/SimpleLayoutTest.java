package dev.kizuna.bs3d.vanilla.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kizuna.backpack3d.client.InteriorRenderer.Rect;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SimpleLayoutTest {
    /** 标准宽度的栏（176）去掉两边各 7 的内边。 */
    private static final int WIDE_INNER = 162;
    /** 界面缩放 3 时右侧只剩 109，去掉内边。 */
    private static final int NARROW_INNER = 95;
    // 固定镜头下几件容器外框的投影，单位是格：灵草囊 1×2×2、皮囊胸挂 4×2×1、骨架背篓 3×4×3。
    private static final SimpleLayout.Entry POUCH = new SimpleLayout.Entry("pouch", 0, 1.91f, 2.78f);
    private static final SimpleLayout.Entry CHEST = new SimpleLayout.Entry("chest", 0, 3.92f, 3.10f);
    private static final SimpleLayout.Entry BASKET = new SimpleLayout.Entry("basket", 0, 4.13f, 5.41f);
    private static final SimpleLayout.Entry CHILD = new SimpleLayout.Entry("child", 1, 1.91f, 2.78f);

    @Test
    void twoColumnsOnlyWhenBothFit() {
        assertEquals(2, SimpleLayout.columns(WIDE_INNER));
        assertEquals(2, SimpleLayout.columns(400));
        assertEquals(1, SimpleLayout.columns(WIDE_INNER - 1));
        assertEquals(1, SimpleLayout.columns(NARROW_INNER));
    }

    @Test
    void blocksFlowLeftToRightAndRowsTakeTheTallestBlock() {
        var tiles = SimpleLayout.arrange(WIDE_INNER, List.of(POUCH, CHEST, BASKET, CHILD));
        // 第一行：灵草囊高 12+45+12，胸挂高 12+50+12；行高取胸挂的 74。
        assertEquals(new SimpleLayout.Tile("pouch", 0, 0, 0, 79, 69, 16), tiles.get(0));
        assertEquals(new SimpleLayout.Tile("chest", 0, 83, 0, 79, 74, 16), tiles.get(1));
        // 第二行从 74+4 起；展开的内层容器紧跟在背篓后面。
        assertEquals(new SimpleLayout.Tile("basket", 0, 0, 78, 79, 111, 16), tiles.get(2));
        assertEquals(new SimpleLayout.Tile("child", 1, 83, 78, 79, 69, 16), tiles.get(3));
        assertEquals(189, SimpleLayout.height(tiles));
    }

    @Test
    void narrowPanelStacksBlocksInOneColumn() {
        var tiles = SimpleLayout.arrange(NARROW_INNER, List.of(POUCH, CHEST, BASKET));
        assertEquals(new SimpleLayout.Tile("pouch", 0, 0, 0, 95, 69, 16), tiles.get(0));
        assertEquals(new SimpleLayout.Tile("chest", 0, 0, 73, 95, 74, 16), tiles.get(1));
        assertEquals(new SimpleLayout.Tile("basket", 0, 0, 151, 95, 111, 16), tiles.get(2));
    }

    @Test
    void blockWiderThanAColumnTakesAWholeRow() {
        // 六格宽的投影 96+12 放不进 79 的一列：前一行没排满也收掉，它从行首起独占一行，比例不变。
        var wide = new SimpleLayout.Entry("wide", 0, 6.0f, 4.0f);
        var tiles = SimpleLayout.arrange(WIDE_INNER, List.of(POUCH, wide, CHEST));
        assertEquals(new SimpleLayout.Tile("pouch", 0, 0, 0, 79, 69, 16), tiles.get(0));
        assertEquals(new SimpleLayout.Tile("wide", 0, 0, 73, 162, 88, 16), tiles.get(1));
        assertEquals(new SimpleLayout.Tile("chest", 0, 0, 165, 79, 74, 16), tiles.get(2));
    }

    @Test
    void blockWiderThanThePanelShrinksItsCells() {
        // 八格宽在 95 的栏里放不下：每格缩到 (95-12)/8，高度按缩小后的比例算。
        var huge = new SimpleLayout.Entry("huge", 0, 8.0f, 5.0f);
        var tile = SimpleLayout.arrange(NARROW_INNER, List.of(huge)).getFirst();
        assertEquals(95, tile.width());
        assertEquals(10.375f, tile.cellPixels());
        assertEquals(12 + 52 + 12, tile.height());
    }

    @Test
    void readingOrderIsTheGivenOrderAndRemovingOneKeepsTheRest() {
        var all = List.of(POUCH, CHEST, BASKET, CHILD);
        assertEquals(List.of("pouch", "chest", "basket", "child"),
                SimpleLayout.arrange(WIDE_INNER, all).stream().map(SimpleLayout.Tile::container).toList());
        assertEquals(List.of("pouch", "basket", "child"),
                SimpleLayout.arrange(WIDE_INNER, List.of(POUCH, BASKET, CHILD)).stream()
                        .map(SimpleLayout.Tile::container).toList());
    }

    @Test
    void titleIsTheTopStripOfATile() {
        var tile = new SimpleLayout.Tile("pouch", 0, 83, 78, 79, 69, 16);
        assertTrue(tile.titleContains(83, 78));
        assertTrue(tile.titleContains(161, 89));
        assertFalse(tile.titleContains(83, 90));
        assertTrue(tile.contains(83, 90));
        assertFalse(tile.contains(162, 90));
        assertFalse(tile.contains(83, 147));
        assertEquals(90, tile.viewTop());
        assertEquals(57, tile.viewHeight());
    }

    @Test
    void rootsFollowAutoPlaceOrderHoweverTheSnapshotListsThem() {
        var back = worn("back", Mount.TORSO_BACK, 0);
        var front = worn("front", Mount.TORSO_FRONT, 0);
        var waistLate = worn("waist-225", Mount.WAIST_RIGHT_BACK, 225);
        var waistEarly = worn("waist-45", Mount.WAIST_LEFT_FRONT, 45);
        var ground = Container.newBuilder().setId("ground").setGrounded(true).build();
        var inSlot = Container.newBuilder().setId("slot").setPlayerSlot(3).build();
        var nested = Container.newBuilder().setId("nested").setParent("back").build();
        var listed = new ArrayList<>(List.of(ground, back, nested, waistLate, inSlot, front, waistEarly));
        var random = new Random(20261204);
        for (int round = 0; round < 20; round++) {
            Collections.shuffle(listed, random);
            assertEquals(List.of("waist-45", "waist-225", "front", "back", "ground"),
                    SimpleLayout.roots(listed).stream().map(Container::getId).toList());
        }
    }

    @Test
    void scrollStaysInsideContent() {
        assertEquals(0, SimpleLayout.clampScroll(-5, 189, 120));
        assertEquals(40, SimpleLayout.clampScroll(40, 189, 120));
        assertEquals(69, SimpleLayout.clampScroll(500, 189, 120));
        assertEquals(0, SimpleLayout.clampScroll(30, 100, 120));
    }

    @Test
    void panelGrowsDownThenUpThenFillsItsBounds() {
        var base = new Rect(416, 97, 176, 166);
        var bounds = new Rect(416, 18, 216, 326);
        // 内容少：就是页面给的起始尺寸，和原版窗口一样高。
        assertEquals(base, SimpleLayout.frame(base, bounds, 100));
        // 内容多：上沿不动往下长。
        assertEquals(new Rect(416, 97, 176, 220), SimpleLayout.frame(base, bounds, 220));
        // 长到下沿还不够：整体往上挪。
        assertEquals(new Rect(416, 64, 176, 280), SimpleLayout.frame(base, bounds, 280));
        // 再多也只占满能用的高，剩下的靠滚动。
        assertEquals(new Rect(416, 18, 176, 326), SimpleLayout.frame(base, bounds, 400));
    }

    @Test
    void panelStartsBesideVanillaWindowAtSameTopAndHeight() {
        var layout = StationLayout.beside(640, 360, new Rect(232, 97, 176, 166));
        assertTrue(layout.simpleAvailable());
        assertEquals(new Rect(416, 97, 176, 166), layout.simple());
        var chest = StationLayout.beside(640, 360, new Rect(232, 69, 176, 222));
        assertEquals(new Rect(416, 69, 176, 222), chest.simple());
    }

    @Test
    void narrowRightSideGivesOneColumnAndTooNarrowHidesPanel() {
        // 右侧只剩 104：栏 104 宽，一列。
        var narrow = StationLayout.beside(568, 360, new Rect(272, 97, 176, 166));
        assertTrue(narrow.simpleAvailable());
        assertEquals(104, narrow.simple().width());
        assertEquals(1, SimpleLayout.columns(narrow.simple().width() - 14));
        // 场景本身就放不下时整页退回原版，栏也不显示。
        assertFalse(StationLayout.beside(320, 240, new Rect(72, 37, 176, 166)).simpleAvailable());
        // 旧的三参数构造：栏贴着内景区域左上角，矮的区域里按区域高度收。
        var legacy = new StationLayout(new Rect(8, 18, 200, 150), new Rect(220, 18, 200, 150), true);
        assertEquals(new Rect(220, 18, 176, 150), legacy.simple());
    }

    private static Container worn(String id, Mount mount, int angle) {
        return Container.newBuilder().setId(id).setWorn(true).setMount(mount).setWaistAngleDegrees(angle).build();
    }
}
