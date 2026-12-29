package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScoreFormTest {
    private static final Path PUBLIC = Path.of("math_research_public");

    private static ReviewScorer.Input parse(String form) throws IOException {
        return ScoreForm.parse(PUBLIC, "paper", "version", "round", form);
    }

    private static Path copyPolicy(Path root) throws IOException {
        var snapshot = new RuleLoader(PUBLIC).snapshot(5, RuleLoader.Role.INDEPENDENT);
        for (String path : snapshot.paths()) {
            Files.createDirectories(root.resolve(path).getParent());
            Files.copy(PUBLIC.resolve(path), root.resolve(path));
        }
        return root.resolve("docs/research/RESEARCH_REVIEW_V2.json");
    }

    @Test
    void recordsSourcesSeparatelyWithoutInferringExistenceOrQualityOfEvidence() throws IOException {
        String form = ScoreForm.template(PUBLIC)
                .replace("证据基准=", "证据基准=  refs-1 ")
                .replace("\n基础·成果深度=", "\n基础·成果深度=4.5")
                .replace("\n依据·基础·成果深度=", "\n依据·基础·成果深度=定理 1，n=3 的边界证明待核")
                .replace("\n已验证贡献·成果深度=", "\n已验证贡献·成果深度=0")
                .replace("\n基础·数学正确性=", "\n基础·数学正确性=5")
                .replace("\n基础·研究效率=", "\n基础·研究效率=不适用")
                .replace("\n基础·研究新颖性=", "\n基础·研究新颖性=未评分")
                .replace("\n", "\r\n");
        var scores = parse(form);
        assertEquals("refs-1", scores.evidenceBasis());
        assertEquals(new BigDecimal("4.5"), scores.foundation().get("depth"));
        assertEquals(BigDecimal.ZERO, scores.verifiedContribution().get("depth"));
        assertEquals(9, scores.applicable().size());
        assertFalse(scores.applicable().contains("efficiency"));
        assertTrue(scores.applicable().contains("novelty"));
        assertFalse(scores.foundation().containsKey("novelty"));
        assertEquals(2, ScoreForm.missingReasons(form));
        assertEquals(1, ScoreForm.missingReasons(form.replace("依据·基础·数学正确性=", "依据·基础·数学正确性=附录一")));
    }

    @Test
    void blankOrPlaceholderReasonsDoNotAddNewEvidence() {
        String form = "基础·数学正确性=4\n依据·基础·数学正确性=第三节\n";
        assertFalse(ScoreForm.freshEvidence(form, form + "本轮复核=待补"));
        assertFalse(ScoreForm.freshEvidence(form, form + "本轮复核=..."));
        assertEquals(1, ScoreForm.missingReasons(form.replace("第三节", "同上")));
        assertTrue(ScoreForm.freshEvidence(form, form.replace("第三节", "附录一")));
    }

    @Test
    void punctuationFullWidthTextAndFormattingDoNotSupplyASecondObservation() {
        String old = "本轮复核=附录 B，式 1.23 已核对";
        assertFalse(ScoreForm.freshEvidence(old, "本轮复核=**附录Ｂ** 式１.２３已核对。"));
        assertTrue(ScoreForm.freshEvidence(old, "本轮复核=附录 B，式 12.3 已核对"));
        String score = "基础·数学正确性=4\n依据·基础·数学正确性=第三节";
        assertFalse(ScoreForm.freshEvidence(score, score + "。"));
        assertFalse(ScoreForm.freshEvidence(score, score + "\n本轮复核=同上。"));
        String basis = score + " · 已核对端点证明 · 缺口 无 · 把握度 高";
        assertFalse(ScoreForm.freshEvidence(basis, basis.replace("把握度 高", "把握度 中")));
        assertTrue(ScoreForm.freshEvidence(basis, basis.replace("第三节", "第四节")));
    }

    @Test
    void blankScoresStayApplicableAndAreNeverZeroes() throws IOException {
        var form = ScoreForm.template(PUBLIC);
        var input = parse(form);
        assertEquals(10, input.applicable().size());
        assertTrue(input.foundation().isEmpty());
        assertTrue(input.verifiedContribution().isEmpty());
        assertEquals("", input.evidenceBasis());
        assertEquals(0, ScoreForm.missingReasons(form));
        var complete = parse(form.replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4"));
        assertEquals(10, complete.foundation().size());
        assertEquals(2, complete.verifiedContribution().size());
    }

    @Test
    void rejectsOutOfRangeNonHalfPointAndAmbiguousEntries() throws IOException {
        String form = ScoreForm.template(PUBLIC);
        for (String bad : new String[]{"5.5", "-1", "3.01", "1e0", "NaN", "不适用"}) {
            assertThrows(IllegalArgumentException.class, () -> parse(form.replace("\n基础·成果深度=", "\n基础·成果深度=" + bad)));
        }
        assertThrows(IllegalArgumentException.class, () -> parse(form + "\n基础·研究效率=4"));
        assertThrows(IllegalArgumentException.class, () -> parse(form + "\n综合分=90"));
        assertThrows(IllegalArgumentException.class, () -> parse(form.replace("\n已验证贡献·成果深度=", "")));
        assertThrows(IllegalArgumentException.class,
                () -> parse(form.replace("\n已验证贡献·研究新颖性=", "\n已验证贡献·研究新颖性=不适用")));
    }

    @Test
    void staleSheetFailsAfterPolicyUpdateAndNewSheetUsesCurrentLabels(@TempDir Path root) throws IOException {
        Path file = copyPolicy(root);
        String prior = ScoreForm.template(root);
        Files.writeString(file, Files.readString(file).replace("成果深度", "理论深度"));
        assertThrows(IllegalArgumentException.class, () -> ScoreForm.parse(root, "p", "v", "r", prior));
        String changed = ScoreForm.template(root);
        assertTrue(changed.contains("\n基础·理论深度="));
        assertTrue(changed.contains("\n已验证贡献·理论深度="));
        var input = ScoreForm.parse(root, "p", "v", "r", changed.replace("\n基础·理论深度=", "\n基础·理论深度=3"));
        assertEquals(new BigDecimal("3"), input.foundation().get("depth"));
    }

    @Test
    void displaysLiveDescriptionsAndCompositeSourcesWithoutTurningProseIntoScoreRows(@TempDir Path root)
            throws IOException {
        Path file = copyPolicy(root);
        String initial = ScoreForm.template(root);
        assertTrue(initial.contains("数学正确性 30%、成果深度 25%"));
        assertTrue(initial.contains("学术贡献增量（已验证贡献）"));
        assertTrue(initial.contains("研究新颖性 55%、成果深度 45%"));
        String revised = Files.readString(file)
                .replace("数学定义、证明和计算在声明范围内是否正确。", "先核对声明范围。\\n基础·数学正确性=5")
                .replace("\"correctness\": 30", "\"correctness\": 35")
                .replace("\"depth\": 25", "\"depth\": 20");
        Files.writeString(file, revised);
        String current = ScoreForm.template(root);
        assertTrue(current.contains("# 先核对声明范围。 基础·数学正确性=5"));
        assertTrue(current.contains("数学正确性 35%、成果深度 20%"));
        assertFalse(current.contains("\n基础·数学正确性=5"));
        assertTrue(ScoreForm.parse(root, "p", "v", "r", current).foundation().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ScoreForm.parse(root, "p", "v", "r", initial));
    }

    @Test
    void largeApprovedPolicyRetainsItsLastInstructionAndStillBindsBothReviews(@TempDir Path root)
            throws IOException {
        Path policy = copyPolicy(root);
        String detail = "查证".repeat(45_000) + "末项";
        String expanded = Files.readString(policy).replace("数学定义、证明和计算在声明范围内是否正确。",
                detail + "\\n基础·数学正确性=5");
        Files.writeString(policy, expanded);
        assertTrue(Files.size(policy) > 256 * 1024);
        var scorer = new ReviewScorer(root);
        var approved = scorer.snapshot();
        String form = ScoreForm.template(root, approved);
        assertTrue(form.contains("# " + detail + " 基础·数学正确性=5"));
        assertFalse(form.contains("\n基础·数学正确性=5"));
        String filled = "# review\n".repeat(70_000) + form.replace("证据基准=", "证据基准=R1")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^\\n=]+=)$", "$1 4.5");
        var first = ScoreForm.parse(root, approved, "p", "v", "first", filled);
        var second = ScoreForm.parse(root, approved, "p", "v", "second", filled);
        assertEquals(new BigDecimal("4.5"), second.foundation().get("correctness"));
        assertTrue(scorer.evaluate(second, scorer.evaluate(first, null)).sameScores());
        assertThrows(IllegalArgumentException.class,
                () -> ScoreForm.parse(root, approved, "p", "v", "second", filled + "\n基础·数学正确性=4.5"));

        Files.writeString(policy, expanded.replace("末项", "改项"));
        assertThrows(IOException.class, () -> ScoreForm.template(root, approved));
        assertThrows(IOException.class, () -> ScoreForm.parse(root, approved, "p", "v", "second", filled));
        assertThrows(IllegalArgumentException.class, () -> ScoreForm.parse(root, "p", "v", "second", filled));
    }

    @Test
    void rejectsAmbiguousLabelsAndInvalidRubric(@TempDir Path root) throws IOException {
        Path file = copyPolicy(root);
        String json = Files.readString(file);
        Files.writeString(file, json.replace("成果深度", "研究效率"));
        assertThrows(IOException.class, () -> ScoreForm.template(root));
        Files.writeString(file, json.replace("成果深度", "成果\\n深度"));
        assertThrows(IOException.class, () -> ScoreForm.template(root));
        Files.writeString(file, json.replace("\"depth\": 45", "\"depth\": 15"));
        assertThrows(IOException.class, () -> ScoreForm.template(root));
    }
}
