package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioFormTest {
    private final Clipboard clipboard = new Clipboard("isolated");
    private final StudioForm form = new StudioForm(clipboard);
    private final List<String> answers = new ArrayList<>();
    private StudioCanvas canvas;

    private StudioCanvas paint() throws IOException {
        if (canvas == null) canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.area("old", 1, 1, 10, 10, false);
            form.paint(canvas);
            assertFalse(canvas.controls.isEmpty());
            for (var c : canvas.controls) {
                assertTrue(c.nativeOnly() && c.id().startsWith("form_"), c.id());
                assertEquals(c.id(), canvas.hit(c.x() + c.w() / 2, c.y() + c.h() / 2));
                assertTrue(c.x() >= 0 && c.y() >= 0 && c.x() + c.w() <= 1440 && c.y() + c.h() <= 900);
            }
            return canvas;
        } finally {
            canvas.g.dispose();
        }
    }

    private void click(String id) throws IOException {
        var button = paint().find(id);
        assertNotNull(button, id);
        form.click(id, button.x() + button.w() / 2, button.y() + button.h() / 2);
    }

    private void ctrl(int key) { form.key(key, GLFW_MOD_CONTROL); }

    @Test void onlyAnExplicitConfirmationSubmitsAndMayOpenAnotherForm() {
        assertEquals(0, form.scope());
        form.request("Title", "", text -> {
            assertFalse(form.showing());
            assertEquals(0, form.scope());
            answers.add(text);
            form.request("Review", "第二份", answers::add);
        });
        int first = form.scope();
        assertTrue(first < 0);
        form.type("A tree 𝑥");
        form.key(GLFW_KEY_ENTER, 0);
        form.type("含有两个叶子。");
        form.key(GLFW_KEY_ENTER, GLFW_MOD_CONTROL | GLFW_MOD_ALT);
        assertTrue(answers.isEmpty());
        ctrl(GLFW_KEY_ENTER);
        assertEquals(List.of("A tree 𝑥\n含有两个叶子。"), answers);
        assertTrue(form.scope() < 0 && first != form.scope());
        ctrl(GLFW_KEY_Z);
        ctrl(GLFW_KEY_KP_ENTER);
        assertEquals(List.of("A tree 𝑥\n含有两个叶子。", "第二份"), answers);
        assertFalse(form.showing());
        ctrl(GLFW_KEY_ENTER);
        assertEquals(2, answers.size());
    }

    @Test void cancellationPreservesChangesUntilExplicitDiscardAndClearsTheLocalHistory() throws Exception {
        form.request("选题方向", "图论", answers::add);
        form.key(GLFW_KEY_ESCAPE, 0);
        assertFalse(form.showing());
        form.request("选题方向", "图论", answers::add);
        ctrl(GLFW_KEY_A);
        form.type("概率论");
        form.key(GLFW_KEY_ESCAPE, 0);
        form.key(GLFW_KEY_ESCAPE, 0);
        assertTrue(form.showing());
        click("form_undo");
        click("form_redo");
        click("form_cancel");
        assertTrue(form.showing());
        click("form_cancel");
        assertFalse(form.showing());
        assertTrue(answers.isEmpty());
        form.request("新题", "", answers::add);
        ctrl(GLFW_KEY_Z);
        assertNull(paint().find("form_confirm"));
        form.clear();
        assertFalse(form.showing());
        assertTrue(answers.isEmpty());
    }

    @Test void pendingRequestsAndQueuedLineNumberKeysCannotOverwriteTheDraft() {
        form.request("稿件", "First", answers::add);
        int body = form.scope();
        form.request("稍后返回的预检", "Other", s -> fail("Unexpected second callback"));
        assertEquals(body, form.scope());
        ctrl(GLFW_KEY_G);
        int number = form.scope();
        assertNotEquals(body, number);
        form.key(GLFW_KEY_ESCAPE, 0);
        assertNotEquals(number, form.scope());
        assertNotEquals(body, form.scope());
        ctrl(GLFW_KEY_ENTER);
        assertEquals(List.of("First"), answers);
    }

    @Test void originalLineNumbersIgnoreVisualWrappingAndAnOptionalFirstLine() throws Exception {
        String head = "% 首行不写入文件\r\n";
        String longLine = "Proof 𝑥 ".repeat(300) + "\n";
        form.request("稿件", head + longLine + "\\label{a}\n", answers::add);
        ctrl(GLFW_KEY_G);
        form.type("2");
        form.key(GLFW_KEY_ENTER, 0);
        form.type("A");
        click("form_skip");
        click("form_jump");
        for (String invalid : List.of("0", "-1", "4", "999999999999", "abc")) {
            ctrl(GLFW_KEY_A);
            form.type(invalid);
            ctrl(GLFW_KEY_ENTER);
            assertNotNull(paint().find("form_line"));
            assertNull(canvas.find("form_confirm"));
        }
        ctrl(GLFW_KEY_A);
        form.type("2");
        click("form_go");
        form.type("B");
        ctrl(GLFW_KEY_G);
        form.type("3");
        form.key(GLFW_KEY_ENTER, 0);
        form.type("End.");
        assertTrue(answers.isEmpty());
        click("form_confirm");
        assertEquals(List.of(head + "A" + longLine + "B\\label{a}\nEnd."), answers);
    }

    @Test void longCaptionPagesStaySeparateFromTheDraftAndTheEditorExpands() throws Exception {
        form.request("核对内容  ·  " + "长说明 𝑥 ".repeat(150), "初稿", answers::add);
        int shortHeight = paint().find("form_input").h();
        click("form_next");
        click("form_back");
        assertNull(paint().find("form_back"));
        String source = "Title\n" + "第十二行的论证仍需核实，不能省略。\n".repeat(60_000) + "最后一行 π 和 δ。\n";
        assertTrue(source.length() > 1_000_000);
        clipboard.setContents(new StringSelection(source), null);
        ctrl(GLFW_KEY_A);
        ctrl(GLFW_KEY_V);
        assertTrue(paint().find("form_input").h() > shortHeight);
        click("form_undo");
        ctrl(GLFW_KEY_A);
        ctrl(GLFW_KEY_C);
        assertEquals("初稿", clipboard.getData(DataFlavor.stringFlavor));
        click("form_redo");
        assertTrue(answers.isEmpty());
        click("form_confirm");
        assertEquals(List.of(source), answers);
    }

    @Test void scrollAndDragCopyOnlyTheVisibleSelection() throws Exception {
        String source = "first\n".repeat(35) + "Last 𝑥";
        form.request("复制", source, answers::add);
        paint();
        form.scroll(-100);
        var field = paint().find("form_input");
        int last = field.y() + field.h() - 24;
        form.click("form_input", field.x(), last);
        assertTrue(form.drag(field.x() + field.w(), last));
        form.cancelDrag();
        assertFalse(form.drag(0, 0));
        ctrl(GLFW_KEY_C);
        assertEquals("Last 𝑥", clipboard.getData(DataFlavor.stringFlavor));
        ctrl(GLFW_KEY_ENTER);
        assertEquals(List.of(source), answers);
    }

    @Test void invalidCharactersCanBeCorrectedButBlankAndOversizedPastesCannotBeSubmitted() throws Exception {
        form.request("输入", "", answers::add);
        for (String blank : List.of("", "\u3000\u00a0\u200b\ufeff", " \n\t")) {
            ctrl(GLFW_KEY_A);
            form.type(blank);
            ctrl(GLFW_KEY_ENTER);
            assertTrue(form.showing());
        }
        clipboard.setContents(new StringSelection("前文\n证\u001b明"), null);
        ctrl(GLFW_KEY_A);
        ctrl(GLFW_KEY_V);
        ctrl(GLFW_KEY_ENTER);
        form.type("补");
        clipboard.setContents(new StringSelection("x".repeat(5_000_001)), null);
        ctrl(GLFW_KEY_A);
        ctrl(GLFW_KEY_V);
        ctrl(GLFW_KEY_ENTER);
        assertTrue(answers.isEmpty());
        assertNull(paint().find("form_confirm"));
        ctrl(GLFW_KEY_END);
        form.type("。");
        ctrl(GLFW_KEY_ENTER);
        assertEquals(List.of("前文\n证补明。"), answers);
    }

    @Test void aProofCanGrowPastTheRegularLimitAndReopenAtItsLastDeclaration() throws Exception {
        String rows = ("theorem item : True := by trivial -- " + "x".repeat(470) + "\n").repeat(10_000);
        assertTrue(rows.length() > 5_000_000);
        String source = rows + "theorem last : True := by trivial";
        form.proof("整理结论", "", answers::add);
        clipboard.setContents(new StringSelection(source), null);
        ctrl(GLFW_KEY_V);
        click("form_confirm");
        assertEquals(source, answers.getFirst());

        form.proof("整理结论", source, answers::add);
        click("form_jump");
        form.type("10001");
        click("form_go");
        form.type("-- ");
        click("form_undo");
        click("form_redo");
        click("form_confirm");
        assertEquals(rows + "-- theorem last : True := by trivial", answers.getLast());
        form.request("整理结论", source, answers::add);
        assertNull(paint().find("form_input"));
        click("form_cancel");
        assertEquals(2, answers.size());
    }

    @Test void oversizedOriginalCanOnlyBeDismissed() throws Exception {
        form.request("原稿", "a".repeat(5_000_001), answers::add);
        form.type("短文本");
        ctrl(GLFW_KEY_ENTER);
        assertNull(paint().find("form_confirm"));
        assertNull(canvas.find("form_input"));
        click("form_cancel");
        assertFalse(form.showing());
        assertTrue(answers.isEmpty());
    }

    @Test void doubleClickCannotApproveASecondRequestAfterEditing() throws Exception {
        for (String text : List.of("Short", "Long\n".repeat(12))) {
            for (boolean rebind : List.of(false, true)) {
                form.request("讨论  ·  " + "说明\n".repeat(4), text, answers::add);
                var button = paint().find("form_confirm");
                var next = new StudioApprovalPanel("核对资料", "账号", text, rebind);
                canvas.g = canvas.frame.createGraphics();
                try {
                    next.paint(canvas);
                    var confirm = canvas.find("approval_confirm");
                    assertTrue(button.y() + button.h() <= confirm.y() || button.y() >= confirm.y() + confirm.h());
                } finally {
                    canvas.g.dispose();
                }
                form.clear();
            }
        }
    }

    @Test void clearingAnExistingPreferenceIsAnExplicitAnswer() throws Exception {
        form.request("选题领域配比", "图论=1", answers::add);
        ctrl(GLFW_KEY_A);
        form.key(GLFW_KEY_DELETE, 0);
        assertTrue(answers.isEmpty());
        click("form_confirm");
        assertEquals(List.of(""), answers);
    }
}
