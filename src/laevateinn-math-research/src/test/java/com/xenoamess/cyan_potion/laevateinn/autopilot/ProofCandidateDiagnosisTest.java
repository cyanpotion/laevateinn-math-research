package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ProofCandidateDiagnosisTest {
    private static final String SENTENCE = "Private  manuscript observation.";

    private static Stage.Context start(Path profile) throws Exception {
        var game = Path.of(".");
        var book = new Notebook(game, profile, profile.resolve("collection"));
        String id = book.start(book.topics().add("Paths", "Count the paths.").id(), "stable").id();
        book.saveDraft(id, "Paths", SENTENCE + "\n\nProof. Private construction.");
        String policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4).dispatch(revision, policy);
        book.saveRun(id, run);
        return new Stage.Context(book, game, profile, run, 1, 80, revision);
    }

    private static ObjectNode claim(String target) {
        return JSON.createObjectNode().put("line", 1).put("statement", SENTENCE).put("target", target)
                .put("premises", "Private hypothesis").put("evidenceLine", 3);
    }

    private static void rejected(Stage.Context context, ObjectNode bad, String cause) throws Exception {
        var data = JSON.createObjectNode();
        var items = data.putArray("claims").add(claim("Private.first")).add(bad).addNull();
        assertNull(ProofStage.candidates(context, items));
        var result = new ProofStage().apply(context, new Stage.Answer(data, "PrivateRequest", false), null);
        assertTrue(result.receipts().isEmpty());
        assertFalse(result.requiresPlayer());
        assertEquals(1, result.gaps().size());
        String message = result.gaps().getFirst();
        assertTrue(message.contains("第 2 项") && message.contains(cause), message);
        assertFalse(message.contains("Private") || message.contains("987654") || message.contains("第 3 项"));
        assertEquals(message, ProofStage.nativeFailureAdvice(message));
        assertEquals("", ProofStage.nativeFailureAdvice(message + "\nPrivate"));
        assertEquals("", ProofStage.nativeFailureAdvice(message.replace("第 2 项", "第 2147483648 项")));
    }

    @Test void firstBadRowExplainsItsFieldWithoutEchoingOrSavingAnyRows(@TempDir Path profile) throws Exception {
        var context = start(profile);
        rejected(context, claim("Private.next").put("PrivateField", 42), "字段");
        rejected(context, claim("Private.next").put("line", "1"), "正文行 line");
        rejected(context, claim("Private.next").put("line", 987654), "正文行 line");
        rejected(context, claim("Private.next").put("statement", ""), "原句 statement");
        rejected(context, claim("Private.next").put("statement", SENTENCE.replace("  ", " ")), "原句 statement");
        rejected(context, claim("Private invalid"), "目标 target");
        rejected(context, claim("Private.first"), "重复");
        rejected(context, claim("Private.next").put("premises", "Private\nrow"), "前提 premises");
        rejected(context, claim("Private.next").put("premises", "Private｜field"), "前提 premises");
        rejected(context, claim("Private.next").put("evidenceLine", 2), "证明行 evidenceLine");
        rejected(context, claim("Private.next").put("evidenceLine", 987654), "证明行 evidenceLine");
        assertTrue(Files.notExists(profile.resolve("claim-findings")));
        assertTrue(Files.notExists(profile.resolve("claim-candidates")));
        assertTrue(context.notebook().store().readEvidence(context.id(), "research/proofs/candidates/v1.json").isEmpty());
    }

    @Test void reviewCanStillReportSeveralUnknownTargetsOrNoOmissions(@TempDir Path profile) throws Exception {
        var context = start(profile);
        var items = JSON.createArrayNode();
        assertTrue(ProofStage.candidates(context, items).isEmpty());
        items.addObject().put("line", 1).put("statement", SENTENCE).put("target", "");
        items.addObject().put("line", 3).put("statement", "Private construction.").put("target", "");
        assertEquals(2, ProofStage.candidates(context, items).size());
        items.addNull();
        assertNull(ProofStage.candidates(context, items));
    }
}
