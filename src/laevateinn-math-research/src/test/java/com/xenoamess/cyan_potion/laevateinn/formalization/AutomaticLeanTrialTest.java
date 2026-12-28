package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutomaticLeanTrialTest {
    private static final String SOURCE = "theorem Trial.identity (n : Nat) : n = n := by\n  rfl\n";
    private static final String WARNING = """
            {"fileName":"lean/Solution.lean","pos":{"line":2},"severity":"warning","data":"unused variable"}
            """;

    @Test void noVersionOrUnsupportedVersionIsReportedSeparatelyFromAnUncleanTrial(@TempDir Path paper)
            throws Exception {
        for (String invalid : List.of("", "\0", "\ud800", SOURCE)) {
            var result = AutomaticLeanTrial.check(paper, invalid);
            assertFalse(result.ran() || result.clean());
            OutboundMaterial.check(result.feedback(), true);
        }
        LeanToolchains.lock(paper, "4.29.0");
        var missing = AutomaticLeanTrial.check(paper, SOURCE);
        assertFalse(missing.ran() || missing.clean());
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> AutomaticLeanTrial.check(paper, SOURCE));
        } finally {
            Thread.interrupted();
        }
    }

    @Test void onlyCompleteHostStatusAndWellFormedEventsCanBeClean() {
        var good = AutomaticLeanTrial.assess(SOURCE, "exit=0\n" + WARNING);
        assertTrue(good.ran() && good.clean(), good.feedback());
        assertTrue(good.feedback().endsWith(WARNING));
        for (String report : List.of("exit=-1 timeout\n", "exit=0 truncated\n", "exit=0 timeout truncated\n",
                "exit=0", "exit=0\nexit=0\n", "exit=1\nexit=0\n", "exit=0\n{}", "exit=0\n" + WARNING.stripTrailing().substring(1),
                "exit=0\n" + WARNING.replace("warning", "error"), "exit=0\n" + WARNING.replace("2", "3"),
                "exit=0\n" + WARNING.replace("unused variable", "declaration uses sorry"),
                "exit=0\n" + WARNING.replace("unused variable", "unsolved goals"))) {
            var result = AutomaticLeanTrial.assess(SOURCE, report);
            assertTrue(result.ran());
            assertFalse(result.clean(), result.feedback());
        }
        var timeout = AutomaticLeanTrial.assess(SOURCE, "exit=-1 timeout truncated\n" + WARNING);
        assertTrue(timeout.feedback().contains("exit=-1 timeout=true truncated=true"));
        assertTrue(timeout.feedback().endsWith(WARNING));
    }

    @Test void noSilentExitCanClearAnExplicitPlaceholderOrAnEmptyProofFile() {
        for (String source : List.of("import Init\n", "-- theorem never attempted\n", "#exit\n" + SOURCE,
                SOURCE.replace("rfl", "sorry"), SOURCE.replace("rfl", "admit"), SOURCE.replace("rfl", "exact sorryAx _ _")))
            assertFalse(AutomaticLeanTrial.assess(source, "exit=0\n").clean());
        String output = WARNING.repeat(256);
        var complete = AutomaticLeanTrial.assess("-- no sorry\n" + SOURCE, "exit=0\n" + output);
        assertTrue(complete.clean());
        assertTrue(complete.feedback().endsWith(output));
    }

    @Test void privateLinesCannotHideTheHostStatusOrRemoveOtherDiagnostics() throws Exception {
        for (String text : List.of("C:\\\\test\\\\hidden", "/opt/private/hidden", "token=hidden", "Bearer hidden",
                "sk-hidden-1234567890", "\\u002fetc\\u002fhidden", "hidden@example.test")) {
            var secret = WARNING.replace("unused variable", text);
            var result = AutomaticLeanTrial.assess(SOURCE, "exit=0\n" + WARNING + secret + WARNING);
            assertFalse(result.clean());
            assertFalse(result.feedback().contains("hidden"), result.feedback());
            assertTrue(result.feedback().contains("exit=0"));
            assertEquals(2, result.feedback().lines().filter(row -> row.contains("unused variable")).count());
            assertFalse(result.toString().contains("unused variable"));
            OutboundMaterial.check(result.feedback(), true);
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void actualSolutionErrorAndExitZeroPlaceholderAreDistinctAndNeverInstalled(@TempDir Path root) throws Exception {
        Path paper = Files.createDirectory(root.resolve("paper"));
        Path scratch = Files.createDirectory(root.resolve("scratch"));
        LeanToolchains.lock(paper, "4.37.1");
        Path installed = Files.writeString(paper.resolve("lean/Solution.lean"), "unchanged");
        String previous = System.setProperty("java.io.tmpdir", scratch.toString());
        try {
            var correct = AutomaticLeanTrial.check(paper, SOURCE);
            assertTrue(correct.ran() && correct.clean(), correct.feedback());
            assertTrue(correct.feedback().contains("exit=0 timeout=false truncated=false"));
            var error = AutomaticLeanTrial.check(paper, SOURCE.replace("rfl", "exact True.intro"));
            assertTrue(error.ran() && !error.clean(), error.feedback());
            assertTrue(error.feedback().contains("exit=1") && error.feedback().contains("True.intro"), error.feedback());
            assertTrue(error.feedback().contains("lean/Solution.lean") && error.feedback().contains("error"));
            var placeholder = AutomaticLeanTrial.check(paper, SOURCE.replace("rfl", "sorry"));
            assertTrue(placeholder.ran() && !placeholder.clean(), placeholder.feedback());
            assertTrue(placeholder.feedback().contains("exit=0") && placeholder.feedback().contains("sorry"));
            for (var trial : List.of(correct, error, placeholder)) {
                OutboundMaterial.check(trial.feedback(), true);
                assertFalse(trial.feedback().contains(root.toString()));
            }
            assertEquals("unchanged", Files.readString(installed));
            assertFalse(Files.exists(paper.resolve("research")));
            try (var files = Files.list(scratch)) { assertEquals(0, files.count()); }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }
}
