package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static org.junit.jupiter.api.Assertions.*;

class NotebookRuleSelectionTest {
    private static final String PROMPT = "docs/research/REFERENCE_AUDIT_PROMPT.md";
    private static final String AUDIT = "docs/research/REFERENCE_AUDIT.md";
    private static final String TEMPLATE = "docs/research/REFERENCE_AUDIT_TEMPLATE.md";
    private static final String REVISION = "edition-one";

    @Test void referenceEvidenceFollowsTheSelectedSourceAndRevocations(@TempDir Path temp) throws Exception {
        var home = temp.resolve("game");
        var profile = temp.resolve("player");
        var local = temp.resolve("synthetic library");
        // Identical files in both roots make the chosen source and approvals significant.
        writeRules(home.resolve("math_research_public"));
        writeRules(local);
        var desk = new Notebook(home, profile, temp.resolve("shelf"));
        var loader = desk.rules();
        var bundled = loader.snapshot(6, COORDINATOR);
        assertFalse(bundled.privateSource());
        var publicAudit = completedAudit(bundled.digest());
        assertTrue(desk.auditApplies(publicAudit, REVISION));

        var choice = new RuleSelection(home, profile);
        choice.choosePrivate(local);
        assertFalse(desk.auditApplies(publicAudit, REVISION));
        choice.approve(choice.preview(PROMPT, "2-3,4-5"));
        for (String file : List.of(AUDIT, TEMPLATE)) choice.approve(choice.preview(file, "2"));
        var selected = loader.snapshot(6, COORDINATOR);
        assertTrue(selected.privateSource());
        assertNotEquals(bundled.digest(), selected.digest());
        assertFalse(selected.text().contains("local note"));
        assertTrue(selected.text().contains("Check the revision."));
        assertFalse(selected.text().contains("Check independently."));
        assertFalse(desk.auditApplies(publicAudit, REVISION));
        var privateAudit = completedAudit(selected.digest());
        assertTrue(desk.auditApplies(privateAudit, REVISION));
        var reopened = new Notebook(home, profile);
        assertTrue(reopened.auditApplies(privateAudit, REVISION));
        assertFalse(new Notebook(home, temp.resolve("other")).auditApplies(privateAudit, REVISION));

        choice.revoke(AUDIT);
        assertFalse(desk.auditApplies(privateAudit, REVISION));
        assertFalse(reopened.auditApplies(publicAudit, REVISION));
        choice.useBundled();
        assertTrue(desk.auditApplies(publicAudit, REVISION));
        assertFalse(reopened.auditApplies(privateAudit, REVISION));
    }

    private static ResearchRun completedAudit(String digest) {
        var run = ResearchRun.start("paper-one", 6).dispatch(REVISION, digest);
        var receipts = StepReport.required(6).stream().map(check -> new StepReport.Receipt(
                check, REVISION, "evidence-" + check.name(), "test-record-" + check.name())).toList();
        String conclusion = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        return run.finish(run.pending().id(), new StepReport(REVISION, conclusion,
                StepReport.Meaning.COMPLETE, conclusion, List.of(), receipts));
    }

    private static void writeRules(Path root) throws IOException {
        Files.createDirectories(root.resolve("docs/research"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"6":["%s","%s","%s"]},
                 "sections":{"6":{"use":"自动修订并复核至通过","independent":"仅核验"}}}
                """.formatted(PROMPT, AUDIT, TEMPLATE));
        Files.writeString(root.resolve(PROMPT),
                "local note\n## 自动修订并复核至通过\nCheck the revision.\n## 仅核验\nCheck independently.");
        Files.writeString(root.resolve(AUDIT), "local note\nCheck references.");
        Files.writeString(root.resolve(TEMPLATE), "local note\nRecord evidence.");
    }
}
