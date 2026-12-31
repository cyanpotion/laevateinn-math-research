package com.xenoamess.cyan_potion.laevateinn.window;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.laevateinn.ResponsesJourney;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.awt.EventQueue;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Real research checkpoints and loopback transport, with no native window, speakers or system tray. */
@Timeout(75)
final class RoomTrayResearchContinuityTest {
    private final CountDownLatch waiting = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger sends = new AtomicInteger();

    private static Notebook prepare(Path home) throws IOException {
        var profile = home.resolve("profile");
        ResponsesJourney.selectDirect(profile);
        Files.writeString(Files.createDirectories(profile.resolve("studio")).resolve("room.txt"),
                "触碰=关\n动态光照=关\n按时问候=关\n静音=开\n");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the opening conditions.");
        return new Notebook(home, profile);
    }

    private static HttpServer serve(HttpHandler proposals) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/models", exchange -> respond(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]}]}
                """));
        server.createContext("/v1/responses", proposals);
        server.start();
        return server;
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void minimizeCloseAndReopenPreserveOneAuthorizedTurn(boolean finishHidden, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = prepare(home);
        var topic = book.topics().add("Finite trees", "How many edges does a tree have?");
        var id = book.startReviewed(topic, "stable", 2, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, "Finite trees", "Every path is a tree.");
        var server = serve(this::proposal);
        var window = new Window();
        var inputs = new ArrayDeque<Runnable>();
        try (var room = open(home, profile, server.getAddress().getPort());
             var tray = new RoomTray(window, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB),
                inputs::add, () -> false, () -> fail(), () -> fail())) {
            room.nativeCollision(action -> fail("An ordinary block is not a collision"));
            click(room, "library", "book_0", "research_record");
            assertEquals(0, sends.get());
            click(room, "auto_start");
            assertFalse(room.researchInProgress());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
            assertEquals(0, sends.get());
            click(room, "approval_confirm");
            assertTrue(waiting.await(15, TimeUnit.SECONDS));
            frame(room, tray, window);
            assertTrue(room.researchInProgress());
            var pending = book.run(id).orElseThrow();
            assertEquals(ResearchRun.Status.PENDING, pending.status());
            var reservation = BudgetLog.load(profile).receipts().getFirst();
            assertEquals(Outcome.UNKNOWN, reservation.usage().outcome());

            window.iconified = true;
            frame(room, tray, window);
            assertTrue(window.isShowing());
            assertTrue(room.researchInProgress());
            tray.reopen(() -> window.iconified = false);
            frame(room, tray, window);
            assertEquals(1, window.focuses);
            assertEquals(pending, book.run(id).orElseThrow());

            var shouldClose = new AtomicBoolean(true);
            var close = new ResearchScene.CloseActions(room::formOpen, () -> fail(), exit -> fail(), () -> fail());
            close.windowClose(false, () -> shouldClose.set(false), () -> inputs.add(() -> tray.park(() -> true)));
            assertFalse(shouldClose.get());
            inputs.remove().run();
            EventQueue.invokeAndWait(() -> { }); // The simulated tray installation runs on the AWT queue.
            frame(room, tray, window);
            assertFalse(window.isShowing());
            assertFalse(room.quitting());
            assertTrue(room.researchInProgress());
            assertEquals(pending, book.run(id).orElseThrow());
            assertEquals(1, sends.get());

            if (finishHidden) {
                finish(room, tray, window);
                assertFalse(window.isShowing());
                assertEquals(ResearchRun.Status.BLOCKED, book.run(id).orElseThrow().status());
            }
            tray.reopen(() -> fail("Already unminimized"));
            tray.reopen(() -> fail("Already visible"));
            frame(room, tray, window);
            assertTrue(window.isShowing());
            assertEquals(2, window.focuses);
            if (!finishHidden) {
                assertEquals(pending, book.run(id).orElseThrow());
                finish(room, tray, window);
            }
            for (int i = 0; i < 4; i++) frame(room, tray, window);
            assertEquals("RESEARCH", room.state().path("screen").asText());
            assertEquals("BLOCKED", room.state().path("status").asText());
            var saved = book.run(id).orElseThrow();
            assertEquals(1, saved.used());
            assertNull(saved.pending());
            assertEquals(ResearchRun.Action.BLOCK, saved.history().getLast().action());
            var dispatches = saved.history().stream().filter(e -> e.action() == ResearchRun.Action.DISPATCH).toList();
            assertEquals(1, dispatches.size());
            assertEquals(pending.pending(), dispatches.getFirst().attempt());
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(1, receipts.size());
            assertEquals(reservation.request(), receipts.getFirst().request());
            assertEquals(Outcome.COMPLETED, receipts.getFirst().usage().outcome());
            assertEquals(1, sends.get());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void parkedCollisionReturnsToTheWaitingPaperWithoutResendingEitherTurn(@TempDir Path home) throws Exception {
        var book = prepare(home);
        for (var name : new String[]{"Finite trees", "Simple paths"}) {
            var topic = book.topics().add(name, "How many edges are there in " + name + "?");
            book.startReviewed(topic, "stable", 2, Notebook.Harness.DIRECT);
        }
        var papers = book.store().list();
        var first = papers.getFirst().id();
        var second = papers.getLast().id();
        var firstWaiting = new CountDownLatch(1);
        var firstRelease = new CountDownLatch(1);
        var server = serve(exchange -> {
            if (sends.get() == 0) proposal(exchange, firstWaiting, firstRelease, """
                    {"status":"COLLISION","summary":"前作定理一覆盖原问题。","quote":"前作定理一覆盖原问题。","gaps":[],
                     "data":{"channels":"合成资料目录","terms":"trees, paths","limits":"仅在本机模拟",
                       "prior":[{"reference":"A. Example, Counting edges (2024).","url":"https://example.org/trees",
                        "locator":"p. 2, Theorem 1","assumptions":"有限无向树","result":"边数等于顶点数减一",
                        "comparison":"与原目标完全相同","relation":"covered"}]}}
                    """);
            else proposal(exchange);
        });
        var window = new Window();
        var messages = new ConcurrentLinkedQueue<String>();
        try (var room = open(home, home.resolve("profile"), server.getAddress().getPort());
             var tray = new RoomTray(window, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB),
                task -> fail(), () -> false, () -> fail(), () -> fail())) {
            room.nativeCollision(review -> tray.collision(review, (title, body) -> messages.add(title + " / " + body)));
            click(room, "library", "book_0", "research_record", "auto_start", "approval_confirm");
            assertTrue(firstWaiting.await(15, TimeUnit.SECONDS));
            click(room, "library", "book_1", "research_record");
            // Let the first paper accrue a full second of room usage while the player reads the second record.
            assertFalse(waiting.await(1_100, TimeUnit.MILLISECONDS), "Opening the second record must not start research");
            click(room, "auto_start");
            assertTrue(waiting.await(15, TimeUnit.SECONDS), "Elapsed room time must not prevent starting the second paper");
            var pending = book.run(second).orElseThrow();
            assertEquals(ResearchRun.Status.PENDING, pending.status());
            tray.park(() -> true);
            EventQueue.invokeAndWait(() -> { });
            frame(room, tray, window);
            assertFalse(window.isShowing());
            firstRelease.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (messages.isEmpty() && System.nanoTime() < end) {
                frame(room, tray, window);
                Thread.sleep(10);
            }
            assertEquals(ResearchRun.Status.COLLISION, book.run(first).orElseThrow().status());
            assertEquals(pending, book.run(second).orElseThrow());
            assertEquals("PENDING", room.state().path("status").asText());
            assertTrue(room.researchInProgress());
            assertFalse(window.isShowing());
            for (int i = 0; i < 4; i++) frame(room, tray, window);
            EventQueue.invokeAndWait(() -> { });
            assertEquals(1, messages.size());
            assertEquals("研究室 · 撞题待处理 / 有研究暂停，等待你决定。打开研究室，在「研究记录」中点「处理撞题」。", messages.remove());
            tray.openReminder();
            tray.openReminder();
            frame(room, tray, window);
            assertTrue(window.isShowing());
            assertEquals(1, window.focuses);
            assertEquals("RESEARCH", room.state().path("screen").asText());
            assertEquals("COLLISION", room.state().path("status").asText());
            assertTrue(room.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("manual_review")));
            assertEquals(pending, book.run(second).orElseThrow());
            finish(room, tray, window);
            assertEquals(ResearchRun.Status.BLOCKED, book.run(second).orElseThrow().status());
            assertEquals(ResearchRun.Status.COLLISION, book.run(first).orElseThrow().status());
            assertEquals(2, sends.get());
        } finally {
            firstRelease.countDown();
            release.countDown();
            server.stop(0);
        }
    }

    private static ResearchSession open(Path home, Path profile, int port) throws Exception {
        // The synthetic advisor constructor is package-private in the parent package.
        var ctor = ResearchSession.class.getDeclaredConstructor(Path.class, Path.class, boolean.class, Advisor.class);
        assertTrue(ctor.trySetAccessible());
        var advisor = SyntheticAdvisor.open(home, profile, port);
        var owner = advisor.addAccount("测试账号");
        advisor.login(owner);
        advisor.selectAccount(owner);
        var room = ctor.newInstance(home, profile, true, advisor);
        room.nativeEditor();
        return room;
    }

    private static void click(ResearchSession room, String... ids) {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id));
            int x = button.path("x").asInt(), y = button.path("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
            room.tick();
        }
    }

    private static final class Window extends GameWindow {
        boolean iconified;
        int focuses;
        Window() { super(null); setShowing(true); }
        @Override public boolean isIconified() { return iconified; }
        @Override public void showWindow() { setShowing(true); }
        @Override public void focusWindow() { focuses++; }
    }

    private static void frame(ResearchSession room, RoomTray tray, Window window) {
        tray.update(() -> { }, () -> fail("The simulated tray is available"));
        boolean visible = window.isShowing() && !window.isIconified();
        if (!visible) room.cancelChatDrag();
        room.audioVisible(visible, visible && !room.formOpen());
        room.tick();
    }

    private void finish(ResearchSession room, RoomTray tray, Window window) throws InterruptedException {
        release.countDown();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (room.researchInProgress() && System.nanoTime() < end) {
            frame(room, tray, window);
            Thread.sleep(10);
        }
        assertFalse(room.researchInProgress());
    }

    private void proposal(HttpExchange exchange) throws IOException {
        proposal(exchange, waiting, release, """
                {"status":"BLOCKED","summary":"缺少原始资料。","quote":"缺少原始资料。","gaps":["核对原文"],"data":{"playerDecision":"PRIVATE_SCOPE"}}
                """);
    }

    private void proposal(HttpExchange exchange, CountDownLatch waiting, CountDownLatch release, String reply)
            throws IOException {
        exchange.getRequestBody().readAllBytes();
        sends.incrementAndGet();
        waiting.countDown();
        try {
            if (!release.await(30, TimeUnit.SECONDS)) throw new IOException("Missing test release");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException(stopped);
        }
        var event = JSON.createObjectNode().put("type", "response.completed");
        var output = event.putObject("response").put("status", "completed").putArray("output");
        event.withObject("/response/usage").put("input_tokens", 128).put("output_tokens", 43);
        output.addObject().put("type", "web_search_call").put("status", "completed")
                .putObject("action").put("type", "search").putArray("sources")
                .addObject().put("type", "url").put("url", "https://example.invalid/tree");
        output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .putArray("content").addObject().put("type", "output_text").put("text", reply);
        respond(exchange, "data: " + event + "\n\n");
    }

    private static void respond(HttpExchange exchange, String text) throws IOException {
        try (exchange) {
            byte[] body = text.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
