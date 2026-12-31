package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReviewBasisTest {
    private static final String TITLE = "Counting edges of paths";
    private static final String PATHS = "A. Example, Paths (2024).";
    private static final String TREES = "B. Example, Trees (2025).";
    private static final String URL = "https://example.org/paths";
    private static final String OTHER = "https://example.org/trees";
    private static final String BODY = """
            # Abstract
            We count the edges of finite paths.

            # Introduction
            We use the definition of a path [1] and a tree [2].

            Theorem 1. A path on $n$ vertices has $n-1$ edges.

            Proof. Every edge joins a consecutive pair. There are exactly $n-1$ such pairs.
            """.strip();
    @TempDir Path root;
    private Notebook book;
    private String id;

    @BeforeEach void init() throws IOException {
        book = new Notebook(root, root);
        id = book.start(book.topics().add(TITLE, "How many edges?").id(), "stable").id();
    }

    private Stage.Context current() throws IOException {
        return new Stage.Context(book, root, root, book.run(id).orElseThrow(),
                book.store().open(id).versions().size(), 70, Stage.revisionOf(book, id));
    }

    private Stage.Context open(List<String> pages) throws Exception {
        assumeTrue(TexCompiler.available());
        var data = new JsonMapper().createObjectNode().put("channels", "合成资料目录").put("terms", "paths")
                .put("limits", "仅含合成样例").put("title", TITLE).put("body", BODY);
        var prior = data.putArray("prior");
        for (String reference : List.of(PATHS, TREES)) {
            boolean first = reference.equals(PATHS);
            prior.addObject().put("reference", reference).put("url", first ? URL : OTHER)
                    .put("locator", first ? "p. 2, Theorem 1" : "p. 5 上轮评分 4.5")
                    .put("assumptions", "有限图").put("result", "路径是树").put("relation", "partial")
                    .put("comparison", "不得进入盲审的旧评价");
        }
        return open(data, pages);
    }

    private Stage.Context open(ObjectNode data, List<String> pages) throws Exception {
        var request = book.saveRun(id, book.run(id).orElseThrow().dispatch(Stage.revisionOf(book, id), "rules"));
        var now = Instant.now();
        var result = new OpeningStage().apply(current(), new Stage.Answer(data, "private-request", true, now,
                now, false, StepReport.Meaning.COMPLETE, pages, null, null, true), null);
        String quote = "初稿已写完。";
        var report = new StepReport(result.revision(), quote, StepReport.Meaning.COMPLETE, quote,
                result.gaps(), result.receipts());
        var passed = book.saveRun(id, request.finish(request.pending().id(), result.revision(), report));
        assertEquals(ResearchRun.Action.PASS, passed.history().getLast().action(), result.gaps().toString());
        return current();
    }

    @Test void absentManuscriptAndUncompiledNotesSupplyNoBasis() throws Exception {
        assertTrue(ReviewBasis.read(current()).isEmpty());
        book.saveDraft(id, TITLE, "First note [1].\n\n# References\n[1] " + PATHS + " " + URL);
        assertTrue(ReviewBasis.read(current()).isEmpty());
    }

    @Test void missingInventoryDiffersFromDamageToARegisteredBuild() throws Exception {
        assumeTrue(TexCompiler.available());
        book.saveArticle(id, 0, TITLE, "An old manuscript without references.");
        var context = current();
        assertTrue(ReviewBasis.read(context).isEmpty());
        Files.writeString(book.store().open(id).directory().resolve("editions/v001/build.json"), "{}");
        assertThrows(IOException.class, () -> ReviewBasis.read(context));
    }

    @Test void aNoMatchOpeningLeavesNoHintsForTheFirstSourcesAddedInALaterEdition() throws Exception {
        assumeTrue(TexCompiler.available());
        var data = new JsonMapper().createObjectNode().put("title", TITLE)
                .put("body", BODY.replace("We use the definition of a path [1] and a tree [2].",
                        "A path consists of vertices in order joined by consecutive edges."));
        data.putArray("prior");
        var opening = open(data, List.of(URL, OTHER));
        assertEquals(2, opening.run().step());
        assertTrue(book.articleBuildVerified(id, 1));
        assertTrue(ReferenceStageInventory.readOpening(opening).works().isEmpty());
        assertThrows(IOException.class, () -> ReferenceStageInventory.read(opening));
        assertTrue(ReviewBasis.read(opening).isEmpty());

        book.saveArticle(id, 1, TITLE, BODY + "\n\n# References\n[1] " + PATHS + " " + URL + "\n[2] " + TREES + " " + OTHER);
        var basis = ReviewBasis.read(current()).orElseThrow();
        assertTrue(basis.material().contains("C2 R2"));
        assertFalse(basis.material().contains("开题检索定位线索"));
        assertFalse(basis.material().contains("未发现匹配前作"));
    }

    @Test void lastMatchedLocatorSurvivesALargeArchivedOpening() throws Exception {
        assumeTrue(TexCompiler.available());
        var pages = new ArrayList<String>();
        String prefix = "https://example.org/related/" + "x".repeat(2000) + "/";
        for (int i = 0; i < 2100; i++) pages.add(prefix + i);
        var data = new JsonMapper().createObjectNode().put("channels", "合成资料目录").put("terms", "paths")
                .put("limits", "仅含合成样例").put("title", TITLE);
        var prior = data.putArray("prior");
        var body = new StringBuilder(BODY);
        String locator = "Definition 12345, Theorem 12345, Section 12345";
        for (int i = 1; i <= 101; i++) {
            String url = URL + "/" + i;
            pages.add(url);
            prior.addObject().put("reference", "A. Example, Path " + i + " (2024).").put("url", url)
                    .put("locator", locator).put("assumptions", "有限图").put("result", "路径是树")
                    .put("relation", "partial").put("comparison", "不可用于盲审的比较");
            if (i > 2) body.append("\n\nA related example is given in [").append(i).append("].");
        }
        var context = open(data.put("body", body.toString()), pages);
        String material = ReviewBasis.read(context).orElseThrow().material();
        assertTrue(material.contains("R101 " + locator + "\n"));
        assertFalse(material.contains(prefix));
        assertFalse(material.contains("不可用于盲审的比较"));
    }

    @Test void onlySafeMatchedCoordinatesSurviveAndNumbersAreNotDocumentIdentities() throws Exception {
        var context = open(List.of(OTHER, URL + "?tracking=absent"));
        var original = ReviewBasis.read(context).orElseThrow();
        assertEquals(original, ReviewBasis.read(context).orElseThrow());
        assertTrue(original.externalId().matches("EXT1-[a-f0-9]{64}"));
        assertTrue(original.receiptId().matches("RV1-[a-f0-9]{64}"));
        String material = original.material();
        assertTrue(material.startsWith("外部文献基准 " + original.externalId() + "\n本版核对码 " + original.receiptId()));
        assertTrue(material.contains("R1 p. 2, Theorem 1\n"));
        assertTrue(material.contains("C1 R1 5:"));
        assertTrue(material.contains("C2 R2 5:"));
        assertTrue(material.contains(URL));
        for (String excluded : List.of("tracking", "private-request", "合成资料", "上轮评分", "旧评价", "路径是树",
                "p. 5", "有限图", id, root.toString())) assertFalse(material.contains(excluded), excluded);
        assertFalse(original.toString().contains(URL));

        String reordered = BODY.replace("path [1] and a tree [2]", "path [2] and a tree [1]")
                + "\n\n# References\n[1] " + TREES + " " + OTHER + "\n[2] " + PATHS + " " + URL;
        book.saveArticle(id, 1, TITLE, reordered);
        assertThrows(IOException.class, () -> ReviewBasis.read(context));
        var moved = ReviewBasis.read(current()).orElseThrow();
        assertEquals(original.externalId(), moved.externalId());
        assertNotEquals(original.receiptId(), moved.receiptId());
        assertTrue(moved.material().contains("C1 R2 5:"));
        assertTrue(moved.material().contains("R2 p. 2, Theorem 1\n"));

        book.saveArticle(id, 2, TITLE, reordered.replace("2024", "2026"));
        var replaced = ReviewBasis.read(current()).orElseThrow();
        assertNotEquals(moved.externalId(), replaced.externalId());
        assertFalse(replaced.material().contains("p. 2, Theorem 1"));
    }

    @Test void absentTransportPageDoesNotSupplyAHintAndRecommittedComparisonIsRejected() throws Exception {
        var context = open(List.of(OTHER));
        assertFalse(ReviewBasis.read(context).orElseThrow().material().contains("开题检索定位线索"));
        String path = "research/opening/attempt-1-prior.txt";
        byte[] bytes = book.store().readCommittedEvidence(id, path, 4 << 20).orElseThrow();
        var modified = new String(bytes, UTF_8).replace("Theorem 1", "Theorem 2");
        book.store().saveEvidence(id, path, modified.getBytes(UTF_8));
        assertThrows(IOException.class, () -> ReviewBasis.read(context));
    }

    @Test void addressDetailsAreBoundWithoutSendingQueryOrFragment() throws Exception {
        assumeTrue(TexCompiler.available());
        String body = "A path is a tree [1].\n\n# References\n[1] " + PATHS + " " + URL + "?v=one#page";
        book.saveArticle(id, 0, TITLE, body);
        var first = ReviewBasis.read(current()).orElseThrow();
        assertFalse(first.material().contains("?v=one"));
        assertFalse(first.material().contains("#page"));
        book.saveArticle(id, 1, TITLE, body.replace("?v=one", "?v=two"));
        var other = ReviewBasis.read(current()).orElseThrow();
        assertNotEquals(first.externalId(), other.externalId());
        assertNotEquals(first.receiptId(), other.receiptId());
    }
}
