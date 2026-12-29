package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicScouting;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class OpeningSearchFormatTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 12, 27);
    private static final String PAGE = "https://example.org/paths";
    private static final List<String> FIELDS = List.of("channels", "terms", "limits");

    private static ObjectNode data() {
        var data = JSON.createObjectNode();
        data.putArray("channels").add(" 合成目录 ").add("预印本索引");
        data.putArray("terms").add("finite paths").add("edge count");
        data.putArray("limits").add("未查纸本").add("仅查英文");
        data.putArray("prior").addObject().put("reference", "A. Example, Counting Edges (2024).")
                .put("url", PAGE).put("locator", "Theorem 1").put("assumptions", "有限路径")
                .put("result", "边数等于顶点数减一").put("comparison", "相同条件下已有本结论")
                .put("relation", "covered");
        return data;
    }

    private static OpeningStageSearch parse(ObjectNode data) throws IOException {
        return OpeningStageSearch.parse(data, DATE, List.of(PAGE));
    }

    @Test void promptShowsTheThreeScalarFieldsAsValidJsonInsideData() throws IOException {
        String prompt = StageReply.instruction(new OpeningStage().format(false));
        assertTrue(prompt.contains(TopicScouting.priorWorkCheck()));
        String example = prompt.lines().filter(line -> line.startsWith("{\"channels\"")).findFirst().orElseThrow();
        var fields = (ObjectNode) JSON.readTree(example);
        assertEquals(3, fields.size());
        for (var key : FIELDS) assertTrue(fields.path(key).isTextual());
        ObjectNode comparison = data().setAll(fields);
        assertTrue(parse(comparison).report().contains("已查渠道 " + fields.path("channels").textValue()));
    }

    @Test void structuredSearchDetailsProduceTheSameReportWithoutChangingTheReplyOrInventingPages()
            throws IOException {
        var lists = data();
        var strings = data().put("channels", "合成目录、预印本索引").put("terms", "finite paths、edge count")
                .put("limits", "未查纸本、仅查英文");
        assertEquals(parse(strings), parse(lists));
        assertEquals(" 合成目录 ", lists.at("/channels/0").textValue());
        lists.putArray("limits").add("无");
        assertEquals(parse(strings.put("limits", "无")), parse(lists));
        lists.putArray("channels").add(PAGE);
        lists.putArray("sources").add(PAGE);
        var unconfirmed = OpeningStageSearch.parse(lists, DATE, List.of());
        assertTrue(unconfirmed.report().contains("检索页对照 无可用回传"));
        assertTrue(unconfirmed.report().contains("未匹配编号 [1]"));
    }

    @Test void everyListItemMustIndividuallyPassContentAndPrivacyChecks() throws IOException {
        for (String key : FIELDS) {
            for (String invalid : List.of("[]", "[1]", "[true]", "[null]", "[{}]", "[[\"text\"]]")) {
                var input = data();
                input.set(key, JSON.readTree(invalid));
                assertThrows(IOException.class, () -> parse(input));
            }
            for (String bad : List.of(" ", "无", "待核。", "Ｎ／Ａ", "a\nb", "end\r", "\nstart", "a\u2028b",
                    "local@example.invalid", "file:///private/sample")) {
                var input = data();
                input.putArray(key).add("有效内容").add(bad);
                var failure = assertThrows(IOException.class, () -> parse(input));
                assertFalse(failure.getMessage().contains("example.invalid"));
            }
        }
    }

    @Test void longSearchFieldsAndFullBibliographiesRetainEveryItem() throws IOException {
        var input = data();
        var terms = input.putArray("terms");
        for (int i = 0; i < 50; i++) terms.add("term " + i);
        terms.add("a".repeat(1501)).add("last term");
        var first = (ObjectNode) input.at("/prior/0");
        first.put("comparison", "逐项核对".repeat(400));
        for (int i = 2; i <= 101; i++) input.withArray("prior").add(first.deepCopy().put("url", PAGE + i));
        var checked = parse(input);
        assertTrue(checked.report().contains("term 49、" + "a".repeat(1501) + "、last term"));
        assertEquals(101, checked.count());
        assertTrue(checked.references().endsWith(PAGE + "101"));
        ((ObjectNode) input.at("/prior/100")).remove("locator");
        assertThrows(IOException.class, () -> parse(input));
    }

    @Test void listsAreNeverAcceptedAsEvidenceFieldsOrManuscriptText() {
        for (var key : List.of("reference", "url", "locator", "assumptions", "result", "comparison", "relation")) {
            var input = data();
            var prior = (ObjectNode) input.at("/prior/0");
            String text = prior.get(key).textValue();
            prior.putArray(key).add(text);
            assertThrows(IOException.class, () -> parse(input));
        }
        for (var key : List.of("title", "derivative")) {
            var input = data();
            input.putArray(key).add("A new theorem");
            assertThrows(IOException.class, () -> OpeningStageSearch.field(input, key));
        }
        var missing = data();
        missing.remove("prior");
        assertThrows(IOException.class, () -> parse(missing));
        var invalid = data();
        ((ObjectNode) invalid.at("/prior/0")).put("url", PAGE + "?foo=bar");
        assertThrows(IOException.class, () -> parse(invalid));
    }

    private static Stage.Context pending(Path home, String question) throws IOException {
        var profile = home.resolve("player");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Paths", question).id(), "").id();
        var revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, book.run(id).orElseThrow().dispatch(revision, "synthetic-rules"));
        return new Stage.Context(book, home, profile, run, 0, 70, revision);
    }

    @Test void aSearchStillNeedsTransportConfirmationAndAConsistentConclusion(@TempDir Path home) throws Exception {
        var context = pending(home, "How many edges?");
        var book = context.notebook();
        var id = context.id();
        var stage = new OpeningStage();
        var now = Instant.now();
        var reply = StageReply.parse("""
                {"status":"COLLISION","summary":"前作已覆盖。","quote":"前作已覆盖。","gaps":[],"data":%s}
                """.formatted(data()));
        var noSearch = new Stage.Answer(reply.data(), "one", false, now, now, false, reply.meaning(), List.of());
        assertTrue(stage.apply(context, noSearch, null).receipts().isEmpty());
        var conflict = new Stage.Answer(reply.data(), "two", true, now, now, false,
                StepReport.Meaning.COMPLETE, List.of(PAGE));
        assertTrue(stage.apply(context, conflict, null).receipts().isEmpty());
        var path = OpeningStage.priorPath(context.run().history().size());
        assertTrue(book.store().readEvidence(id, path).isEmpty());
        var searched = new Stage.Answer(reply.data(), "three", true, now, now, false, reply.meaning(), List.of(PAGE));
        var result = stage.apply(context, searched, null);
        assertEquals(List.of(StepReport.Check.OVERLAP), result.receipts().stream().map(StepReport.Receipt::check).toList());
        var saved = book.store().readCommittedEvidence(id, path, 65536).orElseThrow();
        assertTrue(new String(saved, UTF_8).contains("已查渠道 合成目录、预印本索引\n检索词与别名 finite paths、edge count\n"));
        assertTrue(book.store().open(id).versions().isEmpty());
    }

    @Test void onlyACitedAndBuiltFirstEditionCanReachJournalSelection(@TempDir Path home) throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var stage = new OpeningStage();
        var input = data().put("title", "Counting Path Endpoints");
        ((ObjectNode) input.at("/prior/0")).put("relation", "partial").put("comparison", "未计算端点数");
        String body = """
                # Abstract
                We count the endpoints of a nontrivial finite path.

                # Introduction
                The edge count for paths is known [1]. We count endpoints instead.

                Theorem. Every finite path with at least two vertices has two endpoints.

                Proof. Only the first and last vertices in path order have degree one.
                Every intermediate vertex has two neighbors. The first and last are distinct.
                """;
        String question = "How many endpoints does a path have?";
        var bad = pending(home.resolve("bad"), question);
        var now = Instant.now();
        var rejected = stage.apply(bad, new Stage.Answer(input.put("body", body.replace("[1]", "[2]")),
                "bad-citation", true, now, now, false, StepReport.Meaning.COMPLETE, List.of(PAGE), null, null, true), null);
        assertTrue(rejected.receipts().isEmpty());
        assertTrue(rejected.gaps().getFirst().contains("缺少对应书目"));
        assertTrue(bad.notebook().store().open(bad.id()).versions().isEmpty());

        var good = pending(home.resolve("good"), question);
        var reply = StageReply.parse("""
                {"status":"COMPLETE","summary":"初稿已写好。","quote":"初稿已写好。","gaps":[],"data":%s}
                """.formatted(input.put("body", body)));
        var evidence = stage.apply(good, new Stage.Answer(reply.data(), "candidate", true,
                now, now, false, reply.meaning(), List.of(PAGE), null, null, true), null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var report = new StepReport(evidence.revision(), reply.summary(), reply.meaning(), reply.quote(),
                evidence.gaps(), evidence.receipts());
        var run = good.run();
        assertEquals(2, run.finish(run.pending().id(), good.currentRevision(), report).step());
        assertTrue(good.notebook().articleBuildVerified(good.id(), 1));
    }
}
