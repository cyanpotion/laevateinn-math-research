package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Independent process trees, each with its own pipes, grant checks and termination handle. */
record AuthorCommands(WorkspaceSession.Launcher launcher, PaperWorkspace.Cleanup cleanup) implements AutoCloseable {
    static AuthorCommands create(Path root, NetworkProxy network, Path leanBin) throws IOException {
        var env = AuthorEnvironment.build(root, network, leanBin);
        var identity = RecoveryFiles.fileKey(root);
        var sessions = new HashSet<WorkspaceSession>();
        // The workspace serializes start and close. Each OS owner continues to host exactly one job.
        return new AuthorCommands((command, timeout, max, valid) -> {
            if (!valid.getAsBoolean() || !identity.equals(RecoveryFiles.fileKey(root))) throw new IOException();
            boolean windows = java.io.File.separatorChar == '\\';
            CommandScript script = windows ? null : CommandScript.linux(root, command);
            WorkspaceSession child;
            try {
                child = windows ? WindowsResearchProcess.author(root, env).start(command, timeout, max, valid)
                        : LinuxAuthorProcess.author(root, env).start(script.invocation(), timeout, max, valid);
            } catch (IOException | InterruptedException | RuntimeException | Error failure) {
                if (script != null) {
                    try { script.close(); }
                    catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                }
                throw failure;
            }
            var session = new WorkspaceSession() {
                @Override public void write(String text) throws IOException { child.write(text); }
                @Override public void endInput() throws IOException { child.endInput(); }
                @Override public Update read(int wait) throws IOException, InterruptedException { return child.read(wait); }
                @Override public boolean done() { return child.done(); }
                @Override public void close() throws IOException {
                    child.close();
                    if (script != null) script.close();
                    sessions.remove(this);
                }
            };
            sessions.add(session);
            return session;
        }, () -> WorkspaceSession.closeAll(List.copyOf(sessions)));
    }

    // Give run_shell the same revocation checks as exec_command, even while no output arrives.
    String run(String command, int outputBudget, BooleanSupplier valid) throws IOException, InterruptedException {
        try (var session = launcher.start(command, 0, outputBudget, valid)) {
            session.endInput();
            var output = new StringBuilder();
            for (;;) {
                var frame = session.read(1000);
                output.append(frame.output());
                if (frame.exitCode() == null) continue;
                if (frame.truncated()) output.setLength(output.lastIndexOf("\n") + 1);
                return "exit=" + frame.exitCode() + (frame.timedOut() ? " timeout" : "")
                        + (frame.truncated() ? " truncated" : "") + "\n" + output;
            }
        }
    }

    @Override public void close() throws IOException { cleanup.close(); }
}
