package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ReviewPairTest {
    private static final String RECEIPT = "RV1-" + "1".repeat(64);
    private static final String EXTERNAL = "EXT1-" + "2".repeat(64);
    private static final String PROOF = "基础·证明完整度";
    private static final String NOVELTY = "已验证贡献·研究新颖性";
    private static final String OPTIONAL = "基础·研究效率";
    @TempDir Path home;
    private Notebook book;
    private String id;
    private final ObjectNode blind = JsonNodeFactory.instance.objectNode().put("basis", RECEIPT);
    private final ObjectNode scores = blind.putObject("scores");

    @BeforeEach void start() throws IOException {
        var rules = Path.of("math_research_public");
        for (String file : new RuleLoader(rules).snapshot(5, RuleLoader.Role.INDEPENDENT).paths()) {
            Path target = home.resolve(rules).resolve(file);
            Files.createDirectories(target.getParent());
            Files.copy(rules.resolve(file), target);
        }
        book = new Notebook(home, home);
        id = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
        book.saveDraft(id, "Trees", "Consider a finite tree.");
        for (String line : ReviewDesk.template(book, id, 1, home, home).lines().toList()) {
            if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                scores.putObject(line.substring(0, line.length() - 1)).put("score", 4).put("reason", "本次私有内容");
            }
        }
        score(OPTIONAL).put("score", "不适用");
        score("基础·数学正确性").set("score", DecimalNode.valueOf(new BigDecimal("2.00")));
        score(PROOF).put("score", 3.5);
    }

    private ObjectNode score(String label) { return (ObjectNode) scores.get(label); }

    private String form(String reviewer) throws IOException {
        return ReviewDesk.template(book, id, 1, home, home)
                .replace("审稿编号=", "审稿编号=" + reviewer)
                .replace("证据基准=", "证据基准=" + EXTERNAL)
                .replace("本轮复核=", "本轮复核=私有复核内容")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4")
                .replaceAll("(?m)^(依据·[^=\\n]+)=$", "$1=未变项的私有内容")
                .replace("基础·数学正确性=4", "基础·数学正确性=2")
                .replace(OPTIONAL + "=4", OPTIONAL + "=不适用")
                .replace(PROOF + "=未变项的私有内容", PROOF + "=附录 A 第 3 行，已核对边界条件")
                .replace(NOVELTY + "=未变项的私有内容", NOVELTY + "=引理 B 对照文献第 2 页")
                .replace("【审稿意见与复核】\n", "【审稿意见与复核】\n# 本版核对码 " + RECEIPT + "\n# 协调者复核 私有结论\n")
                .replace("无建设性意见=", "无建设性意见=是")
                .replace("无实质改进空间=", "无实质改进空间=是");
    }

    private static String decided(String reviewer, String form, boolean complete) {
        return ReviewStageArchive.withDecision(form, reviewer, "auto-" + UUID.randomUUID(), complete,
                "a".repeat(64), "b".repeat(64));
    }

    private ReviewPair load(String reviewer) throws IOException {
        return ReviewPair.load(book, id, 1, home, home, reviewer, blind);
    }

    @Test void onlyTheChangedRawScoresAndTheirOwnPriorEvidenceReachTheCoordinator() throws IOException {
        var reviewer = "auto-" + UUID.randomUUID();
        var saved = ReviewStageArchive.save(book, id, 1, home, home, reviewer, decided(reviewer, form(reviewer), true));
        var snapshot = new ReviewHistory(home, id).snapshot();
        score(NOVELTY).put("score", 5);
        var pair = load(reviewer);
        assertNotNull(pair);
        assertEquals(reviewer, pair.previous());
        assertEquals(Set.of(PROOF, NOVELTY), pair.observations().keySet());
        assertThrows(UnsupportedOperationException.class, pair.observations()::clear);
        String text = pair.material();
        assertTrue(text.contains("上一次自动审稿编号 previous=" + reviewer));
        assertTrue(text.contains(PROOF) && text.contains("上轮原分 4，本轮原分 3.5") && text.contains("附录 A 第 3 行"));
        assertTrue(text.contains(NOVELTY) && text.contains("上轮原分 4，本轮原分 5") && text.contains("引理 B"));
        assertFalse(text.contains("私有") || text.contains("协调者") || text.contains("基础·研究新颖性")
                || text.contains(EXTERNAL) || text.contains(RECEIPT) || text.contains("a".repeat(64)));
        assertFalse(pair.toString().contains("附录"));
        score(PROOF).put("score", 4.0);
        score(NOVELTY).put("score", 4);
        assertNull(load(reviewer));
        score(PROOF).put("score", 3);
        assertNull(load("auto-" + UUID.randomUUID()));
        blind.put("basis", EXTERNAL);
        assertNull(load(reviewer));
        blind.put("basis", "RV1-" + "3".repeat(64));
        assertNull(load(reviewer));
        blind.put("basis", RECEIPT);
        score(OPTIONAL).put("score", 3);
        assertNull(load(reviewer));
        score(OPTIONAL).put("score", "不适用");
        score(NOVELTY).putNull("score");
        assertNull(load(reviewer));
        score(NOVELTY).put("score", 4);
        assertNotNull(load(reviewer));
        assertEquals(snapshot, new ReviewHistory(home, id).snapshot());
        Files.writeString(book.store().open(id).directory().resolve(saved.location()), "uncommitted");
        assertNull(load(reviewer));
    }

    @Test void neverFallsBackToAnOlderReviewWhenTheLastOneCannotBeUsed() throws IOException {
        var reviewer = "auto-" + UUID.randomUUID();
        ReviewStageArchive.save(book, id, 1, home, home, reviewer, decided(reviewer, form(reviewer), true));
        assertNotNull(load(reviewer));
        var incomplete = "auto-" + UUID.randomUUID();
        ReviewStageArchive.save(book, id, 1, home, home, incomplete, decided(incomplete, form(incomplete), false));
        assertNull(load(reviewer));
        assertNull(load(incomplete));
        var legacy = "auto-" + UUID.randomUUID();
        ReviewStageArchive.save(book, id, 1, home, home, legacy, form(legacy));
        assertNull(load(legacy));
        var missing = "auto-" + UUID.randomUUID();
        String withoutReason = form(missing).replace("附录 A 第 3 行，已核对边界条件", "");
        ReviewStageArchive.save(book, id, 1, home, home, missing, decided(missing, withoutReason, true));
        assertNull(load(missing));
        var secret = "auto-" + UUID.randomUUID();
        var unsafe = form(secret).replace("附录 A 第 3 行", "Bearer synthetic");
        ReviewStageArchive.save(book, id, 1, home, home, secret, decided(secret, unsafe, true));
        assertNull(load(secret));
        var local = "auto-" + UUID.randomUUID();
        ReviewDesk.save(book, id, 1, home, home, decided(local, form(local), true), true);
        assertNull(load(local));
        ReviewDesk.save(book, id, 1, home, home, form("manual"));
        assertNull(load("manual"));
        assertNull(load(local));
    }

    @Test void aSharedLegacyBasisStillRequiresTheCurrentEditionAndUnchangedRules() throws IOException {
        var reviewer = "auto-" + UUID.randomUUID();
        String legacy = form(reviewer).replace(EXTERNAL, "references-1").replace("# 本版核对码 " + RECEIPT + "\n", "");
        ReviewStageArchive.save(book, id, 1, home, home, reviewer, decided(reviewer, legacy, true));
        assertNull(load(reviewer));
        blind.put("basis", "references-1");
        assertNotNull(load(reviewer));
        Path policy = home.resolve("math_research_public/docs/research/RESEARCH_REVIEW_V2.json");
        var original = Files.readAllBytes(policy);
        Files.writeString(policy, "\n", StandardOpenOption.APPEND);
        assertNull(load(reviewer));
        Files.write(policy, original);
        assertNotNull(load(reviewer));
        book.saveDraft(id, "Trees", "Consider a larger finite tree.");
        assertNull(load(reviewer));
        assertNull(ReviewPair.load(book, id, 2, home, home, reviewer, blind));
    }
}
