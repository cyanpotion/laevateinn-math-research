package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic Lean process for transport tests. The workspace owns the real patch and session ID. */
public final class TrialProcess implements WorkspaceSession {
    private int reads;
    private boolean started, ended, closed;

    public PaperWorkspace open(Path root, String input) throws IOException {
        return PaperWorkspace.initialize(root, input, "", () -> true, command -> {
            assertEquals("lean --version", command);
            String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
            return "exit=0\nLean (version " + version + ", synthetic)";
        }, () -> {}, (command, timeout, max, valid) -> {
            assertFalse(started);
            assertEquals("lean lean/Solution.lean", command);
            started = true;
            return this;
        });
    }

    @Override public void write(String input) { fail("A trial cannot accept input"); }
    @Override public void endInput() { ended = true; }
    @Override public boolean done() { return reads == 3; }
    @Override public void close() { assertFalse(closed); closed = true; }

    @Override public Update read(int waitMillis) {
        assertTrue(started && ended && !closed);
        return switch (++reads) {
            case 1, 2 -> new Update("", null, false, false);
            case 3 -> new Update("", 0, false, false);
            default -> fail("Extra trial poll");
        };
    }

    public void verify() {
        assertEquals(3, reads);
        assertTrue(closed);
    }
}
