package coconut.modules.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

class FakeScoreboardColorTest {
    @Test
    void gemsValueUsesVioletDistinctFromPing() throws ReflectiveOperationException {
        Field colorsField = FakeScoreboard.class.getDeclaredField("VALUE_COLOR");
        colorsField.setAccessible(true);
        int[] colors = (int[]) colorsField.get(null);

        assertEquals(0xFFAA00AA, colors[1]);
        assertEquals(0xFFFF55FF, colors[6]);
        assertNotEquals(colors[6], colors[1]);
    }

    @Test
    void leftFramePatchCoversTheWholeGrassOverlap() throws ReflectiveOperationException {
        assertEquals(17, constant("LEFT_FRAME_PATCH_X"));
        assertEquals(8, constant("LEFT_FRAME_PATCH_WIDTH"));
        assertEquals(280, constant("LEFT_FRAME_PATCH_SOURCE_Y"));
        assertEquals(289, constant("LEFT_FRAME_PATCH_TARGET_Y"));
        assertEquals(9, constant("LEFT_FRAME_PATCH_HEIGHT"));
    }

    private int constant(String name) throws ReflectiveOperationException {
        Field field = FakeScoreboard.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(null);
    }
}
