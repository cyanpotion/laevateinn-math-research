package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Answer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Evidence;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceStageTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ORIGIN = "https://example.org/trees";
    private static final String QUOTE = "Every tree is connected";
    private static final String NO_WEB_SOURCE = "引用核验缺少可核对的网页来源，未采纳本轮答复。请重新检索并核对公开原文。";
    private static final String INITIAL = "本版全篇参考文献及引用初核已完成，仍需独立盲核及对照。";
    private static final String BLIND = "本版全篇参考文献及引用的独立盲核已完成。";
    private static final String FINISHED = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
    private static final String BODY = "# Introduction\nEvery tree is connected [1].\n\n"
            + "# References\n[1] A. Example. Tree properties. 2025. " + ORIGIN;
    private static final String PATH_CLAIM = "Every two vertices in a tree are joined by a path";
    private static final Path HOME = Path.of("").toAbsolutePath();
    private static final String PROMPT = "docs/research/REFERENCE_AUDIT_PROMPT.md";
    private final ReferenceStage stage = new ReferenceStage();
    @TempDir Path root;

    private static Answer answer(ObjectNode data, String id, long t, boolean blind) {
        return new Answer(data, id, true, Instant.ofEpochSecond(t), Instant.ofEpochSecond(t + 1), blind, Meaning.COMPLETE);
    }

    private static ObjectNode table() {
        var audit = JSON.createObjectNode().put("mode", "audit");
        var rows = audit.putArray("rows");
        var ref = rows.addObject().put("id", "R1").put("origin", ORIGIN).put("locator", "p.1")
                .put("corrections", ORIGIN + "/history").put("quote", QUOTE);
        var citation = rows.addObject().put("id", "C1").put("claim", QUOTE).put("ref", "R1")
                .put("locator", "p.1").put("quote", QUOTE).put("use", "MATHEMATICAL");
        var refChecks = ref.putObject("checks");
        for (var metric : List.of("AUTHENTICITY", "METADATA", "CORRESPONDENCE", "CORRECTIONS")) {
            refChecks.putObject(metric).put("result", "PASS").put("basis", "合成样例书目与来源逐项对照");
        }
        var citeChecks = citation.putObject("checks");
        for (var metric : List.of("CORRESPONDENCE", "ORIGINAL_TEXT", "MATHEMATICS")) {
            citeChecks.putObject(metric).put("result", "PASS").put("basis", "引用中的树与给定定义一致");
        }
        var faults = audit.putObject("faults");
        for (var fault : List.of("UNDISCLOSED_SECONDARY", "FABRICATION_OR_ATTRIBUTION", "SUBSTANTIVE_ERROR")) {
            faults.putArray(fault);
        }
        audit.putArray("pending");
        return audit;
    }

    private static ObjectNode compare() {
        var data = JSON.createObjectNode().put("mode", "compare");
        data.putArray("compared").add("R1").add("C1");
        data.putArray("pending");
        data.putArray("rulings");
        data.putArray("rechecks");
        return data;
    }

    private Context ready(boolean formal) throws Exception {
        return ready(formal, BODY);
    }

    private Context ready(boolean formal, String body) throws Exception {
        return ready(formal, body, 10);
    }

    private Context ready(boolean formal, String body, int limit) throws Exception {
        assumeTrue(!formal || TexCompiler.available(), "A local TeX engine is needed to exercise actual edition receipts");
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add("A tree", "Is it connected?").id(), "", limit).id();
        if (formal) notebook.saveArticle(id, 0, "Trees", body);
        else notebook.saveDraft(id, 0, "Trees", body);
        var run = notebook.run(id).orElseThrow();
        String revision = Stage.revisionOf(notebook, id);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(revision, "earlier");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        notebook.saveRun(id, run);
        return new Context(notebook, HOME, profile, run, 1, 70, revision);
    }

    private Context start() throws Exception {
        var c = ready(true);
        return pending(c.notebook(), c.profile(), c.run());
    }

    private Context pending(Notebook notebook, Path profile, ResearchRun ready) throws Exception {
        var rules = RuleLoader.selected(HOME, profile).snapshot(6, RuleLoader.Role.COORDINATOR);
        String revision = Stage.revisionOf(notebook, ready.id());
        var pending = ready.dispatch(revision, rules.digest());
        notebook.saveRun(ready.id(), pending);
        int edition = notebook.store().open(ready.id()).versions().size();
        return new Context(notebook, HOME, profile, pending, edition, 70, revision);
    }

    static RuleSelection privateRules(Path home, Path profile) throws IOException {
        var library = profile.resolveSibling("audit-rules");
        Files.createDirectories(library.resolve("docs/research"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{
                "4":["Proof.md"],
                "5":["Review.md","docs/research/REVIEW_RUBRIC.md","docs/research/RESEARCH_REVIEW_V2.json",
                     "analysis/render_review_zh.py"],
                "6":["docs/research/REFERENCE_AUDIT_PROMPT.md","docs/research/REFERENCE_AUDIT.md",
                     "docs/research/REFERENCE_AUDIT_TEMPLATE.md"]},
                "sections":{"6":{"use":"自动修订并复核至通过","independent":"仅核验"}}}
                """);
        var choice = new RuleSelection(home, profile);
        choice.choosePrivate(library);
        for (var entry : Map.of("Proof.md", "EditionProof", "Review.md", "EditionReview",
                "docs/research/REFERENCE_AUDIT.md", "Check the cited edition.",
                "docs/research/REFERENCE_AUDIT_TEMPLATE.md", "List citations.").entrySet()) {
            Files.writeString(library.resolve(entry.getKey()), "LocalOnly\n" + entry.getValue());
            choice.approve(choice.preview(entry.getKey(), "2"));
        }
        Files.writeString(library.resolve(PROMPT), "LocalOnly\n## 自动修订并复核至通过\nEditionEditor\n## 仅核验\nEditionReader");
        choice.approve(choice.preview(PROMPT, "2-3,4-5"));
        Files.createDirectories(library.resolve("analysis"));
        for (String file : List.of("docs/research/REVIEW_RUBRIC.md", "docs/research/RESEARCH_REVIEW_V2.json",
                "analysis/render_review_zh.py")) {
            Files.copy(home.resolve("math_research_public").resolve(file), library.resolve(file));
        }
        choice.approve(choice.preview("docs/research/REVIEW_RUBRIC.md", "1"));
        choice.approve(choice.preview("docs/research/RESEARCH_REVIEW_V2.json", "1-3"));
        return choice;
    }

    private Path register(Context c) throws IOException {
        return register(c, "S1", ORIGIN);
    }

    private Path register(Context c, String id, String origin) throws IOException {
        return register(c, id, origin, QUOTE + "\nPrivateSourceOnly", "1");
    }

    private Path register(Context c, String id, String origin, String text, String pages) throws IOException {
        var pdf = Files.write(root.resolve("local-example-" + id + ".pdf"), PaperPdf.draft("Property", text));
        String form = SourceDesk.template(c.notebook(), c.id(), c.edition(), HOME, c.profile())
                .replace("\n编号=\n", "\n编号=" + id + "\n")
                .replace("\n题名=\n", "\n题名=Tree properties\n")
                .replace("\n来源=\n", "\n来源=" + origin + "\n")
                .replace("\n版本=\n", "\n版本=v1\n")
                .replace("\n用途=\n", "\n用途=Definition\n")
                .replace("\n页码=\n", "\n页码=" + pages + "\n")
                .replace("\nPDF=\n", "\nPDF=" + pdf + "\n");
        String saved = SourceDesk.save(c.notebook(), c.id(), c.edition(), HOME, c.profile(), form);
        assertTrue(saved.contains("已登记"), saved);
        return pdf;
    }

    private ResearchRun finish(Context c, Evidence checked) {
        String conclusion = checked.gaps().isEmpty() ? FINISHED : "本版核验仍需继续。";
        var report = new StepReport(checked.revision(), conclusion,
                checked.requiresPlayer() ? Meaning.BLOCKED : checked.gaps().isEmpty() ? Meaning.COMPLETE : Meaning.INCOMPLETE,
                conclusion,
                checked.gaps(), checked.receipts(), checked.gaps().size());
        return c.run().finish(c.run().pending().id(), checked.revision(), report);
    }

    @Test void lexicalInventoryPreservesRepeatedKeysAndRejectsUnknownDenominators() throws IOException {
        var repeated = BODY.replace("[1].", "[1][1].");
        String math = "For $x \\in [0,1]$, set $a[2] = 3$.\\[0 \\le x \\le 1\\]\n" + repeated;
        var index = ReferenceStageInventory.scan("test", "test", math, math);
        assertEquals(2, index.uses().size());
        assertNotEquals(index.uses().getFirst().column(), index.uses().getLast().column());
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("test", "test", repeated, BODY));
        for (String bad : List.of("", "No citations.", BODY.replace("[1].", "[2]."),
                BODY.replace("[1].", "[1,2]."), BODY + "\n[2] A. Year 2023. " + ORIGIN)) {
            assertThrows(IOException.class, () -> ReferenceStageInventory.scan("test", "test", bad, bad));
        }
    }

    @Test void rangesAndUnparsedNumbersCannotHideBehindOtherValidUses() throws IOException {
        String refs = BODY.substring(BODY.indexOf("\n# References"))
                + "\n[2] B. Example. Graphs. 2023. https://example.org/graphs"
                + "\n[3] C. Example. Paths. 2024. https://example.org/paths";
        for (String range : List.of("[1]-[3]", "[1] -- [3]", "[1]–[3]", "[1]\n— [3]", "[1]…[3]",
                "[1]\u00a0–\u00a0[3]", "[-2]", "[+3]",
                "[1,2]", "[1-3]", "[01]", "[２]", "［2］", "[\n2]", "[[1]]", "\\parencite{key}")) {
            String body = "See also [1][2][3]. Related results " + range + "." + refs;
            assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(body), range);
            assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", body, body), range);
        }
    }

    @Test void multipleWorksCannotBeSmuggledIntoOneBibliographyRow() throws IOException {
        for (String addition : List.of(" [2] B. Example. Paths. 2024. https://example.org/paths",
                " http://example.org/paths")) {
            String body = BODY + addition;
            assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(body));
        }
        String second = BODY.replace("Tree properties.", "Tree properties. [2] Paths.");
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", second, second));
    }

    @Test void optionalRootDegreeDoesNotConsumeAPrintedMarkerOrHideAnIndex() throws IOException {
        String body = BODY.replace("Every tree", "For $\\sqrt[3]{x}$, $\\sqrt [4]{a[2]}$ and $a[1]-[3]$. Every tree")
                .replace("Tree properties.", "Trees on $[0,1]$ and $a[3]$.");
        var index = ReferenceStageInventory.scan("", "", body, "[2][1][3]\f[1]\f[1][3]");
        assertEquals(1, index.uses().size());
        assertEquals(2, index.sites().get("C1").page());
        assertEquals(3, index.sites().get("R1").page());
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", body, "[1][3]\f[1]\f[1][3]"));
    }

    @Test void auditClaimsMustQuoteTheStatementAtThatOccurrence() throws Exception {
        String body = BODY.replace("[1].", "[1][1]. Each path is finite [1].");
        var c = ready(false, body);
        register(c);
        var index = ReferenceStageInventory.scan("manifest", "pdf", body, body);
        var freeze = new Freeze(c.id(), c.revision(), "round", index.manifest());
        var data = table();
        var rows = data.withArray("rows");
        rows.add(((ObjectNode) rows.get(1)).deepCopy().put("id", "C2"));
        var last = ((ObjectNode) rows.get(1)).deepCopy().put("id", "C3");
        rows.add(last);
        var answer = answer(data, "test", 1, false);
        assertThrows(IOException.class, () -> ReferenceStageTable.read(c, index, freeze, answer, "test"));
        last.put("claim", "Each path is finite");
        var audit = ReferenceStageTable.read(c, index, freeze, answer, "test");
        assertEquals(3, audit.uses().size());
        ((ObjectNode) rows.get(1)).put("claim", "[1][1]");
        assertThrows(IOException.class, () -> ReferenceStageTable.read(c, index, freeze, answer, "test"));
    }

    @Test void locationsRespectPageBreaksFormulaeCrLfAndRepeatedMarkers() throws Exception {
        String body = "See $a[2]$.\r\n  Trees [1][1].\r\n\r\n# References\r\n   [1] A. Example 2025. " + ORIGIN;
        var index = ReferenceStageInventory.scan("manifest", "hash", body, "[2]\f[1]\f[1]\f[1]");
        assertEquals(3, index.sites().size());
        assertEquals("2:9 P2", index.sites().get("C1").locator());
        assertEquals("2:12 P3", index.sites().get("C2").locator());
        assertEquals("5:4 P4", index.sites().get("R1").locator());
        String material = index.material();
        assertTrue(material.contains("C1 R1 2:9 P2\nC2 R1 2:12 P3"));
        assertTrue(material.contains("R1 5:4 P4 " + ORIGIN));
        assertFalse(material.contains("manifest"));
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", body, "[1]\f[2]\f[1]\f[1]"));
        assertThrows(IOException.class, () -> ReferenceStageInventory.scan("", "", body, "[2]\f[1]\f[1]"));
        var query = ReferenceStageInventory.scan("", "", body + "?private=extra", "[2][1][1][1]");
        assertFalse(query.material().contains("private"));
        assertTrue(query.material().contains("R1 5:4 P1\n"));
    }

    @Test void longBibliographiesKeepEveryCoordinateAndSafePublicLink() throws Exception {
        var body = new StringBuilder("The works are related ");
        for (int i = 1; i <= 500; i++) body.append('[').append(i).append(']');
        body.append(".\n# References");
        for (int i = 1; i <= 500; i++) {
            body.append("\n[").append(i).append("] A. Example 2025. ").append(ORIGIN).append('/').append(i);
        }
        body.append('/').append("a".repeat(200));
        var index = ReferenceStageInventory.scan("", "", body.toString(), body.toString());
        String material = index.material();
        assertEquals(1001, material.lines().count());
        assertTrue(material.contains("R500 502:1 P1 " + ORIGIN + "/500/" + "a".repeat(200) + "\n"));
        assertTrue(material.contains("C500 R500 "));
    }

    @Test void blindAndCoordinatorReceiveOnlyFrozenCoordinatesBeforeComparingTheirOwnFindings() throws Exception {
        String body = BODY.replace("# References", "A simple path is finite.\n\n".repeat(90) + "# References");
        var c = ready(true, body, 3);
        var pdf = register(c);
        var index = ReferenceStageInventory.read(c);
        String material = index.material();
        assertEquals(1, index.sites().get("C1").page());
        assertTrue(index.sites().get("R1").page() > 1, material);
        String firstNote = "初核示例的私有依据";
        String secondNote = "盲核示例的独立依据";
        var script = new ResearchPilot.Channel() {
            int calls;
            @Override public boolean valid() { return true; }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                var sources = independent ? List.of("https://example.org/unrelated-page")
                        : List.of("https://EXAMPLE.ORG:443/trees/history?extra=search-only#part",
                        ORIGIN + "/other?sig=private-only");
                return new ResearchPilot.Response(send(request, message, search, independent, step), sources);
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                calls++;
                assertTrue(calls <= 4);
                assertTrue(search);
                assertEquals(6, step);
                assertEquals(calls == 2, independent);
                assertTrue(message.input().contains(material));
                assertFalse(message.instructions().contains(material));
                for (String secret : List.of("PrivateSourceOnly", pdf.getFileName().toString(),
                        root.toString(), index.manifest(), index.pdfHash())) {
                    assertFalse(message.input().contains(secret));
                    assertFalse(message.instructions().contains(secret));
                }
                boolean comparing = calls == 3;
                assertEquals(!independent && !comparing, message.instructions().contains("先用 revise 修稿"));
                assertFalse(message.instructions().contains("本轮仅初核"));
                if (independent) assertTrue(message.instructions().contains("用自己的话说明盲核覆盖范围"));
                if (comparing) assertTrue(message.instructions().contains("用自己的话说明核验范围"));
                assertEquals(comparing, message.input().contains(firstNote));
                assertEquals(comparing, message.input().contains(secondNote));
                assertFalse(message.instructions().contains(firstNote));
                if (calls == 4) {
                    assertTrue(message.input().contains("对照未明确完成"));
                    assertFalse(message.input().contains("上轮自由文本"));
                }
                var reply = JSON.createObjectNode();
                if (comparing) {
                    reply.put("status", "INCOMPLETE").put("summary", "正文引用仍待核。上轮自由文本。").put("quote", "正文引用仍待核。");
                    var decision = compare();
                    decision.withArray("pending").add("C1");
                    reply.set("data", decision);
                } else {
                    String note = independent ? BLIND : INITIAL;
                    reply.put("status", independent ? "COMPLETE" : "INCOMPLETE").put("summary", note).put("quote", note);
                    var audit = table();
                    var check = (ObjectNode) audit.at("/rows/0/checks/CORRECTIONS");
                    check.put("basis", independent ? secondNote : firstNote);
                    reply.set("data", audit);
                }
                reply.putArray("gaps");
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(c.notebook(), HOME, c.profile(), 1, Map.of(6, stage), ignored -> {})) {
            var result = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(120, TimeUnit.SECONDS);
            assertEquals(4, script.calls);
            assertEquals(3, result.used());
            assertEquals(6, result.step());
            assertEquals(ResearchRun.Status.LIMIT, result.status());
            for (var event : result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList()) {
                var packet = ReferenceStageArchive.committed(c.notebook(), c.id(), event);
                var sites = packet.path("manuscriptSites");
                assertEquals(index.sites().get("R1").locator(), sites.path("R1").asText());
                assertEquals(index.sites().get("C1").locator(), sites.path("C1").asText());
                boolean blind = packet.has("blind");
                if (blind) {
                    assertEquals(Meaning.INCOMPLETE, event.report().meaning());
                    assertEquals(List.of(Check.COMMIT),
                            event.report().receipts().stream().map(StepReport.Receipt::check).toList());
                }
                var search = packet.path(blind ? "blind" : "coordinator").path("correctionSearch");
                assertEquals(1, search.path("sourceCount").asInt());
                assertEquals(blind ? 0 : 1, search.path("listed").asInt());
                assertEquals(blind ? 1 : 0, search.path("pending").asInt());
                assertEquals("R1", search.at("/checks/0/id").asText());
                assertEquals(ORIGIN + "/history", search.at("/checks/0/page").asText());
                assertEquals(blind, search.at("/checks/0/status").asText().contains("待核"));
                assertFalse(packet.toString().contains("private-only"));
                assertFalse(packet.toString().contains("search-only"));
                assertFalse(packet.toString().contains("unrelated-page"));
                if (blind) assertFalse(packet.path("coordinator").has("correctionSearch"));
            }
        }
    }

    @Test void emptyComparisonGapsAskTheSameCoordinatorWithoutClearingARealIssue() throws Exception {
        var c = ready(true, BODY, 2);
        register(c);
        String page = ORIGIN + "/comparison", issue = "C1 仍需核对原文的适用条件。";
        var decision = compare();
        decision.putArray("omissions");
        var reply = JSON.createObjectNode().put("status", "INCOMPLETE").put("summary", "本轮已逐项对照。")
                .put("quote", "本轮已逐项对照。");
        reply.putArray("gaps");
        reply.set("data", decision);
        String original = reply.toString();
        var script = new ResearchPilot.Channel() {
            int calls;
            @Override public boolean valid() { return true; }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) {
                String text = send(request, message, search, independent, step);
                return new ResearchPilot.Response(text, search ? List.of(calls == 3 ? page : ORIGIN) : List.of());
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                calls++;
                assertEquals(6, step);
                assertEquals(calls == 2, independent);
                assertEquals(calls <= 3, search);
                if (calls <= 2) {
                    var audit = table();
                    ((ObjectNode) audit.at("/rows/0/checks/CORRECTIONS")).put("basis", independent ? "盲核依据" : "初核依据");
                    return journeyReply(independent ? BLIND : INITIAL, audit);
                }
                if (calls == 3) return original;
                assertEquals(4, calls);
                assertTrue(message.instructions().contains("仅修复上一份最终交付的格式"));
                assertTrue(message.instructions().lines().anyMatch(line -> line.contains("对照") && line.contains("gaps")));
                for (String evidence : List.of(original, page, "初核依据", "盲核依据"))
                    assertTrue(message.input().contains(evidence), evidence);
                reply.put("summary", issue).put("quote", issue).withArray("gaps").add(issue);
                decision.withArray("pending").add("C1");
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(c.notebook(), HOME, c.profile(), 1, Map.of(6, stage), ignored -> {})) {
            var result = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(120, TimeUnit.SECONDS);
            assertEquals(4, script.calls, result.gaps()::toString);
            assertEquals(2, result.used());
            assertEquals(6, result.step());
            assertEquals(ResearchRun.Status.LIMIT, result.status());
            var event = result.history().getLast();
            assertEquals(ResearchRun.Action.RETRY, event.action());
            assertEquals(Meaning.INCOMPLETE, event.report().meaning());
            assertTrue(event.report().unresolved().contains(issue), result.gaps()::toString);
            var packet = ReferenceStageArchive.committed(c.notebook(), c.id(), event);
            assertEquals(event.attempt().calls().coordinator().toString(), packet.at("/coordinator/session").textValue());
            assertEquals("INCOMPLETE", packet.at("/coordinator/meaning").textValue());
            assertEquals("C1", packet.at("/coordinator/data/pending/0").textValue());
            assertEquals("COMPLETE", packet.at("/blind/meaning").textValue());
        }
    }

    @Test void summaryDoesNotTrustAnUnverifiedClaimOrPlayerSkip() throws Exception {
        var c = ready(false);
        var run = c.run();
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(c.revision(), "policy");
            run = run.finish(run.pending().id(), StepReport.unverified(c.revision(), "模型自报已通过 100%"));
        }
        c.notebook().saveRun(c.id(), run);
        String pending = ReferenceAuditSummary.report(c.notebook(), c.id(), 1);
        assertTrue(pending.contains("待核"));
        assertFalse(pending.contains("通过") || pending.contains("100%") || pending.contains("模型自报"));
        c.notebook().saveRun(c.id(), LegacySkip.skip(run));
        String skipped = ReferenceAuditSummary.report(c.notebook(), c.id(), 1);
        assertTrue(skipped.contains("已跳过，未验证"));
        assertFalse(skipped.contains("通过") || skipped.contains("100%"));
    }

    @Test void bothPrivateRolesMustBeApprovedAndRemainCurrentAfterReservation() throws Exception {
        var c = ready(false);
        var choice = privateRules(HOME, c.profile());
        choice.approve(choice.preview(PROMPT, "2-3"));
        assertThrows(IOException.class, () -> stage.context(c));
        choice.approve(choice.preview(PROMPT, "2-3,4-5"));
        var first = pending(c.notebook(), c.profile(), c.run());
        assertFalse(stage.needsIndependent(first));
        choice.useBundled();
        assertThrows(IOException.class, () -> stage.context(first));
        assertThrows(IOException.class, () -> stage.apply(first, answer(table(), "initial", 1, false), null));
        assertEquals(first.run(), first.notebook().run(first.id()).orElseThrow());
    }

    @Test void privateSealReopensOnlyForTheSameRulesAndStaysOutOfTheBlindRequest() throws Exception {
        var c = ready(true);
        var choice = privateRules(HOME, c.profile());
        var first = pending(c.notebook(), c.profile(), c.run());
        register(first);
        var sealed = stage.apply(first, answer(table(), "initial", 1, false), null);
        assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL), sealed.gaps().toString());
        var ready = finish(first, sealed);
        c.notebook().saveRun(c.id(), ready);
        var reopened = new Context(c.notebook(), HOME, c.profile(), ready, 1, 70, c.revision());
        assertTrue(stage.needsIndependent(reopened));
        var paper = new ResearchInstructions.Paper(c.id(), c.revision(), "Trees", "Is it connected?",
                stage.context(reopened), BODY);
        var round = new ResearchInstructions(RuleLoader.selected(HOME, c.profile())).prepare(ready, paper);
        assertEquals(first.run().pending().rulesVersion(), round.rules().digest());
        var blind = round.independent().orElseThrow();
        assertTrue(round.coordinator().instructions().contains("EditionEditor"));
        assertFalse(round.coordinator().instructions().contains("EditionReader"));
        assertTrue(blind.instructions().contains("EditionReader"));
        assertFalse(blind.instructions().contains("EditionEditor"));
        assertTrue(round.coordinator().input().contains("合成样例书目"));
        assertEquals(BODY, blind.input());
        choice.useBundled();
        assertFalse(stage.needsIndependent(reopened));
        assertFalse(stage.context(reopened).contains("合成样例书目"));
    }

    @Test void preparedAuditNeverUsesTheSupplementaryContractOrAStaleReservation() throws Exception {
        var c = start();
        for (boolean independent : List.of(true, false)) {
            var delivery = stage.delivery(c, independent, false);
            assertEquals(stage.material(c, independent), delivery.material());
            assertEquals(stage.format(c, independent), delivery.contract());
            assertThrows(ReviewStage.Unavailable.class, () -> stage.delivery(c, independent, true));
        }
        c.notebook().saveRun(c.id(), c.run().recover());
        assertThrows(IOException.class, () -> stage.delivery(c, true, false));
    }

    @Test void privateSupplementaryReviewUsesApprovedTextAndKeepsItsDigestLocal() throws Exception {
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Is it connected?").id(), "").id();
        book.saveDraft(id, 0, "Trees", BODY);
        var choice = privateRules(HOME, profile);
        var c = pending(book, profile, ResearchRun.start(id, 6));
        var rules = RuleLoader.selected(HOME, profile);
        var review = rules.scoringSnapshot(5, RuleLoader.Role.COORDINATOR);
        for (boolean independent : List.of(true, false)) {
            var prompt = stage.format(c, independent);
            var delivery = stage.delivery(c, independent, true);
            assertEquals(stage.material(c, independent), delivery.material());
            assertEquals(prompt, delivery.contract());
            assertThrows(ReviewStage.Unavailable.class, () -> stage.delivery(c, independent, false));
            assertTrue(prompt.contains("EditionReview"));
            assertEquals(!independent, prompt.contains("EditionProof"));
            assertFalse(prompt.contains("LocalOnly"));
            assertFalse(prompt.contains("reviewRules"));
            assertFalse(prompt.contains(review.digest()));
        }
        Files.writeString(choice.status().root().resolve("analysis/render_review_zh.py"), "# changed");
        assertThrows(IOException.class, () -> stage.format(c, true));
        choice.useBundled();
        assertThrows(IOException.class, () -> stage.format(c, true));
    }

    private record CheckedRound(Context context, Evidence checked, Path source, Path seal, Path packet,
                                Path branch, String beforeCompare) {
        String material() throws IOException {
            return ReferenceStage.materialForCheck(context, checked.receipts());
        }
    }

    private CheckedRound checkedRound(String rationale) throws Exception {
        var first = start();
        Path source = register(first, "S1", ORIGIN, QUOTE + "\n" + "PrivateSourceOnly\n".repeat(56)
                + PATH_CLAIM, "1-2");
        assertEquals(2, PaperPdf.pageCount(source));
        var initial = table().put("account", "PrivateAccountOnly");
        citeBothPages(initial.at("/rows/1"));
        ((ObjectNode) initial.at("/rows/1/checks/MATHEMATICS")).put("basis", rationale)
                .put("session", "PrivateNestedSession");
        var sealed = stage.apply(first, answer(initial, "initial-session", 10, false), null);
        assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
        assertThrows(IOException.class, () -> ReferenceStage.materialForCheck(first, sealed.receipts()));
        var ready = finish(first, sealed);
        var calls = ResearchRun.CallIds.random();
        var run = ready.dispatch(first.revision(), first.run().pending().rulesVersion(), calls);
        first.notebook().saveRun(first.id(), run);
        var c = new Context(first.notebook(), HOME, first.profile(), run, 1, 70, first.revision());
        Path dir = c.notebook().store().open(c.id()).directory();
        Path branch = dir.resolve(".git/refs/heads/master");
        String before = Files.readString(branch);
        var blind = table();
        citeBothPages(blind.at("/rows/1"));
        ((ObjectNode) blind.at("/rows/1")).put("origin", "PrivateUnusedColumn");
        finding(blind, 1, "MATHEMATICS", "FAIL");
        ((ObjectNode) blind.path("faults")).withArray("SUBSTANTIVE_ERROR").add("C1");
        var review = compare().put("instruction", "PrivateCoordinatorNote");
        review.withArray("rulings").addObject().put("id", "C1").put("metric", "MATHEMATICS")
                .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS")
                .put("basis", "原文的定义涵盖本稿所述情形。").put("account", "PrivateRulingAccount");
        recheck(review, "I1-C1-SUBSTANTIVE_ERROR", "C1");
        citeBothPages(review.at("/rulings/0"));
        citeBothPages(review.at("/rechecks/0"));
        var checked = stage.apply(c, answer(review, calls.coordinator().toString(), 14, false),
                answer(blind, calls.independent().toString(), 12, true));
        assertTrue(checked.gaps().isEmpty(), checked.gaps().toString());
        return new CheckedRound(c, checked, source,
                dir.resolve(ReferenceStageArchive.path(first.run().pending().id())),
                dir.resolve(ReferenceStageArchive.path(run.pending().id())), branch, before);
    }

    private static void citeBothPages(JsonNode row) {
        var parts = ((ObjectNode) row).put("locator", "Definition and proof").putArray("quote");
        parts.addObject().put("page", 1).put("text", QUOTE);
        parts.addObject().put("page", 2).put("text", PATH_CLAIM).put("extra", "PrivateMetadata");
    }

    @Test void pendingComparisonReopensBothCommitsAndSharesOnlyProtocolFields() throws Exception {
        var fixture = checkedRound("本版定义与所引原文一致");
        var c = fixture.context();
        String head = Files.readString(fixture.branch());
        String material = fixture.material();
        assertEquals(material, fixture.material());
        assertEquals(head, Files.readString(fixture.branch()));
        assertEquals(c.run(), c.notebook().run(c.id()).orElseThrow());
        var data = JSON.readTree(material);
        assertEquals(BODY, data.path("body").asText());
        assertEquals("本版定义与所引原文一致", data.at("/initial/rows/1/checks/MATHEMATICS/basis").asText());
        assertEquals(QUOTE, data.at("/blind/rows/1/claim").asText());
        assertEquals("compare", data.at("/comparison/mode").asText());
        assertEquals("MATHEMATICS", data.at("/comparison/rulings/0/metric").asText());
        assertEquals("I1-C1-SUBSTANTIVE_ERROR", data.at("/comparison/rechecks/0/id").asText());
        for (String path : List.of("/initial/rows/1", "/blind/rows/1", "/comparison/rulings/0",
                "/comparison/rechecks/0")) {
            var parts = data.at(path).required("quote");
            assertEquals(2, parts.size());
            assertEquals(1, parts.at("/0/page").intValue());
            assertEquals(QUOTE, parts.at("/0/text").textValue());
            assertEquals(2, parts.at("/1/page").intValue());
            assertEquals(PATH_CLAIM, parts.at("/1/text").textValue());
        }
        for (Path packet : List.of(fixture.seal(), fixture.packet())) {
            String locator = JSON.readTree(Files.readString(packet)).at("/sourcePages/C1").textValue();
            assertTrue(locator.matches("sha256:[0-9a-f]{64}#page=1,2"), locator);
        }
        assertEquals(2, data.at("/coverage/blindMatched").asInt());
        assertEquals(2, data.at("/metrics/CORRESPONDENCE/passed").asInt());
        assertEquals(0, data.at("/openFaults/SUBSTANTIVE_ERROR").asInt(-1));
        for (String local : List.of("Private", "initial-session", "local-example", "sha256:", c.id(),
                c.run().pending().calls().coordinator().toString(), c.run().pending().calls().independent().toString(),
                c.run().pending().rulesVersion(), "correctionSearch", "sourcePages")) {
            assertFalse(material.contains(local));
        }
        var incomplete = fixture.checked().receipts().stream().filter(r -> r.check() != Check.METRICS).toList();
        assertThrows(IOException.class, () -> ReferenceStage.materialForCheck(c, incomplete));
        var bad = fixture.checked().receipts().stream().map(r -> r.check() != Check.FINAL_FILES ? r
                : new StepReport.Receipt(r.check(), r.revision(), r.source(), "sha256:" + "0".repeat(64))).toList();
        assertThrows(IOException.class, () -> ReferenceStage.materialForCheck(c, bad));
        c.notebook().saveRun(c.id(), finish(c, fixture.checked()));
        assertThrows(IOException.class, fixture::material);
    }

    @Test void referenceCheckRejectsUncommittedOrMissingTablesAndAReplacedRegisteredSource() throws Exception {
        var fixture = checkedRound("本版定义与所引原文一致");
        assertFalse(fixture.material().isBlank());
        for (Path table : List.of(fixture.packet(), fixture.seal(), fixture.branch())) {
            String saved = Files.readString(table);
            Files.writeString(table, table.equals(fixture.branch()) ? fixture.beforeCompare() : "{}");
            assertThrows(IOException.class, fixture::material);
            Files.writeString(table, saved);
        }
        assertFalse(fixture.material().isBlank());
        Files.write(fixture.source(), PaperPdf.draft("Replacement", QUOTE));
        assertThrows(IOException.class, fixture::material);
    }

    @Test void referenceCheckChecksPlainTextBeforeEncodingItInJson() throws Exception {
        var fixture = checkedRound("/home/player/private-source.pdf");
        var problem = assertThrows(IOException.class, fixture::material);
        assertFalse(problem.getMessage().contains("private-source"));
    }

    @Test void repeatedBlindMisquotesStopAcrossNewSealsAndAskAgainAfterOneRetry() throws Exception {
        var c = start();
        register(c);
        for (int round = 1; round <= 4; round++) {
            var sealed = stage.apply(c, answer(table(), "first" + round, 10, false), null);
            assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
            var blind = pending(c.notebook(), c.profile(), finish(c, sealed));
            var wrong = table();
            ((ObjectNode) wrong.at("/rows/1")).put("quote", "Every tree contains a cycle");
            var result = stage.apply(blind, answer(compare(), "compare" + round, 14, false),
                    answer(wrong, "reader" + round, 12, true));
            assertEquals("C1 摘录未能唯一定位", result.gaps().getFirst());
            assertEquals(List.of(Check.COMMIT), result.receipts().stream().map(r -> r.check()).toList());
            var run = finish(blind, result);
            assertEquals(round >= 3, run.awaitingReferenceChoice(), () -> result.gaps().toString());
            if (round >= 3) {
                assertTrue(run.referenceChoiceReason().contains("C1"));
                assertTrue(run.referenceChoiceReason().contains(round == 3 ? "3 次" : "再试"));
                assertTrue(run.acceptUnverifiedReferences().acceptedUnverifiedReferences());
                run = run.retryReferences();
            }
            if (round != 4) {
                c.notebook().saveRun(c.id(), run);
                var reopened = new Notebook(root, c.profile());
                c = pending(reopened, c.profile(), reopened.run(c.id()).orElseThrow());
            }
        }
    }

    @Test void changingTheFailingCitationBreaksTheRunOfInitialQuoteFailures() throws Exception {
        var c = start();
        register(c);
        int round = 0;
        for (int row : List.of(1, 1, 0, 1, 1, 1, 1, 1)) {
            round++;
            var wrong = table();
            ((ObjectNode) wrong.at("/rows/" + row)).put("quote", "Every tree contains a cycle");
            var result = stage.apply(c, answer(wrong, "writer" + round, 10, false), null);
            var run = finish(c, result);
            assertEquals(round == 8, run.awaitingReferenceChoice(), () -> result.gaps().toString());
            if (round == 5) run = run.instruct("revisit", "请重读原文并核对引文。");
            if (round != 8) c = pending(c.notebook(), c.profile(), run);
        }
    }

    @Test void commitsInitialThenRequiresFreshBlindReviewAndLocalPdfMatch() throws Exception {
        var c = start();
        assertFalse(stage.needsIndependent(c));
        var view = new Notebook(HOME, c.profile(), c.notebook().collection());
        assertTrue(ReferenceAuditSummary.report(view, c.id(), 1).contains("待核"));
        var audit = answer(table(), "one", 10, false);
        assertTrue(stage.apply(c, audit, answer(table(), "blind", 11, true)).receipts().isEmpty());
        var noSource = stage.apply(c, audit, null);
        assertTrue(noSource.gaps().contains("R1 缺原文"), noSource.gaps().toString());
        assertTrue(noSource.receipts().stream().noneMatch(r -> r.check() == Check.INITIAL));
        assertTrue(noSource.requiresPlayer());
        assertTrue(noSource.gaps().stream().anyMatch(ReferenceStage::sourceGuidance));
        var blocked = finish(c, noSource);
        assertEquals(ResearchRun.Status.BLOCKED, blocked.status());
        var first = pending(c.notebook(), c.profile(), blocked.recover());
        var source = register(first);
        Files.delete(register(first, "S2", ORIGIN + "/unrelated"));
        Path head = c.notebook().store().open(c.id()).directory().resolve(".git/refs/heads/master");
        String before = Files.readString(head);
        var sealed = stage.apply(first, audit, null);
        var recorded = ReferenceStageArchive.committed(first.notebook(), first.id(), finish(first, sealed).history().getLast());
        var search = recorded.at("/coordinator/correctionSearch");
        assertEquals(0, search.path("sourceCount").intValue());
        assertEquals(1, search.path("pending").intValue());
        assertTrue(search.at("/checks/0/status").asText().contains("无可用检索来源清单"));
        assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL), sealed.gaps().toString());
        assertNotEquals(before, Files.readString(head));
        assertEquals(first.run(), first.notebook().run(first.id()).orElseThrow());
        var second = pending(c.notebook(), c.profile(), finish(first, sealed));
        assertTrue(stage.needsIndependent(second));
        assertFalse(stage.context(second).contains(source.toString()));
        String pending = ReferenceAuditSummary.report(view, c.id(), 1);
        assertTrue(pending.contains("待核") && pending.contains(ReferenceStageArchive.path(first.run().pending().id())));
        assertFalse(pending.contains("100%"));
        var comparison = answer(compare(), "three", 14, false);
        for (Answer invalid : List.of(answer(table(), "early", 5, true), answer(table(), "one", 12, true),
                answer(table(), "two", 12, false))) {
            assertTrue(stage.apply(second, comparison, invalid).receipts().isEmpty());
        }
        var checked = stage.apply(second, comparison, answer(table(), "two", 12, true));
        assertFalse(checked.requiresPlayer());
        assertEquals(List.of(), checked.gaps());
        var completed = finish(second, checked);
        assertEquals(7, completed.step());
        c.notebook().saveRun(c.id(), completed);
        var passed = completed.history().getLast();
        ReferenceStage.verifyPublication(c.notebook(), c.id(), passed);
        String archived = Files.readString(head);
        String result = ReferenceAuditSummary.report(view, c.id(), 1);
        assertTrue(result.contains("存档验收通过"), result);
        for (String expected : List.of("书目真实性  1/1（100%）", "书目信息  1/1（100%）",
                "所给 DOI  不适用（0/0）", "引文双向对应  2/2（100%）", "实质性引用原文  1/1（100%）",
                "数学假设与结论  1/1（100%）", "撤稿及勘误  1/1（100%）", "未披露二手转引  0",
                "虚构文献及错误归属  0", "实质性引用错误  0", "第 4 步已跳过", "第 5 步已跳过",
                ReferenceStageArchive.path(first.run().pending().id()), ReferenceStageArchive.path(passed.attempt().id()))) {
            assertTrue(result.contains(expected), result);
        }
        for (String sensitive : List.of(QUOTE, ORIGIN, source.toString(), "PrivateSourceOnly")) {
            assertFalse(result.contains(sensitive));
        }
        assertEquals(archived, Files.readString(head));
        assertEquals(completed, view.run(c.id()).orElseThrow());
        assertFalse(ReferenceAuditSummary.report(c.notebook(), c.id(), 1).contains("100%")); // no rules in test home
        Path evidence = c.notebook().store().open(c.id()).directory().resolve("references");
        Path seal;
        try (var files = Files.list(evidence)) {
            seal = files.filter(path -> {
                try { return Files.readString(path).contains("\"sealed\":true"); }
                catch (IOException error) { throw new AssertionError(error); }
            }).findFirst().orElseThrow();
        }
        Files.writeString(seal, "{}");
        assertThrows(IOException.class, () -> ReferenceStage.verifyPublication(c.notebook(), c.id(), passed));
        String altered = ReferenceAuditSummary.report(view, c.id(), 1);
        assertTrue(altered.contains("待核"));
        assertFalse(altered.contains("100%") || altered.contains("验收通过"));
    }

    @Test void oldPdfOrAuditTablesCannotFollowARevisedManuscriptOntoTheShelf() throws Exception {
        AuditJourneyTest.copyRules(root, 6);
        String original = BODY.replace("Tree properties.", "Tree properties. "
                + "Examples and boundary cases for finite connected trees. ".repeat(100));
        var ready = ready(true, original);
        var book = ready.notebook();
        var id = ready.id();
        var first = pending(book, ready.profile(), ready.run());
        register(first);
        var sealed = stage.apply(first, answer(table(), "first", 1, false), null);
        var second = pending(book, ready.profile(), finish(first, sealed));
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", original.replace("Every tree", "Each tree")).put("reason", "按原文第 1 页修正引用措辞。");
        edit.putArray("issues").add("C1");
        var revised = stage.apply(second, answer(edit, "fix", 5, false), answer(table(), "blind", 3, true));
        var current = pending(book, ready.profile(), finish(second, revised));
        assertEquals(2, current.edition());
        register(current, "S2", ORIGIN);
        var fixed = table();
        ((ObjectNode) fixed.at("/rows/1")).put("claim", "Each tree is connected");
        var clean = stage.apply(current, answer(fixed, "new-initial", 7, false), null);
        var last = pending(book, ready.profile(), finish(current, clean));
        var decision = compare();
        recheck(decision, "I1-C1-EDIT", "C1");
        var result = stage.apply(last, answer(decision, "final", 11, false), answer(fixed, "reader", 9, true));
        assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        var audited = finish(last, result);
        var paper = book.store().open(id).directory();
        var seal = paper.resolve(ReferenceStageArchive.path(current.run().pending().id()));
        var comparison = paper.resolve(ReferenceStageArchive.path(last.run().pending().id()));
        var pdf = book.store().pdf(id, 2).orElseThrow();
        byte[] oldSeal = Files.readAllBytes(paper.resolve(ReferenceStageArchive.path(first.run().pending().id())));
        byte[] oldPdf = book.store().readPdf(id, 1, 32 * 1024 * 1024);
        var stale = Map.of(pdf, oldPdf, seal, oldSeal, comparison, oldSeal);
        var pending = audited.dispatch(current.revision(), book.rules().snapshot(7, RuleLoader.Role.COORDINATOR).digest());
        // Replacing even one file after the readers finish must not commit a step-six pass.
        for (var file : stale.entrySet()) {
            var saved = Files.readAllBytes(file.getKey());
            try {
                Files.write(file.getKey(), file.getValue());
                assertThrows(IOException.class, () -> book.saveRun(id, audited));
                assertThrows(IOException.class, () -> book.saveRun(id, pending));
                assertEquals(last.run(), book.run(id).orElseThrow());
            } finally {
                Files.write(file.getKey(), saved);
            }
        }
        assertEquals(audited, book.saveRun(id, audited));
        book.saveRun(id, pending);
        var context = new Context(book, root, ready.profile(), pending, 2, 70, current.revision());
        var lessons = new LessonsStage();
        var binding = java.util.regex.Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(lessons.context(context));
        assertTrue(binding.find());
        var proposal = JSON.createObjectNode().put("binding", binding.group(1)).put("anchor", "Each tree is connected")
                .put("judgment", "起初把每棵树都视为至少有一条边。")
                .put("discovery", "只有一个顶点时没有边，原说法缺少顶点数限制。")
                .put("scope", "适用于允许单顶点的非空有限树。").put("nextCheck", "先代入只有一个顶点的退化情形。");
        var reply = LessonsStageTest.approved(proposal, "lesson");
        var savedPdf = Files.readAllBytes(pdf);
        Files.write(pdf, oldPdf);
        assertThrows(IOException.class, () -> lessons.context(context));
        assertTrue(lessons.apply(context, reply, null).requiresPlayer());
        Files.write(pdf, savedPdf);
        var learned = lessons.apply(context, reply, null);
        assertTrue(learned.gaps().isEmpty(), learned.gaps()::toString);
        var complete = new StepReport(current.revision(), "研究经验整理完成", Meaning.COMPLETE, "整理完成",
                learned.gaps(), learned.receipts());
        var done = pending.finish(pending.pending().id(), complete);
        assertEquals(ResearchRun.Status.SHELVED, done.status());
        // Replace the initial table after the last lesson receipt, just before the shelf transaction.
        Files.write(seal, oldSeal);
        assertFalse(LessonsStage.matchesAudit(context));
        var deferred = book.saveRun(id, done);
        assertEquals(ResearchRun.Action.RECHECK, deferred.history().getLast().action());
        assertTrue(deferred.canReaudit());
        assertEquals(Notebook.Kind.NOTES, book.kind(id));
    }

    private static String journeyReply(String summary, ObjectNode data) {
        boolean incomplete = INITIAL.equals(summary) || "revise".equals(data.path("mode").asText());
        var reply = JSON.createObjectNode().put("status", incomplete ? "INCOMPLETE" : "COMPLETE")
                .put("summary", summary).put("quote", summary);
        reply.putArray("gaps");
        reply.set("data", data);
        return reply.toString();
    }

    private static String lessonReply(String input, String anchor) {
        var binding = java.util.regex.Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
        assertTrue(binding.find());
        var fields = JSON.createObjectNode().put("binding", binding.group(1)).put("anchor", anchor);
        fields.putObject("selfCheck").put("evidence", true).put("scope", true).put("nextAction", true);
        return journeyReply("本轮经验整理已完成。", fields
                .put("judgment", "起初以为所有树都含至少一条边。")
                .put("discovery", "单顶点树没有边，必须区分顶点数量。")
                .put("scope", "适用于允许单顶点的有限树。").put("nextCheck", "先核对单顶点的边界情形。"));
    }

    @Test void automaticRevisionCarriesOnlyRegisteredPagesAndRepeatsBothAudits() throws Exception {
        auditRevision(false);
    }

    @Test void registeredPagesSupportInitialAuditsWithoutInventingSearchesOrExcusingFinalReview() throws Exception {
        auditRevision(true);
    }

    private void auditRevision(boolean reuse) throws Exception {
        AuditJourneyTest.copyRules(root, 6);
        var c = ready(true, BODY, 4);
        var book = c.notebook();
        String id = c.id();
        var pdf = Files.write(root.resolve("local-example.pdf"), PaperPdf.draft("Tree properties",
                QUOTE + "\n" + "Background\n".repeat(56) + "PrivateSourceOnly"));
        assertEquals(2, PaperPdf.pageCount(pdf));
        String form = "操作=登记\n编号=S1\n题名=Tree properties\n来源=" + ORIGIN + "\n版本=v1\n页码=1\nPDF=" + pdf;
        assertTrue(SourceDesk.save(book, id, 1, root, c.profile(), form).contains("已登记"));
        var page = SourceDesk.matchQuote(book, id, 1, c.profile(), ORIGIN, QUOTE, 1).orElseThrow();
        String revised = BODY.replace("Every tree", "Each tree");
        var calls = new ArrayList<String>();
        var script = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean carryRegisteredSources() { return true; }
            @Override public boolean canSearchOnDemand() { return reuse; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var pending = book.run(id).orElseThrow().pending();
                String input = message.input();
                assertFalse(input.contains("PrivateSourceOnly"));
                assertFalse(input.contains(pdf.getFileName().toString()));
                if (step == 6 && independent && !search) {
                    assertEquals(4, pending.number());
                    assertTrue(input.contains("I1-C1-EDIT"));
                    calls.add("opinion");
                    return ReferenceVerdictTest.pass(input);
                }
                boolean local = reuse && step == 6 && !independent && pending.number() % 2 == 1;
                assertEquals(step == 6 && !local, search);
                assertEquals(local, message.instructions().contains("本版书目的登记原文均有可核对的文字页"));
                String role = step + "." + pending.number() + (independent ? ".blind" : ".main");
                calls.add(role);
                String summary;
                ObjectNode data;
                switch (role) {
                    case "6.1.main", "6.2.blind", "6.3.main", "6.4.blind" -> {
                        boolean updated = pending.number() >= 3;
                        assertTrue(input.contains(updated ? "Each tree is connected" : QUOTE));
                        summary = independent ? BLIND : INITIAL;
                        data = table();
                        if (updated) ((ObjectNode) data.at("/rows/1")).put("claim", "Each tree is connected");
                    }
                    case "6.2.main" -> {
                        summary = "已修订引用措辞，须重新核验。";
                        data = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                                .put("body", revised).put("reason", "按原文第 1 页修正引用措辞。");
                        data.putArray("issues").add("C1");
                        data.putArray("pending");
                    }
                    case "6.4.main" -> {
                        assertTrue(input.contains("I1-C1-EDIT"));
                        summary = FINISHED;
                        data = compare();
                        recheck(data, "I1-C1-EDIT", "C1");
                    }
                    case "7.1.main" -> { return lessonReply(input, "Each tree is connected"); }
                    default -> throw new AssertionError(role);
                }
                return journeyReply(summary, data);
            }
        };
        ResearchRun done;
        try (var pilot = new ResearchPilot(book, root, c.profile(), 1, Map.of(6, stage, 7, new LessonsStage()), ignored -> {})) {
            done = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        assertEquals(List.of("6.1.main", "6.2.blind", "6.2.main", "6.3.main", "6.4.blind", "6.4.main",
                "opinion", "7.1.main"), calls, () -> "step " + done.step() + " " + done.status() + " " + done.gaps());
        assertEquals(ResearchRun.Status.SHELVED, done.status());
        var reopened = new Notebook(root, c.profile());
        assertEquals(done, reopened.run(id).orElseThrow());
        assertEquals(revised, reopened.draft(id, 2).orElseThrow().body());
        assertEquals(page, SourceDesk.matchQuote(reopened, id, 2, c.profile(), ORIGIN, QUOTE, 1).orElseThrow());
        assertThrows(SourceDesk.UnregisteredPage.class,
                () -> SourceDesk.matchQuote(reopened, id, 2, c.profile(), ORIGIN, "PrivateSourceOnly", 2));
        var rounds = done.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(4, rounds.size());
        var audit = ReferenceStage.verifiedPublication(reopened, id, rounds.getLast());
        assertEquals(!reuse, audit.seal().at("/coordinator/searched").booleanValue());
        assertTrue(audit.comparison().at("/blind/searched").booleanValue());
        assertTrue(audit.comparison().at("/coordinator/searched").booleanValue());
        var initial = rounds.get(2).attempt();
        var blind = rounds.getLast().attempt().calls().independent();
        assertEquals(initial.id(), audit.comparison().path("initialAttempt").textValue());
        assertEquals(initial.calls().coordinator().toString(), audit.seal().at("/coordinator/session").textValue());
        assertEquals(blind.toString(), audit.comparison().at("/blind/session").textValue());
        assertEquals(page, audit.seal().at("/sourcePages/C1").textValue());
        assertEquals(page, audit.comparison().at("/sourcePages/C1").textValue());
    }

    @Test void rejectedVerdictFollowsTheCoordinatorButNotTheNextBlindReaderAfterRepair() throws Exception {
        AuditJourneyTest.copyRules(root, 6);
        var c = ready(true, BODY, 5);
        register(c);
        String revised = BODY.replace("Every tree", "Each tree");
        String oldInitial = "初稿初核确认了页码";
        String oldBlind = "初稿盲核确认了页码";
        String oldDecision = "初稿裁定接受两表";
        String problem = "初稿引用的措辞未获原文支持";
        String reason = "依据第一页重写引文附近的表述";
        String issue = "I1-C1-EDIT";
        String newInitial = "修订稿初核确认了页码";
        String newBlind = "修订稿盲核确认了页码";
        var calls = new ArrayList<String>();
        var opinions = new ArrayList<UUID>();
        var script = new ResearchPilot.Channel() {
            private String staleApproval;
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public boolean carryRegisteredSources() { return true; }
            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                StageHistory.append(c.profile(), c.id(), step, "synthetic", "offline", request.toString(),
                        current, text, evidence);
            }
            @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                return StageHistory.indexed(c.profile(), c.id(), step, "synthetic", "offline");
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var pending = c.notebook().run(c.id()).orElseThrow().pending();
                String role = step + "." + pending.number() + (!independent ? ".main" : search ? ".blind" : ".opinion");
                calls.add(role);
                String input = message.input();
                boolean updated = pending.number() >= 4;
                if (step == 6 && !search) {
                    assertTrue(independent);
                    opinions.add(request);
                    var packet = JSON.readTree(input.substring(input.lastIndexOf('\n') + 1));
                    String evidence = packet.required("evidence").asText();
                    var material = JSON.readTree(evidence);
                    assertEquals(updated ? revised : BODY, material.required("body").asText());
                    assertTrue(material.required("initial").toString().contains(updated ? newInitial : oldInitial));
                    assertTrue(material.required("blind").toString().contains(updated ? newBlind : oldBlind));
                    assertTrue(packet.required("blindReply").asText().contains(updated ? newBlind : oldBlind));
                    if (!updated) {
                        staleApproval = ReferenceVerdictTest.pass(input);
                        return ReferenceVerdictTest.reject(input, "sourceSupport", "FAIL", problem);
                    }
                    assertEquals(issue, material.at("/coverage/priorIssues/0").asText());
                    assertEquals(issue, material.at("/comparison/rechecks/0/id").asText());
                    assertTrue(packet.required("originalReply").asText().contains(issue));
                    for (var old : List.of(oldInitial, oldBlind, oldDecision, problem)) assertFalse(evidence.contains(old));
                    assertThrowsExactly(IOException.class, () -> ReferenceVerdict.read(staleApproval, evidence));
                    return ReferenceVerdictTest.pass(input);
                }
                assertEquals(step == 6, search);
                String current = input;
                if (independent) {
                    assertEquals(pending.calls().independent(), request);
                    assertTrue(input.contains(updated ? "Each tree is connected [1]" : "Every tree is connected [1]"));
                    String prompt = message.instructions() + input;
                    if (updated) assertFalse(prompt.contains("Every tree is connected [1]"));
                    for (var other : List.of(oldInitial, oldBlind, oldDecision, problem, reason, issue, newInitial)) {
                        assertFalse(prompt.contains(other), other);
                    }
                } else if (step == 6 && pending.number() >= 2) {
                    String history = priorContext(step).text();
                    assertTrue(input.endsWith(history));
                    current = input.substring(0, input.length() - history.length());
                    if (pending.number() >= 3) {
                        for (var old : List.of(oldInitial, oldBlind, oldDecision, problem)) assertTrue(history.contains(old), old);
                    }
                    if (updated) {
                        assertTrue(history.contains(reason));
                        assertTrue(current.contains(issue));
                        assertTrue(current.contains("Each tree is connected [1]"));
                    }
                }
                String summary;
                ObjectNode data;
                switch (role) {
                    case "6.1.main", "6.2.blind", "6.4.main", "6.5.blind" -> {
                        summary = independent ? BLIND : INITIAL;
                        data = table();
                        if (updated) ((ObjectNode) data.at("/rows/1")).put("claim", "Each tree is connected");
                        ((ObjectNode) data.at("/rows/0/checks/CORRECTIONS")).put("basis",
                                updated ? (independent ? newBlind : newInitial) : (independent ? oldBlind : oldInitial));
                    }
                    case "6.2.main", "6.5.main" -> {
                        assertTrue(current.contains(updated ? newInitial : oldInitial));
                        assertTrue(current.contains(updated ? newBlind : oldBlind));
                        summary = updated ? FINISHED : FINISHED + oldDecision + "。";
                        data = compare();
                        if (updated) recheck(data, issue, "C1");
                    }
                    case "6.3.main" -> {
                        summary = "已修订引用措辞，须重新核验。";
                        data = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                                .put("body", revised).put("reason", reason);
                        data.putArray("issues").add("C1");
                        data.putArray("pending");
                    }
                    case "7.1.main" -> { return lessonReply(input, "Each tree is connected"); }
                    default -> throw new AssertionError(role);
                }
                return journeyReply(summary, data);
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(c.notebook(), root, c.profile(), 1,
                Map.of(6, stage, 7, new LessonsStage()), ignored -> {})) {
            result = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        assertEquals(List.of("6.1.main", "6.2.blind", "6.2.main", "6.2.opinion", "6.3.main",
                "6.4.main", "6.5.blind", "6.5.main", "6.5.opinion", "7.1.main"), calls);
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        var rounds = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(List.of(Check.COMMIT), rounds.get(1).report().receipts().stream().map(StepReport.Receipt::check).toList());
        assertNotEquals(opinions.getFirst(), opinions.getLast());
        var opinion = rounds.getLast().report().receipts().getLast();
        assertEquals(Check.MODEL_OPINION, opinion.check());
        assertEquals(opinions.getLast().toString(), opinion.source());
        var reopened = new Notebook(root, c.profile());
        assertEquals(result, reopened.run(c.id()).orElseThrow());
        var audit = ReferenceStage.verifiedPublication(reopened, c.id(), rounds.getLast());
        assertEquals(rounds.get(3).attempt().id(), audit.comparison().path("initialAttempt").textValue());
    }

    private static final String ARXIV = "https://arxiv.org/abs/2401.12345v2";

    private static ObjectNode auditAt(String origin) {
        var data = table();
        var row = (ObjectNode) data.at("/rows/0");
        row.put("origin", origin).put("corrections", "https://arxiv.org/abs/2501.12345");
        if (origin.startsWith("https://doi.org/")) {
            ((ObjectNode) row.path("checks")).putObject("DOI").put("result", "PASS").put("basis", "核对公开 DOI");
        }
        return data;
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://arxiv.org/abs/2401.12345v3", "https://doi.org/10.48550/arXiv.2401.12345"})
    void changedSourceStopsOnceEvenWithDelegatedContinuation(String replacement) throws Exception {
        AuditJourneyTest.copyRules(root, 6);
        var c = ready(true, BODY.replace(ORIGIN, ARXIV), 2);
        assertTrue(SourceDesk.registerPublic(c.notebook(), c.id(), 1, c.profile(), ARXIV, "2401.12345v2",
                PublicPreprintTest.stamped("2401.12345v2", QUOTE)));
        var script = new ResearchPilot.Channel() {
            int calls;
            @Override public boolean valid() { return true; }
            @Override public boolean continueVerification() { return true; }
            @Override public boolean carryRegisteredSources() { return true; }
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((origin, active) -> fail("Previously registered work was requested again"));
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertTrue(search && !independent && step == 6);
                if (++calls == 1) {
                    var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                            .put("body", BODY.replace(ORIGIN, replacement)).put("reason", "依首页更正来源网址，须重核。");
                    edit.putArray("issues").add("R1");
                    edit.putArray("pending");
                    return journeyReply("已更正书目链接，须重新核验。", edit);
                }
                assertEquals(2, calls);
                assertTrue(message.input().contains(replacement));
                return journeyReply(INITIAL, auditAt(replacement));
            }
        };
        try (var pilot = new ResearchPilot(c.notebook(), root, c.profile(), 1, Map.of(6, stage), ignored -> {})) {
            var result = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(120, TimeUnit.SECONDS);
            assertEquals(2, script.calls);
            assertEquals(ResearchRun.Status.LIMIT, result.status(), result.gaps()::toString);
            assertFalse(result.canContinueVerification());
            assertEquals(1, result.group());
            var last = result.history().getLast();
            assertEquals(ResearchRun.Action.BLOCK, last.action());
            assertEquals(Meaning.BLOCKED, last.report().meaning());
            assertTrue(last.report().localGaps().stream().filter(ReferenceStage::sourceGuidance)
                    .anyMatch(gap -> gap.startsWith("R1 ") && gap.contains("尚未在本版登记")));
            var reopened = new Notebook(root, c.profile());
            assertEquals(result, reopened.run(c.id()).orElseThrow());
            assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(reopened, c.id(), 2, c.profile(), replacement));
            assertFalse(ReferenceStageArchive.committed(reopened, c.id(), last).has("sourceRepair"));
        }
    }

    @Test void delegatedAuditRepairsWrongVersionAndPassagePageWithoutAnotherFetch() throws Exception {
        delegatedPublicAudit(true);
    }

    @Test void delegatedInitialAuditObtainsPublicOriginalWithoutWaivingEitherReview() throws Exception {
        delegatedPublicAudit(false);
    }

    @Test void onlyAnObservedBlindSearchAndAnExplicitPublicPageCanTriggerSpacingRepair() throws Exception {
        var ready = ready(true, BODY.replace(ORIGIN, ARXIV));
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        var data = auditAt(ARXIV);
        var parts = ((ObjectNode) data.at("/rows/1")).put("locator", "Section A").putArray("quote");
        var passage = parts.addObject().put("page", 1).put("text", "Claim x + y = z");
        var now = Instant.now();
        var observed = new Answer(data, "reader", true, now, now, true, Meaning.COMPLETE, List.of(ARXIV));
        ReferenceStage.checkBlindSpacing(c, observed); // Unregistered. Leave it to the source workflow.
        assertTrue(SourceDesk.registerPublic(c.notebook(), c.id(), 1, c.profile(), ARXIV, "2401.12345v2",
                PublicPreprintTest.stamped("2401.12345v2", QUOTE + ".\nClaim x+ y = z\nExpressions Sn and 2.5.")));
        ReferenceStage.checkBlindSpacing(c, new Answer(data, "reader", true, now, now, true, Meaning.COMPLETE));
        ReferenceStage.checkBlindSpacing(c, new Answer(data, "reader", false, now, now, true,
                Meaning.COMPLETE, List.of(ARXIV)));
        String advice = assertThrows(StageReply.Invalid.class, () -> ReferenceStage.checkBlindSpacing(c, observed))
                .getMessage();
        assertTrue(advice.contains("C1 的 quote 第 1 段") && advice.contains("第 7 个字符后删一个空格"));
        assertFalse(advice.contains("Claim") || advice.contains(ARXIV));
        var initial = new Answer(data, "author", true, now, now, false, Meaning.INCOMPLETE, List.of(ARXIV));
        ReferenceStage.checkInitialSpacing(c, observed);
        ReferenceStage.checkInitialSpacing(c, new Answer(data, "author", true, now, now, false, Meaning.INCOMPLETE));
        ReferenceStage.checkInitialSpacing(c, new Answer(data, "author", false, now, now, false,
                Meaning.INCOMPLETE, List.of(ARXIV)));
        String initialHint = assertThrows(StageReply.Invalid.class, () -> ReferenceStage.checkInitialSpacing(c, initial))
                .getMessage();
        assertEquals(advice.replace("盲核表", "初核表"), initialHint);
        assertTrue(initialHint.contains("初核表"));
        for (String partial : List.of("Expressions S", "Sn and 2")) {
            passage.put("text", partial);
            String clipped = assertThrows(StageReply.Invalid.class,
                    () -> ReferenceStage.checkBlindSpacing(c, observed)).getMessage();
            assertTrue(clipped.contains("盲核表 C1 的 quote 第 1 段") && clipped.contains("截断"), clipped);
            assertFalse(clipped.contains("Expressions") || clipped.contains("2.5") || clipped.contains(ARXIV));
            assertThrows(StageReply.Invalid.class, () -> ReferenceStage.checkInitialSpacing(c, initial));
        }
        passage.put("text", "Expressions Sn and 2.5.");
        assertTrue(ReferenceStage.checkBlindSpacing(c, observed).contains("C1 · PDF 第 1 页"));
        passage.put("text", "A different statement");
        ReferenceStage.checkInitialSpacing(c, initial);
        ReferenceStage.checkBlindSpacing(c, observed);
        passage.put("text", "Claim x + y = z").put("page", 99);
        ReferenceStage.checkBlindSpacing(c, observed);
    }

    @Test void aRepeatedPassageCanBeCorrectedByTheBlindReaderBeforeTheOnlyComparison() throws Exception {
        AuditJourneyTest.copyRules(root, 6);
        var c = ready(true, BODY.replace(ORIGIN, ARXIV), 2);
        String exact = "Claim x+ y = z", repeated = "Claim x + y = z";
        var first = PublicPreprintTest.stamped("2401.12345v2", QUOTE + ". CacheOnly.\n" + exact);
        assertTrue(SourceDesk.registerPublic(c.notebook(), c.id(), 1, c.profile(), ARXIV, "2401.12345v2",
                ReferenceSpacingJourneyTest.withSecondPage(first, repeated)));
        var initial = auditAt(ARXIV);
        ((ObjectNode) initial.at("/rows/1/checks/MATHEMATICS")).put("basis", "CoordinatorOnly");
        var blind = auditAt(ARXIV);
        ((ObjectNode) blind.at("/rows/1")).put("locator", "PDF p.1").put("quote", repeated);
        var corrected = blind.deepCopy();
        ((ObjectNode) corrected.at("/rows/1")).put("quote", exact);
        var calls = new ArrayList<String>();
        var script = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of(ARXIV) : List.of());
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                String input = message.input(), instructions = message.instructions();
                String role = step == 7 ? "lesson" : independent ? search ? "blind"
                        : instructions.contains("仅修复上一份最终交付的格式") ? "spacing" : "opinion"
                        : calls.isEmpty() ? "initial" : "compare";
                calls.add(role);
                return switch (role) {
                    case "initial" -> journeyReply(INITIAL, initial);
                    case "blind" -> {
                        assertTrue(instructions.contains("不同页重复"));
                        assertFalse(input.contains("CoordinatorOnly"));
                        yield journeyReply(BLIND, blind);
                    }
                    case "spacing" -> {
                        assertTrue(input.contains(repeated));
                        assertTrue(instructions.contains("第 7 个字符后删一个空格"));
                        for (String secret : List.of("CoordinatorOnly", "CacheOnly", exact, "第 2 页", "sha256:"))
                            assertFalse((input + instructions).contains(secret));
                        yield journeyReply(BLIND, corrected);
                    }
                    case "compare" -> {
                        assertTrue(input.contains(exact) && !input.contains(repeated));
                        yield journeyReply(FINISHED, compare());
                    }
                    case "opinion" -> ReferenceVerdictTest.pass(input);
                    default -> lessonReply(input, QUOTE);
                };
            }
        };
        try (var pilot = new ResearchPilot(c.notebook(), root, c.profile(), 1,
                Map.of(6, stage, 7, new LessonsStage()), ignored -> {})) {
            var done = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(180, TimeUnit.SECONDS);
            assertEquals(List.of("initial", "blind", "spacing", "compare", "opinion", "lesson"), calls,
                    done.gaps()::toString);
            assertEquals(ResearchRun.Status.SHELVED, done.status());
            var event = done.history().stream().filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.PASS)
                    .findFirst().orElseThrow();
            var audit = ReferenceStage.verifiedPublication(new Notebook(root, c.profile()), c.id(), event);
            assertEquals(exact, audit.comparison().at("/blind/data/rows/1/quote").textValue());
            assertEquals(1, audit.comparison().at("/blind/correctionSearch/sourceCount").intValue());
            assertEquals(event.attempt().calls().independent().toString(), audit.comparison().at("/blind/session").textValue());
        }
    }

    private void delegatedPublicAudit(boolean repair) throws Exception {
        AuditJourneyTest.copyRules(root, 6);
        var c = ready(true, BODY.replace(ORIGIN, ARXIV), repair ? 4 : 2);
        var calls = new ArrayList<String>();
        var script = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((origin, active) -> {
                    assertEquals(ARXIV, origin);
                    assertTrue(active.getAsBoolean());
                    calls.add("download");
                    return Optional.of(PublicPreprint.verify(origin,
                            PublicPreprintTest.stamped("2401.12345v2", QUOTE + ". CacheOnly.")));
                });
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                String input = message.input();
                assertFalse(input.contains("CacheOnly") || input.contains("PreviousReplyOnly"));
                assertFalse(input.contains("public-") && input.contains(".pdf"));
                if (independent) assertFalse(input.contains("本版上轮未完成点"));
                if (step == 6 && !search) {
                    assertTrue(independent);
                    calls.add("opinion");
                    return ReferenceVerdictTest.pass(input);
                }
                var pending = c.notebook().run(c.id()).orElseThrow().pending();
                String role = step + "." + pending.number() + (independent ? ".blind" : ".main");
                calls.add(role);
                return switch (role) {
                    case "6.1.main" -> journeyReply(INITIAL, auditAt(repair ? ARXIV.replace("v2", "v3") : ARXIV));
                    case "6.2.main" -> {
                        if (!repair) yield journeyReply(FINISHED, compare());
                        assertTrue(input.contains("R1 书目与核验来源不符。") && input.contains("origin 逐字照录"));
                        var data = auditAt(ARXIV);
                        var citation = (ObjectNode) data.at("/rows/1");
                        var parts = citation.put("locator", "PreviousReplyOnly").putArray("quote");
                        parts.addObject().put("page", 1).put("text", QUOTE);
                        parts.addObject().put("page", 99).put("text", QUOTE);
                        yield journeyReply(INITIAL, data);
                    }
                    case "6.3.main" -> {
                        assertTrue(input.contains("C1 摘录与所填 PDF 页码不符") && input.contains("quote 第 2 段"));
                        assertTrue(input.contains("页序不符"));
                        assertFalse(input.contains("登记资料"));
                        yield journeyReply(INITIAL, auditAt(ARXIV));
                    }
                    case "6.2.blind", "6.4.blind" -> journeyReply(BLIND, auditAt(ARXIV));
                    case "6.4.main" -> journeyReply(FINISHED, compare());
                    case "7.1.main" -> lessonReply(input, QUOTE);
                    default -> throw new AssertionError(role);
                };
            }
        };
        ResearchRun done;
        try (var pilot = new ResearchPilot(c.notebook(), root, c.profile(), 1,
                Map.of(6, stage, 7, new LessonsStage()), ignored -> {})) {
            done = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        assertEquals(repair ? List.of("6.1.main", "download", "6.2.main", "6.3.main",
                        "6.4.blind", "6.4.main", "opinion", "7.1.main")
                        : List.of("6.1.main", "download", "6.2.blind", "6.2.main", "opinion", "7.1.main"),
                calls, done.gaps()::toString);
        assertEquals(ResearchRun.Status.SHELVED, done.status());
        var reopened = new Notebook(root, c.profile());
        assertEquals(done, reopened.run(c.id()).orElseThrow());
        if (repair) {
            var rejected = done.history().stream().filter(e -> e.step() == 6 && e.report() != null).skip(1)
                    .findFirst().orElseThrow();
            assertEquals(List.of("C1 摘录与所填 PDF 页码不符"), rejected.report().localGaps());
            var packet = ReferenceStageArchive.committed(reopened, c.id(), rejected);
            assertEquals(rejected.report().localGaps().getFirst(), packet.path("gap").textValue());
            assertEquals("PAGE", packet.at("/sourceRepair/kind").textValue());
            assertEquals(2, packet.at("/sourceRepair/position").intValue());
            assertEquals(99, packet.at("/sourceRepair/page").intValue());
        }
        var page = SourceDesk.matchQuote(reopened, c.id(), 1, c.profile(), ARXIV, QUOTE, 1).orElseThrow();
        var event = done.history().stream().filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.PASS)
                .findFirst().orElseThrow();
        var audit = ReferenceStage.verifiedPublication(reopened, c.id(), event);
        assertEquals(page, audit.seal().at("/sourcePages/C1").textValue());
        assertEquals(page, audit.comparison().at("/sourcePages/C1").textValue());
    }

    @Test void failedLookupDoesNotRetryAndAPausedAuditCannotAdoptAnArrivingOriginal() throws Exception {
        var ready = ready(true, BODY.replace(ORIGIN, ARXIV));
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        var fetched = new ArrayList<String>();
        var events = new ArrayList<String>();
        ReferenceStageSources.obtain(c, (origin, active) -> {
            fetched.add(origin);
            throw new IOException("PrivateFailureDetail");
        }, () -> true, events::add);
        assertEquals(List.of(ARXIV), fetched);
        assertTrue(events.stream().noneMatch(s -> s.contains("PrivateFailureDetail") || s.contains(ARXIV)));
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), ARXIV));
        ReferenceStageSources.obtain(c, (origin, active) -> {
            fetched.add(origin);
            c.notebook().saveRun(c.id(), c.run().pause());
            assertFalse(active.getAsBoolean());
            return Optional.of(PublicPreprint.verify(origin, PublicPreprintTest.stamped("2401.12345v2", QUOTE)));
        }, () -> true, events::add);
        assertEquals(List.of(ARXIV, ARXIV), fetched);
        assertTrue(c.heldReplyOnly());
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), ARXIV));
    }

    private enum AfterFailure { CONTINUE, PAUSE, REVOKE }

    @ParameterizedTest @EnumSource(AfterFailure.class)
    void aFailedLookupLeavesLaterOriginalsEligibleOnlyWhileAuthorized(AfterFailure action) throws Exception {
        String second = "https://arxiv.org/abs/2401.12346v2";
        String body = BODY.replace("[1].", "[1]. Every edge has two ends [2].").replace(ORIGIN, ARXIV)
                + "\n[2] B. Example. Graph edges. 2025. " + second;
        var ready = ready(true, body, 1);
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        var authorized = new AtomicBoolean(true);
        var fetched = new ArrayList<String>();
        var events = new ArrayList<String>();
        boolean proceed = action == AfterFailure.CONTINUE;
        ReferenceStageSources.obtain(c, (origin, active) -> {
            assertTrue(active.getAsBoolean());
            fetched.add(origin);
            if (ARXIV.equals(origin)) {
                if (action == AfterFailure.PAUSE) c.notebook().saveRun(c.id(), c.run().pause());
                if (action == AfterFailure.REVOKE) authorized.set(false);
                assertEquals(proceed, active.getAsBoolean());
                throw new IOException("PrivateFailureDetail");
            }
            assertEquals(second, origin);
            return Optional.of(PublicPreprint.verify(origin,
                    PublicPreprintTest.stamped("2401.12346v2", "Every edge has two ends.")));
        }, authorized::get, events::add);
        assertEquals(proceed ? List.of(ARXIV, second) : List.of(ARXIV), fetched);
        assertTrue(events.stream().noneMatch(s -> s.contains("PrivateFailureDetail") || s.contains(ARXIV)
                || s.contains(second)));
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), ARXIV));
        assertEquals(proceed ? SourceDesk.Availability.READY : SourceDesk.Availability.MISSING,
                SourceDesk.probe(c.notebook(), c.id(), 1, c.profile(), second));
        if (proceed) {
            var gaps = ReferenceStageSources.gaps(c, ReferenceStageInventory.read(c));
            assertEquals("R1 缺原文", gaps.getFirst());
            assertTrue(gaps.stream().noneMatch(s -> s.contains("R2")));
        }
    }

    @Test void missingRegistrationStopsAutomaticRequestsEvenIfAuditOmitsItsRows() throws Exception {
        var c = ready(true);
        var script = new ResearchPilot.Channel() {
            int calls;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                calls++;
                assertEquals(6, step);
                assertTrue(search);
                assertFalse(independent);
                var reply = JSON.createObjectNode().put("status", "COMPLETE").put("summary", "本轮初核已完成。")
                        .put("quote", "已完成");
                reply.putArray("gaps");
                reply.putObject("data").put("mode", "audit").putArray("rows");
                return reply.toString();
            }
        };
        try (var pilot = new ResearchPilot(c.notebook(), HOME, c.profile(), 1, Map.of(6, stage), ignored -> {})) {
            var result = pilot.start(c.run(), 70, c.revision(), script).toCompletableFuture().get(100, TimeUnit.SECONDS);
            assertEquals(1, script.calls);
            assertEquals(1, result.used());
            assertEquals(ResearchRun.Status.BLOCKED, result.status());
            var reopened = new Notebook(root, c.profile()).run(c.id()).orElseThrow();
            assertEquals(result, reopened);
            var last = reopened.history().getLast();
            assertEquals(ResearchRun.Action.BLOCK, last.action());
            var report = last.report();
            assertEquals(Meaning.BLOCKED, report.meaning());
            assertTrue(report.localGaps().stream().anyMatch(ReferenceStage::sourceGuidance));
            assertTrue(report.localGaps().stream().anyMatch(gap -> gap.contains("登记资料")));
            assertEquals(List.of(Check.COMMIT), report.receipts().stream().map(StepReport.Receipt::check).toList());
            var saved = ReferenceStageArchive.committed(c.notebook(), c.id(), last);
            assertEquals(JSON.valueToTree(report.localGaps()), saved.path("sourceGaps"));
        }
    }

    @Test void previewOnlyNeedsFormalBuildEvenWhenAllSourcesAreAvailable() throws Exception {
        var ready = ready(false);
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        register(c);
        var result = stage.apply(c, answer(table(), "initial", 3, false), null);
        assertEquals(ResearchRun.Status.BLOCKED, finish(c, result).status());
        assertEquals(List.of(ReferenceStageInventory.UnavailableBuild.GUIDANCE), result.gaps());
        assertFalse(result.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
    }

    @Test void missingManuscriptPdfAfterSealCannotBeReplacedBySourceEvidence() throws Exception {
        var c = start();
        register(c);
        var seal = stage.apply(c, answer(table(), "initial", 3, false), null);
        var second = pending(c.notebook(), c.profile(), finish(c, seal));
        Files.delete(c.notebook().store().pdf(c.id(), c.edition()).orElseThrow());
        var result = stage.apply(second, answer(compare(), "reviewer", 9, false), answer(table(), "blind", 6, true));
        assertEquals(ResearchRun.Status.BLOCKED, finish(second, result).status());
        assertEquals(List.of(ReferenceStageInventory.UnavailableBuild.GUIDANCE), result.gaps());
        assertFalse(result.receipts().stream().anyMatch(r -> r.check() == Check.FINAL_FILES));
    }

    @Test void changedRegisteredFileAfterSealingPausesTheBlindRoundWithoutLeakingItsPath() throws Exception {
        var c = start();
        var file = register(c);
        var seal = stage.apply(c, answer(table(), "initial", 3, false), null);
        var second = pending(c.notebook(), c.profile(), finish(c, seal));
        assertTrue(stage.needsIndependent(second));
        Files.write(file, PaperPdf.draft("Replacement", QUOTE));
        var failed = stage.apply(second, answer(compare(), "reviewer", 9, false), answer(table(), "blind", 6, true));
        assertTrue(failed.requiresPlayer());
        assertEquals(ResearchRun.Status.BLOCKED, finish(second, failed).status());
        assertTrue(failed.gaps().stream().filter(ReferenceStage::sourceGuidance)
                .anyMatch(gap -> gap.startsWith("R1 ") && gap.contains("失效")));
        assertFalse(failed.gaps().toString().contains(file.getFileName().toString()));
        assertFalse(failed.gaps().toString().contains(ORIGIN));
        assertEquals(List.of(Check.COMMIT), failed.receipts().stream().map(StepReport.Receipt::check).toList());
    }

    @Test void unavailableSourcesAreGroupedByCauseAndOnlyFixedLocalDetailsAreRecognized() throws Exception {
        var c = start();
        register(c);
        register(c, "S2", ORIGIN);
        String body = BODY.replace("[1].", "[1][2][3][4].")
                + "\n[2] A. Example. Paths. 2025. https://example.org/paths?restricted"
                + "\n[3] A. Example. Stars. 2025. https://example.org/stars"
                + "\n[4] A. Example. Edges. 2025. https://example.org/edges";
        var index = ReferenceStageInventory.scan("test", "test", body, body);
        var gaps = ReferenceStageSources.gaps(c, index);
        var details = gaps.stream().filter(ReferenceStage::sourceGuidance).toList();
        assertEquals(3, details.size(), gaps.toString());
        assertTrue(details.stream().anyMatch(s -> s.startsWith("R1 ") && s.contains("多个文件")));
        assertTrue(details.stream().anyMatch(s -> s.startsWith("R2 ") && s.contains("权限")));
        assertTrue(details.stream().anyMatch(s -> s.startsWith("R3、R4 ") && s.contains("尚未在本版登记")));
        assertFalse(ReferenceStage.sourceGuidance(null));
        for (var line : details) {
            assertFalse(ReferenceStage.sourceGuidance(line + " secret"));
            assertFalse(ReferenceStage.sourceGuidance("S1 " + line));
            assertFalse(ReferenceStage.sourceGuidance(line.replace("R", "C")));
            assertFalse(ReferenceStage.sourceGuidance(line.replace("R", "R0")));
        }
    }

    @Test void missingBlindEvidenceCannotPassByAssertingSuccess() throws Exception {
        var c = start();
        register(c);
        var seal = stage.apply(c, answer(table(), "initial", 3, false), null);
        var second = pending(c.notebook(), c.profile(), finish(c, seal));
        var blind = table();
        ((ObjectNode) blind.path("rows").get(1)).put("quote", "Every tree contains a cycle");
        var evidence = stage.apply(second, answer(compare(), "reviewer", 9, false), answer(blind, "blind", 6, true));
        assertEquals(List.of("C1 摘录未能唯一定位"), evidence.gaps());
        assertFalse(evidence.requiresPlayer());
        assertEquals(6, finish(second, evidence).step());
        assertEquals(ResearchRun.Status.READY, finish(second, evidence).status());
        assertFalse(evidence.receipts().stream().anyMatch(r -> r.check() == Check.BLIND));
        var retry = pending(c.notebook(), c.profile(), finish(second, evidence));
        assertFalse(stage.needsIndependent(retry));
        assertTrue(stage.context(retry).contains("C1 摘录未能唯一定位"));
        assertTrue(stage.context(retry).contains("独立盲核表中的摘录"));
        assertTrue(stage.context(retry).contains("quote 未能在登记页内唯一定位"));
        assertFalse(stage.context(retry).contains("Every tree contains a cycle"));
        assertFalse(stage.material(retry, true).contains("摘录未能唯一定位"));
        assertFalse(stage.material(retry, true).contains("缺原文"));
    }

    @Test void failedRulingAndMissingSearchBothSurviveReopeningWithoutBorrowingTheBlindQuote() throws Exception {
        var first = start();
        register(first);
        var seal = stage.apply(first, answer(table(), "initial", 3, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, seal));
        var decision = compare();
        decision.withArray("rulings").addObject().put("id", "R1").put("metric", "AUTHENTICITY")
                .put("quote", "Private rejected extract").put("locator", "PDF p.1")
                .put("result", "PASS").put("basis", "合成样例");
        var failed = stage.apply(second, answer(decision, "compare", 9, false), answer(table(), "blind", 6, true));
        assertEquals(List.of("R1 摘录未能唯一定位"), failed.gaps());
        assertFalse(failed.requiresPlayer());
        var reserved = finish(second, failed).dispatch(first.revision(), second.run().pending().rulesVersion(),
                ResearchRun.CallIds.random());
        String gap = NO_WEB_SOURCE;
        var report = new StepReport(first.revision(), gap, Meaning.INCOMPLETE, gap, List.of(gap), List.of(), 1);
        var book = first.notebook();
        book.saveRun(first.id(), reserved.finish(reserved.pending().id(), report));
        var reopened = new Notebook(root, first.profile());
        var retry = pending(reopened, first.profile(), reopened.run(first.id()).orElseThrow());
        assertFalse(stage.needsIndependent(retry));
        var prior = stage.context(retry);
        assertTrue(prior.contains("主笔对照表中的摘录") && prior.contains("R1 摘录未能唯一定位"));
        assertTrue(prior.contains("上次核验时本机可读取已登记原文"));
        assertFalse(prior.contains("Private rejected extract"));
        assertTrue(stage.format(retry, false).contains("上一次检索没有取得可核对的网页来源"));
        assertFalse(stage.format(retry, false).contains(gap));
        assertFalse(stage.format(retry, true).contains("上一次检索没有取得可核对的网页来源"));
        assertFalse(stage.material(retry, true).contains("摘录未能唯一定位"));
        assertFalse(stage.material(retry, true).contains("缺原文"));
    }

    @Test void webReminderRequiresAnExactLocalRetryOnTheSameAssignment() throws Exception {
        var c = ready(false);
        String gap = NO_WEB_SOURCE;
        String rules = ReferenceStageArchive.currentAuditRules(c);
        var reserved = c.run().dispatch(c.revision(), rules, ResearchRun.CallIds.random());
        var local = new StepReport(c.revision(), gap, Meaning.INCOMPLETE, gap, List.of(gap), List.of(), 1);
        var claimed = new StepReport(c.revision(), gap, Meaning.INCOMPLETE, gap, List.of(gap), List.of());
        var changed = c.run().dispatch(c.revision(), "old rules", ResearchRun.CallIds.random());
        var retry = reserved.finish(reserved.pending().id(), local);
        for (var other : List.of(reserved.finish(reserved.pending().id(), claimed),
                retry.instruct("new", "请重读本稿"), changed.finish(changed.pending().id(), local))) {
            var ctx = new Context(c.notebook(), HOME, c.profile(), other, 1, 70, c.revision());
            assertFalse(stage.format(ctx, false).contains("上一次检索没有取得可核对的网页来源"));
        }
    }

    @Test void wrongRefAndSinglePageHaveSeparateHintsAcrossRestart() throws Exception {
        var first = start();
        register(first);
        var data = table();
        var row = (ObjectNode) data.at("/rows/1");
        row.put("ref", "R3");
        var wrongRef = stage.apply(first, answer(data, "ref", 1, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, wrongRef));
        assertTrue(stage.context(second).contains("C1 引用来源不符。请按正文标记核对该行，ref 应填 R1"));
        row.put("ref", "R1").put("locator", "PDF p.99");
        var wrongPage = stage.apply(second, answer(data, "page", 3, false), null);
        assertFalse(wrongPage.requiresPlayer());
        assertEquals(List.of("C1 摘录与所填 PDF 页码不符"), wrongPage.gaps());
        var run = first.notebook().saveRun(first.id(), finish(second, wrongPage));
        var reopened = new Notebook(root, first.profile());
        var again = pending(reopened, first.profile(), reopened.run(run.id()).orElseThrow());
        var hint = stage.context(again);
        assertTrue(hint.contains("C1 摘录与所填 PDF 页码不符。quote 可唯一定位") && hint.contains("更正 locator"));
        assertFalse(hint.contains("PrivateSourceOnly") || hint.contains("PDF p.99") || hint.contains("sha256:"));
        assertFalse(stage.material(again, true).contains("页序不符"));
        assertFalse(stage.material(again, true).contains("页码不符"));
        assertFalse(stage.needsIndependent(again));
    }

    @Test void aFullTableCannotSubstituteForAnUnfinishedBlindAudit() throws Exception {
        var first = start();
        register(first);
        var seal = stage.apply(first, answer(table(), "first", 1, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, seal));
        var blind = new Answer(table(), "unfinished", true, Instant.ofEpochSecond(3), Instant.ofEpochSecond(4),
                true, Meaning.INCOMPLETE);
        var failed = stage.apply(second, answer(compare(), "compare", 5, false), blind);
        assertFalse(failed.requiresPlayer());
        assertEquals(List.of(Check.COMMIT), failed.receipts().stream().map(StepReport.Receipt::check).toList());
        var again = pending(first.notebook(), first.profile(), finish(second, failed));
        assertFalse(stage.needsIndependent(again));
        assertTrue(stage.context(again).contains("独立盲核未明确完成"));
        assertFalse(stage.material(again, true).contains("独立盲核未明确完成"));
        var resealed = stage.apply(again, answer(table(), "again", 7, false), null);
        var last = pending(first.notebook(), first.profile(), finish(again, resealed));
        assertTrue(stage.needsIndependent(last));
        var checked = stage.apply(last, answer(compare(), "decide", 11, false), answer(table(), "reader", 9, true));
        assertTrue(checked.gaps().isEmpty(), checked.gaps().toString());
        assertEquals(7, finish(last, checked).step());
    }

    @Test void repairHintsAllowOnlyLocalRowAndFieldDiagnostics() {
        var packet = JSON.createObjectNode().put("manifest", "current");
        for (String gap : List.of("C1 缺少核验项目或适用范围不符。", "核验表缺少有效字段 basis。",
                "修订稿第 12 行排版未通过，请核对该行的文字、公式定界符和命令后重新交稿。",
                "修订稿 PDF 超过单卷页数上限，请精简稿件。")) {
            packet.put("gap", gap);
            var local = new StepReport("edition", INITIAL, Meaning.INCOMPLETE, INITIAL, List.of(gap), List.of(), 1);
            assertTrue(ReferenceStageIssues.followUp(packet, local).contains(gap));
            var model = new StepReport("edition", INITIAL, Meaning.INCOMPLETE, INITIAL, List.of(gap), List.of());
            assertFalse(ReferenceStageIssues.followUp(packet, model).contains(gap));
        }
        String secret = "C1 缺少核验项目或适用范围不符。PrivateSourceOnly";
        var local = new StepReport("edition", INITIAL, Meaning.INCOMPLETE, INITIAL, List.of(secret), List.of(), 1);
        assertFalse(ReferenceStageIssues.followUp(packet.put("gap", secret), local).contains("PrivateSourceOnly"));
    }

    @Test void onlyCommittedLocalSourceDiagnosticsCanExtendTheLegacyRowHint() {
        String gap = "C1 缺原文";
        var local = new StepReport("edition", INITIAL, Meaning.INCOMPLETE, INITIAL, List.of(gap), List.of(), 1);
        var model = new StepReport("edition", INITIAL, Meaning.INCOMPLETE, INITIAL, List.of(gap), List.of());
        var packet = JSON.createObjectNode().put("manifest", "current").put("gap", gap);
        packet.putObject("manuscriptSites").put("C1", "1:1 P1");
        String legacy = ReferenceStageIssues.followUp(packet, local);
        assertTrue(legacy.endsWith(gap));
        var repair = packet.putObject("sourceRepair").put("kind", "PAGE").put("id", "C1").put("position", 2);
        assertTrue(ReferenceStageIssues.followUp(packet, local).contains("quote 第 2 段"));
        assertTrue(ReferenceStageIssues.followUp(packet, model).isEmpty());
        for (var invalid : List.of(repair.deepCopy().put("id", "C2"), repair.deepCopy().put("kind", "REF"),
                repair.deepCopy().put("kind", "PAGE PrivateSourceOnly"), repair.deepCopy().put("position", -1),
                repair.deepCopy().put("position", "PrivateSourceOnly"))) {
            packet.set("sourceRepair", invalid);
            assertEquals(legacy, ReferenceStageIssues.followUp(packet, local));
        }
        packet.set("sourceRepair", repair);
        packet.putArray("sourceGaps").add(gap);
        assertEquals(legacy, ReferenceStageIssues.followUp(packet, local));
    }

    @Test void legacyIssueIdsSurviveAndNewOnesStayDistinctAcrossEditions() throws Exception {
        var packet = JSON.createObjectNode();
        packet.putArray("issues").add("C1").add("R1");
        var data = table();
        finding(data, 1, "MATHEMATICS", "FAIL");
        data.withArray("pending").add("C9"); // no such subject in this manuscript
        for (int edition : List.of(1, 1, 2)) {
            ReferenceStageIssues.collect(packet, edition, Set.of("R1", "C1"), data);
        }
        assertEquals(Set.of("C1", "R1", "I1-C1-MATHEMATICS", "I2-C1-MATHEMATICS"),
                ReferenceStageIssues.stored(packet.path("issues")));
        assertFalse(ReferenceStageIssues.matches(2, "I2-C1-MATHEMATICS", "C2"));
        assertTrue(ReferenceStageIssues.matches(2, "I1-C1-MATHEMATICS", "C2"));
        assertTrue(ReferenceStageIssues.matches(2, "C1", "C2"));
        for (String injected : List.of("I1-C1-OTHER", "I1-C1-MATHEMATICS", "C1", "text", "I0-R1-EDIT")) {
            var invalid = packet.withArray("issues").deepCopy().add(injected);
            assertThrows(IOException.class, () -> ReferenceStageIssues.stored(invalid));
        }
    }

    @Test void sameOccurrenceInDifferentFaultCategoriesRequiresSeparateRulings() throws Exception {
        var first = start();
        register(first);
        var initial = table();
        var faults = (ObjectNode) initial.path("faults");
        faults.withArray("UNDISCLOSED_SECONDARY").add("C1");
        faults.withArray("SUBSTANTIVE_ERROR").add("C1");
        var sealed = stage.apply(first, answer(initial, "initial", 10, false), null);
        var next = pending(first.notebook(), first.profile(), finish(first, sealed));
        assertTrue(ReferenceStageArchive.previous(next).issues().isEmpty());
        var partial = compare();
        recheck(partial, "I1-C1-UNDISCLOSED_SECONDARY", "C1");
        var audit = stage.apply(next, answer(partial, "ruling", 16, false), answer(table(), "blind", 14, true));
        assertTrue(audit.gaps().stream().anyMatch(g -> g.contains("I1-C1-SUBSTANTIVE_ERROR")), audit.gaps().toString());
        var again = pending(next.notebook(), next.profile(), finish(next, audit));
        assertEquals(Set.of("I1-C1-UNDISCLOSED_SECONDARY", "I1-C1-SUBSTANTIVE_ERROR"),
                ReferenceStageArchive.previous(again).issues());
    }

    private static void finding(ObjectNode report, int row, String metric, String verdict) {
        ((ObjectNode) report.path("rows").get(row).path("checks").path(metric)).put("result", verdict);
    }

    private static void recheck(ObjectNode resolution, String issue, String now) {
        resolution.withArray("rechecks").addObject().put("id", issue).put("now", now)
                .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS")
                .put("basis", "已按旧问题与本版原文逐项复查。");
    }

    @Test void splitCitationRechecksEachRegisteredPageAndCarriesAllPositionsToTheVerdict() throws Exception {
        String combined = BODY.replace(QUOTE, QUOTE + " and has a path between every two vertices");
        var ready = ready(true, combined);
        var old = pending(ready.notebook(), ready.profile(), ready.run());
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace("[1].", "[1].\n" + PATH_CLAIM + " [1]."))
                .put("reason", "把连通性定义和路径结论分到两处，各自核对原文。");
        edit.putArray("issues").add("C1");
        edit.putArray("pending").add("C1");
        var changed = stage.apply(old, answer(edit, "edit", 1, false), null);
        var current = pending(old.notebook(), old.profile(), finish(old, changed));
        assertEquals(2, current.edition());
        var pdf = register(current, "S1", ORIGIN, QUOTE + "\n" + "Background\n".repeat(56) + PATH_CLAIM, "1-2");
        assertEquals(2, PaperPdf.pageCount(pdf));
        var full = table();
        full.withArray("rows").add(((ObjectNode) full.at("/rows/1").deepCopy()).put("id", "C2")
                .put("claim", PATH_CLAIM).put("quote", PATH_CLAIM).put("locator", "PDF p.2"));
        var compare = compare();
        compare.withArray("compared").add("C2");
        for (String issue : List.of("I1-C1-EDIT", "I1-C1-PENDING")) {
            recheck(compare, issue, "C1");
            compare.withArray("rechecks").addObject().put("id", issue).put("now", "C2")
                    .put("quote", PATH_CLAIM).put("locator", "PDF p.2").put("result", "PASS")
                    .put("basis", "路径结论单独见第二页。");
        }
        ReferenceSubmission.validate(compare, false);
        var seal = stage.apply(current, answer(full, "initial", 3, false), null);
        var next = pending(old.notebook(), old.profile(), finish(current, seal));
        var wrongPage = compare.deepCopy();
        ((ObjectNode) wrongPage.at("/rechecks/1")).put("locator", "PDF p.1");
        var blocked = stage.apply(next, answer(wrongPage, "wrong-page", 7, false), answer(full, "blind", 5, true));
        assertEquals(List.of("C2 摘录与所填 PDF 页码不符"), blocked.gaps());
        assertFalse(blocked.requiresPlayer());
        var again = pending(old.notebook(), old.profile(), finish(next, blocked));
        var resealed = stage.apply(again, answer(full, "second-initial", 9, false), null);
        var last = pending(old.notebook(), old.profile(), finish(again, resealed));
        var passed = stage.apply(last, answer(compare, "fixed", 13, false), answer(full, "fresh", 11, true));
        assertTrue(passed.gaps().isEmpty(), passed.gaps()::toString);
        var material = JSON.readTree(ReferenceStage.materialForCheck(last, passed.receipts()));
        assertEquals(compare.path("rechecks"), material.at("/comparison/rechecks"));
        var candidates = material.at("/coverage/sameSourceCandidates");
        assertEquals("R1", candidates.at("/workByIssue/I1-C1-EDIT").asText());
        assertEquals("R1", candidates.at("/workByIssue/I1-C1-PENDING").asText());
        assertEquals(JSON.valueToTree(List.of("C1", "C2")), candidates.at("/citationsByWork/R1"));
    }

    @Test void passRationalesReachIndependentReviewVerbatimWithoutDecidingTheirMeaningLocally() throws Exception {
        var first = start();
        register(first);
        String history = "上一版仅见摘要，尚未核验原文。本版已读第一版第 1 页并核实此主张。";
        String doubt = "参考文献已完全无误，但仍有关键引用未核。";
        String dispute = "书目已核实，但正文引文待修复。";
        String unresolved = "Original text was not checked.";
        var initial = table();
        ((ObjectNode) initial.at("/rows/0/checks/METADATA")).put("basis", "见扉页");
        ((ObjectNode) initial.at("/rows/1/checks/ORIGINAL_TEXT")).put("basis", history);
        var sealed = stage.apply(first, answer(initial, "first", 1, false), null);
        assertTrue(sealed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL), sealed.gaps()::toString);
        var second = pending(first.notebook(), first.profile(), finish(first, sealed));
        assertTrue(ReferenceStageArchive.previous(second).issues().isEmpty());
        var blind = table();
        ((ObjectNode) blind.at("/rows/1/checks/ORIGINAL_TEXT")).put("basis", doubt);
        finding(blind, 1, "MATHEMATICS", "FAIL");
        ((ObjectNode) blind.path("faults")).withArray("SUBSTANTIVE_ERROR").add("C1");
        var decision = compare();
        decision.withArray("rulings").addObject().put("id", "C1").put("metric", "MATHEMATICS")
                .put("quote", QUOTE).put("locator", "p.1").put("result", "PASS").put("basis", dispute);
        recheck(decision, "I1-C1-SUBSTANTIVE_ERROR", "C1");
        ((ObjectNode) decision.at("/rechecks/0")).put("basis", unresolved);
        var evidence = stage.apply(second, answer(decision, "decision", 5, false), answer(blind, "blind", 3, true));
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
        var packet = ReferenceStageArchive.pending(second, evidence.receipts());
        assertEquals(Set.of("I1-C1-MATHEMATICS", "I1-C1-SUBSTANTIVE_ERROR"),
                ReferenceStageIssues.stored(packet.path("issues")));
        var material = JSON.readTree(ReferenceStage.materialForCheck(second, evidence.receipts()));
        var expected = Map.of("/initial/rows/0/checks/METADATA", "见扉页",
                "/initial/rows/1/checks/ORIGINAL_TEXT", history, "/blind/rows/1/checks/ORIGINAL_TEXT", doubt,
                "/comparison/rulings/0", dispute, "/comparison/rechecks/0", unresolved);
        expected.forEach((path, basis) -> {
            assertEquals("PASS", material.at(path).path("result").textValue(), path);
            assertEquals(basis, material.at(path).path("basis").textValue(), path);
        });
        // The independent verdict must assess whether the explanations support the declared results.
        assertEquals(second.run(), second.notebook().run(second.id()).orElseThrow());
        assertEquals(ResearchRun.Status.PENDING, second.run().status());
    }

    @Test void pendingInitialFindingRequiresARealRecheckEvenAfterTwoCleanTables() throws Exception {
        var first = start();
        register(first);
        var conflict = table();
        ((ObjectNode) conflict.at("/rows/1/checks/ORIGINAL_TEXT")).put("result", "PENDING").put("basis", "仅见摘要");
        var failed = stage.apply(first, answer(conflict, "first", 1, false), null);
        assertFalse(failed.requiresPlayer());
        assertEquals(List.of(Check.COMMIT), failed.receipts().stream().map(StepReport.Receipt::check).toList());
        var retry = pending(first.notebook(), first.profile(), finish(first, failed));
        assertFalse(stage.needsIndependent(retry));
        String problem = "I1-C1-ORIGINAL_TEXT";
        assertTrue(stage.context(retry).contains("初核表未封存"));
        assertTrue(stage.context(retry).contains(problem));
        assertFalse(stage.context(retry).contains("仅见摘要"));
        var sealed = stage.apply(retry, answer(table(), "clean", 3, false), null);
        var second = pending(first.notebook(), first.profile(), finish(retry, sealed));
        assertFalse(stage.material(second, true).contains(problem));
        var incomplete = compare();
        recheck(incomplete, problem, "C1");
        ((ObjectNode) incomplete.at("/rechecks/0")).put("result", "PENDING").put("basis", "原文待查");
        var notFixed = stage.apply(second, answer(incomplete, "decision", 7, false), answer(table(), "blind", 5, true));
        assertTrue(notFixed.gaps().contains("问题 " + problem + " · 缺少本版复查证据"), notFixed.gaps()::toString);
        var third = pending(first.notebook(), first.profile(), finish(second, notFixed));
        var resealed = stage.apply(third, answer(table(), "again", 9, false), null);
        var last = pending(first.notebook(), first.profile(), finish(third, resealed));
        var fixed = compare();
        recheck(fixed, problem, "C1");
        var checked = stage.apply(last, answer(fixed, "resolved", 13, false), answer(table(), "reader", 11, true));
        assertTrue(checked.gaps().isEmpty(), checked.gaps()::toString);
        assertEquals(7, finish(last, checked).step());
    }

    @Test void aPendingBlindCitationAndAFailedRecheckMustBeResolvedOnTheRevisedEdition() throws Exception {
        var first = start();
        register(first);
        var sealed = stage.apply(first, answer(table(), "first", 1, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, sealed));
        var blind = table();
        ((ObjectNode) blind.at("/rows/1/checks/ORIGINAL_TEXT")).put("result", "PENDING").put("basis", "引文待核");
        var conflict = stage.apply(second, answer(compare(), "compare", 5, false), answer(blind, "blind", 3, true));
        var retry = finish(second, conflict);
        assertEquals(6, retry.step());
        assertEquals(ResearchRun.Status.READY, retry.status());
        assertTrue(conflict.gaps().contains("实质性引用原文 待核 [C1]"), conflict.gaps()::toString);
        assertTrue(conflict.receipts().stream().noneMatch(r -> r.check() == Check.BLIND));
        var repair = pending(first.notebook(), first.profile(), retry);
        String problem = "I1-C1-ORIGINAL_TEXT";
        assertTrue(stage.context(repair).contains(problem));
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace("Every tree", "Each tree")).put("reason", "根据原文第一段澄清树的定义。");
        edit.putArray("issues").add("C1");
        edit.putArray("pending");
        var revised = stage.apply(repair, answer(edit, "fix", 7, false), null);
        var current = pending(first.notebook(), first.profile(), finish(repair, revised));
        assertEquals(2, current.edition());
        register(current, "S2", ORIGIN);
        var full = table();
        ((ObjectNode) full.at("/rows/1")).put("claim", "Each tree is connected");
        var clean = stage.apply(current, answer(full, "initial", 9, false), null);
        var next = pending(first.notebook(), first.profile(), finish(current, clean));
        assertTrue(stage.context(next).contains(problem));
        assertFalse(stage.material(next, true).contains(problem));
        var decision = compare();
        recheck(decision, problem, "C1");
        recheck(decision, "I1-C1-EDIT", "C1");
        var basis = (ObjectNode) decision.at("/rechecks/0");
        basis.put("result", "FAIL").put("basis", "引文有误");
        var open = stage.apply(next, answer(decision, "decision", 13, false), answer(full, "reader", 11, true));
        assertTrue(open.gaps().contains("问题 " + problem + " · 仍未解决"), open.gaps()::toString);
        var again = pending(first.notebook(), first.profile(), finish(next, open));
        var resealed = stage.apply(again, answer(full, "again", 15, false), null);
        var last = pending(first.notebook(), first.profile(), finish(again, resealed));
        basis.put("result", "PASS").put("basis", "本版引文与第一版原文一致。");
        var passed = stage.apply(last, answer(decision, "final", 19, false), answer(full, "fresh", 17, true));
        assertEquals(7, finish(last, passed).step(), passed.gaps()::toString);
    }

    @Test void unresolvedRulingsAreKeptEvenWhenTheComparisonWasIncomplete() throws IOException {
        var packet = JSON.createObjectNode();
        packet.putArray("issues");
        var data = compare();
        var rulings = data.withArray("rulings");
        rulings.addObject().put("id", "C1").put("metric", "MATHEMATICS").put("result", "FAIL");
        rulings.addObject().put("id", "R2").put("metric", "AUTHENTICITY").put("result", "PENDING");
        rulings.addObject().put("id", "C1").put("metric", "EDIT").put("result", "PENDING");
        ReferenceStageIssues.collect(packet, 2, Set.of("R1", "C1"), data);
        assertEquals(Set.of("I2-C1-MATHEMATICS"), ReferenceStageIssues.stored(packet.path("issues")));
    }

    @Test void citationTodoPreventsSealingUntilRevisedAndRecheckedEvenWhenAllRowsPass() throws Exception {
        String old = BODY.replace("[1].", "[1].\n" + PATH_CLAIM + " [TODO: citation needed].");
        var ready = ready(true, old);
        var first = pending(ready.notebook(), ready.profile(), ready.run());
        register(first);
        var clean = table();
        clean.putArray("omissions");
        var failed = stage.apply(first, answer(clean, "first", 1, false), null);
        assertEquals(List.of("正文第 3 行有待补引用，请核对原文后补齐书目和编号。"), failed.gaps());
        assertFalse(failed.receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
        var retry = finish(first, failed);
        assertEquals(6, retry.step());
        assertEquals(ResearchRun.Status.READY, retry.status());
        var repair = pending(first.notebook(), first.profile(), retry);
        assertFalse(stage.needsIndependent(repair));
        // The manuscript itself must supply the missing location even if neither reply lists it.
        repairAndRecheckPathCitation(repair, old.replace("[TODO: citation needed]", "[1]"), List.of());
    }

    @Test void disputedBlindReportNeedsAFreshPairAndOneGroundedRecheckPerClaimOnTheUnchangedEdition() throws Exception {
        var body = BODY.replace("[1].", "[1]. Here we count one edge.\nOne plus one equals two.");
        var ready = ready(true, body);
        var first = pending(ready.notebook(), ready.profile(), ready.run());
        register(first);
        var seal = stage.apply(first, answer(table(), "original", 1, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, seal));
        var reported = table();
        reported.putArray("omissions").add(2).add(2).add(3);
        var blocked = stage.apply(second, answer(compare(), "decision", 5, false), answer(reported, "report", 3, true));
        assertEquals(List.of(ReferenceOmissions.OPEN), blocked.gaps());
        var retry = finish(second, blocked);
        var original = retry.history().getLast();
        var book = new Notebook(HOME, first.profile(), first.notebook().collection());
        var next = pending(book, first.profile(), retry);
        assertFalse(stage.needsIndependent(next));
        var old = List.of("I1-L2-OMISSION1", "I1-L2-OMISSION2", "I1-L3-OMISSION1");
        String context = stage.context(next);
        for (String id : old) assertTrue(context.contains(id));
        assertThrows(StageReply.Invalid.class, () -> ReferenceStage.checkOmissionDelivery(next,
                answer(table(), "missing", 7, false), null));
        var clean = table();
        clean.putArray("omissions");
        var fresh = stage.apply(next, answer(clean, "fresh", 7, false), null);
        var review = pending(book, first.profile(), finish(next, fresh));
        assertEquals(first.revision(), review.revision());
        assertTrue(stage.needsIndependent(review), fresh.gaps().toString());
        String sealed = stage.context(review);
        assertTrue(sealed.startsWith(ReferenceStage.SEALED_TABLE));
        assertTrue(sealed.contains("\"omissions\":[]"));
        String independent = stage.material(review, true);
        for (String id : old) {
            assertTrue(sealed.contains(id));
            assertFalse(independent.contains(id));
        }
        var invalidBlind = table();
        invalidBlind.putArray("omissions").add(1);
        var invalid = answer(invalidBlind, "bad", 9, true);
        String before = assertThrows(StageReply.Invalid.class,
                () -> ReferenceStage.checkOmissionDelivery(second, null, invalid)).getMessage();
        assertEquals(before, assertThrows(StageReply.Invalid.class,
                () -> ReferenceStage.checkOmissionDelivery(review, null, invalid)).getMessage());

        var blind = answer(clean.deepCopy(), "new-blind", 9, true);
        var comparison = compare();
        comparison.putArray("omissions");
        recheck(comparison, old.getFirst(), "C1");
        var cited = (ObjectNode) comparison.at("/rechecks/0");
        cited.put("claim", QUOTE).put("basis", "第 2 行已有同句引用，原文第一段直接给出树的连通性。");
        var rows = comparison.withArray("rechecks");
        rows.addObject().put("id", old.get(1)).putNull("now").put("result", "PASS")
                .put("claim", "Here we count one edge").put("basis", "第 2 行末指定本例的计数对象，无需外引。");
        assertThrows(StageReply.Invalid.class, () -> ReferenceStage.checkOmissionDelivery(review,
                answer(comparison, "incomplete", 11, false), blind));
        rows.addObject().put("id", old.getLast()).putNull("now").put("result", "PASS")
                .put("claim", "One plus one equals two").put("basis", "第 3 行直接计算两个 1 的和。");
        for (var mismatch : List.of(cited.deepCopy().put("id", "I2-L2-OMISSION1"),
                cited.deepCopy().put("id", old.get(1)), cited.deepCopy().put("now", "C2"),
                cited.deepCopy().put("claim", "One plus one"), cited.deepCopy().put("claim", "Here we count one edge"),
                cited.deepCopy().putNull("now").put("claim", "1").without(List.of("quote", "locator")),
                cited.deepCopy().put("claim", "[1]"), cited.deepCopy().without("claim"))) {
            rows.set(0, mismatch);
            assertThrows(StageReply.Invalid.class, () -> ReferenceStage.checkOmissionDelivery(review,
                    answer(comparison, "mismatch", 11, false), blind));
        }
        rows.set(0, cited);
        var answer = answer(comparison, "corrected", 11, false);
        ReferenceStage.checkOmissionDelivery(review, answer, blind);
        var checked = stage.apply(review, answer, blind);
        assertEquals(List.of(), checked.gaps());
        var material = JSON.readTree(ReferenceStage.materialForCheck(review, checked.receipts()));
        assertEquals(JSON.valueToTree(old), material.at("/coverage/priorIssues"));
        for (String name : List.of("initial", "blind", "comparison")) {
            assertEquals(JSON.createArrayNode(), material.path(name).required("omissions"));
        }
        assertEquals(rows, material.at("/comparison/rechecks"));
        var finished = finish(review, checked);
        book.saveRun(first.id(), finished);
        assertEquals(1, book.store().open(first.id()).versions().size());
        ReferenceStage.verifyPublication(book, first.id(), finished.history().getLast());
        assertEquals(reported, ReferenceStageArchive.committed(book, first.id(), original).at("/blind/data"));
    }

    @Test void aPendingOmissionAndARejectedExemptionDoNotEraseTheIndependentCitationIssue() throws Exception {
        var ready = ready(true, BODY.replace("[1].", "[1].\nThis holds for larger graphs.\nThis also holds for a cycle."));
        var first = pending(ready.notebook(), ready.profile(), ready.run());
        register(first);
        var report = table();
        report.putArray("omissions").add(3).add(4);
        finding(report, 1, "MATHEMATICS", "PENDING");
        var open = stage.apply(first, answer(report, "open", 1, false), null);
        assertEquals(List.of(ReferenceOmissions.OPEN), open.gaps());
        var next = pending(first.notebook(), first.profile(), finish(first, open));
        var clean = table();
        clean.putArray("omissions");
        var fresh = stage.apply(next, answer(clean, "fresh", 3, false), null);
        var review = pending(first.notebook(), first.profile(), finish(next, fresh));
        var comparison = compare();
        comparison.putArray("omissions");
        var rows = comparison.withArray("rechecks");
        rows.addObject().put("id", "I1-L3-OMISSION1").putNull("now").put("claim", "This holds for larger graphs")
                .put("result", "PENDING").put("basis", "第 3 行尚缺推导。");
        rows.addObject().put("id", "I1-L4-OMISSION1").putNull("now").put("claim", "This also holds for a cycle")
                .put("result", "FAIL").put("basis", "第 4 行缺少支持。");
        var blocked = stage.apply(review, answer(comparison, "decision", 7, false), answer(clean, "blind", 5, true));
        assertTrue(blocked.gaps().contains("问题 I1-L3-OMISSION1 · 缺少本版复查证据"));
        assertTrue(blocked.gaps().contains("问题 I1-L4-OMISSION1 · 仍未解决"));
        assertTrue(blocked.gaps().contains("问题 I1-C1-MATHEMATICS · 缺少本版复查证据"));
        assertThrows(IOException.class, () -> ReferenceStage.materialForCheck(review, blocked.receipts()));
        var retry = pending(first.notebook(), first.profile(), finish(review, blocked));
        assertFalse(stage.needsIndependent(retry));
        assertEquals(Set.of("I1-C1-MATHEMATICS", "I1-L3-OMISSION1", "I1-L4-OMISSION1"),
                ReferenceStageArchive.previous(retry).issues());
    }

    @Test void blindOmissionRequiresARevisionAndARecheckAtTheNewCitation() throws Exception {
        String old = BODY.replace("[1].", "[1].\n" + PATH_CLAIM + ".");
        var ready = ready(true, old);
        var first = pending(ready.notebook(), ready.profile(), ready.run());
        register(first);
        var sealed = stage.apply(first, answer(table(), "first", 1, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, sealed));
        var blind = table();
        blind.putArray("omissions").add(3);
        var failed = stage.apply(second, answer(compare(), "compare", 5, false), answer(blind, "blind", 3, true));
        assertEquals(List.of(ReferenceOmissions.OPEN), failed.gaps());
        assertFalse(failed.requiresPlayer());
        var retry = pending(first.notebook(), first.profile(), finish(second, failed));
        String problem = "I1-L3-OMISSION1";
        assertTrue(stage.context(retry).contains(problem));
        assertTrue(stage.context(retry).contains(ReferenceOmissions.OPEN));
        assertFalse(stage.material(retry, true).contains(problem));
        var ignored = stage.apply(retry, answer(table(), "unchanged", 7, false), null);
        assertEquals(List.of(ReferenceOmissions.OPEN), ignored.gaps());
        var repair = pending(first.notebook(), first.profile(), finish(retry, ignored));
        repairAndRecheckPathCitation(repair, old.replace(PATH_CLAIM + ".", PATH_CLAIM + " [1]."), List.of(3));
    }

    private void repairAndRecheckPathCitation(Context repair, String corrected, List<Integer> reportedLines) throws Exception {
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", corrected).put("reason", "按原文第一段为路径存在性的论述补引。");
        edit.putArray("issues");
        edit.putArray("pending");
        reportedLines.forEach(edit.putArray("omissions")::add);
        var revised = stage.apply(repair, answer(edit, "fix", 9, false), null);
        assertNotEquals(repair.revision(), revised.revision());
        assertTrue(repair.notebook().articleBuildVerified(repair.id(), 2));
        var current = pending(repair.notebook(), repair.profile(), finish(repair, revised));
        register(current, "S2", ORIGIN);
        assertFalse(stage.needsIndependent(current));
        var full = table();
        full.putArray("omissions");
        var citation = (ObjectNode) full.at("/rows/1").deepCopy();
        full.withArray("rows").add(citation.put("id", "C2").put("claim", PATH_CLAIM));
        var clean = stage.apply(current, answer(full, "new-initial", 11, false), null);
        var last = pending(current.notebook(), current.profile(), finish(current, clean));
        assertTrue(stage.needsIndependent(last));
        String problem = "I1-L3-OMISSION1";
        assertTrue(stage.context(last).contains(problem));
        assertFalse(stage.material(last, true).contains(problem));
        var decision = compare();
        decision.withArray("compared").add("C2");
        recheck(decision, problem, "C2");
        var checked = stage.apply(last, answer(decision, "final", 15, false), answer(full, "reader", 13, true));
        assertTrue(checked.gaps().isEmpty(), checked.gaps()::toString);
        assertEquals(7, finish(last, checked).step());
    }

    @Test void unnumberedClaimsAreBoundToTheOldBodyAndRecheckedAtNewCitationSites() throws IOException {
        var packet = JSON.createObjectNode();
        packet.putArray("issues");
        assertFalse(ReferenceOmissions.reported(packet));
        var lines = packet.putObject("blind").putObject("data").putArray("omissions").add(2).add(2);
        var main = packet.putObject("coordinator").putObject("data").putArray("omissions").add(2);
        assertTrue(ReferenceOmissions.reported(packet));
        String original = BODY.replace("[1].", "[1]. Another claim [citation needed].").replace("\n", "\r\n");
        ReferenceOmissions.collect(packet, 3, original, true);
        var expected = Set.of("I3-L2-OMISSION1", "I3-L2-OMISSION2");
        assertEquals(expected, ReferenceStageIssues.stored(packet.path("issues")));
        assertFalse(ReferenceStageIssues.matches(3, "I3-L2-OMISSION1", "C1"));
        assertFalse(ReferenceStageIssues.matches(4, "I3-L2-OMISSION1", "R1"));
        assertTrue(ReferenceStageIssues.matches(4, "I3-L2-OMISSION1", "C2"));
        assertThrows(IOException.class, () -> ReferenceStageIssues.stored(packet.withArray("issues").deepCopy()
                .add("I3-L2-OMISSION0")));
        lines.removeAll();
        for (String invalid : List.of("0", "1", "3", "4", "5", "2147483650", "2.0", "\"2\"")) {
            main.removeAll().add(JSON.readTree(invalid));
            assertThrows(IOException.class, () -> ReferenceOmissions.collect(packet, 3, original, false), invalid);
            assertEquals(expected, ReferenceStageIssues.stored(packet.path("issues")));
        }
    }

    // Exercise journal routing and citation archives here. Native proof execution is covered by FullJourneyTest.
    private Context afterSyntheticProof(Context previous, ResearchRun ready) throws Exception {
        assertEquals(4, ready.step());
        String revision = previous.currentRevision();
        var pending = ready.dispatch(revision, "proof");
        var receipts = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", check.name())).toList();
        var report = new StepReport(revision, "本版证明已核验。", Meaning.COMPLETE, "证明已核验", List.of(), receipts)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
        var resumed = pending.finish(pending.pending().id(), report);
        assertEquals(6, resumed.step());
        previous.notebook().saveRun(previous.id(), resumed);
        var reopened = new Notebook(root, previous.profile());
        assertEquals(resumed, reopened.run(previous.id()).orElseThrow());
        return pending(reopened, previous.profile(), resumed);
    }

    @Test void editedCitationRetainsOnlyItsCommittedIssuesAcrossProofAndExtension() throws Exception {
        assumeTrue(TexCompiler.available());
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Is it connected?").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", BODY);
        var run = ResearchRun.start(id, 5, 2);
        String revision = Stage.revisionOf(book, id);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(revision, "review");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未审稿"));
        }
        var first = pending(book, profile, run.skip());
        register(first);
        var initial = table();
        finding(initial, 1, "MATHEMATICS", "FAIL");
        var sealed = stage.apply(first, answer(initial, "first", 10, false), null);
        var second = pending(book, profile, finish(first, sealed));
        assertTrue(stage.needsIndependent(second));
        var blind = table();
        finding(blind, 1, "ORIGINAL_TEXT", "PENDING");
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace("2025", "2024")).put("reason", "据首页改年份");
        edit.putArray("issues").add("R1");
        var changed = stage.apply(second, answer(edit, "edit", 16, false), answer(blind, "blind", 14, true));
        assertFalse(changed.requiresPlayer());
        assertEquals(List.of(Check.COMMIT), changed.receipts().stream().map(StepReport.Receipt::check).toList());
        var limit = finish(second, changed);
        assertTrue(ResearchRun.requiresRevisionProof(limit.history().getLast()));
        assertEquals(ResearchRun.Status.LIMIT, limit.status());
        var current = afterSyntheticProof(second, limit.extend());
        assertFalse(stage.needsIndependent(current));
        var expected = Set.of("I1-C1-MATHEMATICS", "I1-C1-ORIGINAL_TEXT", "I1-R1-EDIT");
        var prior = ReferenceStageArchive.previous(current);
        assertEquals(ReferenceStageArchive.Previous.empty(expected), prior);
        assertEquals(prior, ReferenceStageArchive.previous(current, ReferenceStageInventory.read(current)));
        assertFalse(stage.context(current).contains("合成样例书目"));
        register(current);
        var resealed = stage.apply(current, answer(table(), "new-initial", 20, false), null);
        var compare = pending(current.notebook(), profile, finish(current, resealed));
        var fresh = ReferenceStageArchive.previous(compare);
        assertEquals("new-initial", fresh.initial().requestId());
        assertEquals(expected, fresh.issues());
    }

    @Test void supplementaryEditReturnsThroughProofWithoutDiscardingUnresolvedCitationFindings() throws Exception {
        assumeTrue(TexCompiler.available());
        var profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Is it connected?").id(), "").id();
        book.saveArticle(id, 0, "Trees", BODY);
        var initial = pending(book, profile, ResearchRun.start(id, 6));
        var issues = Set.of("I1-C1-MATHEMATICS");
        var findings = table();
        finding(findings, 1, "MATHEMATICS", "FAIL");
        var packet = ReferenceStageArchive.packet(initial, answer(findings, "earlier", 1, false), null, issues);
        var commit = ReferenceStageArchive.save(initial, packet);
        var retry = new Evidence(initial.revision(), List.of(commit), List.of("书目待复核"));
        var review = pending(book, profile, finish(initial, retry));
        assertTrue(ReferenceStage.reviewDue(review));
        String rules = RuleLoader.selected(HOME, profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        var blind = JSON.createObjectNode().put("reviewRules", rules)
                .put("basis", ReviewBasis.read(review).orElseThrow().receiptId())
                .put("excerpt", QUOTE).put("review", "请注明树的连通性来自定义。")
                .put("noAdvice", false).put("exhausted", false);
        blind.putArray("issues").add("请注明树的连通性来自定义。");
        var scores = blind.putObject("scores");
        for (var line : ReviewDesk.template(book, id, 1, HOME, profile).lines().toList()) {
            if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                scores.putObject(line.substring(0, line.length() - 1)).put("score", 4.5).put("at", "首句")
                        .put("reason", "已核对树的定义及其出处").put("gap", "无").put("confidence", "高");
            }
        }
        var main = JSON.createObjectNode().put("reviewRules", rules).put("clear", false)
                .put("excerpt", QUOTE).put("impact", "明确连通性来自定义。");
        main.putArray("resolutions");
        main.putObject("replacement").put("title", "Trees").put("body", BODY.replace("[1].", "by definition [1]."));
        var edit = stage.apply(review, answer(main, "edit", 6, false), answer(blind, "review", 4, true));
        assertFalse(edit.requiresPlayer(), edit.gaps()::toString);
        assertTrue(edit.receipts().isEmpty());
        var proof = finish(review, edit);
        assertTrue(ResearchRun.requiresRevisionProof(proof.history().getLast()), edit.gaps()::toString);
        var current = afterSyntheticProof(review, proof);
        assertTrue(ReferenceStage.reviewDue(current));
        assertTrue(stage.needsIndependent(current));
        assertTrue(stage.format(current, true).contains("仅补审"));
        assertEquals(ReferenceStageArchive.Previous.empty(issues), ReferenceStageArchive.previous(current));
    }

    @Test void revisionCannotDropInitialOrBlindFindingsOrMergeDifferentProblemsAtOneCitation() throws Exception {
        var first = start();
        register(first);
        var initial = table();
        finding(initial, 0, "METADATA", "FAIL");
        finding(initial, 1, "MATHEMATICS", "FAIL");
        var sealed = stage.apply(first, answer(initial, "first", 10, false), null);
        var second = pending(first.notebook(), first.profile(), finish(first, sealed));
        assertTrue(stage.needsIndependent(second));
        var blind = table();
        finding(blind, 1, "ORIGINAL_TEXT", "PENDING");
        ((ObjectNode) blind.path("faults")).withArray("SUBSTANTIVE_ERROR").add("C1");
        blind.withArray("pending").add("R1");
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace("Every tree", "Each tree")).put("reason", "逐条厘清原文第 1 页的含义并修正书目。");
        edit.putArray("issues").add("R1"); // The coordinator omitted all the C1 problems.
        var changed = stage.apply(second, answer(edit, "revision", 16, false), answer(blind, "blind", 14, true));
        var current = pending(first.notebook(), first.profile(), finish(second, changed));
        assertFalse(stage.needsIndependent(current));
        var issues = ReferenceStageArchive.previous(current).issues();
        String reminders = stage.context(current);
        for (String id : List.of("I1-R1-METADATA", "I1-C1-MATHEMATICS", "I1-C1-ORIGINAL_TEXT",
                "I1-C1-SUBSTANTIVE_ERROR", "I1-R1-PENDING")) {
            assertTrue(issues.contains(id), issues.toString());
            assertTrue(reminders.contains(id));
        }
        assertFalse(issues.contains("C1") || issues.contains("R1"));
        register(current, "S2", ORIGIN);
        var fixed = table();
        ((ObjectNode) fixed.path("rows").get(1)).put("claim", "Each tree is connected");
        var checked = stage.apply(current, answer(fixed, "new-initial", 20, false), null);
        var next = pending(current.notebook(), current.profile(), finish(current, checked));
        var partial = compare();
        for (String issue : issues) if (!issue.endsWith("-MATHEMATICS")) {
            recheck(partial, issue, issue.contains("-R1-") ? "R1" : "C1");
        }
        var audit = stage.apply(next, answer(partial, "resolution", 26, false), answer(fixed, "new-blind", 24, true));
        assertTrue(audit.gaps().stream().anyMatch(g -> g.contains("I1-C1-MATHEMATICS")), audit.gaps().toString());
        var ready = finish(next, audit);
        assertEquals(6, ready.step());
        current = pending(next.notebook(), next.profile(), ready);
        var retry = stage.apply(current, answer(fixed, "retry-initial", 30, false), null);
        var last = pending(current.notebook(), current.profile(), finish(current, retry));
        recheck(partial, "I1-C1-MATHEMATICS", "C1");
        var complete = stage.apply(last, answer(partial, "resolved", 36, false), answer(fixed, "last-blind", 34, true));
        assertTrue(complete.gaps().isEmpty(), complete.gaps().toString());
        assertEquals(7, finish(last, complete).step());
    }

    @Test void onlyTheCoordinatorGetsTheArticleSyntaxForAnOrdinaryReferenceRevision() throws Exception {
        var ready = ready(false);
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        String prompt = StageReply.instruction(stage.format(c, false));
        String syntax = ArticleSource.formulaSyntax();
        assertTrue(prompt.contains(INITIAL));
        assertTrue(prompt.contains("mode=\"revise\""));
        assertTrue(prompt.contains(syntax));
        assertEquals(prompt.indexOf(syntax), prompt.lastIndexOf(syntax));
        String example = JSON.writeValueAsString("$\\frac{1}{n}$");
        assertTrue(prompt.contains(example));
        String blind = StageReply.instruction(stage.format(c, true));
        assertTrue(blind.contains("只读全量盲核"));
        for (String instructions : List.of(prompt, blind)) {
            assertTrue(instructions.contains("CORRECTIONS 检查的是本次核查证据和影响"));
            assertTrue(instructions.contains("不要求出版方出具无勘误证明"));
            assertTrue(instructions.contains("空索引或网页打不开都不能单独支持通过"));
            assertTrue(instructions.contains("影响未排除时保留 PENDING"));
        }
        assertFalse(blind.contains(FINISHED));
        assertFalse(blind.contains("mode=\"revise\""));
        assertFalse(blind.contains(syntax));
        assertFalse(blind.contains(example));

        String body = BODY.replace(QUOTE, "Assign each vertex weight " + JSON.readTree(example).textValue() + ". " + QUOTE);
        ReferenceStageInventory.checkStructure(body);
        String source = ArticleSource.write("Trees", body);
        assertTrue(TexPreflight.inspect(source).issues().isEmpty());
        assertEquals(body, ArticleSource.read(source).orElseThrow().body());
    }

    @Test void unsupportedRevisionMathReturnsARepairTaskWithoutReplacingTheManuscriptOrCertifyingIt() throws Exception {
        var ready = ready(false);
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace(QUOTE, "Set the weight to $\\boxed{x}$. " + QUOTE))
                .put("reason", "根据引文第一段，说明顶点权重的定义。");
        edit.putArray("issues").add("C1");
        var failed = stage.apply(c, answer(edit, "revision", 10, false), null);
        assertFalse(failed.requiresPlayer());
        assertTrue(failed.gaps().getFirst().contains("未支持的命令"));
        assertEquals(List.of(Check.COMMIT), failed.receipts().stream().map(StepReport.Receipt::check).toList());
        assertEquals(c.revision(), c.currentRevision());
        assertEquals(BODY, c.notebook().draft(c.id()).orElseThrow().body());
        var run = finish(c, failed);
        assertEquals(ResearchRun.Status.READY, run.status());
        var saved = ReferenceStageArchive.committed(c.notebook(), c.id(), run.history().getLast());
        assertFalse(saved.at("/coordinator/data").has("body"));
        var retry = pending(c.notebook(), c.profile(), run);
        assertFalse(stage.needsIndependent(retry));
        assertTrue(stage.context(retry).contains("修订稿未采纳"));
    }

    @Test void rejectedTypesettingPreflightKeepsTheCorrectionAndNeverPublishesTheReplacement() throws Exception {
        var ready = ready(false);
        var c = pending(ready.notebook(), ready.profile(), ready.run());
        var edit = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace(QUOTE, "See ../example/table.tex for a related calculation. " + QUOTE))
                .put("reason", "已对照原文第一段，补充术语说明和推导。");
        edit.putArray("issues").add("C1");
        edit.putArray("omissions").add(2);
        var failed = stage.apply(c, answer(edit, "preflight", 10, false), null);
        assertFalse(failed.requiresPlayer(), failed.gaps()::toString);
        assertTrue(failed.gaps().getFirst().contains("排版预检"));
        assertEquals(c.revision(), c.currentRevision());
        var run = finish(c, failed);
        assertEquals(ResearchRun.Status.READY, run.status());
        var saved = ReferenceStageArchive.committed(c.notebook(), c.id(), run.history().getLast());
        assertFalse(saved.at("/coordinator/data").has("body"));
        var retry = pending(c.notebook(), c.profile(), run);
        assertTrue(stage.context(retry).contains(ReferenceOmissions.OPEN));
        assertTrue(stage.context(retry).contains("I1-L2-OMISSION1"));
        assertTrue(stage.context(retry).contains("I1-C1-EDIT"));
        assertTrue(stage.context(retry).contains(failed.gaps().getFirst()));
        assertFalse(stage.context(retry).contains("table.tex"));
    }

    @Test void unclassifiedBuildAndStorageErrorsStillRequireLocalAttention() throws Exception {
        assertNull(ReviewStage.referenceCorrection(new IOException("本机排版未通过，请检查公式、宏包、字体及临时目录权限。")));
        assertNull(ReviewStage.referenceCorrection(new java.nio.file.AccessDeniedException("private-directory")));
        var invalid = assertThrows(ArticleSource.LineError.class, () -> ArticleSource.write("Trees", "Set $\\boxed{x}$."));
        assertTrue(ReviewStage.referenceCorrection(invalid).contains("第 " + invalid.editorLine() + " 行"));
    }

    @Test void changesAreCompiledButDoNotReuseEarlierChecks() throws Exception {
        var first = start();
        register(first);
        var data = JSON.createObjectNode().put("mode", "revise").put("title", "Trees")
                .put("body", BODY.replace("Every tree", "Each tree")).put("reason", "合成样例中澄清术语，原文来源第一段。");
        data.putArray("issues").add("R99");
        var unknown = stage.apply(first, answer(data, "nonexistent", 7, false), null);
        assertEquals(first.revision(), first.currentRevision());
        assertFalse(unknown.requiresPlayer());
        assertTrue(unknown.gaps().getFirst().contains("问题编号"));
        var c = pending(first.notebook(), first.profile(), finish(first, unknown));
        assertFalse(stage.context(c).contains("R99"));
        data.putArray("issues").add("C1");
        var edited = stage.apply(c, answer(data, "revision", 10, false), null);
        assertNotEquals(c.revision(), edited.revision());
        assertFalse(edited.requiresPlayer());
        assertTrue(c.notebook().articleBuildVerified(c.id(), 2));
        assertEquals(BODY, c.notebook().draft(c.id(), 1).orElseThrow().body());
        var current = pending(c.notebook(), c.profile(), finish(c, edited));
        assertFalse(stage.needsIndependent(current));
        assertTrue(stage.context(current).contains("C1"));
        assertThrows(IOException.class, () -> stage.apply(c, answer(data, "old", 11, false), null));
        var newTable = table();
        ((ObjectNode) newTable.path("rows").get(1)).put("claim", "Each tree is connected");
        var oldConsent = stage.apply(current, answer(newTable, "old-consent", 11, false), null);
        assertTrue(oldConsent.requiresPlayer());
        assertTrue(oldConsent.gaps().stream().anyMatch(line -> line.contains("尚未在本版登记")));
        assertTrue(oldConsent.receipts().stream().noneMatch(r -> r.check() == Check.INITIAL));
        var currentEdition = pending(current.notebook(), current.profile(), finish(current, oldConsent).recover());
        register(currentEdition);
        var sealed = stage.apply(currentEdition, answer(newTable, "revised-first", 12, false), null);
        var next = pending(current.notebook(), current.profile(), finish(currentEdition, sealed));
        assertTrue(stage.needsIndependent(next));
        var audit = stage.apply(next, answer(compare(), "reviewer", 16, false),
                answer(newTable, "revised-second", 14, true));
        assertTrue(audit.gaps().stream().anyMatch(gap -> gap.contains("C1") && gap.contains("复查")), audit.gaps().toString());
        assertEquals(6, finish(next, audit).step());
    }
}
