package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Claim;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofSourceCoverageTest {
    private static final String FIRST = "theorem Trial.first : True";
    private static final String LAST = "theorem Trial.last (n : Nat) : n = n";
    private static final String WRAPPED = "theorem Trial.last\r\n    (n : Nat) :\r\n    n = n";

    @TempDir Path root;

    private static void rejects(String challenge, String solution, String description, String... targets) {
        var invalid = assertThrows(LocalProofVerifier.ReviewFailure.class, () -> LocalProofVerifier.reviewSources(
                challenge.getBytes(UTF_8), solution.getBytes(UTF_8), List.of(targets)));
        String advice = invalid.advice();
        assertTrue(advice.startsWith(description), advice);
        assertFalse(advice.contains("Trial") || advice.contains("Private"));
        assertTrue(LocalProofVerifier.ReviewFailure.recognizes(advice));
        assertFalse(LocalProofVerifier.ReviewFailure.recognizes(advice + " Private"));
    }

    @Test void separatesMissingExtraReorderedAndRenamedTargetsFromChangedTypes() throws Exception {
        String a = FIRST + " := by sorry\n", b = LAST + " := by sorry\n";
        String x = FIRST + " := by trivial\n", y = LAST + " := by rfl\n";
        String z = "theorem Private.extra : True := by trivial\n";
        var targets = new String[]{"Trial.first", "Trial.last"};
        LocalProofVerifier.reviewSources((a + b).getBytes(UTF_8), (x + y).getBytes(UTF_8), List.of(targets));
        rejects(a + b, x, "Solution 第 2 项起与 Challenge 对不上，声明总数较少", targets);
        rejects(a + b, x + z + y, "Solution 第 2 项起与 Challenge 对不上，声明总数较多", targets);
        rejects(a + b, y + x, "Solution 第 1 项声明顺序与 Challenge 不符", targets);
        rejects(a + b, x + z, "Solution 第 2 项声明名与 Challenge 不符", targets);
        rejects(a + b, x + y.replace("n = n", "n  = n"), "Solution 第 2 项声明头与 Challenge 不一致", targets);
        rejects(a + b, x + y, "两份 Lean 文件 第 2 项起与 claims 对不上，声明总数较多", "Trial.first");
        rejects(a, x, "两份 Lean 文件 第 2 项起与 claims 对不上，声明总数较少", targets);
        LocalProofVerifier.reviewSources((b + a).getBytes(UTF_8), (y + x).getBytes(UTF_8), List.of(targets));
        assertEquals(List.of("Trial.last", "Trial.first"), LocalProofVerifier.reviewedTargetOrder(
                (b + a).getBytes(UTF_8), (y + x).getBytes(UTF_8), List.of(targets)));
        rejects(a + b, x + y, "两份 Lean 文件 第 2 项声明名与 claims 的 target 不符", "Trial.first", "Trial.first");
        rejects(b + a, y + x.replace("True", "False"), "Solution 第 2 项声明头与 Challenge 不一致", targets);
        rejects(a + b, x + y, "两份 Lean 文件 第 2 项声明名与 claims 的 target 不符", "Trial.first", "Private.extra");
        rejects(ProofPrelude.TEXT + a, x, "两份 Lean 文件的内置定义前缀不一致", "Trial.first");
    }

    @Test void syntaxDiagnosticsCountPhysicalLinesAndPointToTheUnfinishedItem() {
        String a = FIRST + " := by sorry\r\n", b = LAST + " := by sorry\n";
        String x = FIRST + " := by trivial\r", y = LAST + " := by rfl\n";
        String start = x + "\r\n-- Private\r\n" + LAST;
        rejects(a + b, start + " := by\n  -- unfinished\n", "Solution 第 2 项（第 4 行）在 by 后缺少");
        rejects(a + b, start + " := by\n  admit\n", "Solution 第 2 项（第 5 行）证明仍有占位");
        rejects(a + b, start + " := by\n  native_decide\n", "Solution 第 2 项（第 5 行）证明含不支持的命令");
        rejects(a + b, x + "/-- Private -/\n" + y, "Solution 第 2 行含本机无法解析的注释");
        rejects(a + b, x + x, "Solution 第 2 项（第 2 行）声明名重复");
        rejects(a + b, FIRST + " := by\n" + y, "Solution 第 1 项（第 1 行）在 by 后缺少");
        rejects(a + b, x + LAST + " := rfl", "Solution 第 2 项（第 2 行）缺少 by");
        rejects(a + b, x + LAST, "Solution 第 2 项（第 2 行）声明头尚未结束");
        rejects(a + b, x + "theorem Trial.x : := by trivial", "Solution 第 2 项（第 2 行）声明头缺少完整类型");
        rejects(a + y, x + y, "Challenge 第 2 项（第 2 行）独立命题须以");
        rejects(a + b.replace("Nat)", "Nat]"), x + y, "Challenge 第 2 项（第 2 行）声明头括号不匹配");
        rejects(a + WRAPPED.replace("Trial.last", "Trial..last") + " := by sorry", x + y,
                "Challenge 第 2 项（第 2 行）声明名不合规");
        rejects(a + b, "", "Solution 第 1 项缺少声明");
        long line = ProofPrelude.TEXT.lines().count() + 2;
        rejects(ProofPrelude.TEXT + a + b, ProofPrelude.TEXT + x + x,
                "Solution 第 2 项（第 " + line + " 行）声明名重复");
    }

    private Inventory reviewed() throws IOException {
        LeanToolchains.lock(root, "4.37.1");
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", "Trial.last").put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        rows.addObject().put("target", "Trial.first").put("statement", ": True").put("proof", "trivial");
        var draft = ProofDraft.assemble(List.of("Trial.first", "Trial.last"), rows);
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        byte[] source = "Truth and reflexivity.".getBytes(UTF_8);
        byte[] claims = """
                {"claims":[{"id":"B","target":"Trial.last"},{"id":"A","target":"Trial.first"}]}
                """.getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), source);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), claims);
        return new Inventory("edition", "session", sha256(claims), Map.of("main.tex", sha256(source)),
                true, List.of(), List.of(new Claim("A", "Trial.first", sha256(FIRST.getBytes(UTF_8)), true),
                        new Claim("B", "Trial.last", sha256(LAST.getBytes(UTF_8)), true)));
    }

    @Test void assignmentsInsideTheStatementArePartOfTheReviewedClaim() throws Exception {
        var header = """
                theorem Trial.nested (n : Nat) (k : Nat := 0) :
                  let f := fun i : Nat => i + k
                  let g := Nat.rec
                    (motive := fun _ => Nat) 0 (fun _ x => x + 1) n
                  f g = f g""";
        String proof = " := by\n  have h : n = n := by rfl\n  rfl\n";
        var challenge = (header + " := by sorry\n").getBytes(UTF_8);
        var solution = (header + proof).getBytes(UTF_8);
        var expected = Map.of("Trial.nested", sha256(header.getBytes(UTF_8)));
        assertEquals(expected, ProofSource.challengeHeaders(challenge));
        assertEquals(expected, LocalProofVerifier.reviewHeaders(challenge, solution));
        for (var changed : List.of(header.replace("i + k", "i + n"), header.replace("x + 1", "x + 2"),
                header.replace("k : Nat := 0", "k : Nat := 1"), header.replace("f g = f g", "f g = f n"))) {
            assertThrows(IOException.class, () ->
                    LocalProofVerifier.reviewHeaders(challenge, (changed + proof).getBytes(UTF_8)));
        }
        for (var invalid : List.of(" := by sorry", " := by admit", " := by", " := by native_decide")) {
            assertThrows(IOException.class, () ->
                    LocalProofVerifier.reviewHeaders(challenge, (header + invalid).getBytes(UTF_8)));
        }
    }

    @Test void byInsideAStatementDoesNotCutOffTheRemainingTypeOrLeakIntoTheNextHeader() throws Exception {
        String first = "theorem Trial.local (n : Nat) :\n  have h : n = n := by rfl\n  n = n";
        String second = "theorem Trial.next (letter : Nat) : (let x := letter; x) = letter";
        byte[] challenge = (first + " := by sorry\n" + second + " := by sorry").getBytes(UTF_8);
        byte[] solution = (first + " := by rfl\n" + second + " := by rfl").getBytes(UTF_8);
        assertEquals(Map.of("Trial.local", sha256(first.getBytes(UTF_8)), "Trial.next", sha256(second.getBytes(UTF_8))),
                LocalProofVerifier.reviewHeaders(challenge, solution));
    }

    @Test void explicitArgumentsRemainPartOfTheSignedHeaderAndWorkInBothProofForms() throws Exception {
        String steps = "theorem Trial.steps (n : Nat) : List.range (n+3) = List.range (n+1) ++ [n+1] ++ [n+2]";
        String explicit = "theorem Trial.explicit (α : Type) (a : α) : @Eq α a a";
        String local = "theorem Trial.poly (α : Type) (x : α) (φ : α → α) : φ x = φ x";
        String challenge = steps + " := by sorry\n" + explicit + " := by sorry\n" + local + " := by sorry\n";
        String solution = steps + " := by\n    rw [@List.range_succ (n+2), @List.range_succ (n+1)]\n"
                + explicit + " := by exact @Eq.refl α a\n" + local + " := by exact @_root_.Eq.refl α (@φ x)\n";
        var expected = Map.of("Trial.steps", sha256(steps.getBytes(UTF_8)),
                "Trial.explicit", sha256(explicit.getBytes(UTF_8)), "Trial.poly", sha256(local.getBytes(UTF_8)));
        assertEquals(expected, LocalProofVerifier.challengeHeaders(challenge.getBytes(UTF_8)));
        assertEquals(expected, LocalProofVerifier.reviewHeaders(challenge.getBytes(UTF_8), solution.getBytes(UTF_8)));
        assertThrows(IOException.class, () -> LocalProofVerifier.reviewHeaders(challenge.getBytes(UTF_8),
                solution.replace("@Eq α a a", "a = a").getBytes(UTF_8)));
    }

    @Test void explicitArgumentsDoNotHideAttributesPlaceholdersOrCommands() {
        byte[] challenge = (FIRST + " := by sorry").getBytes(UTF_8);
        for (String blocked : List.of("@[simp]", "@ [simp]", "@", "@@foo", "@#eval", "@sorry", "@admit",
                "@_root_.sorryAx", "@native_decide", "@macro", "@macro_rules", "@elab", "@elab_rules",
                "@unsafe", "@run_tac", "@run_cmd",
                "@Eq.refl Nat 0; @[extern]", "@Eq.refl Nat 0; sorry")) {
            for (String prefix : List.of(" := by exact ", " := by\n  exact ")) {
                assertThrows(IOException.class, () -> LocalProofVerifier.reviewHeaders(challenge,
                        (FIRST + prefix + blocked).getBytes(UTF_8)), blocked);
            }
            assertThrows(IOException.class, () -> LocalProofVerifier.challengeHeaders(
                    ("theorem Trial.bad : " + blocked + " := by sorry").getBytes(UTF_8)), blocked);
        }
    }

    @Test void everySolutionNeedsItsOwnProofBeforeReplay() throws Exception {
        var inventory = reviewed();
        var frozen = ProofSource.freeze(new ProofInputs(root), inventory);
        assertEquals(List.of("Trial.first", "Trial.last"), NativeProofInputs.freeze(frozen).targets());
        String first = FIRST + " := by trivial\n";
        String last = LAST + " := by\n  -- proof follows\n  rfl\n";
        Files.writeString(root.resolve("lean/Solution.lean"), first + last);
        ProofSource.freeze(new ProofInputs(root), inventory);
        for (String missing : List.of(FIRST + " := by\n" + last,
                first + LAST + " := by\n\n  -- unfinished\n", first, first + first)) {
            Files.writeString(root.resolve("lean/Solution.lean"), missing);
            var outcome = LocalProofVerifier.verify(root, inventory, (cmd, bytes) -> fail("unexpected process"));
            assertTrue(outcome.result().inventoryVerified());
            assertFalse(outcome.result().passed());
            assertTrue(outcome.result().both().isEmpty());
        }
    }

    @Test void anEmptyTheoremNameIsReportedAsADeclarationGap() throws Exception {
        var inventory = reviewed();
        Files.writeString(root.resolve("lean/Solution.lean"), FIRST + " := by trivial\npublic theorem    := by rfl\n");
        var outcome = LocalProofVerifier.verify(root, inventory, (cmd, bytes) -> fail("unexpected process"));
        assertTrue(outcome.result().inventoryVerified());
        assertFalse(outcome.result().passed());
        assertTrue(outcome.result().report().contains("声明头"));
    }

    @Test void wrappedHeadersKeepExactBytesAndRequireAnIndependentReview() throws Exception {
        var prior = reviewed();
        String challenge = FIRST + " := by\n  sorry\n" + WRAPPED + "\n  :=\n  by sorry\n";
        String solution = FIRST + " :=\n  by trivial\n" + WRAPPED + " := by\n"
                + "  have h : n = n := by\n    rfl\n  -- use the local proof\n  exact h\n";
        Files.writeString(root.resolve("lean/Challenge.lean"), challenge);
        Files.writeString(root.resolve("lean/Solution.lean"), solution);
        var headers = LocalProofVerifier.reviewHeaders(challenge.getBytes(UTF_8), solution.getBytes(UTF_8));
        assertEquals(List.of("Trial.first", "Trial.last"), List.copyOf(headers.keySet()));
        assertEquals(sha256(FIRST.getBytes(UTF_8)), headers.get("Trial.first"));
        assertEquals(sha256(WRAPPED.getBytes(UTF_8)), headers.get("Trial.last"));
        assertThrows(UnsupportedOperationException.class, headers::clear);
        assertEquals(headers, LocalProofVerifier.challengeHeaders(("module\npublic import Init\npublic "
                + challenge.replace(WRAPPED, "public " + WRAPPED)).getBytes(UTF_8)));
        var stale = LocalProofVerifier.verify(root, prior, (cmd, bytes) -> fail("unreviewed header"));
        assertFalse(stale.result().passed());
        assertTrue(stale.result().both().isEmpty());
        var updated = new Inventory(prior.revision(), prior.session(), prior.claimsSha256(), prior.manuscriptSha256(),
                true, List.of(), List.of(prior.claims().getFirst(),
                        new Claim("B", "Trial.last", sha256(WRAPPED.getBytes(UTF_8)), true)));
        var source = ProofSource.freeze(new ProofInputs(root), updated);
        var parts = new String(source.payload(), UTF_8).lines()
                .map(line -> new String(Base64.getDecoder().decode(line), UTF_8)).toList();
        assertEquals(challenge, parts.get(2));
        assertEquals(solution, parts.get(3));
        assertEquals(solution + "\n#print axioms Trial.first\n#print axioms Trial.last\n", parts.get(5));
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(source));
    }

    @Test void ordinaryTacticBlocksAndSplitProofMarkersDoNotRelaxNativeInputChecks() throws Exception {
        var inventory = reviewed();
        String challenge = FIRST + " := by sorry\n" + LAST + " := by sorry\n";
        String proof = "  calc\n    n = n := by rfl\n";
        for (String marker : List.of(" := by\n", " :=\n  by\n", "\n  := by\n")) {
            String solution = FIRST + " := by trivial\n" + LAST + marker + proof;
            Files.writeString(root.resolve("lean/Solution.lean"), solution);
            var frozen = ProofSource.freeze(new ProofInputs(root), inventory);
            assertEquals(sha256(challenge.getBytes(UTF_8)), frozen.inputs().challengeSha256());
            assertThrows(IOException.class, () -> NativeProofInputs.freeze(frozen));
        }
    }

    @Test void newCandidatesNeedMatchingOrderButLegacySolutionsStillBindByName() throws Exception {
        var inventory = reviewed();
        var challenge = Files.readAllBytes(root.resolve("lean/Challenge.lean"));
        var solution = (LAST + " := by rfl\n" + FIRST + " := by trivial\n").getBytes(UTF_8);
        assertThrows(IOException.class, () -> LocalProofVerifier.reviewHeaders(challenge, solution));
        Files.write(root.resolve("lean/Solution.lean"), solution);
        var legacy = ProofSource.freeze(new ProofInputs(root), inventory);
        assertEquals(sha256(solution), legacy.inputs().solutionSha256());
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(legacy));
    }

    @Test void mixedLineEndingsCompareByLineButSignTheOriginalChallenge() throws Exception {
        var lf = WRAPPED.replace("\r\n", "\n");
        for (String header : List.of(WRAPPED, lf, WRAPPED.replaceFirst("\r\n", "\n"))) {
            byte[] challenge = (header + " := by sorry\n").getBytes(UTF_8);
            var signed = Map.of("Trial.last", sha256(header.getBytes(UTF_8)));
            assertEquals(signed, LocalProofVerifier.challengeHeaders(challenge));
            for (String other : List.of(lf, WRAPPED)) {
                byte[] solution = (other + " := by rfl\n").getBytes(UTF_8);
                assertEquals(signed, LocalProofVerifier.reviewHeaders(challenge, solution));
                assertEquals(signed, ProofSource.matchingHeaders(challenge, solution, false));
                for (String changed : List.of(other.replace("    n", "  n"), other.replace("n = n", "n = 1"),
                        other.replaceFirst("\\R", " "))) {
                    byte[] bad = (changed + " := by rfl\n").getBytes(UTF_8);
                    assertThrows(IOException.class, () -> LocalProofVerifier.reviewHeaders(challenge, bad));
                    assertThrows(IOException.class, () -> ProofSource.matchingHeaders(challenge, bad, false));
                }
            }
        }
    }

    @Test void reviewRejectsMissingOrInjectedDeclarationsAndEveryHeaderChange() {
        byte[] challenge = (WRAPPED + " := by sorry\n").getBytes(UTF_8);
        String solution = WRAPPED + " := by\n  rfl\n";
        for (String bad : List.of(solution.replace("\r\n", "\r"), solution.replace("    n", "  n"),
                solution.replace("n = n", "n = 1"), solution.replace("Trial.last", "Trial.other"),
                solution + solution, solution + FIRST + " := by trivial\n", WRAPPED, WRAPPED + " :=",
                WRAPPED + " :=\n  by\n  -- no proof\n", WRAPPED + " :=\n  by sorry\n", WRAPPED + " := rfl",
                WRAPPED + " := by\n  have h : n = n := by\n    admit\n  exact h",
                solution + "  axiom Extra : False\n", solution + "  #eval 0\n", solution + "  run_tac skip\n",
                solution + "  native_decide\n", solution + "  theorem Other : True := by trivial\n")) {
            assertThrows(IOException.class, () -> LocalProofVerifier.reviewHeaders(challenge, bad.getBytes(UTF_8)));
        }
        for (String bad : List.of("", "-- only comments\n", WRAPPED + " := by", WRAPPED + " := by trivial",
                "theorem Trial.first\n  : := by sorry", "theorem Trial.first\n  unfinished := by sorry",
                "theorem Trial.last\n  axiom Extra : False\n  : True := by sorry", "import Other\n" + FIRST + " := by sorry",
                "theorem Trial..last : True := by sorry", "theorem " + "x.".repeat(20_000) + ".bad : True := by sorry",
                FIRST + " := by sorry\n" + FIRST + " := by sorry")) {
            assertThrows(IOException.class, () -> LocalProofVerifier.challengeHeaders(bad.getBytes(UTF_8)));
        }
        assertThrows(IOException.class, () -> LocalProofVerifier.challengeHeaders(new byte[]{(byte) 0xff}));
    }

    @Test void unboundedHeadersRetainTheSourceGrammarAndFullDigest() throws Exception {
        assertFalse(DeclarationNames.source(null));
        assertFalse(DeclarationNames.source(""));
        assertTrue(DeclarationNames.source("namespace"));
        for (String target : List.of("x".repeat(241), "_Name'.".repeat(20_000) + "_tail'")) {
            String header = "theorem " + target + " : True";
            var parsed = LocalProofVerifier.challengeHeaders((header + " := by sorry").getBytes(UTF_8));
            assertEquals(Map.of(target, sha256(header.getBytes(UTF_8))), parsed);
        }
    }

    @Test void fullModulesAreNotLimitedToLegacyByteOrLineCounts() throws Exception {
        String text = FIRST + " := by sorry\n--";
        String full = text + "x".repeat(1024 * 1024 - text.length());
        assertEquals(1, LocalProofVerifier.challengeHeaders(full.getBytes(UTF_8)).size());
        assertEquals(1, LocalProofVerifier.challengeHeaders((full + "x").getBytes(UTF_8)).size());
        String manyLines = "\n".repeat(20_001) + FIRST + " := by sorry";
        assertEquals(1, LocalProofVerifier.challengeHeaders(manyLines.getBytes(UTF_8)).size());
    }

    @Test void targetNamesCannotReuseKernelExports() {
        for (String name : List.of("Nat.add", "String", "Quot.sound", "Classical.choice", "propext")) {
            var rows = JSON.createArrayNode();
            rows.addObject().put("target", name).put("statement", ": True").put("proof", "trivial");
            assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(name), rows), name);
        }
    }
}
