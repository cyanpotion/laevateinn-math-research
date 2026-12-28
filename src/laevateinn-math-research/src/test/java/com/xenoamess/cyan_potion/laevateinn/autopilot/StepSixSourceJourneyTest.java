package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Both transports see the same synthetic events. Website evidence never substitutes for registered PDF pages. */
class StepSixSourceJourneyTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FIRST = "https://example.test/trees";
    private static final String SECOND = "https://example.test/paths";
    private static final String CORRECTION = FIRST + "/%E5%8B%98%E8%AF%AF";
    private static final String HISTORY = SECOND + "/history";
    private static final String BODY = """
            A tree is connected [1]. A simple path has distinct vertices [2].
            # References
            [1] Example. Trees. 2024. %s
            [2] Example. Paths. 2025. %s
            """.formatted(FIRST, SECOND);
    @TempDir Path home;
    private Stage.Context context;

    @Test void directSearchRetainsTheTwoCorrectionPagesAfterRevision() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", StepSixSourceJourneyTest::reply);
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var result = client.respondRound("fixture", "chosen", "high", "Audit", BODY, true, ignored -> {}, ignored -> {});
            assertEquals(List.of(FIRST, CORRECTION, HISTORY), result.searchSources());
            check(result.text(), result.searchSources());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeSearchRetainsTheTwoCorrectionPagesWithoutCountingSearchHits() throws Exception {
        CodexRoundProbeTest.runLocal(home.resolve("native"), "unused-loopback-probe", true,
                StepSixSourceJourneyTest::reply, server -> {
                    server.startRoundThread("gpt-5.4", "Audit");
                    server.startTurn(BODY, "high");
                    var result = server.awaitCompletion(Duration.ofSeconds(30), ignored -> {});
                    assertTrue(result.successful());
                    assertEquals(List.of(CORRECTION, HISTORY), result.searchSources());
                    check(result.text(), result.searchSources());
                });
    }

    private static void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            var stream = new StringBuilder();
            event(stream, "response.created", Map.of("id", "resp_fixture", "status", "in_progress"));
            var items = JSON.createArrayNode();
            var actions = List.of(Map.of("type", "search", "query", "trees", "sources",
                            List.of(Map.of("type", "url", "url", FIRST))),
                    Map.of("type", "open_page", "url", FIRST + "/勘误#changes"),
                    Map.of("type", "find_in_page", "url", HISTORY, "pattern", "Updates"));
            for (var action : actions) {
                items.addObject().put("type", "web_search_call").put("id", "ws_" + items.size())
                        .put("status", "completed").set("action", JSON.valueToTree(action));
            }
            items.addObject().put("type", "message").put("id", "msg_fixture").put("status", "completed")
                    .put("role", "assistant").put("phase", "final_answer").putArray("content").addObject()
                    .put("type", "output_text").put("text", audit().toString());
            for (int i = 0; i < items.size(); i++) {
                stream.append("data: ").append(JSON.writeValueAsString(Map.of("type", "response.output_item.done",
                        "output_index", i, "item", items.get(i)))).append("\n\n");
            }
            event(stream, "response.completed", Map.of("id", "resp_fixture", "status", "completed", "output", items));
            CodexRoundProbeTest.stream(exchange, stream.toString());
        }
    }

    private static void event(StringBuilder stream, String type, Map<String, ?> response) throws IOException {
        stream.append("data: ").append(JSON.writeValueAsString(Map.of("type", type, "response", response))).append("\n\n");
    }

    private static ObjectNode audit() {
        var data = JSON.createObjectNode().put("mode", "audit");
        data.putArray("pending");
        var faults = data.putObject("faults");
        for (var fault : ReferenceAudit.Fault.values()) faults.putArray(fault.name());
        var rows = data.putArray("rows");
        for (int i = 1; i <= 2; i++) {
            String claim = i == 1 ? "A tree is connected" : "A simple path has distinct vertices";
            var ref = rows.addObject().put("id", "R" + i).put("origin", i == 1 ? FIRST : SECOND)
                    .put("corrections", i == 1 ? CORRECTION : HISTORY).put("locator", "PDF p.1").put("quote", claim);
            var citation = rows.addObject().put("id", "C" + i).put("ref", "R" + i).put("claim", claim)
                    .put("use", "MATHEMATICAL").put("locator", "Statement and proof");
            var quote = citation.putArray("quote");
            quote.addObject().put("page", 1).put("text", claim);
            quote.addObject().put("page", 2).put("text", i == 1 ? "Tree proof" : "Path proof");
            for (var row : List.of(ref, citation)) {
                var checks = row.putObject("checks");
                for (var metric : row == ref ? ReferenceStageTable.workMetrics(false)
                        : ReferenceStageTable.citationMetrics(ReferenceAudit.Use.MATHEMATICAL)) {
                    checks.putObject(metric.name()).put("result", "PASS").put("basis", "合成书目与分段原文已核对。");
                }
            }
        }
        return data;
    }

    @BeforeEach void reviseTheManuscriptWithoutChangingItsTwoSources() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Paths", "Are trees connected?").id(), "stable").id();
        book.saveDraft(id, "Original", BODY.replace("A tree", "Every tree"));
        for (int i = 0; i < 2; i++) {
            String claim = i == 0 ? "A tree is connected" : "A simple path has distinct vertices";
            Path pdf = home.resolve("source-" + i + ".pdf");
            Files.write(pdf, PaperPdf.draft("Example", claim + "\n"
                    + "Background\n".repeat(56) + (i == 0 ? "Tree proof" : "Path proof")));
            var reply = SourceDesk.save(book, id, 1, home, profile, "操作=登记\n编号=S" + (i + 1)
                    + "\n题名=Example\n来源=" + (i == 0 ? FIRST : SECOND) + "\n版本=v1\n页码=1-2\nPDF=" + pdf);
            assertTrue(reply.contains("已登记"), reply);
        }
        book.saveDraft(id, "Revised", BODY);
        assertEquals(2, SourceDesk.carryUnchanged(book, id, 2, profile));
        var revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 6).dispatch(revision, "rules");
        context = new Stage.Context(book, home, profile, run, 2, 70, revision);
    }

    private void check(String text, List<String> sources) throws Exception {
        var data = JSON.readTree(text);
        ReferenceSubmission.validate(data, false);
        var answer = new Stage.Answer(data, "initial", true, Instant.EPOCH, Instant.EPOCH.plusSeconds(1),
                false, StepReport.Meaning.COMPLETE, sources);
        var record = ReferenceStageArchive.packet(context, answer, null, Set.of());
        var search = record.at("/coordinator/correctionSearch");
        assertEquals(2, search.path("listed").intValue());
        assertEquals(0, search.path("pending").intValue());
        assertEquals(CORRECTION, search.at("/checks/0/page").textValue());
        assertEquals(HISTORY, search.at("/checks/1/page").textValue());
        var index = ReferenceStageInventory.scan("manifest", "pdf", BODY, BODY);
        var freeze = new ReferenceAudit.Freeze(context.id(), context.revision(), "round", index.manifest());
        var table = ReferenceStageTable.read(context, index, freeze, answer, "test");
        assertTrue(table.locations().get("C1").endsWith("#page=1,2"));
        assertTrue(table.locations().get("C2").endsWith("#page=1,2"));
        assertNotEquals(table.locations().get("C1"), table.locations().get("C2"));
        ((ObjectNode) data.at("/rows/1/quote/1")).put("page", 1);
        assertThrows(IOException.class, () -> ReferenceStageTable.read(context, index, freeze, answer, "test"));
    }
}
