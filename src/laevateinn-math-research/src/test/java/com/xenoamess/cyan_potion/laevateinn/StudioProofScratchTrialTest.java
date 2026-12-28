package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.StudioProofCorrection.TRIAL;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(90)
@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class StudioProofScratchTrialTest {
    private static final boolean REAL_TRIAL = Boolean.getBoolean("laevateinn.test.leanWorkspace");
    private static final String SOLUTION = "theorem Private.identity (n : Nat) : n = n := by\r\n"
            + "  have h : n = n := by rfl\r\n  exact h\r\n";
    private static final ProofScratch.Draft FILES = new ProofScratch.Draft("", SOLUTION);
    @TempDir Path home;
    private ResearchSession room;
    private String id, owner, revision, title, shown;
    private ProofScratch scratch;

    @BeforeEach void open() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        // By default exercise the unsupported pin refusal without invoking any external program.
        String pin = REAL_TRIAL ? "leanprover/lean4:v4.37.1" : "leanprover/lean4:v4.29.0";
        id = book.start(book.topics().add("Identity", "Reflexivity.").id(), pin).id();
        book.saveDraft(id, "Identity", "Theorem 1. Each number equals itself.");
        book.saveRun(id, ResearchRun.start(id, 4).instruct("all", "核对恒等式。"));
        revision = Stage.revisionOf(book, id);
        var advisor = SyntheticAdvisor.open(home, profile, (_, _) -> fail("No browser"));
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("本机合成账号"));
        assertTrue(advisor.followPriority());
        owner = advisor.selectedAccount().orElseThrow().toString();
        scratch = new ProofScratch(profile, id, revision, owner, book.harness(id).orElseThrow().name());
        room.nativeEditor();
        room.editor = (caption, text, confirm) -> {
            title = caption;
            shown = text;
            room.form.request(caption, text, confirm);
        };
        for (String button : List.of("library", "book_0", "research_record", "assistants")) press(button);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void press(String button) {
        room.execute("press", JSON.createObjectNode().put("id", button));
    }

    private void preview() throws Exception {
        var button = room.state().path("controls").valueStream().filter(c -> TRIAL.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(room.screen + " " + room.message));
        assertTrue(button.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean());
        settle();
    }

    private void settle() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private void confirm() {
        assertFalse(room.state().toString().contains("Private.identity"));
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
    }

    @Test void previewsOnlyTheLocalSolutionAndNeverInstallsOrVerifiesIt() throws Exception {
        scratch.save(FILES);
        var before = room.notebook.run(id);
        var solution = room.paper.directory().resolve("lean/Solution.lean");
        assertFalse(Files.exists(solution));
        preview();
        assertEquals(SOLUTION, shown);
        assertTrue(title.contains("本机隔离") && title.contains("不核定、不改稿、不外发"));
        assertTrue(room.report.isEmpty());
        confirm();
        assertTrue(room.progress.contains("隔离副本"));
        settle();
        assertTrue(room.report.contains("隔离试编") && room.report.contains(REAL_TRIAL ? "退出码 0" : "版本锁"), room.report);
        if (REAL_TRIAL) assertTrue(room.report.contains("未运行 Comparator"));
        assertTrue(room.privateDraftReport());
        assertFalse(room.hasHelper() || room.report.contains("Private.identity"));
        assertEquals(before, room.notebook.run(id));
        assertEquals(FILES, scratch.load().orElseThrow());
        assertFalse(Files.exists(solution));
        assertTrue(ClaimDesk.reviewed(room.notebook, id, 1, room.profile).isEmpty());
    }

    @Test void staleEditorsAndChangedAccountsCannotAuthorizeTheTrial() throws Exception {
        scratch.save(FILES);
        preview();
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        assertTrue(room.report.contains("未试编"));
        press("report_close");

        preview();
        room.chatText("x");
        confirm();
        assertTrue(room.report.contains("未试编"));
        assertEquals(FILES, scratch.load().orElseThrow());
        press("report_close");

        preview();
        scratch.save(new ProofScratch.Draft("-- changed\n", SOLUTION));
        confirm();
        settle();
        assertTrue(room.report.contains("重新预览"), room.report);
        press("report_close");

        preview();
        var other = room.advisor.addAccount("另一个合成账号");
        room.advisor.login(other);
        room.advisor.moveAccount(other, 0);
        assertTrue(room.advisor.followPriority());
        confirm();
        settle();
        assertTrue(room.report.contains("未试编"), room.report);
    }

    @Test void foreignSourcesLeaveTheBatchFlowAloneAndChallengeAloneCannotCompile() throws Exception {
        for (var foreign : List.of(new ProofScratch(room.profile, id + "-other", revision, owner, "CODEX"),
                new ProofScratch(room.profile, id, revision + "-old", owner, "CODEX"),
                new ProofScratch(room.profile, id, revision, UUID.randomUUID().toString(), "CODEX"),
                new ProofScratch(room.profile, id, revision, owner, "DIRECT"))) foreign.save(FILES);
        preview();
        assertNull(shown);
        assertTrue(room.report.contains("分批证明"), room.report);
        press("report_close");
        scratch.save(new ProofScratch.Draft("-- independent challenge\n", ""));
        preview();
        assertNull(shown);
        assertTrue(room.report.contains("还没有 Solution.lean"), room.report);
    }
}
