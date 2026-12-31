package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.datatransfer.Clipboard;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Exercise only the in-game path field. The fake picker never opens a desktop dialog or reads a PDF. */
final class StudioPdfFormTest {
    private static final String CHOOSE = "form_choose_pdf";
    private static final String TITLE = "选择 PDF  ·  选择文件或输入绝对路径";
    private final StudioForm form = new StudioForm(new Clipboard("isolated"));
    private final List<PdfFilePicker.Reply> picks = new ArrayList<>();
    private final List<String> submitted = new ArrayList<>();
    private StudioCanvas canvas;

    @TempDir Path home;

    private StudioCanvas paint() throws IOException {
        if (canvas == null) canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            form.paint(canvas);
            return canvas;
        } finally {
            canvas.g.dispose();
        }
    }

    private void click(String id) throws IOException {
        var control = paint().find(id);
        assertNotNull(control, id);
        assertTrue(control.nativeOnly());
        int x = control.x() + control.w() / 2, y = control.y() + control.h() / 2;
        assertEquals(id, canvas.hit(x, y));
        form.click(id, x, y);
    }

    @Test void onlyExplicitPdfFormsOfferPickingAndLongInstructionsStillPage() throws Exception {
        form.request(TITLE + "\n说明".repeat(15), "original", submitted::add);
        assertNull(paint().find(CHOOSE));
        form.pdfPicker(picks::add);
        click("form_next");
        var choose = paint().find(CHOOSE);
        assertTrue(choose.x() >= canvas.find("form_next").x() + canvas.find("form_next").w());
        assertTrue(choose.y() + choose.h() <= canvas.find("form_input").y());
        click("form_back");
        click(CHOOSE);
        click("form_cancel");
        form.request(TITLE, "separate", submitted::add);
        assertNull(paint().find(CHOOSE));
        picks.getFirst().accept(home.resolve("late.pdf"));
        click("form_confirm");
        assertEquals(List.of("separate"), submitted);
    }

    @Test void cancellationPreservesTheDraftAndRepeatedClicksOpenOnlyOnePicker() throws Exception {
        form.request(TITLE, "manual", submitted::add);
        form.pdfPicker(picks::add);
        form.key(GLFW_KEY_END, GLFW_MOD_CONTROL);
        click(CHOOSE);
        form.click(CHOOSE, 0, 0);
        assertEquals(1, picks.size());
        assertNull(paint().find(CHOOSE));
        assertNull(canvas.find("form_confirm"));
        form.key(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        assertTrue(submitted.isEmpty());
        picks.getFirst().accept(null);
        assertNotNull(paint().find(CHOOSE));
        form.type(".pdf");
        click("form_confirm");
        assertEquals(List.of("manual.pdf"), submitted);
    }

    @Test void cancellingADirtyFormIgnoresALateSelectionAndItsDuplicateDuringRetry() throws Exception {
        form.request(TITLE, "", submitted::add);
        form.pdfPicker(picks::add);
        form.type("manual.pdf");
        click(CHOOSE);
        click("form_cancel");
        assertTrue(form.showing());
        assertNull(paint().find(CHOOSE));
        assertNull(canvas.find("form_confirm"));
        picks.getFirst().accept(home.resolve("late.pdf"));
        click(CHOOSE);
        picks.getFirst().accept(home.resolve("duplicate.pdf"));
        assertNull(paint().find("form_confirm"));
        picks.getLast().accept(null);
        click("form_confirm");
        assertEquals(List.of("manual.pdf"), submitted);
    }

    @Test void choosingAFileIsOneUndoableEditAndNeverSubmits() throws Exception {
        form.request(TITLE, "manual.pdf", submitted::add);
        form.pdfPicker(picks::add);
        click(CHOOSE);
        Path chosen = home.resolve("论文 𝑥 draft.pdf");
        picks.getFirst().accept(chosen);
        assertTrue(form.showing());
        assertTrue(submitted.isEmpty());
        click("form_undo");
        click("form_redo");
        form.key(GLFW_KEY_BACKSPACE, 0);
        form.type("F");
        click("form_confirm");
        assertEquals(List.of(home.resolve("论文 𝑥 draft.pdF").toAbsolutePath().toString()), submitted);
    }

    @Test void aWholeSelectionKeepsItsOrderAndCanBeUndoneAsOneEdit() throws IOException {
        var callbacks = new ArrayList<PdfFilePicker.FilesReply>();
        form.request(TITLE, "", submitted::add);
        form.pdfFiles(callbacks::add);
        click(CHOOSE);
        assertNull(paint().find(CHOOSE));
        Path first = home.resolve("手稿 甲.pdf");
        Path second = home.resolve("手稿 乙.pdf");
        callbacks.getFirst().complete(List.of(first, second), "");
        assertNotNull(paint().find(CHOOSE));
        assertTrue(submitted.isEmpty());
        click("form_undo");
        assertNull(paint().find("form_confirm"));
        click("form_redo");
        click("form_confirm");
        assertEquals(List.of(first + "\n" + second), submitted);
    }

    @Test void directoryPickerFillsOnlyItsOwnForm() throws IOException {
        form.request("选择目录", "", submitted::add);
        form.pathPicker(StudioPathPicker.Kind.DIRECTORY, reply -> reply.complete(List.of(home), ""));
        assertNull(paint().find(CHOOSE));
        click("form_choose_directory");
        assertTrue(submitted.isEmpty());
        click("form_confirm");
        assertEquals(List.of(home.toString()), submitted);

        form.request(TITLE, "", submitted::add);
        form.pdfPicker(picks::add);
        assertNull(paint().find("form_choose_directory"));
        click(CHOOSE);
        Path chosen = home.resolve("投稿.pdf");
        picks.getFirst().accept(chosen);
        click("form_confirm");
        assertEquals(List.of(home.toString(), chosen.toString()), submitted);
    }

    @Test void staleResultsCannotCompleteTheNextPickOrOverwriteANewerEdit() throws Exception {
        form.request(TITLE, "first", submitted::add);
        form.pdfPicker(picks::add);
        click(CHOOSE);
        form.clear();
        form.request(TITLE, "second", submitted::add);
        form.pdfPicker(picks::add);
        click(CHOOSE);
        picks.getFirst().accept(home.resolve("late.pdf"));
        assertNull(paint().find(CHOOSE));
        form.key(GLFW_KEY_END, GLFW_MOD_CONTROL);
        form.type(".pdf");
        picks.getLast().accept(home.resolve("other.pdf"));
        picks.getLast().accept(home.resolve("twice.pdf"));
        click("form_confirm");
        assertEquals(List.of("second.pdf"), submitted);
    }

    @Test void invalidSelectionKeepsTheDraftAndAllowsAnImmediateRetry() throws Exception {
        form.request(TITLE, "manual.pdf", submitted::add);
        form.pdfPicker(picks::add);
        click(CHOOSE);
        picks.getFirst().complete(null, "请选择一个 PDF 文件。");
        assertTrue(submitted.isEmpty());
        click(CHOOSE);
        picks.getLast().accept(home.resolve("replacement.pdf"));
        click("form_undo");
        click("form_confirm");
        assertEquals(List.of("manual.pdf"), submitted);
    }

    @Test void unavailablePickerLeavesManualEntryUsable() throws Exception {
        form.request(TITLE, "", submitted::add);
        form.pdfPicker(reply -> { throw new IllegalStateException(); });
        click(CHOOSE);
        assertNotNull(paint().find(CHOOSE));
        form.type("manual.pdf");
        click("form_confirm");
        assertEquals(List.of("manual.pdf"), submitted);
    }
}
