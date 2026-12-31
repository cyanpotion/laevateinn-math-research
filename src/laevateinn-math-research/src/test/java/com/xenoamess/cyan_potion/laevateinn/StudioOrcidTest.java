package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.identity.OrcidPublicRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioOrcidTest {
    private static final String FIRST = "0000-0000-0000-001X";
    private static final String NEXT = "0000-0002-1825-0097";
    @TempDir Path home;
    private final Clipboard clipboard = new Clipboard("ORCID sample");
    private StudioIdentityFields fields;
    private StudioIdentityEditor editor;

    private void open(StudioOrcid orcid) throws IOException {
        fields = new StudioIdentityFields(new IdentityBook(home));
        editor = new StudioIdentityEditor(fields, clipboard, () -> {}, () -> editor.close(),
                () -> {}, (image, result) -> {}, orcid);
    }

    private void paste(String id) {
        editor.focusKey("ORCID");
        editor.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
        clipboard.setContents(new StringSelection(id), null);
        editor.key(GLFW_KEY_V, GLFW_MOD_CONTROL);
    }

    private void receive() {
        assertTimeoutPreemptively(Duration.ofSeconds(6), () -> {
            while (!editor.tick()) Thread.sleep(5);
        });
    }

    @Test void unregisteredBrowserOnlyOpensTheSiteAndPastingUpdatesTheActiveDraft() throws Exception {
        var opened = new AtomicInteger();
        var requested = new AtomicInteger();
        var orcid = new StudioOrcid(id -> {
            assertEquals(FIRST, id);
            requested.incrementAndGet();
            return new OrcidPublicRecord("Ye", "Li", "Li Ye");
        }, () -> { opened.incrementAndGet(); return ""; }, false);
        open(orcid);
        assertEquals("打开 ORCID", orcid.label());
        editor.click("form_orcid_open", 0, 0);
        receive();
        assertEquals(1, opened.get());
        assertEquals(0, requested.get());
        assertFalse(fields.dirty());
        paste("https://orcid.org/" + FIRST + "/");
        assertEquals(FIRST, fields.get("ORCID"));
        receive();
        assertEquals("Ye", fields.get("名"));
        assertEquals("Li", fields.get("姓"));
        assertEquals("Li Ye", fields.get("英文署名"));
        assertTrue(new IdentityBook(home).aliases().isEmpty());
        editor.click("form_confirm", 0, 0);
        open(orcid);
        assertEquals("https://orcid.org/" + FIRST, fields.get("ORCID"));
        assertEquals("Li Ye", fields.get("英文署名"));
        assertFalse(editor.tick());
        assertFalse(orcid.hint().contains("正在"));
        assertEquals(1, requested.get());
    }

    @Test void staleLookupCannotChangeTheNewIdAndManualCorrectionsWin() throws Exception {
        var started = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        open(new StudioOrcid(id -> {
            if (id.equals(FIRST)) {
                started.countDown();
                try { Thread.sleep(10000); } catch (InterruptedException cancelled) { done.countDown(); }
                return new OrcidPublicRecord("Old", "Author", "");
            }
            return new OrcidPublicRecord("New", "Family", "");
        }, () -> "", false));
        paste(FIRST);
        assertTrue(started.await(4, java.util.concurrent.TimeUnit.SECONDS));
        paste(NEXT.replace("-", ""));
        editor.focusKey("名");
        editor.type("Manual");
        receive();
        assertTrue(done.await(4, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(NEXT, fields.get("ORCID"));
        assertEquals("Manual", fields.get("名"));
        assertEquals("Family", fields.get("姓"));
        assertTrue(fields.get("英文署名").isEmpty());
        assertFalse(editor.tick());
        editor.focusKey("ORCID");
        editor.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
        editor.key(GLFW_KEY_BACKSPACE, 0);
        assertEquals("Manual", fields.get("名"));
        assertTrue(fields.get("姓").isEmpty());
        assertFalse(editor.tick());
    }

    @Test void privateAndOfflineNamesDoNotEraseManualDataOrPreventSaving() throws Exception {
        var orcid = new StudioOrcid(id -> {
            if (id.equals(FIRST)) throw new IOException("not for display");
            return new OrcidPublicRecord("", "", "");
        }, () -> "", false);
        open(orcid);
        editor.focusKey("英文署名");
        editor.type("Manual");
        paste("0000-0000-0000-0000");
        assertTrue(orcid.hint().contains("校验"));
        paste(FIRST);
        receive();
        assertTrue(orcid.hint().contains("未能读取"));
        paste(NEXT);
        receive();
        assertTrue(orcid.hint().contains("没有公开"));
        editor.click("form_confirm", 0, 0);
        open(orcid);
        assertEquals("Manual", fields.get("英文署名"));
    }

    @Test void futureRegisteredCallbackUsesTheSameLookupAndRespectsPriorEdits() throws Exception {
        var orcid = new StudioOrcid(id -> new OrcidPublicRecord("Other", "Family", ""), () -> FIRST, true);
        open(orcid);
        editor.focusKey("名");
        editor.type("Custom");
        assertEquals("登录 ORCID", orcid.label());
        editor.click("form_orcid_open", 0, 0);
        receive();
        assertEquals(FIRST, fields.get("ORCID"));
        receive();
        assertEquals("Custom", fields.get("名"));
        assertEquals("Family", fields.get("姓"));
        editor.click("form_new", 0, 0);
        editor.click("form_discard", 0, 0);
        assertFalse(fields.dirty());
        assertTrue(fields.get("姓").isEmpty());
    }

    @Test void earlierAutomaticNamesFollowTheIdAndCancellationStopsLateReplies() throws Exception {
        var orcid = new StudioOrcid(id -> id.equals(FIRST)
                ? new OrcidPublicRecord("Ye", "Li", "")
                : new OrcidPublicRecord("Qi", "Lin", ""), () -> FIRST, true);
        open(orcid);
        paste(FIRST);
        receive();
        assertEquals("Ye Li", fields.get("英文署名"));
        paste(NEXT);
        assertTrue(fields.get("姓").isEmpty());
        receive();
        assertEquals("Qi Lin", fields.get("英文署名"));
        assertEquals("Qi", fields.get("名"));
        editor.click("form_orcid_open", 0, 0);
        assertEquals("取消登录", orcid.label());
        editor.click("form_orcid_open", 0, 0);
        assertFalse(editor.tick());
        assertEquals(NEXT, fields.get("ORCID"));
        paste(FIRST);
        editor.close();
        assertFalse(editor.tick());
        assertEquals("", fields.get("姓"));
    }
}
