package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.click;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

final class StudioResearchInstructionTest {
    @ParameterizedTest @ValueSource(booleans = {false, true}) @Timeout(45)
    void aRoundEndingWhileTypingRequiresFreshConfirmationWithoutLosingTheNote(
            boolean processUpdates, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("opening.md"), "Check the tree draft.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Count the edges.");
        String id = book.startReviewed(card, "stable", 1, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Trees", "A singleton tree has no edges.");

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
            click(room, "approval_confirm");
            String note = "请先核对单顶点的情形。";
            try (var pending = requests.poll(15, TimeUnit.SECONDS)) {
                assertNotNull(pending);
                pending.getRequestBody().readAllBytes();
                click(room, "note");
                room.chatText("C:\\synthetic\\private.txt");
                click(room, "form_confirm");
                assertTrue(room.formOpen(), () -> room.message);
                assertTrue(book.run(id).orElseThrow().instructions().isEmpty());
                room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
                room.chatText(note);
                pending.sendResponseHeaders(400, -1);
            }
            while (room.automating()) {
                if (processUpdates) room.tick();
                Thread.sleep(5);
            }
            // A native click can precede the next frame, even after the grant has closed.
            if (processUpdates) room.tick();
            click(room, "form_confirm");
            assertTrue(room.formOpen(), () -> room.message);
            assertTrue(book.run(id).orElseThrow().instructions().isEmpty());
            click(room, "form_confirm");
            assertFalse(room.formOpen(), () -> room.message);
            room.tick();
            var reopened = new Notebook(home, profile).run(id).orElseThrow();
            assertEquals(List.of(note), reopened.instructions().stream().map(ResearchRun.Instruction::text).toList());
            assertTrue(StudioTimeline.report(reopened).contains("仅本地记录"));
            assertTrue(requests.isEmpty());
        } finally {
            server.stop(0);
        }
    }
}
