package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PreviousDependencyReceiptTest {
    private static final Path GAME = Path.of(".");
    private static final String LOCK = "leanprover/lean4:v4.10.0";

    @Test void oldReceiptSurvivesReopeningUntilAnExplicitRegistrationRecordsTheUses(@TempDir Path profile)
            throws Exception {
        var book = new Notebook(GAME, profile, profile.resolve("collection"));
        String id = book.start(book.topics().add("Identities", "Check both identities.").id(), LOCK).id();
        book.saveDraft(id, "Identities", "Theorem 1. One equals one.\nTheorem 2. Two equals two.");
        var revision = Stage.revisionOf(book, id);
        var policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var context = new Stage.Context(book, GAME, profile, run, 1, 70, revision);
        var declarations = JSON.createArrayNode();
        declarations.addObject().put("target", "Ex.one").put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        declarations.addObject().put("target", "Ex.two").put("statement", ": (2 : Nat) = 2").put("proof", "rfl");
        var files = ProofDraft.assemble(List.of("Ex.one", "Ex.two"), declarations).files();
        for (var file : files.entrySet()) book.store().saveEvidence(id, file.getKey(), file.getValue());

        // The old generated register omitted all dependency edges. Create that exact owned file first.
        var form = ClaimDesk.template(book, id, 1, GAME, profile).lines().filter(s -> s.startsWith("#"))
                .collect(Collectors.joining("\n")).replace("# 全文核定=否", "# 全文核定=是")
                + "\nC1｜1｜Theorem 1. One equals one.｜无｜｜Proof｜Ex.one"
                + "\nC2｜2｜Theorem 2. Two equals two.｜无｜｜Proof｜Ex.two\n";
        ClaimDesk.save(book, id, 1, GAME, profile, form);
        var old = read(context, ClaimDesk.reviewed(book, id, 1, profile).orElseThrow(), "legacy", true);
        var register = book.store().readEvidence(id, CLAIMS).orElseThrow();
        assertTrue(JSON.readTree(register).path("claims").get(1).required("uses").isEmpty());

        // Preserve the actual approval digest for a form with C2 depending on C1, using the old six-field rows.
        var dependent = ClaimDesk.template(book, id, 1, GAME, profile).replace("# 全文核定=否", "# 全文核定=是")
                .replace("｜无｜｜Proof｜Ex.two", "｜无｜C1｜Proof｜Ex.two");
        ClaimDesk.save(book, id, 1, GAME, profile, dependent);
        var approval = ClaimDesk.reviewed(book, id, 1, profile).orElseThrow();
        var previous = JSON.valueToTree(approval);
        for (var row : previous.required("rows")) ((ObjectNode) row).remove("dependencies");
        byte[] inventory = JSON.writeValueAsBytes(old);
        byte[] replay = syntheticReplay(old, hash(inventory), files);
        for (var bytes : List.of(inventory, replay))
            book.store().saveEvidence(id, "research/proofs/" + hash(bytes) + ".json", bytes);
        byte[] pin = JSON.writeValueAsBytes(Map.of("session", old.session(), "policy", policy,
                "review", hash(JSON.writeValueAsBytes(previous)), "inventory", hash(inventory), "replay", hash(replay)));
        ProfileFiles.write(profile, "proof-checks", key(context) + ".json", pin);

        var reopened = new Notebook(GAME, profile, profile.resolve("collection"));
        var current = new Stage.Context(reopened, GAME, profile, reopened.run(id).orElseThrow(), 1, 70, revision);
        assertTrue(ProofStage.currentSummary(current).orElseThrow().contains("两项同时通过 2/2"));
        assertArrayEquals(register, reopened.store().readEvidence(id, CLAIMS).orElseThrow());
        assertArrayEquals(pin, Files.readAllBytes(profile.resolve("proof-checks").resolve(key(current) + ".json")));
        for (var bytes : List.of(inventory, replay))
            assertArrayEquals(bytes, reopened.store().readEvidence(id, "research/proofs/" + hash(bytes) + ".json").orElseThrow());

        var changed = JSON.readTree(register);
        ((ObjectNode) changed.required("claims").get(1)).put("statement", "Different statement.");
        reopened.store().saveEvidence(id, CLAIMS, JSON.writeValueAsBytes(changed));
        assertFalse(ProofStage.current(current));
        reopened.store().saveEvidence(id, CLAIMS, register);
        var fresh = read(current, approval, "new", true);
        var updated = reopened.store().readEvidence(id, CLAIMS).orElseThrow();
        assertEquals(hash(updated), fresh.claimsSha256());
        var uses = JSON.readValue(updated, KnowledgeIndex.Manuscript.class).claims().get(1).uses();
        assertEquals(1, uses.size());
        assertEquals(new KnowledgeIndex.Key(id, "C1"), uses.getFirst().source().key());
        assertFalse(ProofStage.current(current));
    }

    private static byte[] syntheticReplay(Inventory old, String digest, Map<String, byte[]> files) throws Exception {
        var targets = old.claims().stream().map(c -> new Target(c.id(), c.target(), c.statementSha256(),
                true, true, true, true, false, List.of(), List.of())).toList();
        var runs = List.of(Tool.LEAN, Tool.COMPARATOR).stream().map(tool -> {
            boolean lean = tool == Tool.LEAN;
            var inputs = new Inputs(LOCK, hash(files.get("lean/lake-manifest.json")), "Challenge",
                    hash(files.get("lean/Challenge.lean")), "Solution", hash(files.get("lean/Solution.lean")),
                    lean ? "" : hash(files.get("lean/comparator.json")));
            return new Run(tool, inputs, lean ? "4.10.0" : "synthetic", "5.0", "Linux", "Linux", true, true,
                    true, lean ? List.of("lean", "Solution.lean") : List.of("comparator", "--json"),
                    "synthetic", 0, false, targets);
        }).toList();
        return JSON.writeValueAsBytes(new Replay(old.revision(), old.session(), digest, runs));
    }
}
