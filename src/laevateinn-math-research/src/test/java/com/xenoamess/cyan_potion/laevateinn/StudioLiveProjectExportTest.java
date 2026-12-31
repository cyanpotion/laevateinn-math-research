package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.click;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioLiveProjectExportTest {
    @TempDir Path home;
    @TempDir Path output;

    enum Outcome { SAVED, OCCUPIED, CLOSED }

    @ParameterizedTest @EnumSource(Outcome.class)
    void aLiveExportWaitsForTheReceiptWithoutBlockingNavigationOrResending(Outcome outcome) throws Exception {
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("opening.md"), "Check the tree draft.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Count the edges.");
        String id = book.startReviewed(card, "stable", 1, Notebook.Harness.DIRECT).id();
        var paper = book.saveDraft(id, "Trees", "A singleton tree has no edges.");
        var original = Files.readAllBytes(paper.directory().resolve("paper.json"));
        var requests = new LinkedBlockingQueue<HttpExchange>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", requests::add);
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            room.nativeEditor();
            advisor.login(advisor.addAccount("合成账号"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            click(room, "library");
            click(room, "book_0");
            click(room, "auto_start");
            var target = output.resolve("等待研究完成.zip");
            var export = room.projectExport;
            try (var call = requests.poll(15, TimeUnit.SECONDS)) {
                assertNotNull(call, room.message);
                call.getRequestBody().readAllBytes();
                assertTrue(room.automating());
                for (boolean cancel : List.of(true, false)) {
                    click(room, "project_zip");
                    assertTrue(room.formOpen(), room.message);
                    room.chatText(target.toString());
                    click(room, "form_confirm");
                    assertTrue(room.formOpen(), room.message);
                    assertFalse(export.busy());
                    assertFalse(Files.exists(target));
                    click(room, cancel ? "form_cancel" : "form_confirm");
                    assertEquals(!cancel, export.busy());
                }
                assertTrue(room.progress.isEmpty());
                assertTrue(export.status().contains("等待本轮"), export.status());
                click(room, "project_dismiss");
                assertTrue(export.status().isEmpty());
                assertTrue(export.busy());
                click(room, "project_zip");
                assertFalse(room.formOpen());
                assertEquals(target, export.destination());
                assertFalse(room.state().toString().contains(target.getFileName().toString()));
                click(room, "library");
                assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
                assertNotNull(book.run(id).orElseThrow().pending());
                assertFalse(Files.exists(target));
                if (outcome == Outcome.OCCUPIED) Files.writeString(target, "keep");
                if (outcome == Outcome.CLOSED) export.close();
                call.sendResponseHeaders(400, -1);
            }
            while (export.busy() || room.researchInProgress()) {
                room.tick();
                Thread.sleep(5);
            }
            room.tick();
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertFalse(room.state().toString().contains(target.getFileName().toString()));
            assertTrue(requests.isEmpty());
            assertNull(book.run(id).orElseThrow().pending());
            assertArrayEquals(original, Files.readAllBytes(paper.directory().resolve("paper.json")));
            if (outcome == Outcome.CLOSED) {
                assertNull(export.destination());
                assertFalse(Files.exists(target));
                return;
            }
            assertEquals(target, export.destination());
            click(room, "project_status");
            assertTrue(room.formOpen());
            assertFalse(room.state().toString().contains(target.getFileName().toString()));
            click(room, "form_cancel");
            if (outcome == Outcome.OCCUPIED) {
                assertTrue(export.status().contains("未导出"), export.status());
                assertEquals("keep", Files.readString(target));
            } else {
                assertTrue(export.status().contains("论文工程已导出"), export.status());
                try (var zip = new ZipFile(target.toFile())) {
                    String root = "paper-" + id + "/";
                    for (String file : List.of("paper.json", "research/workflow/state.json", ".git/HEAD")) {
                        try (var in = zip.getInputStream(zip.getEntry(root + file))) {
                            assertArrayEquals(Files.readAllBytes(paper.directory().resolve(file)), in.readAllBytes());
                        }
                    }
                    assertNotNull(zip.getEntry(root + "private/handoff/SHA256SUMS"));
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void anEditionSavedAfterSelectionIsIncludedWithoutRewritingTheProject() throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var selected = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable");
        var latest = book.saveDraft(selected.id(), "Trees", "The first saved answer.");
        var source = latest.versions().getFirst().source();
        var manuscript = Files.readAllBytes(source);
        var target = output.resolve("latest.zip");
        PaperProject.settled(book, profile, selected).export(target);
        assertEquals(latest, book.store().open(selected.id()));
        assertArrayEquals(manuscript, Files.readAllBytes(source));
        try (var zip = new ZipFile(target.toFile())) {
            var name = "paper-" + selected.id() + "/editions/v001/main.tex";
            try (var in = zip.getInputStream(zip.getEntry(name))) {
                assertArrayEquals(manuscript, in.readAllBytes());
            }
        }
    }

    @Test void progressReceivedDuringAnUnsuccessfulSnapshotIsFlushedAfterwards() throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable");
        try (var activity = new StudioDeskActivity(profile, book.collection(), paper.id())) {
            activity.add(0, 1, "开题");
            assertThrows(IOException.class, () -> activity.readSaved(() -> {
                activity.add(1, 1, "检索图论");
                try (var saved = new StudioDeskActivity(profile, book.collection(), paper.id())) {
                    assertEquals(1, saved.times().size());
                }
                throw new IOException("synthetic write failure");
            }));
        }
        try (var reopened = new StudioDeskActivity(profile, book.collection(), paper.id())) {
            assertEquals(2, reopened.times().size());
        }
    }

    @Test void aQueuedSnapshotSeesTheSettledRoundAndTheNextTurnRunsWithoutManualResume() throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable");
        book.saveRun(paper.id(), ResearchRun.start(paper.id(), 6).instruct("note", "检查引用。"));
        var sent = new AtomicInteger();
        var first = new CountDownLatch(1);
        var settle = new CountDownLatch(1);
        try (var scheduler = new ResearchScheduler(book, 1, ready -> new Prepared("draft", "rules", (run, note) -> {
            if (sent.incrementAndGet() > 1) return Result.rejected("等待授权");
            first.countDown();
            settle.await();
            return Result.reply(StepReport.unverified("draft", "继续核对。"));
        }))) {
            var done = scheduler.schedule(paper.id());
            assertTrue(first.await(10, TimeUnit.SECONDS));
            var read = new FutureTask<>(() -> ResearchScheduler.betweenTurns(paper.directory(), () -> {
                assertEquals(1, sent.get());
                return book.run(paper.id()).orElseThrow();
            }));
            var worker = Thread.startVirtualThread(read);
            try {
                while (worker.getState() != Thread.State.WAITING && !read.isDone()) Thread.sleep(5);
                assertFalse(read.isDone());
            } finally {
                settle.countDown();
            }
            var snapshot = read.get(10, TimeUnit.SECONDS);
            assertNull(snapshot.pending());
            assertEquals(ResearchRun.Status.READY, snapshot.status());
            assertEquals(1, snapshot.total());
            assertEquals(ResearchRun.Status.BLOCKED, done.toCompletableFuture().get(10, TimeUnit.SECONDS).status());
            assertEquals(2, sent.get());
        }
    }
}
