package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioProofReceiptDamageTest {
    @Test void damagedIndexDoesNotCrashPreparationOrGrantCoverage(@TempDir Path profile) throws Exception {
        var game = Path.of(".");
        var book = new Notebook(profile, profile);
        String id = book.start(book.topics().add("Identity", "Check an equality.").id(), "stable").id();
        book.saveDraft(id, "Identity", "Theorem 1. One equals one.");
        book.store().saveEvidence(id, "lean/Challenge.lean",
                "theorem Example.one : (1 : Nat) = 1 := by sorry\n".getBytes(UTF_8));
        var form = ClaimDesk.template(book, id, 1, game, profile).lines()
                .filter(line -> line.startsWith("#")).collect(Collectors.joining("\n"))
                .replace("全文核定=否", "全文核定=是") + "\nC1｜1｜Theorem 1. One equals one.｜无｜｜Proof｜Example.one\n";
        ClaimDesk.save(book, id, 1, game, profile, form);
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isPresent());
        var revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, "a".repeat(64)));
        var context = new Stage.Context(book, game, profile, run, 1, StudioGoal.target(profile, id), revision);
        var key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((id + "\n" + revision).getBytes(UTF_8))) + ".json";
        for (String damaged : List.of("null", "{", "{}", "{\"session\":null}")) {
            ProfileFiles.write(profile, "proof-checks", key, damaged.getBytes(UTF_8));
            String report = StudioLean.report(book, id, LeanToolchains.latest(), profile, game);
            assertTrue(report.contains("暂无可核实的同版结果"), report);
            assertTrue(report.contains("本次未运行程序"), report);
            assertFalse(ProofStage.current(context));
            assertEquals(damaged, Files.readString(profile.resolve("proof-checks").resolve(key)));
        }
    }
}
