package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** One command in the isolated coordinator copy. No handle is shared across requests. */
interface WorkspaceSession extends AutoCloseable {
    @FunctionalInterface
    interface Launcher {
        WorkspaceSession start(String command, int timeoutMillis, int maxOutputBytes, BooleanSupplier valid)
                throws IOException, InterruptedException;
    }

    /** A null exit code means output is still pending. A final frame includes any remaining output. */
    record Update(String output, Integer exitCode, boolean timedOut, boolean truncated) {
        @Override public String toString() { return "Workspace command update"; }
    }

    /** Queue UTF-8 input in order, without implicitly sending a line ending. */
    void write(String text) throws IOException;
    void endInput() throws IOException;
    Update read(int waitMillis) throws IOException, InterruptedException;
    boolean done();

    /** A cleanup failure must not strand any of the other process trees. */
    static void closeAll(Iterable<? extends WorkspaceSession> children) throws IOException {
        IOException failure = null;
        for (var child : children) {
            try { child.close(); }
            catch (IOException problem) {
                if (failure == null) failure = problem;
                else failure.addSuppressed(problem);
            }
        }
        if (failure != null) throw failure;
    }
    /** Stop the isolated process tree and wait for cleanup before releasing its workspace. */
    @Override void close() throws IOException;
}
