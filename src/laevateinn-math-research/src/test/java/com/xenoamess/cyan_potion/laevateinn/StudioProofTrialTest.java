package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofCorrection;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.StudioProofCorrection.TRIAL;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Real desktop forms and an unapproved prefix in a temporary notebook without an installed toolchain. */
@Timeout(60)
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class StudioProofTrialTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    @TempDir Path home;
    private ResearchSession room;
    private ProofCorrection draft;
    private String title, initial, previousRoot;

    @BeforeEach void open() throws Exception {
        previousRoot = System.setProperty(NATIVE, home.resolve("missingTools").toString());
        Path profile = home.resolve("profile");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("proof.md"), "Synthetic proof inventory.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"4":["proof.md"]}}
                """);
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Identities", "Equalities.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Identities", "One.\nTwo.\nThree.");
        ClaimDesk.propose(book, id, 1, profile, List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "One.", "无", "正文第 1 行", "Example.first"),
                new ClaimDesk.Row("V1C2", List.of(2), "Two.", "无", "正文第 2 行", "Example.second"),
                new ClaimDesk.Row("V1C3", List.of(3), "Three.", "无", "正文第 3 行", "Example.third")));
        String revision = Stage.revisionOf(book, id);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var first = ResearchRun.start(id, 4).dispatch(revision, policy);
        var report = StepReport.unverified(revision, "缺少证明。");
        var run = first.finish(first.pending().id(), report).dispatch(revision, policy);
        book.saveRun(id, run);
        var context = new Stage.Context(book, home, profile, run, 1, 70, revision);
        var stage = new ProofStage();
        var key = Pattern.compile("清单码 ([0-9a-f]{16})，start=1").matcher(stage.context(context));
        assertTrue(key.find());
        var data = JSON.createObjectNode();
        data.putArray("claims");
        var items = data.putObject("proofBatch").put("key", key.group(1)).put("start", 1).putArray("items");
        items.addObject().put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        items.addObject().put("statement", "(n : Nat) (h : n = 0) : Prod.fst (MathCoreV1.fib n) = 0")
                .put("proof", "rw [h]\nrfl");
        assertTrue(stage.apply(context, new Stage.Answer(data, "reply", false), null).receipts().isEmpty());
        book.saveRun(id, run.finish(run.pending().id(), report));
        draft = ProofCorrection.open(book, id, 1, home, profile);

        room = new ResearchSession(home, profile, false);
        room.nativeEditor();
        room.editor = (caption, text, confirm) -> {
            title = caption;
            initial = text;
            room.form.request(caption, text, confirm);
        };
        press("library");
        press("book_0");
        press("research_record");
        press("assistants");
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (previousRoot == null) System.clearProperty(NATIVE);
        else System.setProperty(NATIVE, previousRoot);
    }

    private void press(String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
    }

    private void start(String id) {
        var button = control(id);
        assertTrue(button.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press(id));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
    }

    private void settle() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private void click(String id) throws InterruptedException {
        start(id);
        settle();
    }

    private void submit(String value) throws InterruptedException {
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(value);
        click("form_confirm");
    }

    @Test void choosingAPrefixOnlyPreviewsItAndEditedTextCannotRun() throws Exception {
        assertFalse(room.supportsCommand(TRIAL));
        var canvas = new StudioCanvas();
        canvas.paint(room);
        var trial = canvas.find(TRIAL);
        var correction = canvas.find(StudioProofCorrection.BUTTON);
        var left = canvas.find("helper_claims");
        var right = canvas.find("edit_claims");
        assertEquals(left.y(), trial.y());
        assertEquals(correction.w(), trial.w());
        assertTrue(left.x() + left.w() < trial.x() && trial.x() + trial.w() < correction.x());
        assertTrue(correction.x() + correction.w() < right.x());

        click(TRIAL);
        assertEquals("2", initial);
        submit("0");
        assertTrue(title.contains("项数无效"));
        int selectorY = control("form_confirm").path("y").asInt();
        byte[] masked = room.screenshot();
        submit("1");
        assertTrue(initial.startsWith(draft.trialPreview(1)));
        assertTrue(initial.contains("Example.first") && !initial.contains("Example.second"));
        assertTrue(title.contains("本机非隔离") && title.contains("前 1 项") && title.contains("不核定、不改稿、不外发"));
        assertTrue(Math.abs(control("form_confirm").path("y").asInt() - selectorY) > 46);
        assertArrayEquals(masked, room.screenshot());
        assertFalse(room.state().toString().contains("Example.first"));
        click("form_cancel");
        assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
        assertTrue(room.report.isEmpty());
        click(TRIAL);
        click("form_confirm");
        // A repeated keyboard event before the first frame cannot authorize a local process.
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        assertTrue(room.progress.isEmpty());
        assertTrue(room.report.contains("未试编"), room.report);
        press("report_close");
        click(TRIAL);
        click("form_confirm");
        assertEquals(draft.trialPreview(2), initial);
        assertTrue(initial.contains("MathCoreV1") && initial.contains("Example.second"));
        submit(initial.replace("rfl", "simp"));
        assertEquals(ResearchSession.Screen.REPORT, room.screen);
        assertTrue(room.report.contains("预览") && room.report.contains("未试编"), room.report);
        assertFalse(room.hasHelper());
    }

    @Test void aConcurrentChangeEvenOutsideThePreviewedPrefixInvalidatesApproval() throws Exception {
        click(TRIAL);
        submit("1");
        assertTrue(initial.startsWith(draft.trialPreview(1)));
        draft.save(2, draft.template(2).replace("rfl", "simp"));
        click("form_confirm");
        assertEquals(ResearchSession.Screen.REPORT, room.screen);
        assertTrue(room.report.contains("重新预览"), room.report);
        assertTrue(room.privateDraftReport());
        assertFalse(room.hasHelper());
        press("report_close");
        assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
        assertTrue(room.report.isEmpty());
    }

    @Test void aMissingToolchainProducesAPrivateReportAndLateResultsStayOffOtherScreens() throws Exception {
        var before = room.notebook.run(room.paper.id());
        click(TRIAL);
        click("form_confirm");
        byte[] masked = room.screenshot();
        start("form_confirm");
        assertTrue(room.state().path("busy").asBoolean());
        settle();
        assertEquals(ResearchSession.Screen.REPORT, room.screen);
        assertEquals(StudioProofCorrection.RESULT, room.reportTitle);
        assertTrue(room.report.contains("未试编"), room.report);
        assertTrue(room.privateDraftReport());
        assertArrayEquals(masked, room.screenshot());
        assertFalse(room.hasHelper());
        assertEquals(before, room.notebook.run(room.paper.id()));
        assertTrue(ClaimDesk.reviewed(room.notebook, room.paper.id(), 1, room.profile).isEmpty());
        assertEquals(draft.trialPreview(2), initial);
        press("report_close");

        var other = room.notebook.start(room.notebook.topics().add("Other", "Another question.").id(), "stable");
        room.notebook.saveDraft(other.id(), "Other", "A different paper.");
        click(TRIAL);
        click("form_confirm");
        start("form_confirm");
        press("library");
        press(room.papers.getFirst().id().equals(other.id()) ? "book_0" : "book_1");
        press("research_record");
        press("assistants");
        settle();
        assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
        assertEquals(other.id(), room.paper.id());
        assertTrue(room.report.isEmpty());
    }
}
