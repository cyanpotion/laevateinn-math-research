package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class TopicActualCountTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String KEY = "a".repeat(64);
    private static final String RULES = "b".repeat(64);

    @TempDir Path profile;

    private TopicPool pool() throws IOException {
        return new TopicPool(profile, Path.of("math_research_public"));
    }

    private static ObjectNode candidate(int number) {
        var row = JSON.createObjectNode().put("title", "Topic " + number).put("question", "Question " + number)
                .put("field", "图论").put("source", "https://example.org/topics/" + number)
                .put("evidence", "第 2 节").put("overlap", "clear").put("confidence", "中")
                .put("localDecision", true).put("reason", "新增分类").put("condition", "复核边界");
        var points = row.putArray("points");
        for (int i = 0; i < 8; i++) points.add(4);
        return row;
    }

    private static String response(int count, ObjectNode... more) {
        var result = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var rows = result.putArray("candidates");
        IntStream.rangeClosed(1, count).forEach(i -> rows.add(candidate(i)));
        rows.addAll(List.of(more));
        return result.toString();
    }

    @ParameterizedTest @ValueSource(ints = {8, 12})
    void tenKeepsEveryQualifiedCardAndTheOriginalTarget(int qualified) throws IOException {
        String reply = response(qualified);
        var batch = pool().accept(10, "图论", List.of(), reply);
        assertEquals(10, batch.target());
        assertEquals(qualified, batch.registered());
        assertEquals(qualified, batch.cards().size());
        assertEquals(qualified == 8 ? 2 : 0, batch.deficit());
        assertTrue(batch.selectionSummary().contains(qualified == 8
                ? "实际收录 8 张，比目标少 2 张" : "实际收录 12 张，超过目标 2 张"));
        assertTrue(batch.issues().isEmpty(), batch::selectionSummary);
        var folder = Path.of(batch.report()).getParent();
        assertEquals(reply, Files.readString(folder.resolve("research.json")));
        assertEquals(batch.selectionSummary(), Files.readString(folder.resolve("selection.txt")));
        assertEquals(batch.cards(), pool().cards());
        assertEquals(batch, pool().latestReveal().orElseThrow());
    }

    @Test void positiveWeightsCanExceedEvenARoundedZeroButDisabledAndUnlistedFieldsStayOut() throws IOException {
        var weights = Map.of("图论", 1, "分析", 99, "代数", 0);
        var batch = pool().accept(10, "数学", List.of(), weights, response(12,
                candidate(13).put("field", "代数"), candidate(14).put("field", "其他")));
        assertEquals(Map.of("图论", 0, "分析", 10, "代数", 0), batch.targets());
        assertEquals(12, batch.cards().size());
        assertEquals(0, batch.deficit());
        assertEquals(batch.targets(), batch.remaining());
        assertTrue(batch.selectionSummary().contains("图论  ·  实得 12 张，建议 0 张，超过建议数 12 张"));
        assertEquals(List.of("T13 主领域已禁用", "T14 主领域不在目标内"), batch.issues());
        assertEquals(batch, pool().latestReveal().orElseThrow());
    }

    @Test void oneSearchUsesTheSameIdForTheRequestAndTheWholeReview() throws IOException {
        var owner = UUID.randomUUID();
        Path shelf = profile.resolve("shelf");
        var calls = new AtomicInteger();
        TopicDraw.Search search = request -> {
            assertEquals(1, calls.incrementAndGet());
            return response(12);
        };
        var draw = new TopicDraw(pool(), owner, shelf, 10, "图论", Map.of(), List::of, () -> true, search);
        var result = draw.run(draw.preview(), ignored -> {});
        String id = draw.requestId().toString();
        var batch = result.batch();
        assertEquals(1, calls.get(), result::message);
        assertEquals(id, batch.id());
        assertEquals(12, batch.cards().size(), result::message);
        assertTrue(batch.cards().stream().allMatch(card -> id.equals(card.batchId())));
        assertEquals(profile.resolve("topics").resolve(id), Path.of(batch.report()).getParent());
        assertEquals(batch, pool().latestReveal().orElseThrow());
        var next = new TopicDraw(pool(), owner, shelf, 10, "图论", Map.of(), List::of, () -> true, search);
        assertNotEquals(draw.requestId(), next.requestId());
        assertEquals(1, calls.get());
    }

    @Test void aLargeReplyKeepsEveryQualifiedCardAndReplaysLateIssuesWithoutAnotherSearch() throws IOException {
        var failed = candidate(10_003).put("overlap", "search_failed").put("reason", "检索失败，未评分");
        var points = failed.putArray("points");
        for (int i = 0; i < 8; i++) points.addNull();
        String reply = response(10_001, candidate(1), failed, candidate(10_004).put("points", "invalid"));
        var calls = new AtomicInteger();
        var draw = new TopicDraw(pool(), UUID.randomUUID(), profile.resolve("shelf"), 10, "图论",
                Map.of(), List::of, () -> true, request -> {
                    assertEquals(1, calls.incrementAndGet());
                    return reply;
                });
        var result = draw.run(draw.preview(), ignored -> {});
        var batch = result.batch();
        assertEquals(10_004, batch.registered(), result::message);
        assertEquals(10, batch.target());
        assertEquals(10_001, batch.cards().size());
        for (int i = 0; i < batch.cards().size(); i++) assertEquals("Topic " + (i + 1), batch.cards().get(i).title());
        assertEquals(List.of("T10002 与本批 T1 重复", "T10003 检索失败，未评分", "T10004 缺少八维原分"),
                batch.issues());
        assertEquals(List.of("F", "F"), batch.discards().stream().map(TopicPool.Card::grade).toList());
        assertEquals(List.of("Topic 1", "Topic 10004"), batch.discards().stream().map(TopicPool.Card::title).toList());
        var directory = profile.resolve("topics").resolve(draw.requestId().toString());
        assertEquals(reply, Files.readString(directory.resolve("research.json")));
        assertEquals(batch.selectionSummary(), Files.readString(directory.resolve("selection.txt")));
        for (String name : List.of("proposals.tsv", "candidates.tsv", "reviews.tsv")) {
            String table = Files.readString(directory.resolve(name));
            assertEquals(10_003, table.lines().count());
            assertTrue(table.contains("\"T10002\""));
            assertFalse(table.contains("\"T10003\""));
        }
        var reopened = pool();
        assertEquals(batch, reopened.latestReveal().orElseThrow());
        assertEquals(batch.cards(), reopened.cards());
        assertEquals(1, calls.get());
    }

    @Test void longFieldsSurviveScoringAndReopeningWhileInvalidRowsStayOut() throws IOException {
        String title = "Tree ".repeat(2_000) + "counts";
        String evidence = "𝑥".repeat(131_073) + " \"原文\"\t第 3 节\r\nhttps://example.org/tree";
        String reply = response(0,
                candidate(1).put("title", title).put("source", "见证据").put("evidence", evidence),
                candidate(2).put("reason", "证".repeat(9_000) + "\0"),
                candidate(3).put("evidence", false));
        var batch = pool().accept(1, "图论", List.of(), reply);
        assertEquals(3, batch.registered());
        assertEquals(List.of("T2 字段无效 reason", "T3 字段无效 evidence"), batch.issues());
        assertEquals(1, batch.cards().size());
        var card = batch.cards().getFirst();
        assertEquals("B", card.grade());
        assertEquals(title, card.title());
        assertEquals(evidence, card.evidence());
        var directory = Path.of(batch.report()).getParent();
        assertEquals(reply, Files.readString(directory.resolve("research.json")));
        for (String table : List.of("proposals.tsv", "reviews.tsv")) {
            var row = TopicRatingTable.read(directory.resolve(table), TopicRatingTable.REVIEWS).get("T1");
            assertEquals(evidence, row.get("证据"));
        }
        assertTrue(Files.readString(Path.of(batch.report())).contains(evidence.replace("\r\n", "<br>")));
        assertEquals(batch, pool().latestReveal().orElseThrow());
        assertEquals(List.of(card), pool().cards());
    }

    @Test void lateCandidatesStillRequireEvidenceNoveltyAndValidScores() throws IOException {
        var pool = pool();
        pool.trash(pool.add("Topic 16", "已丢弃").id());
        var batch = pool.accept(10, "图论", List.of("Ｔｏｐｉｃ １５"), response(10,
                candidate(11).put("source", "待核"), candidate(1),
                candidate(13).put("overlap", "uncertain"), candidate(14).put("freeze", "前作覆盖"),
                candidate(15), candidate(16), candidate(17), candidate(18).put("points", "无效"), candidate(19)));
        assertEquals(19, batch.registered());
        assertEquals(12, batch.cards().size());
        assertEquals(List.of("Topic 17", "Topic 19"), batch.cards().stream().skip(10).map(TopicPool.Card::title).toList());
        assertEquals(List.of("T11 缺少可定位的前作链接", "T12 与本批 T1 重复", "T13 与前作的重合情况待核",
                "T14 冻结", "T15 与已知论文重复", "T16 重复题目在垃圾桶中", "T18 缺少八维原分"), batch.issues());
        assertThrows(IllegalStateException.class, () -> pool.add("Topic 14", "另一个表述"));
    }

    @ParameterizedTest @ValueSource(ints = {0, 2, 3})
    void aSingleRequestKeepsTheEntireReviewEvenWithNoResultsOrSurplusCards(int qualified) throws IOException {
        var candidates = IntStream.rangeClosed(1, qualified)
                .mapToObj(i -> candidate(i).put("field", i == 1 ? "分析" : "图论")).toArray(ObjectNode[]::new);
        String reply = response(0, candidates);
        var calls = new AtomicInteger();
        var draw = new TopicDraw(pool(), UUID.randomUUID(), profile.resolve("shelf"), 1, "数学",
                Map.of("图论", 3, "分析", 1), List::of, () -> true, request -> {
                    assertEquals(1, calls.incrementAndGet());
                    assertTrue(request.contains("单抽也可收录 0 张或多张"));
                    assertTrue(request.contains("正权重领域即使建议数为 0 也可收录"));
                    assertTrue(request.contains("\"candidates\":[]"));
                    return reply;
                });
        var result = draw.run(draw.preview(), ignored -> {});
        var batch = result.batch();
        assertEquals(1, calls.get(), result::message);
        assertEquals(1, batch.target());
        assertEquals(Map.of("图论", 1, "分析", 0), batch.targets());
        assertEquals(qualified, batch.registered());
        assertEquals(qualified, batch.cards().size(), result::message);
        assertEquals(qualified == 0 ? 1 : 0, batch.deficit());
        assertTrue(batch.issues().isEmpty(), batch::selectionSummary);
        assertEquals(draw.requestId().toString(), batch.id());
        var folder = profile.resolve("topics").resolve(batch.id());
        assertEquals(reply, Files.readString(folder.resolve("research.json")));
        assertEquals(batch.selectionSummary(), Files.readString(folder.resolve("selection.txt")));
        assertEquals(List.of(batch), pool().batches());
        assertEquals(batch.cards(), pool().cards());
        if (qualified == 0) {
            assertTrue(batch.report().isEmpty());
            assertTrue(batch.selectionSummary().contains("登记 0 题，实际收录 0 张"));
            assertTrue(pool().latestReveal().isEmpty());
        } else {
            assertEquals("分析", batch.cards().getFirst().field());
            assertTrue(batch.selectionSummary().contains("超过目标 " + (qualified - 1) + " 张"));
            assertEquals(batch, pool().latestReveal().orElseThrow());
        }
    }

    @Test void anEmptySingleReviewDoesNotReplayOrDeleteThePreviousCards() throws IOException {
        var first = pool().accept(1, "图论", List.of(), response(2));
        assertEquals(first, pool().latestReveal().orElseThrow());
        var empty = pool().accept(1, "图论", List.of(), response(0));
        assertEquals(List.of(first, empty), pool().batches());
        assertEquals(first.cards(), pool().cards());
        assertTrue(pool().latestReveal().isEmpty());
    }

    private static TopicDraw.Checkpoint pending() {
        return new TopicDraw.Checkpoint(UUID.randomUUID().toString(), List.of(new TopicDraw.Turn(RULES, "")), 1);
    }

    private static String archiveKey(TopicDraw.Checkpoint draw) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("archive:" + draw.id()).getBytes(StandardCharsets.UTF_8)));
    }

    @Test void aNewRequestPreservesTheLegacyReviewAndEveryUnconfirmedTurn() throws Exception {
        var pool = pool();
        var part = pool.accept(10, "图论", List.of(), response(8));
        var old = new TopicDraw.Checkpoint(UUID.randomUUID().toString(),
                List.of(new TopicDraw.Turn(RULES, part.id()), new TopicDraw.Turn(RULES, "")), 5);
        pool.reserve(KEY, null, old);
        var reveal = pool.latestReveal().orElseThrow();
        assertEquals(old.id(), reveal.id());
        assertEquals(8, reveal.cards().size());
        var lost = pending();
        var next = pending();
        pool.reserve(KEY, old, lost);
        pool.reserve(KEY, lost, next);
        var reopened = pool();
        assertEquals(old, reopened.drawSnapshot(archiveKey(old)).checkpoint());
        assertEquals(lost, reopened.drawSnapshot(archiveKey(lost)).checkpoint());
        assertEquals(next, reopened.drawSnapshot(KEY).checkpoint());
        assertEquals(reveal, reopened.latestReveal().orElseThrow());
    }

    @Test void staleOrCollidingReservationsCannotReplaceEitherRecord() throws Exception {
        var pool = pool();
        var old = pending();
        var unrelated = pending();
        String archive = archiveKey(old);
        pool.reserve(KEY, null, old);
        pool.reserve(archive, null, unrelated);
        var file = profile.resolve("topics/pool.json");
        byte[] original = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> pool.reserve(KEY, null, pending()));
        assertThrows(IOException.class, () -> pool.reserve(KEY, old, unrelated));
        assertThrows(IOException.class, () -> pool.reserve(KEY, old, pending()));
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(old, pool().drawSnapshot(KEY).checkpoint());
        assertEquals(unrelated, pool().drawSnapshot(archive).checkpoint());
    }
}
