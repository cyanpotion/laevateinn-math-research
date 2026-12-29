package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/** One live process tree per author turn. Its lifetime is independent of the paper directory. */
record AuthorCommands(WorkspaceSession.Launcher launcher, PaperWorkspace.Cleanup cleanup) implements AutoCloseable {
    static AuthorCommands create(Path root, NetworkProxy network, Path leanBin) throws IOException {
        var env = AuthorEnvironment.build(root, network, leanBin);
        if (java.io.File.separatorChar == '\\') {
            var process = WindowsResearchProcess.author(root, env);
            return new AuthorCommands(process::start, process::close);
        }
        var process = LinuxAuthorProcess.author(root, env);
        return new AuthorCommands(process::start, process::close);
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
