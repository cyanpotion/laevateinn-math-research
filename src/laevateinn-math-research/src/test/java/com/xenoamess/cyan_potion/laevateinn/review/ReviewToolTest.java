package com.xenoamess.cyan_potion.laevateinn.review;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewToolTest {
    private static final Path PUBLIC = Path.of("math_research_public");

    @Test
    void invalidOverrideNeverFallsBackOrRevealsPrivatePaths(@TempDir Path temp) throws IOException {
        String executable = File.separatorChar == '\\' ? "python.exe" : "python3";
        Path candidate = Files.writeString(temp.resolve(executable), "selection fixture only");
        if (!Files.isExecutable(candidate)) assertTrue(candidate.toFile().setExecutable(true));
        String search = "bad\0path" + File.pathSeparator + temp;
        assertEquals(candidate, ReviewTool.python("", search));
        for (String bad : new String[]{"relative", "bad\0path", temp.toString(), temp.resolve("missing").toString()}) {
            var failure = assertThrows(IOException.class, () -> ReviewTool.python(bad, search));
            assertTrue(failure.getMessage().contains("-Dlaevateinn.python"));
            assertFalse(failure.getMessage().contains(bad));
        }
    }

    @Test
    void removedAfterSnapshotReportsOnlyThePublicRelativeName(@TempDir Path temp) throws IOException {
        var snapshot = new RuleLoader(PUBLIC).snapshot(5, RuleLoader.Role.INDEPENDENT);
        var input = new ReviewScorer.Input("paper", "r", "one", "baseline", Map.of(), Map.of(), null);
        var failure = assertThrows(IOException.class, () -> ReviewTool.run(temp, snapshot, input, null));
        assertTrue(failure.getMessage().contains(ReviewTool.SCRIPT));
        assertFalse(failure.getMessage().contains(temp.toString()));
    }

    private Process child(String code) throws IOException {
        Path interpreter = ReviewTool.python(System.getProperty("laevateinn.python", ""), System.getenv("PATH"));
        return new ProcessBuilder(interpreter.toString(), "-I", "-S", "-B", "-c", code)
                .directory(Path.of(System.getProperty("java.io.tmpdir")).toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    @Test
    void interruptedExchangeReapsChildAndPreservesInterrupt() throws IOException {
        Process child = child("import time; time.sleep(30)");
        try {
            Thread.currentThread().interrupt();
            var error = assertThrows(IOException.class, () -> ReviewTool.exchange(child, new byte[0], 30_000));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(error.getMessage().contains("已中断"));
            assertFalse(child.isAlive());
        } finally {
            Thread.interrupted();
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void timedOutExchangeCleansUpEvenWithBlockedInput() throws IOException {
        Process child = child("import time; time.sleep(30)");
        try {
            var error = assertThrows(IOException.class, () -> ReviewTool.exchange(child, new byte[256 * 1024], 100));
            assertTrue(error.getMessage().contains("超时"));
            assertFalse(child.isAlive());
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void diagnosticReportsExitCodeWithoutForwardingInterpreterOutput() throws IOException {
        Process child = child("import sys; sys.stdin.read(); print('private'); sys.exit(12)");
        var error = assertThrows(IOException.class, () -> ReviewTool.exchange(child, new byte[0], 10_000));
        assertTrue(error.getMessage().contains("退出码 12"));
        assertFalse(error.getMessage().contains("private"));
        assertFalse(child.isAlive());
    }
}
