package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofCorrection;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.StudioProofCorrection.BUTTON;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

@Timeout(60)
final class StudioProofCorrectionTest {
    @TempDir Path home;
    private record Form(String title, String text) { }
    private final ArrayDeque<Form> forms = new ArrayDeque<>();

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void startClick(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
        assertTrue(control.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press(room, id));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertTrue(room.input("ui_click", at).path("ok").asBoolean());
    }

    private static void settle(ResearchSession room) throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private static void click(ResearchSession room, String id) throws InterruptedException {
        startClick(room, id);
        settle(room);
    }

    private static void submit(ResearchSession room, String text) throws InterruptedException {
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(text);
        click(room, "form_confirm");
    }

    private static boolean offersDeclarationEdit(ResearchSession room) {
        return room.state().path("controls").valueStream()
                .anyMatch(c -> "form_declaration".equals(c.path("id").asText()));
    }

    private void assistants(ResearchSession room) {
        room.nativeEditor();
        room.editor = (title, text, confirm) -> {
            forms.add(new Form(title, text));
            room.form.request(title, text, confirm);
        };
        press(room, "library");
        press(room, "book_0");
        press(room, "research_record");
        press(room, "assistants");
    }

    private String seed(Path profile) throws Exception {
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Identities", "Equalities.").id(), "stable").id();
        book.saveDraft(id, "Identities", "Claim A.\nClaim B.\nClaim C.");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("proof.md"), "Synthetic proof inventory.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"4":["proof.md"]}}
                """);
        String revision = Stage.revisionOf(book, id);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var first = ResearchRun.start(id, 4).dispatch(revision, policy);
        book.saveRun(id, first.finish(first.pending().id(), StepReport.unverified(revision, "缺少证明。")));
        return id;
    }

    private ProofCorrection batch(Path profile, String id) throws Exception {
        var book = new Notebook(home, profile);
        ClaimDesk.propose(book, id, 1, profile, List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "Claim A.", "无", "正文第 1 行", "Example.first"),
                new ClaimDesk.Row("V1C2", List.of(2), "Claim B.", "无", "正文第 2 行", "Example.second"),
                new ClaimDesk.Row("V1C3", List.of(3), "Claim C.", "无", "正文第 3 行", "Example.third")));
        String revision = Stage.revisionOf(book, id);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var report = StepReport.unverified(revision, "缺少证明。");
        var run = book.run(id).orElseThrow().dispatch(revision, policy);
        book.saveRun(id, run);
        var context = new Stage.Context(book, home, profile, run, 1, 70, revision);
        var stage = new ProofStage();
        var key = Pattern.compile("清单码 ([0-9a-f]{16})，start=1").matcher(stage.context(context));
        assertTrue(key.find());
        var data = JSON.createObjectNode();
        data.putArray("claims");
        var items = data.putObject("proofBatch").put("key", key.group(1)).put("start", 1).putArray("items");
        for (int i = 0; i < 2; i++) items.addObject().put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        var result = stage.apply(context, new Stage.Answer(data, "reply", false), null);
        assertTrue(result.receipts().isEmpty());
        book.saveRun(id, run.finish(run.pending().id(), report));
        return ProofCorrection.open(book, id, 1, home, profile);
    }

    @Test void nativeClaimEditorSavesAndReopensTheLastOfTenThousandLargeRows() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        for (int pass = 0; pass < 2; pass++) {
            try (var room = new ResearchSession(home, profile, false)) {
                room.nativeEditor();
                press(room, "library");
                press(room, "book_0");
                press(room, "research_record");
                press(room, "assistants");
                click(room, "edit_claims");
                String template = ClaimDesk.template(room.notebook, id, 1, home, profile);
                if (pass == 0) {
                    StringBuilder form = new StringBuilder();
                    template.lines().filter(line -> line.startsWith("#")).forEach(line -> form.append(line).append('\n'));
                    String fields = "｜1｜Claim A.｜" + "p".repeat(500) + "｜｜Proof 1｜Example.item";
                    for (int i = 1; i <= 10_001; i++) form.append('C').append(i).append(fields).append(i).append('\n');
                    assertTrue(form.length() > 5_000_000);
                    submit(room, form.toString());
                } else {
                    assertTrue(template.endsWith("Example.item10001\n"));
                    click(room, "form_jump");
                    room.chatText(Long.toString(template.lines().count()));
                    click(room, "form_go");
                    room.chatText("Reviewed");
                    click(room, "form_confirm");
                }
                var saved = ClaimDesk.template(room.notebook, id, 1, home, profile);
                assertEquals(10_001, saved.lines().filter(line -> !line.startsWith("#")).count());
                assertTrue(saved.contains((pass == 0 ? "\nC" : "\nReviewedC") + "10001｜1｜Claim A."));
                assertTrue(ClaimDesk.reviewed(room.notebook, id, 1, profile).isEmpty());
            }
        }
    }

    @Test void onlyTheNativeEditorCanCorrectOneProofAndRetryWithoutApprovingIt() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        var original = batch(profile, id);
        try (var room = new ResearchSession(home, profile, false)) {
            assistants(room);
            var before = room.notebook.run(id);
            assertFalse(room.supportsCommand(BUTTON));
            var canvas = new StudioCanvas();
            canvas.paint(room);
            var left = canvas.find("helper_claims");
            var middle = canvas.find(BUTTON);
            var right = canvas.find("edit_claims");
            assertEquals(left.y(), middle.y());
            assertEquals(right.y(), middle.y());
            assertTrue(left.x() + left.w() < middle.x() && middle.x() + middle.w() < right.x());
            click(room, BUTTON);
            assertEquals("2", forms.remove().text());
            byte[] masked = room.screenshot();
            click(room, "form_confirm");
            assertEquals(original.template(2), forms.remove().text());
            assertArrayEquals(masked, room.screenshot());
            assertFalse(room.state().toString().contains("Example.second"));
            String invalid = original.template(2).replace("Example.second", "Example.third");
            submit(room, invalid);
            var retry = forms.remove();
            assertEquals(invalid, retry.text());
            assertTrue(retry.title().contains("保留前两行"));
            String valid = original.template(2).replace("rfl", "simp");
            submit(room, valid);
            assertFalse(room.formOpen());
            assertTrue(room.message.contains("未验证") && room.message.contains("未外发"), room.message);
            assertFalse(room.hasHelper());
            var saved = ProofCorrection.open(room.notebook, id, 1, home, profile);
            assertEquals(original.template(1), saved.template(1));
            assertEquals(valid, saved.template(2));
            assertEquals(before, room.notebook.run(id));
            assertTrue(ClaimDesk.reviewed(room.notebook, id, 1, profile).isEmpty());
        }
    }

    @Test void optingInFixesAnIllTypedStatementAndPreservesTheFollowingProof() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        var initial = batch(profile, id);
        String wrong = "(w : Nat) : List.length (List.reverse w) = List.length w";
        initial.saveDeclaration(1, initial.declarationTemplate(1).replace("(n : Nat) : n = n", wrong));
        try (var room = new ResearchSession(home, profile, false)) {
            assistants(room);
            var before = room.notebook.run(id);
            var old = ProofCorrection.open(room.notebook, id, 1, home, profile);
            click(room, BUTTON);
            assertTrue(forms.remove().title().contains("默认只校对证明"));
            byte[] masked = room.screenshot();
            click(room, "form_declaration");
            submit(room, "3");
            assertTrue(forms.remove().title().contains("序号无效"));
            submit(room, "1");
            var form = forms.remove();
            assertEquals(old.declarationTemplate(1), form.text());
            assertTrue(form.title().contains("等价") && form.title().contains("依赖") && form.title().contains("不核定"));
            assertFalse(offersDeclarationEdit(room));
            assertArrayEquals(masked, room.screenshot());
            assertFalse(room.state().toString().contains("List.reverse"));

            String renamed = form.text().replace("Example.first", "Example.other");
            submit(room, renamed);
            var retry = forms.remove();
            assertEquals(renamed, retry.text());
            assertTrue(retry.title().contains("声明名"));
            String fixed = form.text().replace("w : Nat", "w : List Bool").replace("rfl", "rw [List.length_reverse]");
            submit(room, fixed);
            assertFalse(room.formOpen());
            assertTrue(room.message.contains("未核定") && room.message.contains("未外发"), room.message);
            assertFalse(room.hasHelper());
            var saved = ProofCorrection.open(room.notebook, id, 1, home, profile);
            assertEquals(fixed, saved.declarationTemplate(1));
            assertEquals(old.template(2), saved.template(2));
            assertFalse(saved.trialPreview(2).contains(wrong));
            assertEquals(before, room.notebook.run(id));
            assertTrue(ClaimDesk.reviewed(room.notebook, id, 1, profile).isEmpty());
        }
    }

    @Test void aCancelledChoiceCannotFollowThePlayerIntoAnotherForm() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        var original = batch(profile, id);
        try (var room = new ResearchSession(home, profile, false)) {
            assistants(room);
            click(room, BUTTON);
            forms.remove();
            click(room, "form_declaration");
            click(room, "form_cancel");
            click(room, StudioProofCorrection.TRIAL);
            forms.remove();
            assertFalse(offersDeclarationEdit(room));
            click(room, "form_cancel");
            for (int toggles : List.of(0, 2)) {
                click(room, BUTTON);
                forms.remove();
                for (int i = 0; i < toggles; i++) click(room, "form_declaration");
                click(room, "form_confirm");
                assertEquals(original.template(2), forms.remove().text());
                assertFalse(offersDeclarationEdit(room));
                click(room, "form_cancel");
            }
        }
    }

    @Test void aStaleDraftCanBeCopiedButNeverOverwriteAnotherCorrection() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        var other = batch(profile, id);
        try (var room = new ResearchSession(home, profile, false)) {
            assistants(room);
            click(room, BUTTON);
            forms.remove();
            submit(room, "3");
            assertTrue(forms.remove().title().contains("序号无效"));
            submit(room, "1");
            assertEquals(other.template(1), forms.remove().text());
            String changed = other.template(1).replace("rfl", "simp");
            other.save(1, changed);
            String local = other.template(1).replace("rfl", "exact Eq.refl n");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText(local);
            startClick(room, "form_confirm");
            // The worker only posts its result. Until the next tick the originating page must still own the edit.
            assertTrue(room.state().path("busy").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> press(room, "library"));
            for (String key : List.of("ALT+3", "ESCAPE")) room.input("ui_key", JSON.createObjectNode().put("key", key));
            var library = new StudioCanvas();
            library.paint(room);
            var control = library.find("library");
            room.input("ui_click", JSON.createObjectNode().put("x", control.x() + control.w() / 2)
                    .put("y", control.y() + control.h() / 2));
            assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
            settle(room);
            var copy = forms.remove();
            assertTrue(copy.title().contains("仅供复制") && copy.title().contains("重新打开"));
            assertEquals(local, copy.text());
            click(room, "form_confirm");
            assertFalse(room.formOpen());
            assertEquals(changed, ProofCorrection.open(room.notebook, id, 1, home, profile).template(1));
            press(room, "library");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
        }
    }

    @Test void noDraftExplainsWhereToLookAndPendingOrUnknownRequestsHaveNoControl() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        try (var room = new ResearchSession(home, profile, false)) {
            assistants(room);
            click(room, BUTTON);
            assertTrue(forms.isEmpty());
            assertTrue(room.message.contains("整理结论"), room.message);
        }
        var book = new Notebook(home, profile);
        var sent = book.run(id).orElseThrow().dispatch("v1", "policy");
        for (var run : List.of(sent, sent.uncertain(sent.pending().id()).pause())) {
            book.saveRun(id, run);
            try (var room = new ResearchSession(home, profile, false)) {
                assistants(room);
                assertFalse(room.state().path("controls").valueStream()
                        .anyMatch(c -> BUTTON.equals(c.path("id").asText())));
            }
        }
    }

    @Test void onlyTheLatestEditionOffersTheExtraButtonAlongsidePreviousReview() throws Exception {
        Path profile = home.resolve("profile");
        String id = seed(profile);
        new Notebook(home, profile).saveDraft(id, "Identities", "Revised claim.");
        try (var room = new ResearchSession(home, profile, false)) {
            assistants(room);
            assertEquals(2, room.edition);
            var canvas = new StudioCanvas();
            canvas.paint(room);
            var review = canvas.find("edit_" + StudioAssistantActions.PREVIOUS_REVIEW);
            assertEquals(review.x(), canvas.find(BUTTON).x());
            assertEquals(review.w(), canvas.find(BUTTON).w());
            press(room, "library");
            press(room, "book_0");
            press(room, "reader");
            press(room, "older");
            assertEquals(ResearchSession.Screen.READER, room.screen);
            assertEquals(1, room.edition);
            press(room, "paper_tools");
            press(room, "research_record");
            press(room, "assistants");
            assertEquals(1, room.edition);
            canvas.paint(room);
            assertNull(canvas.find(BUTTON));
        }
    }
}
