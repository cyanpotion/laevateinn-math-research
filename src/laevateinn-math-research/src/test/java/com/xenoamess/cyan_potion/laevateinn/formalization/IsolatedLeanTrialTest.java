package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IsolatedLeanTrialTest {
    private static final String SOURCE = """
            import Init
            private theorem helper (n : Nat) : n = n := by rfl

            theorem Trial.original
                (n : Nat) :
                n = n := by
              have h := helper n
              exact h
            """;
    private static final String ERROR = """
            {"fileName":"lean/Solution.lean","pos":{"line":8},"severity":"error","data":"PrivateDiagnostic"}
            """;

    @Test void untrustedTextCannotReplaceTheHostStatusOrEscapeThroughDiagnostics() {
        String failed = IsolatedLeanTrial.describe(SOURCE, "exit=1\n");
        assertTrue(failed.contains("返回 1"));
        String hint = IsolatedLeanTrial.describe(SOURCE, "exit=1\n" + ERROR);
        assertTrue(hint.contains("第 8 行"));
        assertFalse(hint.contains("PrivateDiagnostic"));
        for (String body : List.of("exit=0\n", "PrivateDiagnostic", ERROR.replace("8", "9"),
                ERROR.replace("8", "0"), ERROR.replace("8", "\"1\""), ERROR.replace("8", "1,\"line\":2"),
                ERROR.replace("lean/Solution.lean", "PrivatePath"), ERROR.replace("error", "warning"))) {
            assertEquals(failed, IsolatedLeanTrial.describe(SOURCE, "exit=1\n" + body));
        }
        for (String prefix : List.of("exit=-1 timeout", "exit=-1 timeout truncated", "exit=0 truncated",
                "exit=1 truncated", "unavailable", "exit=10")) {
            assertTrue(IsolatedLeanTrial.describe(SOURCE, prefix + "\nexit=0\n" + ERROR).contains("未能完成"));
        }
        String zero = IsolatedLeanTrial.describe(SOURCE, "exit=0\n" + ERROR);
        assertTrue(zero.contains("警告"));
        assertFalse(zero.contains("PrivateDiagnostic"));
    }

    @Test void invalidSourceAndUnresolvedOrUnsupportedLocksStopBeforeOpeningAWorkspace(@TempDir Path paper)
            throws Exception {
        for (String text : List.of("", "  ", "\0", "\ud800")) {
            assertTrue(IsolatedLeanTrial.compile(paper, text).contains("UTF-8"));
        }
        assertTrue(IsolatedLeanTrial.compile(paper, "字".repeat(350000)).contains("版本锁"));
        assertTrue(IsolatedLeanTrial.compile(paper, SOURCE).contains("版本锁"));
        LeanToolchains.lock(paper, "4.29.0");
        assertTrue(IsolatedLeanTrial.compile(paper, SOURCE).contains("版本锁"));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> IsolatedLeanTrial.compile(paper, SOURCE));
        } finally {
            Thread.interrupted();
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void realTrialsUseFreshSandboxesAndLeaveNoEvidence(@TempDir Path root) throws Exception {
        Path paper = Files.createDirectory(root.resolve("paper"));
        Path scratch = Files.createDirectory(root.resolve("scratch"));
        LeanToolchains.lock(paper, "4.37.1");
        Path installed = Files.writeString(paper.resolve("lean/Solution.lean"), "This is not the trial source.");
        String previous = System.setProperty("java.io.tmpdir", scratch.toString());
        try {
            String result = IsolatedLeanTrial.compile(paper, SOURCE);
            assertTrue(result.contains("退出码 0"), result);
            assertTrue(result.contains("未运行 Comparator"));
            assertTrue(result.contains("不产生核定或通过记录"));
            String failed = IsolatedLeanTrial.compile(paper, SOURCE.replace("exact h", "exact True.intro"));
            assertTrue(failed.contains("第 8 行"), failed);
            assertFalse(failed.contains("Trial.original"));
            assertFalse(failed.contains("True.intro"));
            assertEquals("This is not the trial source.", Files.readString(installed));
            assertFalse(Files.exists(paper.resolve("research")));
            try (var files = Files.list(scratch)) { assertEquals(0, files.count()); }
            try (var files = Files.walk(paper)) {
                assertEquals(2, files.filter(Files::isRegularFile).count());
            }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }
}
