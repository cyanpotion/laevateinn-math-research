package com.xenoamess.cyan_potion.laevateinn.window;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class ResearchSceneTest {
    @Test void functionKeysAreIndependentFromTheDigitsWithoutStealingAltF4() {
        for (int i = 0; i < 9; i++) {
            String command = ResearchScene.shortcut(GLFW_KEY_1 + i, GLFW_MOD_ALT);
            assertEquals("ALT+" + (i + 1), command);
        }
        for (int i = 0; i < 12; i++) {
            String command = "F" + (i + 1);
            assertEquals(command, ResearchScene.shortcut(GLFW_KEY_F1 + i, 0));
            assertEquals(command, ResearchScene.shortcut(GLFW_KEY_F1 + i, GLFW_MOD_CAPS_LOCK));
        }
        assertNull(ResearchScene.shortcut(GLFW_KEY_F13, 0));
        assertNull(ResearchScene.shortcut(GLFW_KEY_0, GLFW_MOD_ALT));
        assertNull(ResearchScene.shortcut(GLFW_KEY_F4, GLFW_MOD_ALT));
        assertNull(ResearchScene.shortcut(GLFW_KEY_F1, GLFW_MOD_CONTROL));
        assertNull(ResearchScene.shortcut(GLFW_KEY_F2, GLFW_MOD_SHIFT));
    }

    @Test void wheelUsesTheArrowKeyPathForEachFiniteVerticalGesture() {
        for (double offset : new double[]{0.25, 1, 3}) {
            assertEquals(ResearchScene.shortcut(GLFW_KEY_UP, 0), ResearchScene.wheelKey(offset));
            assertEquals(ResearchScene.shortcut(GLFW_KEY_DOWN, 0), ResearchScene.wheelKey(-offset));
        }
        for (double offset : new double[]{0, -0.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertNull(ResearchScene.wheelKey(offset));
        }
    }

    @Test void localInputRequiresTheCurrentRoomToBeVisibleAndNoOpenEditor() {
        assertTrue(ResearchScene.acceptsInput(false, true, 0, 0));
        assertFalse(ResearchScene.acceptsInput(true, true, 4, 4));
        assertFalse(ResearchScene.acceptsInput(false, false, 4, 4));
        assertFalse(ResearchScene.acceptsInput(false, true, Long.MIN_VALUE, 0));
        assertFalse(ResearchScene.acceptsInput(false, true, 4, 5));
        assertTrue(ResearchScene.acceptsInput(false, true, 5, 5));
    }

    @Test void anotherWindowOrAPendingTextDialogInterruptsActiveRoomEffects() {
        assertTrue(ResearchScene.roomFocused(false, GLFW_TRUE));
        assertFalse(ResearchScene.roomFocused(false, GLFW_FALSE));
        assertFalse(ResearchScene.roomFocused(true, GLFW_TRUE));
        assertFalse(ResearchScene.roomFocused(true, GLFW_FALSE));
    }
}
