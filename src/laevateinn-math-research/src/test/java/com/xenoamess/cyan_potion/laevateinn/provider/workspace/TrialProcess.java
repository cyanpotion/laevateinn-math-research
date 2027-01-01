package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic Lean process for transport tests. The workspace owns the real patch and session ID. */
public final class TrialProcess implements WorkspaceSession {
    private int reads;
    private PaperWorkspace workspace;
    private boolean started, ended, closed;

    // The launcher injection in initialize() is for disposable workspaces. Keep the actual
    // persistent author grant, file handling, command archive and transport schemas.
    public void install(PaperWorkspace work) throws ReflectiveOperationException, IOException {
        workspace = work;
        var commands = PaperWorkspace.class.getDeclaredField("commands");
        commands.setAccessible(true);
        var original = (WorkspaceCommands) commands.get(work);
        assertFalse(original.active());
        var archive = WorkspaceCommands.class.getDeclaredField("archive");
        archive.setAccessible(true);
        var sink = (CommandTranscript.Archive) archive.get(original);
        assertNotNull(sink);
        original.close();
        commands.set(work, new WorkspaceCommands((command, timeout, max, valid) -> {
            assertFalse(started);
            if (command.equals("lean --version")) return new Version();
            assertEquals("lean lean/Solution.lean", command);
            started = true;
            return this;
        }, () -> true, sink));
    }

    private static final class Version implements WorkspaceSession {
        private boolean done;
        @Override public void write(String input) { fail("Unexpected input"); }
        @Override public void endInput() { }
        @Override public boolean done() { return done; }
        @Override public void close() { assertTrue(done); }
        @Override public Update read(int waitMillis) {
            assertFalse(done);
            done = true;
            String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
            return new Update("Lean (version " + version + ", synthetic)", 0, false, false);
        }
    }

    @Override public void write(String input) { fail("A trial cannot accept input"); }
    @Override public void endInput() { ended = true; }
    @Override public boolean done() { return reads == 3; }
    @Override public void close() { assertFalse(closed); closed = true; }

    @Override public Update read(int waitMillis) {
        assertTrue(started && ended && !closed);
        return switch (++reads) {
            case 1, 2 -> {
                // Release each long poll deterministically without sleeping through real deadlines.
                workspace.playerMessage();
                yield new Update("", null, false, false);
            }
            case 3 -> new Update("", 0, false, false);
            default -> fail("Extra trial poll");
        };
    }

    public void verify() {
        assertEquals(3, reads);
        assertTrue(closed);
    }
}
