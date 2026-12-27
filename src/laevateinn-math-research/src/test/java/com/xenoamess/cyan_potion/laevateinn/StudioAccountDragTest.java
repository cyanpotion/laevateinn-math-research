package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.StudioAccounts.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioAccountDragTest {
    private final List<Profile> rows = IntStream.range(0, 6)
            .mapToObj(i -> profile("研究组 " + i, "private@example.test")).toList();

    private static Profile profile(String alias, String label) {
        return new Profile(UUID.randomUUID(), alias, Optional.of(new Account(label, true)),
                Optional.empty(), false, false);
    }

    @Test void smallStepsAccumulateFromTheActualPressAndReturningDoesNotEndTheGesture() {
        var shown = new ArrayList<>(rows);
        var owner = shown.get(1).id();
        var drag = new StudioAccountDrag(owner, shown, 0, 1);
        drag.anchor(85, 320);
        shown.clear();
        assertEquals(owner, drag.id());
        assertEquals(rows, drag.rows());
        assertFalse(drag.pointerMove(86, 321));
        assertFalse(drag.pointerMove(88, 323));
        assertFalse(drag.active());
        assertTrue(drag.pointerMove(88, 324));
        assertTrue(drag.active());
        assertFalse(drag.pointerMove(88, 324));
        assertEquals(-1, drag.target());
        assertTrue(drag.pointerMove(85, 320));
        assertTrue(drag.active());
        assertTrue(drag.pointerMove(85, 250));
        assertEquals(0, drag.target());
    }

    @Test void shortLastPageUsesAbsoluteIndicesAndCancelsOnGapsOrEmptyRows() {
        var drag = new StudioAccountDrag(rows.get(5).id(), rows, 1, 5);
        assertEquals(1, drag.page());
        assertFalse(drag.pointerMove(LEFT + 32, TOP + STEP + HEIGHT / 2));
        assertTrue(drag.pointerMove(RIGHT - 1, TOP));
        assertEquals(4, drag.target());
        for (int y : new int[]{TOP - 1, TOP + HEIGHT, TOP + STEP, TOP + STEP * 2}) {
            drag.pointerMove(LEFT, y);
            assertEquals(-1, drag.target());
        }
        drag.pointerMove(RIGHT, TOP);
        assertEquals(-1, drag.target());
        drag.pointerMove(LEFT, TOP);
        assertEquals(4, drag.target());
    }

    @Test void markerTracksInsertionSideAndNeverChangesHitTesting() throws IOException {
        var c = new StudioCanvas();
        c.area("account_drag_1", 80, 319, 60, 81, true);
        var controls = List.copyOf(c.controls);
        var drag = new StudioAccountDrag(rows.get(1).id(), rows, 0, 1);
        overlay(c, drag);
        int probe = RIGHT - 40;
        assertEquals(0, c.frame.getRGB(probe, TOP + STEP + 20));
        drag.pointerMove(120, TOP + HEIGHT / 2);
        overlay(c, drag);
        int gap = (STEP - HEIGHT) / 2;
        assertNotEquals(0, c.frame.getRGB(probe, TOP - gap));
        assertNotEquals(0, c.frame.getRGB(probe, TOP + 20));
        assertNotEquals(0, c.frame.getRGB(probe, TOP + STEP + 20));
        // At handle height the floating card leaves both rows' alias lines unobstructed.
        assertEquals(c.frame.getRGB(probe, TOP + 20), c.frame.getRGB(175, TOP + 20));
        assertEquals(c.frame.getRGB(probe, TOP + STEP + 20), c.frame.getRGB(175, TOP + STEP + 20));
        assertEquals(0, c.frame.getRGB(probe, TOP + HEIGHT + gap));
        int last = TOP + STEP * 3;
        drag.pointerMove(120, last + 40);
        overlay(c, drag);
        assertEquals(0, c.frame.getRGB(probe, last - gap));
        assertNotEquals(0, c.frame.getRGB(probe, last + HEIGHT + gap));
        drag.pointerMove(120, last + HEIGHT);
        overlay(c, drag);
        assertEquals(0, c.frame.getRGB(probe, last + HEIGHT + gap));
        assertEquals(0, c.frame.getRGB(probe, last + 20));
        assertEquals(controls, c.controls);
    }

    @Test void cardFollowsBothAxesWithinOneRowAndOnlyShowsTheSanitizedAlias() throws IOException {
        var c = new StudioCanvas();
        var first = card(c, "实验室", "first@example.test", 320, TOP);
        assertTrue(Arrays.stream(first).anyMatch(pixel -> pixel != 0));
        assertArrayEquals(first, card(c, "实验室", "another@example.test", 365, TOP + 5));
        assertFalse(Arrays.equals(first, card(c, "个人", "first@example.test", 320, TOP)));
    }

    @Test void legacyPrivateAliasesAlwaysRenderTheHiddenLabel() throws IOException {
        var c = new StudioCanvas();
        int[] hidden = card(c, "别名已隐藏", "first@example.test", 320, TOP);
        for (String alias : List.of("研究组 hidden@example.test", "another＠example.test", "密码：示例", "Bearer synthetic")) {
            assertArrayEquals(hidden, card(c, alias, "another@example.test", 320, TOP));
        }
    }

    @Test void cancellationCardStaysOnCanvasEvenBeyondTheWindow() throws IOException {
        var c = new StudioCanvas();
        var drag = new StudioAccountDrag(rows.get(1).id(), rows, 0, 1);
        drag.pointerMove(-500, -500);
        overlay(c, drag);
        Color warning = new Color(c.frame.getRGB(230, 40), true);
        assertTrue(warning.getRed() > warning.getGreen());
        drag.pointerMove(1800, 1100);
        overlay(c, drag);
        warning = new Color(c.frame.getRGB(c.frame.getWidth() - 30, c.frame.getHeight() - 44), true);
        assertTrue(warning.getRed() > warning.getGreen());
    }

    private int[] card(StudioCanvas c, String alias, String label, int x, int y) {
        var row = profile(alias, label);
        var drag = new StudioAccountDrag(row.id(), List.of(rows.getFirst(), row), 0, 1);
        drag.pointerMove(x, y);
        overlay(c, drag);
        // The opaque interior moves with the pointer even as the marker stays fixed to the row.
        return c.frame.getRGB(x + 24, y - 4, 225, 46, null, 0, 225);
    }

    private static void overlay(StudioCanvas c, StudioAccountDrag drag) {
        c.g = c.frame.createGraphics();
        try {
            c.g.setBackground(new Color(0, true));
            c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            drag.paint(c);
        } finally {
            c.g.dispose();
        }
    }
}
