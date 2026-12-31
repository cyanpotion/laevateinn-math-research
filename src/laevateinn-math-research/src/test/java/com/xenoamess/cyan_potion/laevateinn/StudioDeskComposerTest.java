package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import java.io.IOException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioDeskComposerTest {
    private final StudioDeskComposer draft = new StudioDeskComposer();

    @Test void changingPagesLeavesTheDraftSelectionAndOtherPapersAlone() {
        var other = new StudioDeskComposer();
        other.input.type("另一篇");
        draft.input.type("请检查上界");
        draft.input.key(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        draft.input.key(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        draft.cite(1, 2, "旧引文");
        draft.cite(3, 7, null);
        draft.input.type("下界");
        assertTrue(draft.text().contains("第 3 版 · 第 7 页"));
        assertFalse(draft.text().contains("旧引文"));
        assertTrue(draft.text().endsWith("请检查下界"));
        draft.clearCitation();
        assertEquals("请检查下界", draft.text());
        draft.input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertEquals("请检查上界", draft.text());
        assertEquals("另一篇", other.text());
    }

    @Test void aCitationAloneCannotBeSentAndClearingItDiscardsTheReferenceAndUndoHistory() {
        assertThrows(IllegalArgumentException.class, () -> draft.cite(0, 1, ""));
        assertThrows(IllegalArgumentException.class, () -> draft.cite(1, 0, ""));
        String excerpt = "引理 𝛂 ≥ 0\n".repeat(1500) + "证毕";
        draft.cite(1, 1, excerpt);
        draft.input.replace("　\n ");
        assertFalse(draft.hasContent());
        assertEquals("", draft.text());
        draft.input.replace("这里为什么成立？");
        assertTrue(draft.input.key(GLFW_KEY_ENTER, GLFW_MOD_SHIFT));
        draft.input.type("请补全证明。");
        assertFalse(draft.input.key(GLFW_KEY_ENTER, 0));
        assertTrue(draft.text().contains(excerpt));
        assertTrue(draft.text().endsWith("这里为什么成立？\n请补全证明。"));
        draft.clear();
        draft.input.key(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertFalse(draft.hasContent());
        draft.input.type("新问题");
        assertEquals("新问题", draft.text());
    }

    @Test void attachmentsCanBeSentAloneOrWithAReferenceAndStayOnOnePaper() throws IOException {
        var c = new StudioCanvas();
        draft.input.replace("\u00a0");
        assertFalse(draft.hasContent());
        draft.attachments.add(ChatDocument.text("note.txt", "一段证明。"));
        assertTrue(draft.hasContent());
        assertEquals("请查看所附资料。", draft.text());
        assertFalse(new StudioDeskComposer().hasContent());
        paint(c, true);
        var attach = c.find("desk_attach");
        var send = c.find("desk_send");
        assertTrue(attach.nativeOnly() && send.nativeOnly());
        assertTrue(attach.y() + attach.h() <= send.y());
        draft.cite(2, 3, "一个引理");
        paint(c, true);
        assertEquals(attach, c.find("desk_attach"));
        assertEquals(send, c.find("desk_send"));
        var remove = c.find("desk_uncite");
        assertTrue(remove.x() + remove.w() <= attach.x());
        assertTrue(draft.text().contains("一个引理"));
        assertTrue(draft.text().endsWith("请查看所附资料。"));
        draft.input.replace("请交叉核对");
        assertTrue(draft.text().endsWith("请交叉核对"));
        draft.clear();
        paint(c, true);
        assertEquals(0, draft.attachments.size());
        assertNull(c.find("desk_send"));
        assertNull(c.find("desk_uncite"));
        assertEquals(attach, c.find("desk_attach"));
    }

    @Test void theNativeActionsNeverOverlapTheEditableRows() throws IOException {
        var c = new StudioCanvas();
        paint(c, true);
        assertNull(c.find("desk_send"));
        assertNull(c.find("desk_uncite"));
        var plain = c.find("desk_input");
        assertTrue(plain.nativeOnly());
        draft.cite(2, 3, "摘录".repeat(1000));
        draft.input.replace("甲\n乙\n丙");
        paint(c, false);
        assertNull(c.find("desk_send"));
        paint(c, true);
        var field = c.find("desk_input");
        var remove = c.find("desk_uncite");
        var send = c.find("desk_send");
        assertTrue(remove.nativeOnly() && send.nativeOnly());
        assertTrue(remove.y() + remove.h() <= field.y());
        assertTrue(field.x() + field.w() <= send.x());
        assertEquals(plain.y() + plain.h(), field.y() + field.h());
        assertEquals(1, draft.input.firstRow());
        draft.input.clickInComposer(field.x(), field.y());
        draft.input.type("第");
        assertEquals("甲\n第乙\n丙", draft.input.text());
        draft.clearCitation();
        paint(c, true);
        assertEquals(plain, c.find("desk_input"));
        assertNull(c.find("desk_uncite"));
        assertEquals(0, draft.input.firstRow());
    }

    private void paint(StudioCanvas c, boolean enabled) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            draft.paint(c, 60, 710, 846, 145, true, enabled, "使用所选账号和本机工作目录。");
        } finally {
            c.g.dispose();
        }
    }
}
