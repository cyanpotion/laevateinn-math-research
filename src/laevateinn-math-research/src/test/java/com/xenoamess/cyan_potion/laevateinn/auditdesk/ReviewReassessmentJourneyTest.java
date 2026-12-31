package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ReviewReassessmentJourneyTest {
    private static final Path HOME = Path.of("");
    private static final String TITLE = "Counting edges of a finite path";
    private static final String FIRST = """
            # Proposition
            A path on $n$ vertices has $n-1$ edges for $n \\geq 2$.
            # Proof
            In path order each vertex except the first has one edge to its predecessor.
            These edges exhaust the path.
            """;
    private static final String SECOND = FIRST.replace("\\geq 2", "\\geq 1")
            + "For a singleton there are no such edges, in agreement with the formula.\n";
    private static final String BASIS = "paths-baseline-R1";
    private static final String RECHECK = "前版第 4 行逐对枚举相邻点，核对每条边只由后一个端点计入";
    @TempDir Path root;

    // Use a separate verified-novelty score so the contribution delta has the opposite sign
    // from the difference between the two historical assessments.
    private record Marks(String general, String correctness, String verifiedNovelty) {}
    private static final Marks ORIGINAL = new Marks("2", "2", "2");
    private static final Marks REASSESSED = new Marks("3.5", "2.5", "3");
    private static final Marks CURRENT = new Marks("4", "3.5", "2.5");

    private static final Pattern EVIDENCE = Pattern.compile("(?m)^依据·([^=\\n]+)=$");

    private static String reason(String dimension) {
        return switch (dimension) {
            case "基础·数学正确性" -> "前驱与边逐项对应";
            case "基础·研究新颖性" -> "对照 R1 的路径计数口径";
            case "基础·成果深度" -> "结论只涉及路径的边数";
            case "基础·证明完整度" -> "从每条边反查后一个端点";
            case "基础·Lean 形式化质量" -> "核对形式化范围是否包括首个顶点";
            case "基础·反例与边界分析" -> "对比单点与两点的退化情形";
            case "基础·文献调查质量" -> "复查 R1 的路径长度约定";
            case "基础·研究效率" -> "直接计数避免按路径长度逐案归纳";
            case "基础·可复现性" -> "用三点路径逐边重算";
            case "基础·研究方向价值" -> "检验将同一计数法推广到森林的条件";
            case "已验证贡献·研究新颖性" -> "区分 P1 与 R1 的参数下界";
            case "已验证贡献·成果深度" -> "限定 P1 相对 R1 的适用范围";
            default -> throw new AssertionError(dimension);
        };
    }

    private static String fill(String template, String reviewer, String observation, Marks marks) {
        var form = template.replaceAll("(?m)^((?:独立)?审稿编号=)$", "$1" + reviewer)
                .replace("\n证据基准=\n", "\n证据基准=" + BASIS + "\n")
                .replace("\n本轮复核=\n", "\n本轮复核=" + observation + "\n")
                .replaceAll("(?m)^基础·数学正确性=$", "基础·数学正确性=" + marks.correctness())
                .replaceAll("(?m)^已验证贡献·研究新颖性=$", "已验证贡献·研究新颖性=" + marks.verifiedNovelty())
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=" + marks.general())
                .replace("\n无建设性意见=", "\n无建设性意见=是")
                .replace("\n无实质改进空间=", "\n无实质改进空间=是");
        return EVIDENCE.matcher(form).replaceAll(row -> row.group() + observation + " · " + reason(row.group(1))
                + " · 缺口 一般图不在验证范围内 · 把握度 中");
    }

    private static void assertPair(String text) {
        assertTrue(text.contains("手录前版重评 · 第 1 版第 1 轮 → 第 2 版第 2 轮"), text);
        assertTrue(text.contains("前版历史原分 | 前版重评 | 本版评分 | 重评差"), text);
        var rows = text.lines().map(String::strip).toList();
        assertTrue(rows.contains("数学正确性 | 2 | 2.5 | 3.5 | +1"), text);
        assertTrue(rows.contains("已验证贡献 · 研究新颖性 | 2 | 3 | 2.5 | -0.5"), text);
        assertTrue(rows.contains("数学成果质量 | 40 | 64 | 77 | +13"), text);
        assertTrue(rows.contains("研究可信度 | 40 | 67 | 78.5 | +11.5"), text);
        assertTrue(rows.contains("学术贡献增量 | 40 | 64.5 | 63.5 | -1"), text);
    }

    private static ReviewStageArchive.Round automatic(Notebook book, String id, Path profile, String review,
                                                        String observation) throws IOException {
        String next = ReviewDesk.template(book, id, 2, HOME, profile);
        assertFalse(next.contains(RECHECK));
        return ReviewStageArchive.save(book, id, 2, HOME, profile, review, fill(next, review, observation, CURRENT));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    void pairedScoresSurviveRestartAndDoNotSupplyEitherAutomaticRound() throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var id = book.start(book.topics().add(TITLE, "How many edges does a finite path have?").id(), "").id();
        book.saveArticle(id, 0, TITLE, FIRST);
        assertTrue(book.articleBuildVerified(id, 1));
        ReviewDesk.save(book, id, 1, HOME, profile, fill(ReviewDesk.template(book, id, 1, HOME, profile),
                "first-reader", "第 1 版第 2 行从两个顶点的路径核对命题下界", ORIGINAL));
        book.saveArticle(id, 1, TITLE, SECOND);
        assertTrue(book.articleBuildVerified(id, 2));
        ReviewDesk.save(book, id, 2, HOME, profile, fill(ReviewDesk.template(book, id, 2, HOME, profile),
                "current-reader", "第 2 版第 6 行代入单点路径，计数结果为零", CURRENT));

        var before = new ReviewHistory(profile, id).read();
        var run = book.run(id).orElseThrow();
        assertEquals(2, before.size());
        assertNotEquals(before.getFirst().result().input().revision(), before.getLast().result().input().revision());
        var discussion = ReviewDesk.excerpt(book, id, 2, HOME, profile);
        assertTrue(discussion.contains("第 2 版手录审稿共 1 轮"), discussion);
        assertTrue(ReviewDesk.canReassess(book, id, 2, HOME, profile));
        String blank = ReviewDesk.previousTemplate(book, id, 2, HOME, profile);
        assertFalse(blank.contains("first-reader") || blank.contains("current-reader") || blank.contains(BASIS));
        var emptyFields = ScoreForm.template(HOME.resolve("math_research_public")).lines()
                .filter(line -> line.endsWith("=") && !line.startsWith("#")).toList();
        assertTrue(blank.lines().toList().containsAll(emptyFields));
        String saved = ReviewDesk.savePrevious(book, id, 2, HOME, profile,
                fill(blank, "paired-reader", RECHECK, REASSESSED));
        assertPair(saved);
        assertFalse(saved.contains("first-reader") || saved.contains("current-reader") || saved.contains("paired-reader"));

        var reopened = new Notebook(root, profile);
        var archive = new ReviewHistory(profile, id);
        var paired = archive.snapshot();
        assertEquals(before, paired.entries());
        assertEquals(1, paired.reassessments().size());
        var separate = paired.reassessments().getFirst();
        assertEquals(1, separate.previousRound());
        assertEquals(2, separate.currentRound());
        assertEquals(before.getFirst().result().input().revision(), separate.result().input().revision());
        assertTrue(separate.form().contains(RECHECK));
        assertEquals(discussion, ReviewDesk.excerpt(reopened, id, 2, HOME, profile));
        String report = ReviewDesk.report(reopened, id, 2, HOME, profile);
        assertPair(report);
        assertFalse(report.contains("满足初筛") || report.contains("未取得本批前版独立重评"), report);
        assertEquals(run, reopened.run(id).orElseThrow());

        String first = "auto-" + UUID.randomUUID();
        String second = "auto-" + UUID.randomUUID();
        var one = automatic(reopened, id, profile, first, "第 2 版第 4 行按路径次序验证每个前驱唯一");
        assertTrue(one.complete() && one.clear());
        assertFalse(one.paired());
        assertFalse(ReviewStageArchive.current(reopened, id, 2, HOME, profile, first, "paired-reader", null, null));
        var two = automatic(reopened, id, profile, second, "第 2 版第 5 行逐条反查每条边的两个相邻端点");
        assertTrue(two.complete() && two.clear() && two.paired());
        assertEquals(first, two.previousId());
        assertTrue(ReviewStageArchive.current(reopened, id, 2, HOME, profile, second, first, null, null));
        var continued = archive.snapshot();
        assertEquals(4, continued.entries().size());
        assertEquals(paired.reassessments(), continued.reassessments());
        assertPair(ReviewDesk.report(new Notebook(root, profile), id, 2, HOME, profile));
        assertEquals(run, reopened.run(id).orElseThrow());
    }
}
