package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceAlternativeTest {
    private static final String DOI = "10.1234/trees";
    private static final String ARTICLE = "https://doi.org/" + DOI;
    private static final String RECORD = "https://api.crossref.org/v1/works/" + DOI;
    private static final String ORIGINAL = FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ARTICLE;
    private static final String REVISED = ORIGINAL.replace(ARTICLE, "doi:" + DOI + ". Citing preprint v2. " + PREPRINT);
    private static final String ADVICE = "R1 未能取得可核对的公开原文，继续查证。";
    private static final String QUESTION = "是否允许核对私人藏本，还是仅使用公开版本？";
    private static final List<String> SOURCES = List.of(PREPRINT, PREPRINT + "/history", RECORD);

    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;
    private final List<String> calls = new ArrayList<>();

    @Test void authorCanSupplyTheSamePublishedWorkWithoutEditingTheManuscript() throws Exception {
        var data = table(ARTICLE);
        ((ObjectNode) data.at("/rows/0")).putArray("sources").add(PREPRINT);
        var result = run(1, new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((url, active) -> {
                    if (url.equals(ARTICLE)) return Optional.empty();
                    assertEquals(PREPRINT, url);
                    return Optional.of(PublicPreprint.verify(url, PublicPreprintTest.stamped("2401.12345v2",
                            "Trees\nA. Example (2025)\nDOI " + DOI + "\n" + QUOTE + ".")));
                });
            }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Expected an observed initial audit");
            }
            @Override public Response sendObserved(UUID request, Message message, boolean search, boolean blind, int step) {
                assertEquals(6, step);
                assertFalse(blind);
                assertTrue(search);
                return reply("INCOMPLETE", "本版全篇参考文献及引用初核已完成，仍需独立盲核及对照。",
                        data, List.of(ARTICLE, RECORD));
            }
        });
        var event = result.history().getLast();
        assertEquals(Action.RETRY, event.action(), result.gaps()::toString);
        assertTrue(event.report().receipts().stream().anyMatch(receipt -> receipt.check() == StepReport.Check.INITIAL));
        assertEquals(1, book.store().open(id).versions().size());
        assertEquals(ORIGINAL, book.draft(id, 1).orElseThrow().body());
        var packet = ReferenceStageArchive.committed(book, id, event);
        assertEquals(SourceDesk.matchQuote(book, id, 1, profile, ARTICLE, QUOTE, 1).orElseThrow(),
                packet.at("/sourcePages/C1").textValue());
    }

    @Test void aDifferentEditionStillNeedsARevisionIfTheJournalCopyIsUnavailable() throws Exception {
        assertRevisedAndRechecked("INCOMPLETE");
    }

    @Test void aBareBlockStillAllowsAnAuthorizedPublicAlternative() throws Exception {
        assertRevisedAndRechecked("BLOCKED");
    }

    private void assertRevisedAndRechecked(String status) throws Exception {
        var result = run(4, new Channel(true, status, false));
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        assertEquals(List.of("journal", "doi", "revise", "initial", "fetch", "blind", "compare", "verdict"), calls);
        var reopened = new Notebook(home, profile);
        assertEquals(result, reopened.run(id).orElseThrow());
        assertEquals(ORIGINAL, reopened.draft(id, 1).orElseThrow().body());
        assertEquals(REVISED, reopened.draft(id, 2).orElseThrow().body());
        assertTrue(reopened.articleBuildVerified(id, 2));
        var rounds = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.RETRY, Action.RETRY, Action.PASS),
                rounds.stream().map(ResearchRun.Event::action).toList());
        var first = rounds.getFirst();
        assertEquals(StepReport.Meaning.INCOMPLETE, first.report().meaning());
        assertTrue(first.report().localGaps().contains(ADVICE));
        assertEquals("BLOCKED".equals(status), first.report().localGaps().contains(ResearchPilot.AUTO_RETRY));
        var packet = ReferenceStageArchive.committed(reopened, id, first);
        assertEquals(ADVICE, packet.at("/sourceGaps/0").asText());
        assertFalse(packet.has("sealed"));
        var revision = Stage.revisionOf(reopened, id);
        assertNotEquals(first.attempt().revision(), revision);
        assertEquals(revision, rounds.get(1).report().revision());
        var archive = ReferenceStage.verifiedPublication(reopened, id, rounds.getLast());
        assertEquals(2, archive.edition());
        assertEquals(rounds.get(2).attempt().id(), archive.comparison().required("initialAttempt").asText());
        var page = SourceDesk.matchQuote(reopened, id, 2, profile, PREPRINT, QUOTE, 1).orElseThrow();
        for (String row : List.of("R1", "C1")) {
            assertEquals(page, archive.seal().at("/sourcePages/" + row).asText());
            assertEquals(page, archive.comparison().at("/sourcePages/" + row).asText());
        }
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(reopened, id, 2, profile, ARTICLE));
    }

    @ParameterizedTest
    @CsvSource({"false, INCOMPLETE", "true, BLOCKED"})
    void noPermissionOrExplicitBlockRequiresThePlayer(boolean authorized, String status) throws Exception {
        boolean privateChoice = "BLOCKED".equals(status);
        var result = run(4, new Channel(authorized, status, privateChoice));
        assertEquals(ResearchRun.Status.BLOCKED, result.status(), result.gaps()::toString);
        assertEquals(authorized ? List.of("journal", "doi") : List.of("journal"), calls);
        assertEquals(1, result.used());
        var stopped = result.history().getLast();
        assertEquals(Action.BLOCK, stopped.action());
        assertEquals(privateChoice, ResearchPilot.awaitingChoice(result));
        if (privateChoice) {
            assertTrue(result.gaps().contains(QUESTION));
            assertTrue(stopped.report().receipts().isEmpty());
            assertTrue(book.store().readEvidence(id, ReferenceStageArchive.path(stopped.attempt().id())).isEmpty());
        } else {
            assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("登记资料")));
        }
        assertEquals(1, book.store().open(id).versions().size());
        assertEquals(ORIGINAL, book.draft(id, 1).orElseThrow().body());
    }

    private ResearchRun run(int limit, ResearchPilot.Channel channel) throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Are trees connected?").id(), "", limit).id();
        book.saveArticle(id, 0, "Trees", ORIGINAL);
        String revision = Stage.revisionOf(book, id);
        var run = afterProofSkip(id, revision, limit);
        while (run.status() == ResearchRun.Status.READY) {
            var pending = run.dispatch(revision, "fixture");
            run = pending.finish(pending.pending().id(), StepReport.unverified(revision, "未审稿"));
        }
        var ready = book.saveRun(id, run.skip());
        assertTrue(PublicPreprint.supports(ARTICLE));
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(book, id, 1, profile, ARTICLE));
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
            return pilot.start(ready, 70, revision, channel)
                    .toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
    }

    private final class Channel implements ResearchPilot.Channel {
        private final boolean authorized;
        private final String status;
        private final boolean privateChoice;

        Channel(boolean authorized, String status, boolean privateChoice) {
            this.authorized = authorized;
            this.status = status;
            this.privateChoice = privateChoice;
        }

        @Override public boolean valid() { return true; }

        @Override public Optional<ResearchPilot.Preprints> preprints() {
            if (!authorized) return Optional.empty();
            return Optional.of((origin, active) -> {
                if (ARTICLE.equals(origin)) {
                    if (book.store().open(id).versions().size() == 1) {
                        assertTrue(active.getAsBoolean());
                        calls.add("doi");
                    }
                    return Optional.empty();
                }
                assertTrue(active.getAsBoolean());
                assertEquals(PREPRINT, origin);
                assertEquals(REVISED, book.draft(id, 2).orElseThrow().body());
                calls.add("fetch");
                return Optional.of(PublicPreprint.verify(origin, PublicPreprintTest.stamped("2401.12345v2", QUOTE + ".")));
            });
        }

        @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
            return fail("Expected an observed request");
        }

        @Override public Response sendObserved(UUID request, Message message, boolean search, boolean blind, int step)
                throws IOException {
            String input = message.input();
            if (step == 7) {
                var code = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
                assertTrue(code.find());
                return new Response("""
                        {"status":"COMPLETE","summary":"已完成","quote":"已完成","gaps":[],
                         "data":{"selfCheck":{"evidence":true,"scope":true,"nextAction":true},"binding":"%s",
                         "anchor":"%s","judgment":"起初以为所有树都含至少一条边。",
                         "discovery":"单顶点树没有边，必须区分顶点数量。","scope":"适用于允许单顶点的有限树。",
                         "nextCheck":"先核对单顶点的边界情形。"}}
                        """.formatted(code.group(1), SECOND), List.of());
            }
            assertEquals(6, step);
            if (!search) {
                assertTrue(blind);
                calls.add("verdict");
                return new Response(ReferenceVerdictTest.pass(input), List.of());
            }
            var attempt = book.run(id).orElseThrow().pending();
            assertEquals(1, attempt.group());
            if (blind) {
                assertEquals(4, attempt.number());
                assertTrue(input.contains(PREPRINT));
                assertFalse(input.contains(ADVICE));
                calls.add("blind");
                return reply("COMPLETE", "新版独立盲核已完成。", table(PREPRINT), SOURCES);
            }
            return switch (attempt.number()) {
                case 1 -> {
                    calls.add("journal");
                    if (privateChoice) {
                        yield reply(status, QUESTION, table(ARTICLE).put("playerDecision", "PRIVATE_SCOPE"),
                                List.of(ARTICLE, RECORD), QUESTION);
                    }
                    yield reply(status, "初核仍缺原文。", table(ARTICLE), List.of(ARTICLE, RECORD));
                }
                case 2 -> {
                    calls.add("revise");
                    assertEquals(1, book.store().open(id).versions().size());
                    assertEquals(ORIGINAL, book.draft(id, 1).orElseThrow().body());
                    for (String hint : List.of("本版上轮未完成点（本机核对）", ADVICE, "请重新核对", "另有公开版本")) {
                        assertTrue(input.contains(hint), hint);
                    }
                    var edit = JsonNodeFactory.instance.objectNode().put("mode", "revise").put("title", "Trees")
                            .put("body", REVISED).put("reason", "逐页核实公开预印本也给出相同条件下的连通性定义，注明引用版本。");
                    edit.putArray("issues").add("R1").add("C1");
                    edit.putArray("pending");
                    yield reply("INCOMPLETE", "已明确改引预印本，须重核。", edit, SOURCES);
                }
                case 3 -> {
                    calls.add("initial");
                    assertTrue(input.contains(PREPRINT));
                    yield reply("INCOMPLETE", "新版初核已完成，待独立核对。", table(PREPRINT), SOURCES);
                }
                case 4 -> {
                    calls.add("compare");
                    var comparison = compare();
                    for (String row : List.of("R1", "C1")) {
                        comparison.withArray("rechecks").addObject().put("id", "I1-" + row + "-EDIT").put("now", row)
                                .put("quote", QUOTE).put("locator", "PDF p.1").put("result", "PASS")
                                .put("basis", "已按预印本第二版首页核实定义及其适用范围。");
                    }
                    yield reply("COMPLETE", "本版全篇参考文献及引用均已核验完成，无遗留问题。", comparison, SOURCES);
                }
                default -> throw new AssertionError(attempt);
            };
        }
    }

    private static ObjectNode table(String origin) {
        var data = audit("核对连通性定义及版本。", origin);
        var row = (ObjectNode) data.at("/rows/0");
        if (ARTICLE.equals(origin)) row.put("corrections", RECORD);
        ((ObjectNode) row.path("checks")).putObject("DOI").put("result", "PASS").put("basis", DOI);
        return data;
    }

    private static Response reply(String status, String text, ObjectNode data, List<String> pages, String... gaps) {
        var response = JsonNodeFactory.instance.objectNode().put("status", status).put("summary", text).put("quote", text);
        var pending = response.putArray("gaps");
        for (String gap : gaps) pending.add(gap);
        response.set("data", data);
        return new Response(response.toString(), pages);
    }
}
