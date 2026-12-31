package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceCommandsTest {
    @TempDir Path root;
    private ResearchTools grant;
    private int starts;
    private String command;
    private final Stub child = new Stub();
    private static final String TRIAL = "apply_patch_and_check";
    private static final String SOLUTION = "theorem p : True := by trivial";

    private static final class Stub implements WorkspaceSession {
        final ArrayDeque<Update> replies = new ArrayDeque<>();
        String input = "";
        boolean ended;
        boolean closed;
        int waitMillis;
        boolean interrupt;
        @Override public void write(String chars) { input += chars; }
        @Override public void endInput() { ended = true; }
        @Override public Update read(int wait) throws InterruptedException {
            waitMillis = wait;
            if (interrupt) throw new InterruptedException();
            return replies.remove();
        }
        @Override public boolean done() { return replies.isEmpty(); }
        @Override public void close() { assertFalse(closed); closed = true; }
    }

    private PaperWorkspace open() throws Exception {
        var work = PaperWorkspace.initialize(root, "task", "", () -> true,
                cmd -> fail("concurrent shell"), () -> assertTrue(child.closed || starts == 0),
                (cmd, timeout, max, valid) -> { starts++; command = cmd; return child; });
        grant = work.tools();
        return work;
    }

    private static ObjectNode args() { return JsonNodeFactory.instance.objectNode(); }
    private String call(String name, ObjectNode args) throws Exception {
        return grant.call(UUID.randomUUID().toString(), name, args);
    }

    private String start() throws Exception {
        String text = call("exec_command", args().put("cmd", "calculate").putNull("yield_time_ms"));
        assertTrue(text.startsWith("session_id="));
        return text.lines().findFirst().orElseThrow().substring("session_id=".length());
    }

    private static ObjectNode poll(String id) {
        return args().put("session_id", id).put("chars", "").put("yield_time_ms", 0).putNull("end_input");
    }

    private static ObjectNode patch() {
        return args().put("patch", "*** Begin Patch\n*** Add File: lean/Solution.lean\n+" + SOLUTION
                + "\n*** End Patch");
    }

    private String beginTrial(PaperWorkspace work) throws Exception {
        grant = work.tools(true, true);
        String output = grant.call("trial", TRIAL, patch());
        assertTrue(output.startsWith("patched\nsession_id="), output);
        assertEquals("lean lean/Solution.lean", command);
        assertTrue(child.ended);
        assertFalse(child.closed);
        assertEquals(10_000, child.waitMillis);
        return UUID.fromString(output.lines().skip(1).findFirst().orElseThrow().substring("session_id=".length())).toString();
    }

    @Test void longTrialYieldsOnceThenPollsTheSameProcessWithoutReapplyingThePatch() throws Exception {
        child.replies.add(new WorkspaceSession.Update("", null, false, false));
        child.replies.add(new WorkspaceSession.Update("Solution.lean:1: type mis", null, false, false));
        child.replies.add(new WorkspaceSession.Update("match", 1, false, false));
        try (var work = open()) {
            String id = beginTrial(work);
            assertThrows(IOException.class, () -> grant.call("trial", TRIAL, patch()));
            assertTrue(call(TRIAL, patch()).contains("占用"));
            assertTrue(call("read_file", args().put("path", "lean/Solution.lean")).contains("占用"));
            assertTrue(call("write_stdin", poll(id).put("chars", "unexpected")).contains("已关闭"));
            assertEquals("session_id=" + id + "\n", call("write_stdin", poll(id).put("yield_time_ms", 30_000)));
            assertEquals(30_000, child.waitMillis);
            assertEquals("exit=1\nSolution.lean:1: type mismatch", call("write_stdin", poll(id)));
            assertTrue(child.closed);
            assertTrue(call("write_stdin", poll(id)).contains("无效"));
            assertEquals(SOLUTION, work.draft().solution().strip());
            assertEquals(1, starts);
        }
    }

    @Test void quickTrialReturnsTheFinalStatusWithoutAHandle() throws Exception {
        child.replies.add(new WorkspaceSession.Update("", 0, false, false));
        try (var work = open()) {
            grant = work.tools(true, true);
            assertEquals("patched\nexit=0\n", call(TRIAL, patch()));
            assertTrue(child.ended && child.closed);
            assertEquals(SOLUTION, work.draft().solution().strip());
        }
    }

    @Test void cancellingATrialRetainsTheAppliedPatchAndHidesPartialPrivateOutput() throws Exception {
        child.replies.add(new WorkspaceSession.Update("C:", null, false, false));
        child.replies.add(new WorkspaceSession.Update("\\private\\draft\n", null, false, false));
        try (var work = open()) {
            String id = beginTrial(work);
            var result = call("write_stdin", poll(id));
            assertTrue(result.contains("未回传"));
            assertFalse(result.contains("private"));
            assertEquals("stopped", call("stop_command", args().put("session_id", id)));
            assertTrue(child.closed);
            assertEquals(SOLUTION, work.draft().solution().strip());
        }
    }

    @Test void collectingAnUnfinishedTrialClosesTheChildBeforeReadingTheDraft() throws Exception {
        child.replies.add(new WorkspaceSession.Update("", null, false, false));
        try (var work = open()) {
            String id = beginTrial(work);
            assertEquals(SOLUTION, work.draft().solution().strip());
            assertTrue(child.closed);
            assertTrue(call("write_stdin", poll(id)).contains("无效"));
        }
    }

    @Test void interruptionWhileWaitingForTheFirstFrameStopsTheTrialWithoutRepeatingTheEdit() throws Exception {
        child.interrupt = true;
        try (var work = open()) {
            grant = work.tools(true, true);
            assertThrows(InterruptedException.class, () -> grant.call("interrupted", TRIAL, patch()));
            assertTrue(child.closed);
            assertThrows(IOException.class, () -> grant.call("interrupted", TRIAL, patch()));
            assertEquals(1, starts);
            assertEquals(SOLUTION, Files.readString(root.resolve("lean/Solution.lean")).strip());
        }
    }

    @Test void separatedFramesNeverExposeHalfACredentialOrAPrivatePath() throws Exception {
        child.replies.add(new WorkspaceSession.Update("ready\r\nC:", null, false, false));
        child.replies.add(new WorkspaceSession.Update("\\private\\draft\n", null, false, false));
        child.replies.add(new WorkspaceSession.Update("remaining", 9, false, false));
        try (var ignored = open()) {
            var id = start();
            String warning = call("write_stdin", poll(id));
            assertTrue(warning.contains("未回传"));
            assertFalse(warning.contains("private"));
            String last = call("write_stdin", poll(id));
            assertTrue(last.startsWith("exit=9"));
            assertTrue(last.contains("remaining"));
            assertFalse(last.contains("private"));
            assertTrue(child.closed);
        }
    }

    @Test void noSideEffectsFromBadArgumentsOrAnotherOwner() throws Exception {
        try (var ignored = open()) {
            for (var args : List.of(args().put("cmd", "x").put("cwd", "path"),
                    args().put("cmd", "x").put("yield_time_ms", -1), args().put("cmd", "\u0000"),
                    args().put("cmd", "x").put("yield_time_ms", 1.2))) {
                assertTrue(call("exec_command", args).contains("参数"));
            }
            assertEquals(0, starts);
            child.replies.add(new WorkspaceSession.Update("", null, false, false));
            String id = start();
            assertTrue(call("write_stdin", poll("other").put("chars", "x")).contains("无效"));
            assertTrue(call("write_stdin", poll(id).put("chars", "x").put("end_input", "true")).contains("参数"));
            assertTrue(call("stop_command", args().put("session_id", "other")).contains("无效"));
            assertEquals("", child.input);
            assertFalse(child.closed);
        }
        assertTrue(child.closed);
    }

    @Test void fileAccessIsExclusiveAndOnlyResumesAfterTermination() throws Exception {
        child.replies.add(new WorkspaceSession.Update("ok\npar", null, false, false));
        child.replies.add(new WorkspaceSession.Update("tial\n", null, false, false));
        child.replies.add(new WorkspaceSession.Update("42", 0, false, false));
        try (var ignored = open()) {
            String id = start();
            var field = args().put("path", "request.txt");
            assertTrue(call("read_file", field).contains("占用"));
            assertTrue(call("run_shell", args().put("command", "echo")).contains("占用"));
            assertTrue(call("exec_command", args().put("cmd", "new")).contains("占用"));
            assertEquals(1, starts);
            var send = poll(id).put("chars", "17+25\n").put("end_input", true);
            assertEquals("session_id=" + id + "\npartial\n", call("write_stdin", send));
            assertTrue(child.ended);
            assertTrue(call("write_stdin", send).contains("已关闭"));
            assertEquals("17+25\n", child.input);
            assertEquals("exit=0\n42", call("write_stdin", poll(id)));
            assertTrue(child.closed);
            assertEquals("task", call("read_file", field));
            assertTrue(call("write_stdin", poll(id)).contains("无效"));
        }
    }

    @Test void collectionStopsTheWriterBeforeReading() throws Exception {
        child.replies.add(new WorkspaceSession.Update("", null, false, false));
        try (var work = open()) {
            work.restoreManuscript("draft");
            start();
            assertThrows(IOException.class, () -> work.restoreManuscript("racy"));
            assertEquals("draft", work.manuscript().orElseThrow());
            assertTrue(child.closed);
        }
    }

    @Test void truncatedOutputNeverLeaksTheLastFragment() throws Exception {
        child.replies.add(new WorkspaceSession.Update("complete\nunread", -1, true, true));
        try (var ignored = open()) {
            assertEquals("exit=-1 timeout truncated\ncomplete\n", call("exec_command", args().put("cmd", "test")));
        }
    }
}
