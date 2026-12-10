package dev.kizuna.bs3d.vanilla.client;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class StationLayoutTest {
    @Test
    void scenesStayOutsideNativeSlotsAtUsualGuiScale() {
        var layout = StationLayout.beside(640, 360, 232, 176);
        assertTrue(layout.visible());
        assertTrue(layout.player().right() < 232);
        assertTrue(layout.interior().x() > 408);
        assertTrue(layout.interior().right() <= 640);
    }

    @Test
    void crampedScreenFallsBackInsteadOfCoveringRecipeControls() {
        assertFalse(StationLayout.beside(320, 240, 72, 176).visible());
        assertFalse(StationLayout.beside(640, 120, 232, 176).visible());
    }

    @Test
    void equipmentMenuStartsRightOfTheIconRail() {
        // 列表自己再留 8 像素边距：缺省的图标列底板到 26，列表从 28 起。
        int margin = StationLayout.MARGIN_PIXELS;
        assertEquals(28, StationLayout.equipmentMenuArea(427, 240, 4, 24).x() + margin);
        assertEquals(28, StationLayout.equipmentMenuArea(427, 240, 0, 0).x() + margin);
        // 图标列拖到列表中间：整个列表挪到它右边。拖到列表够不着的地方：不动。
        var moved = StationLayout.equipmentMenuArea(427, 240, 100, 120);
        assertTrue(moved.x() + margin > 122);
        assertEquals(427, moved.right());
        assertEquals(28, StationLayout.equipmentMenuArea(427, 240, 300, 320).x() + margin);
    }

    @Test
    void recipeBookRecenteringDoesNotReuseOldBounds() {
        var moved = StationLayout.beside(640, 360, 309, 176);
        assertTrue(moved.visible());
        assertTrue(moved.player().right() < 309);
        assertEquals(493, moved.interior().x());
    }
}
