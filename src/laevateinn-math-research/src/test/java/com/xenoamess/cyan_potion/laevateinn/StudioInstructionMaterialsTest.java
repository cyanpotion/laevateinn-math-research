package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.InstructionFiles;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class StudioInstructionMaterialsTest {
    private static final String READ = "read_research_attachment";
    private static final String PRIVATE = "Synthetic local observation";
    private static final Message ASSIGNMENT = new Message("Check the proof.", "A tree on one vertex has no edges.");
    @TempDir Path home;

    private static String instruction(UUID group, int count) {
        return "请核对树的例子。\n【研究附件组 " + group + " · 共 " + count + " 件】";
    }

    private static ResearchTools.Output read(ResearchTools tools, UUID group, int document, int... pages)
            throws IOException, InterruptedException {
        var args = JsonNodeFactory.instance.objectNode().put("group", group.toString()).put("document", document)
                .put("format", document > 1 ? "image" : "auto").putNull("cursor");
        var numbers = args.putArray("pages");
        for (int page : pages) numbers.add(page);
        return tools.invoke(UUID.randomUUID().toString(), READ, args);
    }

    private static List<ChatDocument> documents() throws IOException {
        try (var pdf = new PDDocument()) {
            pdf.addPage(new PDPage());
            pdf.addPage(new PDPage());
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            return List.of(ChatDocument.text("example.txt", PRIVATE),
                    ChatDocument.screenshot(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB)),
                    ChatDocument.pdf("examples.pdf", bytes.toByteArray(), 2));
        }
    }

    private static String start(Notebook book) throws IOException {
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        return book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
    }

    @Test void humanReadableChatKeepsTheCaptionButDoesNotPrintTheProtocolId() {
        var group = UUID.randomUUID();
        var body = "请对照这两份勘误。";
        var full = StudioInstructionMaterials.withAttachments(body, group, 2);
        assertEquals(body + "\n附件 · 2 件", StudioInstructionMaterials.forDisplay(full));
        assertEquals(full + "原文", StudioInstructionMaterials.forDisplay(full + "原文"));
        assertTrue(StudioInstructionMaterials.steer(full).contains(group.toString()));
    }

    @Test void ordinaryTextAndQuotedMarkersDoNotChangeTheLiveMessage() {
        String note = instruction(UUID.randomUUID(), 1);
        for (String text : List.of("请先查第二条。", note + "\n仅为示例", note.replace("共 1 件", "共 0 件"))) {
            assertEquals(text, StudioInstructionMaterials.steer(text));
        }
    }

    @Test void liveSteerAndNextTurnReadTheSavedGroupButRepairsAndReviewersHaveNoTool() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            var owner = advisor.addAccount("合成注册");
            advisor.login(owner);
            advisor.moveAccount(owner, 0);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Fixture", List.of("high"))));
            advisor.select("fixture", "high");
            var book = room.notebook;
            String paper = start(book);
            book.saveDraft(paper, 0, "Trees", ASSIGNMENT.input());
            String revision = Stage.revisionOf(book, paper);
            var initial = ResearchRun.start(paper, 4, 10).dispatch(revision, "rules");
            book.saveRun(paper, initial);
            UUID group = UUID.randomUUID();
            String note = instruction(group, 3);
            class Local implements ResearchProvider {
                StudioChannel channel;
                ResearchTools previous;
                @Override public String id() { return "local"; }
                @Override public String label() { return "Local writer"; }
                @Override public Set<Capability> capabilities() { return Set.of(Capability.LIVE_STEER); }
                @Override public Session open(Request request) {
                    return new Session() {
                        @Override public Result execute(Control control) throws IOException, InterruptedException {
                            if (request.independent() || request.message().input().equals("repair")) {
                                assertNull(request.tools());
                                assertFalse(request.message().instructions().contains(READ));
                            } else checkWriter(request);
                            return new Result("done", List.of(), 15, 7);
                        }
                        @Override public boolean steerConfirmed(String text) {
                            return text.startsWith(note) && text.contains(READ) && text.contains("不得向检索工具")
                                    && !text.contains(PRIVATE);
                        }
                        @Override public void close() { }
                    };
                }

                private void checkWriter(Request request) throws IOException, InterruptedException {
                    var tools = request.tools();
                    var help = request.message().instructions();
                    assertTrue(tools.definitions().stream().anyMatch(tool -> tool.name().equals(READ)));
                    assertFalse(help.contains(PRIVATE) || request.message().input().contains(PRIVATE));
                    if (previous == null) {
                        assertFalse(help.contains(READ));
                        InstructionFiles.save(book.store().open(paper).directory(), group, documents());
                        assertFalse(read(tools, group, 1, 1).text().contains(PRIVATE));
                        book.saveRun(paper, initial.instruct("live", note));
                        var receipt = new CountDownLatch(1);
                        channel.steer(request.id(), note, receipt::countDown);
                        assertTrue(receipt.await(5, TimeUnit.SECONDS));
                        assertEquals(note, book.run(paper).orElseThrow().instructions().getLast().text());
                        assertTrue(read(tools, group, 0).text().contains("examples.pdf"));
                        assertEquals(1, read(tools, group, 2, 1).images().size());
                        assertEquals(2, read(tools, group, 3, 1, 2).images().size());
                        previous = tools;
                    } else {
                        assertTrue(help.contains(READ) && help.contains("不得向检索工具"));
                        assertEquals(previous.definitions(), tools.definitions());
                    }
                    assertTrue(read(tools, group, 1, 1).text().contains(PRIVATE));
                }
            }
            var local = new Local();
            try (var channel = new StudioChannel(room, paper, profile, 70, 4, new ResearchRoutes(List.of(local)))) {
                local.channel = channel;
                channel.coordinate(UUID.randomUUID(), ASSIGNMENT, false, 4, revision, true);
                assertThrows(CancellationException.class, () -> read(local.previous, group, 1, 1));
                var report = new StepReport(revision, "done", StepReport.Meaning.INCOMPLETE, "done",
                        List.of("recheck"), List.of());
                var next = book.run(paper).orElseThrow().finish(initial.pending().id(), report);
                book.saveRun(paper, next.dispatch(revision, "rules"));
                channel.coordinate(UUID.randomUUID(), new Message("Check", note), false, 4, revision, true);
                channel.sendObserved(UUID.randomUUID(), ASSIGNMENT, false, true, 4);
                channel.sendObserved(UUID.randomUUID(), new Message("Format", "repair"), false, false, 4);
            }
        }
    }

    @Test void derivedTargetNeverGrantsTheOldGroupsAndOnlyTheReservedWriterCanRead() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        String id = start(book);
        String revision = Stage.revisionOf(book, id);
        var old = UUID.randomUUID();
        var current = UUID.randomUUID();
        var foreign = UUID.randomUUID();
        var mismatch = UUID.randomUUID();
        var files = List.of(ChatDocument.text("example.txt", PRIVATE));
        var directory = book.store().open(id).directory();
        InstructionFiles.save(directory, old, files);
        InstructionFiles.save(directory, current, files);
        InstructionFiles.save(directory, mismatch, files);
        var other = book.startReviewed(book.topics().add("Paths", "Count paths."), "", 10, Notebook.Harness.DIRECT);
        InstructionFiles.save(book.store().open(other.id()).directory(), foreign, files);
        var calls = ResearchRun.CallIds.random();
        var pending = ResearchRun.start(id, 6, 10).instruct("old", instruction(old, 1)).dispatch(revision, "rules", calls);
        book.saveRun(id, pending);
        var state = book.researchSnapshot(id);
        var tool = new ResearchTools(List.of(new ResearchTools.Definition("local", "Local only",
                JsonNodeFactory.instance.objectNode().put("type", "object"))), (_, _) -> fail());
        var wrong = new StudioInstructionMaterials(book, id, state, 6, calls.independent(), () -> true).attach(tool);
        var writer = new StudioInstructionMaterials(book, id, state, 6, calls.coordinator(), () -> true).attach(tool);
        assertFalse(read(wrong, old, 1, 1).text().contains(PRIVATE));
        assertTrue(read(writer, old, 1, 1).text().contains(PRIVATE));
        var report = new StepReport(revision, "overlap", StepReport.Meaning.COLLISION, "overlap", List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, revision, "reviewer", "theorem-4")));
        var derived = pending.finish(pending.pending().id(), report).derive();
        book.saveRun(id, derived);
        assertTrue(StudioInstructionMaterials.help(book.researchSnapshot(id)).isEmpty());
        assertFalse(read(writer, old, 1, 1).text().contains(PRIVATE));
        var next = derived.instruct("fresh", instruction(current, 1))
                .instruct("wrong-paper", instruction(foreign, 1))
                .instruct("wrong-size", instruction(mismatch, 2)).dispatch(revision, "rules");
        book.saveRun(id, next);
        var fresh = new StudioInstructionMaterials(book, id, book.researchSnapshot(id), 1, UUID.randomUUID(),
                () -> true).attach(tool);
        assertFalse(read(fresh, old, 1, 1).text().contains(PRIVATE));
        assertFalse(read(fresh, foreign, 1, 1).text().contains(PRIVATE));
        assertFalse(read(fresh, mismatch, 1, 1).text().contains(PRIVATE));
        assertTrue(read(fresh, current, 1, 1).text().contains(PRIVATE));
    }
}
