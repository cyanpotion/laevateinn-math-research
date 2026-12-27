package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioChoiceMenuTest {
    private static final List<String> MODELS = IntStream.range(0, 25).mapToObj(i -> "模型 " + i).toList();
    private final StudioChoiceMenu menu = new StudioChoiceMenu();
    private final List<Integer> choices = new ArrayList<>();

    private void open(int selected) {
        menu.open("选择模型", MODELS, selected, 78, 564, 376, 42, choices::add);
    }

    private void paint(StudioCanvas c) {
        c.g = c.frame.createGraphics();
        try { menu.paint(c); }
        finally { c.g.dispose(); }
    }

    private void click(StudioCanvas c, String id) {
        var hit = c.find(id);
        assertNotNull(hit, id);
        menu.press(c.hit(hit.x() + hit.w() / 2, hit.y() + hit.h() / 2));
    }

    @Test void menuReplacesEveryUnderlyingTargetUntilDismissed() throws IOException {
        var c = new StudioCanvas();
        c.area("chat_send", 704, 735, 104, 46, false);
        open(12);
        paint(c);
        assertNull(c.find("chat_send"));
        assertNotNull(c.find("choice_12"));
        for (var control : c.controls) {
            assertTrue(control.id().startsWith("choice_"));
            assertTrue(control.nativeOnly());
            assertTrue(control.x() >= 78 && control.x() + control.w() <= 78 + 376);
            assertTrue(control.y() >= 0 && control.y() + control.h() < 564);
        }
        menu.press(c.hit(735, 750));
        assertFalse(menu.showing());
        menu.key("ENTER");
        menu.press("choice_12");
        assertTrue(choices.isEmpty());
        c.area("chat_send", 704, 735, 104, 46, false);
        paint(c);
        assertEquals("chat_send", c.hit(735, 750));
    }

    @Test void arrowsStayWithinTheListAndEscDoesNotCommit() {
        open(0);
        menu.key("UP");
        menu.key("DOWN");
        menu.key("DOWN");
        menu.key("UP");
        assertTrue(menu.showing());
        assertTrue(choices.isEmpty());
        menu.key("ENTER");
        assertFalse(menu.showing());
        assertEquals(List.of(1), choices);
        open(MODELS.size() - 1);
        menu.key("DOWN");
        menu.key("SPACE");
        assertEquals(List.of(1, 24), choices);
        open(3);
        menu.key("RIGHT");
        menu.key("LEFT");
        menu.key("ESCAPE");
        assertFalse(menu.showing());
        assertEquals(List.of(1, 24), choices);
    }

    @Test void longCatalogSupportsWheelAndPointerPagingWithoutApplyingStaleRows() throws IOException {
        var c = new StudioCanvas();
        open(0);
        paint(c);
        assertNotNull(c.find("choice_0"));
        assertNull(c.find("choice_24"));
        click(c, "choice_next");
        paint(c);
        assertNull(c.find("choice_0"));
        click(c, "choice_prev");
        paint(c);
        assertNotNull(c.find("choice_0"));
        menu.scroll(-0.5);
        paint(c);
        assertNull(c.find("choice_0"));
        assertNotNull(c.find("choice_1"));
        menu.scroll(-Double.MAX_VALUE);
        for (var offset : List.of(0d, Double.NaN, Double.POSITIVE_INFINITY)) menu.scroll(offset);
        paint(c);
        assertNull(c.find("choice_next"));
        menu.press("choice_1");
        menu.press("choice_bogus");
        assertTrue(menu.showing());
        assertTrue(choices.isEmpty());
        click(c, "choice_24");
        assertEquals(List.of(24), choices);
        open(23);
        menu.scroll(Double.MAX_VALUE);
        menu.key("ENTER");
        assertEquals(List.of(24, 0), choices);
    }

    @Test void choosingClearsTheMenuBeforeTheCallbackOpensAnotherOne() throws IOException {
        var c = new StudioCanvas();
        var labels = new ArrayList<>(List.of("low", "medium", "high", "xhigh"));
        menu.open("本段对话推理强度", labels, 3, 352, 823, 191, 40, i -> {
            assertFalse(menu.showing());
            choices.add(i);
            open(4);
        });
        labels.clear();
        paint(c);
        assertEquals(4, c.controls.size());
        for (var control : c.controls) {
            assertTrue(control.x() >= 352 && control.x() + control.w() <= 543);
            assertTrue(control.y() + control.h() < 823);
        }
        click(c, "choice_2");
        assertTrue(menu.showing());
        menu.key("ENTER");
        assertEquals(List.of(2, 4), choices);
        assertFalse(menu.showing());
    }

    @Test void emptyCatalogAndExternalDismissalDiscardTheCallback() {
        open(4);
        menu.open("推理", List.of(), -1, 330, 824, 112, 39, choices::add);
        assertFalse(menu.showing());
        menu.key("ENTER");
        open(5);
        menu.clear();
        menu.scroll(-1);
        menu.press("choice_5");
        assertTrue(choices.isEmpty());
    }

    @Test void narrowEdgeAnchorsAndLongUnicodeNamesRemainOnTheCanvas() throws IOException {
        var c = new StudioCanvas();
        for (int y : List.of(10, 824)) {
            menu.open("模型", List.of("数学𠀀".repeat(200) + "-B"), -1, 1310, y, 112, 39, choices::add);
            paint(c);
            var item = c.find("choice_0");
            assertNotNull(item);
            assertTrue(item.x() >= 0 && item.x() + item.w() <= c.frame.getWidth());
            assertTrue(item.y() >= 0 && item.y() + item.h() <= c.frame.getHeight());
            assertTrue(y < 100 ? item.y() > y + 39 : item.y() + item.h() < y);
            click(c, "choice_0");
        }
        assertEquals(List.of(0, 0), choices);
    }
}
