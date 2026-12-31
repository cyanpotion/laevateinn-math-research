package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(60)
final class StudioResearchPathPickerTest {
    @TempDir Path home;
    private ResearchSession room;
    private String paper;

    @BeforeEach void open() throws IOException {
        room = new ResearchSession(home, home.resolve("player"), false);
        room.nativeEditor();
        var book = room.notebook;
        paper = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(paper, "\\section{Trees}\nTwo vertices.", PaperPdf.draft("Trees", "Two vertices."));
        press("library", "book_0", "research_record");
    }

    @AfterEach void close() throws Exception {
        if (room != null) room.close();
    }

    private void press(String... ids) {
        for (String id : ids) room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private boolean visible(String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private void click(String id) throws InterruptedException {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + "  " + room.message));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
        room.tick();
    }

    private void replaceText(String text) {
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(text);
    }

    private void chooseFiles(Path first, Path second) throws InterruptedException {
        room.fileChooser = (kind, reply) -> {
            assertEquals(LocalFilePicker.Kind.ATTACHMENTS, kind);
            reply.complete(List.of(first, second), "");
        };
        click("form_choose_file");
        assertFalse(room.state().toString().contains(first.getFileName().toString()));
    }

    @Test void directorySelectionSurvivesFormCorrectionAndWaitsForApproval() throws Exception {
        Path parent = Files.createDirectory(home.resolve("Local exports"));
        Path target = parent.resolve("投稿包");
        room.directoryChooser = reply -> reply.accept(parent);
        click("prepare_submission");
        click("form_choose_directory");
        click("form_confirm");
        assertTrue(visible("form_choose_directory"), room.message);
        replaceText("期刊=Test Review\n稿型=Article\n" + SubmissionPackage.template(false, true)
                .replace("必交=投稿附信、英文亮点、作者声明", "必交="));
        click("form_choose_directory");
        click("form_confirm");
        assertFalse(visible("form_choose_directory"), room.message);
        assertFalse(Files.exists(target));
        click("form_confirm");
        assertTrue(Files.exists(target.resolve("author-checklist.txt")), room.message);
        assertTrue(new SubmissionLedger(room.profile).timelines().isEmpty());
    }

    @Test void bothRegistrationAndReceiptOfferAttachmentsAndOnlyRecordAnApprovedDigest() throws Exception {
        Path a = Files.writeString(home.resolve("Private appendix.txt"), "A");
        Path b = Files.writeString(home.resolve("说明.txt"), "B");
        var ledger = new SubmissionLedger(room.profile);
        click("record_submission");
        assertTrue(visible("form_choose_file"));
        replaceText(StudioSubmissions.template(room.profile, paper).replace("\n事件=", "\n事件=计划")
                .replace("\n期刊=", "\n期刊=Test Review").replace("\n版本=", "\n版本=1"));
        click("form_confirm");
        assertEquals(SubmissionLedger.Type.PLANNED, ledger.timelines().getFirst().status(), room.message);
        press("report_close");
        click("help_submit");
        click("submit_receipt");
        chooseFiles(a, b);
        click("form_confirm");
        assertFalse(visible("form_choose_file"), room.message);
        assertEquals(SubmissionLedger.Type.PLANNED, ledger.timelines().getFirst().status());
        click("form_confirm");
        var recorded = ledger.timelines().getFirst();
        assertEquals(SubmissionLedger.Type.SUBMITTED, recorded.status(), room.message);
        assertEquals(SubmissionPackage.attachments(a + "|" + b, room.profile, room.notebook.collection()).digest(),
                recorded.delivery().attachmentSha256());
    }

    @Test void optionalPublicDataCanBeSkippedOrSelectedDirectlyWithoutAPathEditor() throws Exception {
        Path a = Files.writeString(home.resolve("data files.csv"), "2");
        Path b = Files.writeString(home.resolve("目录.csv"), "3");
        var previews = new ArrayList<List<Path>>();
        StudioZenodo.editDataFiles(room, () -> true, previews::add);
        room.picker.press("choice_0");
        assertEquals(List.of(List.of()), previews);
        for (var selected : List.of(List.<Path>of(), List.of(a, b))) {
            room.fileChooser = (kind, reply) -> {
                assertEquals(LocalFilePicker.Kind.ATTACHMENTS, kind);
                reply.complete(selected, "");
            };
            StudioZenodo.editDataFiles(room, () -> true, previews::add);
            room.picker.press("choice_1");
            room.tick();
            assertFalse(room.formOpen());
        }
        assertEquals(List.of(List.of(), List.of(a, b)), previews);
    }

    @Test void sourcePickerCompletesOnlyThePdfFieldOfTheCurrentRecord() throws Exception {
        Path path = Files.write(home.resolve("私人 前作.pdf"), PaperPdf.draft("Source", "A private note."));
        room.pdfChooser = reply -> reply.accept(path);
        press("assistants", "help_next", "help_next", "help_next");
        click("edit_sources");
        replaceText(SourceDesk.template(room.notebook, paper, 1, home, room.profile)
                .replace("\n编号=\n", "\n编号=S1\n").replace("\n题名=\n", "\n题名=Lecture notes\n")
                .replace("\n来源=\n", "\n来源=Seminar\n").replace("\n版本=\n", "\n版本=v2\n")
                .replace("\n用途=\n", "\n用途=Lemma 1\n").replace("\n页码=\n", "\n页码=1\n"));
        click("form_choose_pdf");
        assertFalse(room.state().toString().contains(path.getFileName().toString()));
        assertFalse(Files.exists(room.profile.resolve("sources")));
        click("form_confirm");
        assertTrue(room.report.contains("已登记 S1"), room.report + room.message);
        assertFalse(room.report.contains(path.getFileName().toString()));
    }
}
