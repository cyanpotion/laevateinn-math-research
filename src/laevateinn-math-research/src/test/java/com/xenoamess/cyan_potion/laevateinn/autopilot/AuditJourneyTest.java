package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.refdesk.ReferenceDesk;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Offline integration. The channel supplies synthetic answers, never a score report or a receipt. */
@Timeout(240)
final class AuditJourneyTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TITLE = "Small finite trees";
    static final String QUOTE = "Every tree is connected";
    static final String FIRST = QUOTE + " by definition [1].";
    static final String SECOND = "A singleton tree has no edges.";
    static final String ZERO = "At zero edges the two counts are both zero.";
    static final String ORIGIN = "https://example.invalid/trees";
    static final String PREPRINT = "https://arxiv.org/abs/2401.12345v2";
    static final String UNSUPPORTED = "Every tree contains a cycle";
    static final String CITATION = "A. Example. Trees. 2025.";
    private static final String BODY = "# Introduction\n" + FIRST + "\n\n# Boundary case\n" + SECOND
            + "\nIt has no pair of distinct vertices.\n\n# References\n[1] " + CITATION + " " + ORIGIN;
    private static final String INITIAL = "初核独有的检索笔记";
    private static final String BLIND = "盲核独有的检索笔记";
    private static final String CONCLUSION = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
    private static final String SUMMARY = CONCLUSION + "共核对一条书目和一处引用。";
    @TempDir Path home;
    private Notebook book;
    private Path profile;
    private String id;

    static void copyRules(Path home, int firstStep) throws IOException {
        Path from = Path.of("math_research_public");
        Path to = home.resolve("math_research_public");
        var loader = new RuleLoader(from);
        var files = new HashSet<String>();
        for (int step = firstStep; step <= 7; step++) {
            files.addAll(loader.snapshot(step, RuleLoader.Role.COORDINATOR).paths());
            if (step == 5 || step == 6) files.addAll(loader.snapshot(step, RuleLoader.Role.INDEPENDENT).paths());
        }
        for (String path : files) {
            Files.createDirectories(to.resolve(path).getParent());
            Files.copy(from.resolve(path), to.resolve(path));
        }
    }

    private ResearchRun prepare(int limit) throws Exception {
        copyRules(home, 5);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add(TITLE, "What happens on one vertex?").id(), "", limit).id();
        book.saveArticle(id, 0, TITLE, BODY);
        assertTrue(book.articleBuildVerified(id, 1));
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, afterProofSkip(id, revision, limit));
        registerSource(book, id, 1, home, profile);
        return run;
    }

    static ResearchRun afterProofSkip(String id, String revision, int limit) {
        ResearchRun run = ResearchRun.start(id, 4, limit);
        while (run.status() == Status.READY) {
            var pending = run.dispatch(revision, "no-proof-environment");
            run = pending.finish(pending.pending().id(), StepReport.unverified(revision, "未做形式化验证。"));
        }
        assertEquals(Status.LIMIT, run.status());
        run = LegacySkip.skip(run);
        assertEquals(Set.of(4), run.skipped());
        return run;
    }

    static void registerSource(Notebook book, String id, int edition, Path home, Path profile) throws IOException {
        registerSource(book, id, edition, home, profile, ORIGIN);
    }

    static void registerSource(Notebook book, String id, int edition, Path home, Path profile, String origin)
            throws IOException {
        var file = ORIGIN.equals(origin) ? "local-source.pdf" : "revised-source.pdf";
        var pdf = Files.write(home.resolve(file), PaperPdf.draft("Trees", QUOTE));
        var form = SourceDesk.template(book, id, edition, home, profile)
                .replace("\n编号=\n", "\n编号=S1\n").replace("\n题名=\n", "\n题名=Trees\n")
                .replace("\n版本=\n", "\n版本=2025\n").replace("\n来源=\n", "\n来源=" + origin + "\n")
                .replace("\n用途=\n", "\n用途=Definition\n").replace("\n页码=\n", "\n页码=1\n")
                .replace("\nPDF=\n", "\nPDF=" + pdf + "\n");
        assertTrue(SourceDesk.save(book, id, edition, home, profile, form).contains("已登记"));
        assertTrue(SourceDesk.matchQuote(book, id, edition, profile, origin, QUOTE).isPresent());
    }

    static ObjectNode review(Notebook book, String id, int edition, Path home, Path profile,
                             String excerpt, boolean verified) throws IOException {
        var review = JSON.createObjectNode().put("basis", "R1").put("excerpt", excerpt)
                .put("review", verified ? "核对树的连通性定义、双计数恒等式和零值情形，本版已完成本机形式化。"
                        : "核对树的连通性定义和单顶点情形，未进行本机形式化。")
                .put("noAdvice", true).put("exhausted", true);
        review.putArray("issues");
        var scores = review.putObject("scores");
        for (String line : ReviewDesk.template(book, id, edition, home, profile).lines().toList()) {
            if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                scores.putObject(line.substring(0, line.length() - 1)).put("score", 4.5)
                        .put("at", verified ? "定理一、二及来源 R1" : "首段及边界情形")
                        .put("reason", verified ? "对读 R1 的定义和两项已核验的算术陈述" : "已对读连通性定义及单顶点论证")
                        .put("gap", "无").put("confidence", "高");
            }
        }
        assertFalse(scores.isEmpty());
        return review;
    }

    static ObjectNode respond(String excerpt, boolean verified) {
        var response = JSON.createObjectNode().put("clear", true).put("excerpt", excerpt)
                .put("impact", verified ? "复核双计数和零值边界，两条结论与题面相符" : "复核了定义及单顶点情形，结论范围一致")
                .putNull("replacement");
        response.putArray("resolutions");
        return response;
    }

    static ObjectNode audit(String note, String origin) {
        var data = JSON.createObjectNode().put("mode", "audit");
        var rows = data.putArray("rows");
        var reference = rows.addObject().put("id", "R1").put("origin", origin).put("corrections", origin + "/history")
                .put("locator", "Definition, p. 1").put("quote", QUOTE).putObject("checks");
        for (var metric : List.of("AUTHENTICITY", "METADATA", "CORRECTIONS", "CORRESPONDENCE")) {
            reference.putObject(metric).put("result", "PASS").put("basis", note + "，按样例的版本记录核对。");
        }
        var cite = rows.addObject().put("id", "C1").put("ref", "R1").put("claim", QUOTE)
                .put("locator", "Definition, p. 1").put("quote", QUOTE).put("use", "MATHEMATICAL").putObject("checks");
        for (var metric : List.of("CORRESPONDENCE", "ORIGINAL_TEXT", "MATHEMATICS")) {
            cite.putObject(metric).put("result", "PASS").put("basis", "树的定义包含连通性，有限情形满足条件。");
        }
        var faults = data.putObject("faults");
        for (String key : List.of("UNDISCLOSED_SECONDARY", "FABRICATION_OR_ATTRIBUTION", "SUBSTANTIVE_ERROR")) {
            faults.putArray(key);
        }
        data.putArray("pending");
        return data;
    }

    static ObjectNode compare() {
        var data = JSON.createObjectNode().put("mode", "compare");
        data.putArray("compared").add("R1").add("C1");
        data.putArray("rulings");
        data.putArray("rechecks");
        data.putArray("pending");
        return data;
    }

    private static ObjectNode lesson(String input, boolean verified) {
        var binding = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
        assertTrue(binding.find());
        if (verified) return JSON.createObjectNode().put("binding", binding.group(1)).put("anchor", ZERO)
                .put("judgment", "初稿只写了双计数的一般式。")
                .put("discovery", "边数为零时仍能直接计算，无需除以边数。")
                .put("scope", "适用于允许零值的自然数计数问题。").put("nextCheck", "逐项核对零值与一般式。");
        return JSON.createObjectNode().put("binding", binding.group(1)).put("anchor", SECOND)
                .put("judgment", "起初以为所有树都含至少一条边。")
                .put("discovery", "单顶点树没有边，必须区分顶点数量。")
                .put("scope", "适用于允许单顶点的有限树。").put("nextCheck", "先核对单顶点的边界情形。");
    }

    static final class Script implements ResearchPilot.Channel {
        private final Notebook book;
        private final String id;
        private final int edition;
        private final Path home;
        private final Path profile;
        private final boolean repairBlindQuote;
        final List<String> calls = new ArrayList<>();
        final List<UUID> opinions = new ArrayList<>();
        final Set<UUID> ids = new HashSet<>();
        private String execution;
        boolean closed;
        private boolean firstLessonIncomplete;
        private boolean wrappedLesson;
        private boolean quoteReviewHistory;

        Script(Notebook book, String id, int edition, Path home, Path profile) {
            this(book, id, edition, home, profile, false);
        }

        Script(Notebook book, String id, int edition, Path home, Path profile, boolean repairBlindQuote) {
            this.book = book;
            this.id = id;
            this.edition = edition;
            this.home = home;
            this.profile = profile;
            this.repairBlindQuote = repairBlindQuote;
        }

        @Override public boolean valid() { return !closed; }
        @Override public void close() { closed = true; }

        void verifyCalls() {
            assertEquals(repairBlindQuote
                    ? List.of("5.1.independent", "5.1.main", "5.2.independent", "5.2.main", "6.1.main",
                            "6.2.independent", "6.2.main", "6.3.main", "6.4.independent", "6.4.main", "7.1.main")
                    : List.of("5.1.independent", "5.1.main", "5.2.independent", "5.2.main",
                            "6.1.main", "6.2.independent", "6.2.main", "7.1.main"), calls);
        }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int scheduledStep) throws IOException {
            var run = book.run(id).orElseThrow();
            assertEquals(Status.PENDING, run.status());
            assertEquals(run.step(), scheduledStep);
            assertTrue(ids.add(request));
            String material = message.input();
            assertFalse(material.contains(home.toString()));
            assertFalse(material.contains("local-source.pdf"));
            if (scheduledStep == 6 && independent && !search) {
                assertEquals(repairBlindQuote ? "6.4.main" : "6.2.main", calls.getLast());
                assertNotEquals(run.pending().calls().independent(), request);
                assertNotEquals(run.pending().calls().coordinator(), request);
                var digest = Pattern.compile("(?m)^executionSha256=([0-9a-f]{64})$").matcher(material);
                assertTrue(digest.find());
                execution = digest.group(1);
                assertTrue(material.contains(SUMMARY));
                assertTrue(material.contains(BLIND));
                if (repairBlindQuote) {
                    var payload = JSON.readTree(material.substring(material.lastIndexOf('\n') + 1));
                    var blind = JSON.readTree(payload.required("blindReply").asText());
                    assertEquals(QUOTE, blind.at("/data/rows/1/quote").textValue());
                    var evidence = JSON.readTree(payload.required("evidence").asText());
                    assertFalse(evidence.toString().contains(UNSUPPORTED));
                    assertEquals(2, evidence.at("/coverage/blindMatched").intValue());
                }
                opinions.add(request);
                return ReferenceVerdictTest.pass(material);
            }
            assertEquals(run.step() == 6 || independent && run.step() == 5, search);
            int turn = run.pending().number();
            if (scheduledStep == 6 && run.limit() == 1 && run.group() > 1) turn = run.group();
            String role = run.step() + "." + turn + (independent ? ".independent" : ".main");
            calls.add(role);
            String origin = repairBlindQuote ? PREPRINT : ORIGIN;
            boolean verified = !run.skipped().contains(4);
            String boundary = verified ? ZERO : SECOND;
            if (independent) assertTrue(material.contains(boundary));
            if (scheduledStep == 6) {
                assertTrue(material.contains("冻结稿引文索引"));
                assertTrue(material.contains("C1 R1 "));
            }
            String summary = "本轮审稿已完成。";
            if (quoteReviewHistory && scheduledStep == 5 && run.used() == 1) {
                summary += independent ? "旧稿中“尚未解决”的单点情形已给出证明。"
                        : "旧稿的“仍有建设性意见”已逐项复核，本版均已处理。";
            }
            ObjectNode data;
            switch (role) {
                case "5.1.independent", "5.2.independent" -> {
                    assertTrue(message.instructions().contains(verified ? "同版 Lean 与本机 Comparator 核验记录" : "跳过本机形式化"));
                    var binding = Pattern.compile("(?m)^本版核对码 (RV1-[a-f0-9]{64})$").matcher(material);
                    assertTrue(binding.find(), "Each independent reader needs this edition's reference map");
                    assertTrue(material.contains("外部文献基准 EXT1-"));
                    data = review(book, id, edition, home, profile, run.used() == 0 ? FIRST : boundary, verified)
                            .put("basis", binding.group(1));
                }
                case "5.1.main", "5.2.main" -> {
                    assertTrue(material.contains("核对树的连通性定义"));
                    data = respond(run.used() == 0 ? boundary : FIRST, verified);
                }
                case "6.1.main", "6.3.main" -> {
                    if (role.equals("6.1.main")) {
                        assertFalse(material.contains(BLIND));
                    } else {
                        assertTrue(repairBlindQuote);
                        assertTrue(material.contains("C1 摘录未能唯一定位") && material.contains(UNSUPPORTED));
                        assertTrue(SourceDesk.matchQuote(book, id, edition, profile, origin, UNSUPPORTED).isEmpty());
                        assertTrue(SourceDesk.matchQuote(book, id, edition, profile, origin, QUOTE).isPresent());
                    }
                    data = audit(INITIAL, origin);
                    summary = "本版全篇参考文献及引用初核已完成，仍需独立盲核及对照。";
                }
                case "6.2.independent", "6.4.independent" -> {
                    if (role.equals("6.4.independent")) assertTrue(repairBlindQuote);
                    assertFalse(material.contains(INITIAL));
                    assertFalse(message.instructions().contains(INITIAL));
                    assertFalse(material.contains(UNSUPPORTED));
                    data = audit(BLIND, origin);
                    if (repairBlindQuote && role.equals("6.2.independent"))
                        ((ObjectNode) data.at("/rows/1")).put("quote", UNSUPPORTED);
                    summary = "本版全篇参考文献及引用的独立盲核已完成。";
                }
                case "6.2.main", "6.4.main" -> {
                    if (role.equals("6.4.main")) assertTrue(repairBlindQuote);
                    assertTrue(material.contains(INITIAL) && material.contains(BLIND));
                    data = compare();
                    summary = SUMMARY;
                }
                case "7.1.main", "7.2.main" -> {
                    if (firstLessonIncomplete && run.used() == 0) {
                        return """
                                {"status":"INCOMPLETE","summary":"经验尚未整理。","quote":"尚未整理","gaps":["缺经验"],"data":{}}
                                """;
                    }
                    assertTrue(material.contains(verified ? "已跳过的步骤 []" : "已跳过的步骤 [4]"));
                    data = lesson(material, verified);
                    if (!wrappedLesson) {
                        data.putObject("selfCheck").put("evidence", true).put("scope", true).put("nextAction", true);
                    }
                    summary = "本轮经验整理已完成。";
                }
                default -> throw new AssertionError(role + "  " + run.gaps());
            }
            boolean initial = role.equals("6.1.main") || role.equals("6.3.main");
            String quote = SUMMARY.equals(summary) ? CONCLUSION : scheduledStep == 6 ? summary : "已完成";
            var response = JSON.createObjectNode().put("status", initial ? "INCOMPLETE" : "COMPLETE")
                    .put("summary", summary).put("quote", quote);
            var gaps = response.putArray("gaps");
            if (initial) gaps.add("仍需独立盲核及对照。");
            response.set("data", data);
            return response.toString();
        }
    }

    @Test void promptChangeAfterVerifiedLessonsBlocksTheFinalWrite() throws Exception {
        checkStaleAudit(false);
    }

    @Test void templateChangeWhilePausedStopsResumeAtTheLastSlot() throws Exception {
        checkStaleAudit(true);
    }

    private void changeAuditRule(String document) throws IOException {
        Files.writeString(home.resolve("math_research_public/docs/research").resolve(document),
                "\n\n合成测试的核验规则修订。\n", StandardOpenOption.APPEND);
    }

    // Inject the change precisely after all three real lesson receipts have been read back.
    // While paused the audit is still current at PASS, and only changes before a later RESUME.
    private void checkStaleAudit(boolean paused) throws Exception {
        assumeTrue(TexCompiler.available(), "Integration requires a local TeX engine");
        var ready = prepare(2);
        var script = new Script(book, id, 1, home, profile);
        script.firstLessonIncomplete = paused;
        // The boundary wrapper calls LessonsStage.apply directly with the six validated lesson fields.
        script.wrappedLesson = true;
        String revision = Stage.revisionOf(book, id);
        var boundary = new Stage() {
            private final LessonsStage lessons = new LessonsStage();
            private ResearchPilot pilot;

            @Override public String format(boolean independent) { return lessons.format(independent); }
            @Override public boolean needsIndependent(Context context) { return lessons.needsIndependent(context); }
            @Override public String context(Context context) throws IOException { return lessons.context(context); }

            @Override public Evidence apply(Context context, Answer main, Answer independent)
                    throws IOException, InterruptedException {
                var proposal = main.meaning() == StepReport.Meaning.COMPLETE
                        ? LessonsStageTest.approved(main.data(), main.requestId()) : main;
                var actual = lessons.apply(context, proposal, independent);
                if (!actual.gaps().isEmpty()) return actual;
                assertEquals(StepReport.required(7), actual.receipts().stream().map(StepReport.Receipt::check)
                        .collect(Collectors.toSet()));
                assertTrue(LessonsStage.matchesAudit(context));
                if (paused) pilot.change(id, ResearchRun::pause);
                else changeAuditRule("REFERENCE_AUDIT_PROMPT.md");
                return actual;
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, boundary);
        ResearchRun settled;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            boundary.pilot = pilot;
            settled = pilot.start(ready, 70, revision, script).toCompletableFuture().get(210, TimeUnit.SECONDS);
        }
        var reopened = new Notebook(home, profile);
        assertEquals(settled, reopened.run(id).orElseThrow());
        var persisted = settled;
        if (paused) {
            assertEquals(Status.PAUSED, settled.phase());
            assertEquals(Action.PASS, settled.history().getLast().action());
            assertTrue(LessonsStage.matchesAudit(new Stage.Context(reopened, home, profile, settled, 1, 70, revision)));
            changeAuditRule("REFERENCE_AUDIT_TEMPLATE.md");
            persisted = reopened.saveRun(id, settled.resume());
        }

        var checked = new Notebook(home, profile);
        var saved = checked.run(id).orElseThrow();
        assertEquals(persisted, saved);
        assertFalse(LessonsStage.matchesAudit(new Stage.Context(checked, home, profile, saved, 1, 70, revision)));
        assertEquals(paused ? Status.LIMIT : Status.BLOCKED, saved.status());
        assertEquals(Action.RECHECK, saved.history().getLast().action());
        assertEquals(paused ? Action.RESUME : Action.PASS, saved.history().reversed().get(1).action());
        assertTrue(saved.gaps().stream().anyMatch(gap -> gap.contains("重核引用")));
        assertEquals(Notebook.Kind.NOTES, checked.kind(id));
        assertEquals(7, saved.step());
        assertEquals(paused ? 2 : 1, saved.used());
        assertEquals(ready.total() + 4 + saved.used(), saved.total());
        assertEquals(settled.history(), saved.history().subList(0, settled.history().size()));
        assertTrue(saved.history().stream().anyMatch(e -> e.step() == 6 && e.action() == Action.PASS));
        assertEquals(0, new Career(profile).refresh(checked).completed());
        assertTrue(new LessonBook(home).inspect(checked.store(), id, 1).indexed());
        assertTrue(saved.canReaudit());
        var retry = checked.saveRun(id, saved.reaudit());
        var restarted = new Notebook(home, profile).run(id).orElseThrow();
        assertEquals(retry, restarted);
        assertEquals(6, restarted.step());
        assertEquals(2, restarted.group());
        assertEquals(0, restarted.used());
        assertEquals(saved.total(), restarted.total());
    }

    @Test void realStagesFromTwoIndependentReviewsToReopenedShelfAfterExplicitProofSkip() throws Exception {
        assumeTrue(TexCompiler.available(), "Integration requires a local TeX engine");
        var ready = prepare(10);
        var script = new Script(book, id, 1, home, profile);
        script.quoteReviewHistory = true;
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        String revision = Stage.revisionOf(book, id);
        Path head = book.store().open(id).directory().resolve(".git/refs/heads/master");
        String before = Files.readString(head);
        ResearchRun finished;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            finished = pilot.start(ready, 70, revision, script).toCompletableFuture().get(210, TimeUnit.SECONDS);
            assertFalse(pilot.active(id));
        }
        assertTrue(script.closed);
        assertEquals(Status.SHELVED, finished.status(), script.calls + "  " + finished.gaps());
        assertEquals(List.of("5.1.independent", "5.1.main", "5.2.independent", "5.2.main",
                "6.1.main", "6.2.independent", "6.2.main", "7.1.main"), script.calls);
        assertEquals(1, script.opinions.size());
        assertEquals(script.calls.size() + 1, script.ids.size());

        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(finished, saved);
        assertNotEquals(before, Files.readString(head));
        assertTrue(ReviewStage.current(new Stage.Context(reopened, home, profile, saved, 1, 70, revision)));
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(id));
        String desk = ReferenceDesk.report(reopened, id, 1, home, profile);
        assertTrue(desk.startsWith("第 6 步自动核验  ·  第 1 版  ·  存档验收通过"), desk);
        assertTrue(desk.contains("手录证据  ·  第 1 版  ·  待核"));
        assertFalse(ReferenceDesk.excerpt(reopened, id, 1, home, profile).contains("存档验收通过"));
        assertEquals(Set.of(4), saved.skipped());
        assertEquals(List.of(id), reopened.store().readShelf(10).stream().map(row -> row.id()).toList());
        assertEquals(BODY, reopened.draft(id, 1).orElseThrow().body());
        assertEquals(revision, Stage.revisionOf(reopened, id));
        var decisions = saved.history().stream().filter(e -> e.step() > 4 && e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.PASS, Action.RETRY, Action.PASS, Action.PASS),
                decisions.stream().map(ResearchRun.Event::action).toList());
        assertEquals(List.of(5, 5, 6, 6, 7), decisions.stream().map(ResearchRun.Event::step).toList());
        assertTrue(decisions.get(1).report().reply().contains("“仍有建设性意见”"));
        for (var event : decisions) {
            assertEquals(revision, event.report().revision());
            var checks = event.report().receipts().stream().map(StepReport.Receipt::check).collect(Collectors.toSet());
            assertFalse(checks.contains(Check.LOCAL_PROOFS));
            if (event.action() == Action.PASS) {
                var expected = new HashSet<>(StepReport.required(event.step()));
                if (event.step() == 6) expected.add(Check.MODEL_OPINION);
                assertEquals(expected, checks);
                assertTrue(event.gaps().isEmpty());
            }
        }
        var initial = decisions.get(2).report().receipts();
        assertTrue(initial.stream().anyMatch(r -> r.check() == Check.INITIAL));
        assertTrue(initial.stream().noneMatch(r -> r.check() == Check.BLIND || r.check() == Check.MODEL_OPINION));
        var comparison = decisions.get(3).report();
        assertEquals(SUMMARY, comparison.reply());
        assertEquals(CONCLUSION, comparison.quote());
        assertEquals(1, comparison.receipts().stream().filter(r -> r.check() == Check.MODEL_OPINION).count());
        var opinion = comparison.receipts().getLast();
        assertEquals(Check.MODEL_OPINION, opinion.check());
        assertEquals(script.opinions.getFirst().toString(), opinion.source());
        assertTrue(opinion.location().startsWith("model-opinion-v1:6:" + script.execution + ":"));
        ReferenceStage.verifyPublication(reopened, id, decisions.get(3));
        var archived = new LessonBook(home).inspect(reopened.store(), id, 1);
        assertTrue(archived.indexed() && archived.checklistReady());
        assertEquals(1, archived.lessons().size());
        assertTrue(archived.lessons().getFirst().discovery().contains("单顶点树没有边"));
    }
}
