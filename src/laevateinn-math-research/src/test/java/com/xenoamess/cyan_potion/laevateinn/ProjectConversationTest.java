package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ProjectConversationTest {
    private static final String SOURCE = "https://example.org/paths";
    private static final String ANSWER = "  完整回答「𝔸」\r\n\\begin{proof}…\\end{proof}\n ";
    @TempDir Path home;

    private Paper paper() throws IOException {
        return new Paper("trees", "Trees", Files.createDirectory(home.resolve("trees")), List.of());
    }

    private ProjectConversation exchange(Paper paper) throws IOException {
        var request = new ResearchProvider.Request(UUID.randomUUID(), new Message("只查本轮", "材料\n"),
                "fixture", "high", false, false);
        return new ProjectConversation(paper, request, StudioExecution.Mode.CODEX, 4);
    }

    private static ProjectConversation answered(Paper paper, long order, String model, boolean independent,
                                                StudioExecution.Mode mode) throws IOException {
        // Monotone ids resolve a tie if two requests start on the same clock tick.
        var request = new ResearchProvider.Request(new UUID(0, order), new Message("PrivateInstruction", "PrivateInput"),
                model, "high", false, independent);
        var exchange = new ProjectConversation(paper, request, mode, 5);
        exchange.received(new ResearchProvider.Result(ANSWER, List.of(SOURCE), 3, 1), false);
        return exchange;
    }

    @Test void listsOnlyAnsweredCodexModelsForThisPaperByFirstRequestStart() throws Exception {
        var paper = paper();
        assertEquals(List.of(), ProjectConversation.codexModels(paper));
        assertFalse(Files.exists(paper.directory().resolve("private")));
        var other = new Paper("other", "Other", Files.createDirectory(home.resolve("other")), List.of());
        var codex = StudioExecution.Mode.CODEX;
        var writer = answered(paper, 1, "Zeta_5.1", false, codex);
        var reviewer = answered(paper, 2, "alpha-2", true, codex);
        reviewer.save(null);
        writer.save(null);
        answered(paper, 3, "Zeta_5.1", true, codex).save(null);
        answered(paper, 4, "direct-model", false, StudioExecution.Mode.DIRECT).save(null);
        answered(paper, 5, "DefAult", false, codex).save(null);
        answered(paper, 6, "private/model", true, codex).save(null);
        answered(other, 1, "elsewhere", true, codex).save(null);
        var missing = exchange(paper);
        missing.received(new ResearchProvider.Result(ANSWER, List.of(), 3, 1), true);
        missing.save(null);

        var models = ProjectConversation.codexModels(paper);
        assertEquals(List.of("Zeta_5.1", "alpha-2"), models);
        assertThrows(UnsupportedOperationException.class, () -> models.add("unsaved"));
        assertEquals(List.of("elsewhere"), ProjectConversation.codexModels(other));
    }

    @Test void onlyPublicModelSlugsAreUsableForDisclosure() {
        assertTrue(ProjectConversation.usableModel("7"));
        assertTrue(ProjectConversation.usableModel("gpt-5.4_Example"));
        assertTrue(ProjectConversation.usableModel("A" + "x".repeat(95)));
        assertFalse(ProjectConversation.usableModel(null));
        for (var invalid : List.of("", " ", "UNKNOWN", "dEfAuLt", "Auto", "none", "NULL", "unset", "undefined",
                "unspecified", "unreported", "unavailable", "x".repeat(97), ".leading", "_x", "-x", "slug ",
                "a/b", "two words", "model\nextra", "中文", "SK-fixture", "github_pat_fixture", "xoxb-fixture"))
            assertFalse(ProjectConversation.usableModel(invalid), invalid);
    }

    @Test void typesetEditionsFreezeOnlyTheirPapersAnsweredModelsAtSaveTime() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX installation required");
        var original = new Notebook.Draft("Paths", "# Proof\r\nA path with two vertices has one edge.\r\n");
        var revised = new Notebook.Draft("Paths", original.body() + "A path with three vertices has two edges.\n");
        var codex = StudioExecution.Mode.CODEX;
        String id, first;
        byte[] firstPdf;
        Path collection;
        try (var room = room()) {
            assertEquals("fixture", room.advisor.model());
            var book = room.notebook;
            collection = book.collection();
            var paper = book.start(book.topics().add("Paths", "How many edges are in a path?").id(), "");
            id = paper.id();
            var other = book.start(book.topics().add("Cycles", "How many edges are in a cycle?").id(), "");
            answered(other, 1, "other-paper", false, codex).save(null);
            var writer = answered(paper, 2, "z-writer", false, codex);
            answered(paper, 3, "a-reviewer", true, codex).save(null);
            writer.save(null);
            book.saveArticle(id, 0, original.title(), original.body());
            first = book.store().readVersion(id, 1);
            firstPdf = book.store().readPdf(id, 1);
            assertDisclosure(first, "z-writer, a-reviewer");
        }

        // Reopen without an advisor. The new answer came after the first edition was archived.
        var reopened = new Notebook(home, home.resolve("profile"), collection);
        answered(reopened.store().open(id), 4, "m-revision", false, codex).save(null);
        assertEquals(original, reopened.draft(id, 1).orElseThrow());
        reopened.saveArticle(id, 1, revised.title(), revised.body());
        assertDisclosure(reopened.store().readVersion(id, 2), "z-writer, a-reviewer, m-revision");
        assertEquals(revised, reopened.draft(id, 2).orElseThrow());
        assertEquals(first, reopened.store().readVersion(id, 1));
        assertArrayEquals(firstPdf, reopened.store().readPdf(id, 1));
        assertTrue(reopened.articleBuildVerified(id, 1));
        assertTrue(reopened.articleBuildVerified(id, 2));
    }

    private static void assertDisclosure(String source, String models) {
        String credit = "\n\\section*{Acknowledgments}\nThe author thanks Dr.~Lævateinn for insightful discussions "
                + "and valuable assistance throughout this research.";
        assertTrue(source.contains(credit + "\n\\section*{AI Use}\nCodex was used in preparing this manuscript. "
                + "Models used: " + models + ".\n% Codex models: " + models + "\n\\end{document}"));
        for (String excluded : List.of("fixture", "other-paper", "PrivateInput", "PrivateInstruction", ANSWER, SOURCE))
            assertFalse(source.contains(excluded), excluded);
    }

    @Test void damagedOrForeignModelEvidenceFailsWithoutLeakingPrivateDetails() throws Exception {
        var paper = paper();
        answered(paper, 1, "valid", false, StudioExecution.Mode.CODEX).save(null);
        var other = new Paper("other", "Other", Files.createDirectory(home.resolve("other")), List.of());
        var foreign = answered(other, 2, "foreign", true, StudioExecution.Mode.CODEX).save(null);
        var file = Files.copy(foreign, paper.directory().resolve("private/conversation").resolve(foreign.getFileName()));
        var mismatch = assertThrows(IOException.class, () -> ProjectConversation.codexModels(paper));
        Files.writeString(file, "{\"PrivateInput\": \"PrivateAnswer\", damaged}");
        var damaged = assertThrows(IOException.class, () -> ProjectConversation.codexModels(paper));
        for (var failure : List.of(mismatch, damaged)) {
            assertEquals("无法核对本篇对话中的模型记录。", failure.getMessage());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        }
    }

    @Test void publishesExactlyOnceAndReadsOnlyTheBoundPaperAndFilename() throws Exception {
        var paper = paper();
        assertEquals(List.of(), ProjectConversation.files(paper));
        assertFalse(Files.exists(paper.directory().resolve("private")));
        var exchange = exchange(paper);
        exchange.received(new ResearchProvider.Result(ANSWER, List.of(SOURCE), 3, 1), false);
        Path file = exchange.save(null);
        assertEquals(paper.directory().resolve("private/conversation"), file.getParent());
        var turn = ProjectConversation.read(paper, file);
        assertEquals(1, turn.schema());
        assertEquals("trees", turn.paperId());
        assertEquals("CODEX", turn.mode());
        assertEquals(4, turn.step());
        assertEquals(ANSWER, turn.answer());
        assertEquals(List.of(SOURCE), turn.sources());
        Instant.parse(turn.startedAt());
        Instant.parse(turn.finishedAt());
        assertTrue(file.getFileName().toString().matches("\\d{8}T\\d{6}\\.\\d{9}Z-" + turn.requestId() + "\\.json"));
        String original = Files.readString(file);
        assertTrue(original.contains("完整回答"));
        assertFalse(turn.toString().contains("完整回答"));
        assertThrows(IOException.class, () -> exchange.save(null));
        assertEquals(original, Files.readString(file));
        try (var entries = Files.list(file.getParent())) {
            assertEquals(List.of(file), entries.toList());
        }
        Files.writeString(file.resolveSibling(".turn-incomplete.tmp"), "incomplete");
        assertEquals(List.of(file), ProjectConversation.files(paper));
        assertThrows(IOException.class, () -> ProjectConversation.read(
                new Paper("other", "Other", paper.directory(), List.of()), file));
        var elsewhere = Files.copy(file, home.resolve(file.getFileName()));
        assertThrows(IOException.class, () -> ProjectConversation.read(paper, elsewhere));
        var renamed = Files.copy(file, file.resolveSibling(
                file.getFileName().toString().replace(turn.requestId(), UUID.randomUUID().toString())));
        assertThrows(IOException.class, () -> ProjectConversation.read(paper, renamed));
        Files.createLink(home.resolve("alias"), file);
        assertThrows(IOException.class, () -> ProjectConversation.read(paper, file));
    }

    @Test void refusesAReplacedPaperDuringTheTurn() throws Exception {
        var paper = paper();
        var exchange = exchange(paper);
        Files.move(paper.directory(), home.resolve("original"));
        Files.createDirectory(paper.directory());
        assertThrows(IOException.class, () -> exchange.save(null));
        assertFalse(Files.exists(paper.directory().resolve("private")));
    }

    @Test void noReplyNeverProducesAnAnswerOrAClaimOfSuccess() throws Exception {
        var paper = paper();
        for (var delivery : ResearchPilot.Delivery.values()) {
            var exchange = exchange(paper);
            exchange.failed(delivery);
            var saved = ProjectConversation.read(paper, exchange.save(null));
            assertEquals(delivery == ResearchPilot.Delivery.ACCEPTED
                    ? "ACCEPTED_WITHOUT_ANSWER" : delivery.name(), saved.status());
            assertNull(saved.answer());
        }
        var interrupted = exchange(paper);
        interrupted.interrupted();
        var saved = ProjectConversation.read(paper, interrupted.save(null));
        assertEquals("INTERRUPTED", saved.status());
        assertNull(saved.answer());
        assertEquals("UNKNOWN", ProjectConversation.read(paper, exchange(paper).save(null)).status());
        assertEquals(List.of(), ProjectConversation.codexModels(paper));
    }

    private static final class Fixture implements ResearchProvider {
        final List<Request> requests = new ArrayList<>();
        @Override public String id() { return "fixture"; }
        @Override public String label() { return "Private provider label"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    requests.add(request);
                    if (request.message().input().equals("cancel")) throw new InterruptedException("private message");
                    if (request.message().input().equals("resume")) control.posts().reconnect(true);
                    return new Result(ANSWER, request.independent() ? List.of() : List.of(SOURCE), 8, 3);
                }
                @Override public void close() { }
            };
        }
    }

    private ResearchSession room() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (registration, browser) -> {});
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        advisor.login(advisor.addAccount("Private account label"));
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Test", List.of("high"))));
        advisor.select("fixture", "high");
        return room;
    }

    private Paper start(ResearchSession room) throws IOException {
        var card = room.notebook.topics().add("Paths", "How many edges does a finite path have?");
        return room.notebook.startReviewed(card, "", ResearchRun.UNLIMITED, Notebook.Harness.DIRECT);
    }

    @Test void oneRecordPerExchangeIncludingRetriesMissingSourcesAndCancellation() throws Exception {
        var fixture = new Fixture();
        try (var room = room()) {
            var paper = start(room);
            assertTrue(Files.readString(paper.directory().resolve(".gitignore")).contains("/private/"));
            try (var channel = new StudioChannel(room, paper.id(), room.profile, 70, 1,
                    new ResearchRoutes(List.of(fixture)))) {
                var message = new Message("保持原文\r\n", "resume");
                channel.bindContinuation(() -> false);
                assertThrows(ResearchPilot.Unavailable.class, () ->
                        channel.sendObserved(UUID.randomUUID(), message, true, false, 6));
                assertTrue(ProjectConversation.files(paper).isEmpty());
                channel.bindContinuation(() -> true);
                assertEquals(ANSWER, channel.sendObserved(UUID.randomUUID(), message, true, false, 6).text());
                var unavailable = assertThrows(ResearchPilot.Unavailable.class, () -> channel.sendObserved(
                        UUID.randomUUID(), new Message("核对原文", "盲审"), true, true, 6));
                assertEquals(ResearchPilot.Unavailable.Issue.NO_SOURCE, unavailable.issue());
                assertEquals(List.of(Outcome.FAILED, Outcome.COMPLETED, Outcome.FAILED),
                        BudgetLog.load(room.profile).receipts().stream().map(row -> row.usage().outcome()).toList());
                assertThrows(InterruptedException.class, () -> channel.sendObserved(
                        UUID.randomUUID(), new Message("作者", "cancel"), false, false, 6));
            }
            var files = ProjectConversation.files(paper);
            assertEquals(3, files.size());
            assertEquals(3, fixture.requests.size());
            for (int i = 0; i < files.size(); i++) {
                var request = fixture.requests.get(i);
                var turn = ProjectConversation.read(paper, files.get(i));
                assertEquals(request.id().toString(), turn.requestId());
                assertEquals(request.message().instructions(), turn.instructions());
                assertEquals(request.message().input(), turn.input());
                assertEquals(request.model(), turn.model());
                assertEquals(request.effort(), turn.effort());
                assertEquals(request.independent() ? "INDEPENDENT" : "COORDINATOR", turn.role());
                assertEquals(List.of("ANSWERED", "NO_SOURCE", "INTERRUPTED").get(i), turn.status());
                assertEquals(i == 2 ? null : ANSWER, turn.answer());
                assertEquals(i == 0 ? List.of(SOURCE) : List.of(), turn.sources());
                String json = Files.readString(files.get(i));
                for (String excluded : List.of("Private account label", "Private provider label", "private message"))
                    assertFalse(json.contains(excluded));
            }
        }
    }

    @Test void aBlockedArchiveWarnsWithoutRetryingOrLosingTheAcceptedReply() throws Exception {
        var fixture = new Fixture();
        try (var room = room()) {
            var paper = start(room);
            Path blocked = Files.createDirectories(paper.directory().resolve("private")).resolve("conversation");
            Files.writeString(blocked, "existing");
            try (var channel = new StudioChannel(room, paper.id(), room.profile, 70, 1,
                    new ResearchRoutes(List.of(fixture)))) {
                var result = channel.sendObserved(UUID.randomUUID(), new Message("task", "data"), true, false, 6);
                assertEquals(ANSWER, result.text());
                assertEquals(List.of(SOURCE), result.searchSources());
                assertEquals(1, fixture.requests.size());
                var receipts = BudgetLog.load(room.profile).receipts();
                assertEquals(1, receipts.size());
                assertEquals(Outcome.COMPLETED, receipts.getFirst().usage().outcome());
            }
            room.tick();
            assertTrue(room.conversation.view(room, paper.id()).notice.contains("私有对话未能保存"));
            assertEquals("existing", Files.readString(blocked));
        }
    }
}
