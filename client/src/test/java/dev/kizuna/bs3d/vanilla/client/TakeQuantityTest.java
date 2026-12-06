package dev.kizuna.bs3d.vanilla.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TakeQuantityTest {
    private static final int GROUP = 48;

    @Test
    void opensOnTheWholeGroup() {
        var quantity = new TakeQuantity(GROUP);
        assertEquals(GROUP, quantity.value());
        assertEquals("48", quantity.text());
        assertTrue(quantity.valid());
        assertEquals(1.0, quantity.fraction());
    }

    @Test
    void firstTypedDigitReplacesThenDigitsAppend() {
        var quantity = new TakeQuantity(GROUP);
        quantity.type(1);
        assertEquals(1, quantity.value(), "刚打开时打的第一个数字替换整组那个数");
        quantity.type(2);
        assertEquals(12, quantity.value());
    }

    @Test
    void typingPastTheGroupStopsAtTheGroup() {
        var quantity = new TakeQuantity(GROUP);
        quantity.type(9);
        quantity.type(9);
        assertEquals(GROUP, quantity.value(), "打出来的数超过这组的数量时停在这组的数量上");
    }

    @Test
    void leadingZeroAndEmptyBoxAreNotTakeable() {
        var quantity = new TakeQuantity(GROUP);
        quantity.type(0);
        assertEquals(0, quantity.value());
        assertFalse(quantity.valid(), "0 个不能取");
        assertEquals("", quantity.text());
        quantity.type(7);
        assertEquals(7, quantity.value());
        quantity.backspace();
        assertFalse(quantity.valid(), "删空了不能取");
        assertEquals("", quantity.text());
    }

    @Test
    void backspaceDropsTheLastDigit() {
        var quantity = new TakeQuantity(GROUP);
        quantity.backspace();
        assertEquals(4, quantity.value(), "48 删一位是 4");
        quantity.type(5);
        assertEquals(45, quantity.value(), "删过以后再打数字是接在后面");
    }

    @Test
    void sliderCoversOneToTheWholeGroup() {
        var quantity = new TakeQuantity(GROUP);
        quantity.slide(0);
        assertEquals(1, quantity.value());
        quantity.slide(1);
        assertEquals(GROUP, quantity.value());
        quantity.slide(0.5);
        assertEquals(25, quantity.value(), "正中是 1 + round(0.5 × 47)");
        quantity.slide(-3);
        assertEquals(1, quantity.value(), "拖出左端停在 1");
        quantity.slide(9);
        assertEquals(GROUP, quantity.value(), "拖出右端停在整组");
        quantity.slide(0.5);
        quantity.type(3);
        assertEquals(3, quantity.value(), "拖过滑块以后打数字是替换");
    }

    @Test
    void nudgeStaysInRangeAndStartsFromOneWhenEmpty() {
        var quantity = new TakeQuantity(GROUP);
        quantity.nudge(1);
        assertEquals(GROUP, quantity.value());
        quantity.nudge(-1);
        assertEquals(GROUP - 1, quantity.value());
        quantity.type(0);
        quantity.nudge(1);
        assertEquals(1, quantity.value(), "空着的时候加一从 1 起");
        quantity.nudge(-5);
        assertEquals(1, quantity.value());
    }

    @Test
    void singleItemIsFixed() {
        var quantity = new TakeQuantity(1);
        assertTrue(quantity.fixed());
        assertEquals(1.0, quantity.fraction());
        quantity.slide(0);
        assertEquals(1, quantity.value());
        assertFalse(new TakeQuantity(2).fixed());
    }

    @Test
    void wholeGroupOnlyDoesNotMove() {
        // 容器本身、地面背包里的物品只能整组取：怎么拖、怎么打都停在整组上。
        var quantity = TakeQuantity.whole(GROUP);
        assertTrue(quantity.fixed());
        quantity.slide(0);
        quantity.type(3);
        quantity.backspace();
        quantity.nudge(-1);
        assertEquals(GROUP, quantity.value());
        assertTrue(quantity.valid());
        assertEquals(1.0, quantity.fraction());
    }

    @Test
    void rejectsEmptyGroupAndNonDigits() {
        assertThrows(IllegalArgumentException.class, () -> new TakeQuantity(0));
        assertThrows(IllegalArgumentException.class, () -> new TakeQuantity(GROUP).type(10));
    }
}
