package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Isolated("Sets an unusable legacy interpreter property")
class TopicReviewTest {
    private static final String TOOL = "analysis/review_topics.py";
    private static final Path RULES = Path.of("math_research_public");
    private static final String CANDIDATE = """
            {"title":"点|集\\t\\"树\\"","question":"Which trees?","field":"图论",
             "source":"https://example.org/tree","evidence":"甲\\r\\n乙","reason":"需|复核",
             "condition":"核对","overlap":"clear","confidence":"中","localDecision":true,
             "points":[4,4,4,3,3,2,3,4]}
            """;

    @TempDir Path root;

    @Test
    void missingInterpreterDoesNotBlockReservationOrScoring() throws Exception {
        String key = "laevateinn.python";
        String previous = System.setProperty(key, root.resolve("PRIVATE-MISSING.exe").toString());
        try {
            var draw = new TopicDraw(new TopicPool(root, RULES), UUID.randomUUID(), root.resolve("shelf"),
                    1, "图论", Map.of(), List::of, () -> true,
                    request -> "{\"cutoff\":\"2025-01-01\",\"candidates\":[" + CANDIDATE + "]}", 1);
            var result = draw.run(draw.preview(), ignored -> {});
            assertEquals(1, result.batch().cards().size(), result::message);
            assertEquals("B", result.batch().cards().getFirst().grade());
            assertFalse(result.message().contains("PRIVATE-MISSING"));
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test
    void delegatedReviewMatchesThePinnedToolsTablesAndReportByteForByte() throws IOException {
        Path folder = Files.createDirectory(root.resolve("batch"));
        var issues = new ArrayList<String>();
        var row = TopicReview.parse("T1", new JsonMapper().readTree(CANDIDATE));
        var reviewed = new TopicReview(RULES, folder).review(List.of(row), issues);
        assertTrue(issues.isEmpty());
        assertEquals(Map.of("T1", new TopicReview.Assessment("70", "B", "66 C")), reviewed);
        String nl = System.lineSeparator();
        String candidate = "编号\t题目\t来源" + nl + "\"T1\"\t\"点|集\t\"\"树\"\"\"\t\"https://example.org/tree\"\n";
        String proposed = "编号\t问题动机\t新增内容\t数学后果\t适用范围\t文献排查\t先导证据\t证明路线\t形式化可行性"
                + "\t把握度\t冻结理由\t处置\t取舍依据\t复评条件\t证据" + nl
                + "\"T1\"\t\"4\"\t\"4\"\t\"4\"\t\"3\"\t\"3\"\t\"2\"\t\"3\"\t\"4\"\t\"中\"\t\"\""
                + "\t\"未入选\"\t\"需|复核\"\t\"核对\"\t\"甲\r\n乙\"\n";
        assertEquals(candidate, Files.readString(folder.resolve("candidates.tsv")));
        assertEquals(proposed, Files.readString(folder.resolve("proposals.tsv")));
        assertEquals(proposed.replace("未入选", "条件预研"), Files.readString(folder.resolve("reviews.tsv")));
        assertEquals("T1\tB" + nl, Files.readString(folder.resolve("bands.tsv")));
        Path report = folder.resolve("topic-review.md");
        assertEquals((report + nl).repeat(2), Files.readString(folder.resolve("review.log")));
        assertEquals("""
                # batch · 开题审核 v1.0

                [全量登记](candidates.tsv) · [原始分与判断](reviews.tsv)

                登记和审核各 1 题。A 0、B 1、C 0、D 0、X 0、待补 0。
                优先审议 0，条件预研 1，未入选 0。保守复算将新增内容降低一级。

                ## 优先审议（0）

                ## 有条件预研（1）

                | 编号 | 题目 | 总分 /100 | 档位 | 保守分及档位 | 取舍依据 | 复评条件 |
                |---|---|---:|---|---|---|---|
                | T1 | 点&#124;集\t"树" | 70 | B | 66 C | 需&#124;复核 | 核对 |

                ## 未入选 · D 档低分暂缓（0）

                ## 未入选 · C 档仅预研（0）

                ## 未入选 · 冻结、待补或其他原因（0）

                ## 全量评分与证据

                各项 0～5 分，缺项不折算总分。

                | 编号 | 问题动机 | 新增内容 | 数学后果 | 适用范围 | 文献排查 | 先导证据 | 证明路线 | 形式化可行性 | 数学价值 /70 | 研究证据 /30 | 把握度 | 来源 | 证据 |
                |---|---|---|---|---|---|---|---|---|---|---|---|---|---|
                | T1 | 4 | 4 | 4 | 3 | 3 | 2 | 3 | 4 | 53 | 17 | 中 | https://example.org/tree | 甲<br>乙 |
                """.replace("\n", nl), Files.readString(report));
    }

    @ParameterizedTest
    @ValueSource(strings = {"review.log", "bands.tsv", "proposals.tsv", "candidates.tsv", "reviews.tsv", "topic-review.md"})
    void preexistingOutputIsNotTrustedOrOverwritten(String name) throws IOException {
        var review = new TopicReview(RULES, root);
        var row = TopicReview.parse("T1", new JsonMapper().readTree(CANDIDATE));
        Path occupied = Files.writeString(root.resolve(name), "T1\tA\n");
        var issues = new ArrayList<String>();
        assertThrows(IOException.class, () -> review.review(List.of(row), issues));
        assertTrue(issues.isEmpty());
        assertEquals("T1\tA\n", Files.readString(occupied));
    }

    @Test
    void snapshotUsesRawBytesButStagingVerifiesAndWritesTheTrustedNormalizedTool() throws Exception {
        String lf = Files.readString(Path.of("math_research_public", TOOL)).replace("\r\n", "\n");
        Path source = root.resolve(TOOL);
        Files.createDirectories(source.getParent());
        Files.writeString(source, lf);
        String digest = sha256(source);
        TopicReview.preflight(root, digest);
        Files.writeString(source, lf.replace("\n", "\r\n"));
        assertThrows(IOException.class, () -> TopicReview.preflight(root, null));
        assertThrows(IOException.class, () -> TopicReview.preflight(root, digest));
        TopicReview.preflight(root, sha256(source));
        Path batch = Files.createDirectory(root.resolve("batch"));
        new TopicReview(root, batch);
        assertArrayEquals(lf.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Files.readAllBytes(batch.resolve("review_topics.py")));

        Files.writeString(source, "# modified after preflight");
        assertThrows(IOException.class, () -> TopicReview.preflight(root, sha256(source)));
        Path blocked = Files.createDirectory(root.resolve("blocked"));
        assertThrows(IOException.class, () -> new TopicReview(root, blocked));
        assertFalse(Files.exists(blocked.resolve("review_topics.py")));
    }

    @Test
    void missingScriptDoesNotDiscloseTheInstallationDirectory() {
        var error = assertThrows(IOException.class, () -> TopicReview.preflight(root, "0".repeat(64)));
        assertTrue(error.getMessage().contains("选题工具"));
        assertFalse(error.getMessage().contains(root.toString()));
    }

    private static String sha256(Path source) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source)));
    }
}
