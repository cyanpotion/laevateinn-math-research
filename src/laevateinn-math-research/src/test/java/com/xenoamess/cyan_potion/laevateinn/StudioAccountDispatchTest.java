package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;

/** Account changes must respect a background delegation even if the foreground worker is idle. */
class StudioAccountDispatchTest {
    private record Prompt(String text, Consumer<String> submit) {}
    private static final String CATALOG = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
            "supported_reasoning_levels":["xhigh","high"]},
            {"slug":"alternate","display_name":"Other","visibility":"list",
            "supported_reasoning_levels":["xhigh","high"]}]}
            """;

    private static void rules(Path home) throws IOException {
        StudioUsageNotice.remember(home.resolve("player"));
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the synthetic question.");
    }

    private static void startOne(ResearchSession room, ArrayDeque<Prompt> forms) throws IOException {
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        press(room, "pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "How many edges?"));
        press(room, "queue_open", "queue_add_all");
        click(room, "queue_start");
        assertTrue(forms.isEmpty());
        assertFalse(room.approval.showing());
        assertTrue(room.queue.active() && room.progress.isEmpty());
    }

    private static void settings(ResearchSession room, boolean models) {
        press(room, "settings");
        var controls = room.state().path("controls").valueStream().map(row -> row.path("id").asText()).toList();
        assertTrue(controls.contains("accounts"));
        assertEquals(models, controls.contains("models"));
        if (models) assertThrows(IllegalArgumentException.class, () -> press(room, "models"));
        for (String obsolete : List.of("login", "logout")) {
            assertFalse(controls.contains(obsolete), obsolete);
            assertThrows(IllegalArgumentException.class, () -> press(room, obsolete));
        }
    }

    private static UUID addAndLogin(ResearchSession room, ArrayDeque<Prompt> forms) throws InterruptedException {
        settings(room, false);
        press(room, "accounts");
        click(room, "account_add");
        assertTrue(room.accounts.alias.active());
        assertTrue(forms.isEmpty());
        room.chatText("合成账号");
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.accounts.alias.active());
        assertEquals("合成账号", room.advisor.profiles().getFirst().alias());
        var owner = room.advisor.profiles().getFirst().id();
        click(room, "account_login_0");
        assertTrue(room.advisor.profiles().getFirst().identity().isEmpty());
        click(room, "account_login_default");
        await(room, () -> room.progress.isEmpty() && owner.equals(room.advisor.selectedAccount().orElse(null)));
        assertTrue(room.advisor.profiles().getFirst().identity().isPresent());
        assertTrue(room.advisor.profiles().getFirst().enabled());
        assertFalse(room.state().path("controls").valueStream()
                .anyMatch(row -> row.path("id").asText().startsWith("account_select_")));
        return owner;
    }

    private static void awaitCatalog(ResearchSession room, UUID owner) throws InterruptedException {
        await(room, () -> room.progress.isEmpty() && owner.equals(room.advisor.selectedAccount().orElse(null))
                && room.advisor.listModels().size() == 2);
    }

    private static void pickSecond(ResearchSession room, String setting) {
        click(room, setting);
        click(room, "choice_1");
    }

    private static void changeModelsWithoutRefreshing(ResearchSession room, ArrayDeque<Prompt> forms, String reason)
            throws IOException {
        var before = room.advisor.resolveChoice(null);
        click(room, "models");
        assertTrue(room.message.contains(reason) && room.message.contains("模型"), () -> room.message);
        assertTrue(room.progress.isEmpty());
        assertEquals(before, room.advisor.resolveChoice(null));
        pickSecond(room, "model");
        pickSecond(room, "effort");
        assertEquals("alternate", room.advisor.model());
        assertEquals("high", room.advisor.effort());
        click(room, "step_models");
        var form = forms.remove();
        form.submit.accept(form.text.replace("1 开题=继承", "1 开题=1 high"));
        assertTrue(room.message.contains("下一轮"), () -> room.message);
        assertEquals("gpt-6-astra", room.models.resolve(room, "other-paper", 1).slug());
        assertEquals("high", room.models.resolve(room, "other-paper", 1).effort());
        assertEquals("alternate", room.models.resolve(room, "other-paper", 2).slug());
    }

    @Test void pendingRenameCannotFollowARowAfterReordering(@TempDir Path home) throws IOException {
        try (var manager = new GameManager();
             var room = new ResearchSession(home, home.resolve("player"), false)) {
            room.nativeAccountInput(new GameWindow(manager));
            room.editor = (title, text, accept) -> fail("Unexpected desktop prompt");
            room.advisor.addAccount("个人");
            var other = room.advisor.addAccount("实验室");
            press(room, "settings", "accounts");
            click(room, "account_rename_0");
            assertEquals("个人", room.accounts.alias.text());
            room.nativeCapture(() -> fail("Account drafts must not use the native framebuffer"));
            var masked = room.screenshot();
            assertTrue(masked.length > 0);
            room.chatText("私人笔记");
            assertEquals("私人笔记", room.accounts.alias.text());
            assertTrue(room.exitEditorOpen(), "Tray exit must return to the unconfirmed alias");
            assertFalse(room.state().toString().contains("私人笔记"));
            assertArrayEquals(masked, room.screenshot());
            for (String key : List.of("ESCAPE", "ENTER", "CTRL+V", "TAB")) {
                assertThrows(IllegalArgumentException.class,
                        () -> room.execute("ui_key", JSON.createObjectNode().put("key", key)));
                assertEquals("私人笔记", room.accounts.alias.text());
            }

            // Another operation changes the registration at the displayed index before confirmation.
            room.advisor.moveAccount(other, 0);
            var reordered = room.advisor.profiles();
            assertEquals(other, reordered.getFirst().id());
            click(room, "account_alias_save");
            assertEquals(reordered, room.advisor.profiles());
            assertTrue(room.accounts.alias.active());
            click(room, "account_alias_cancel");
            assertFalse(room.accounts.alias.active());
            assertFalse(room.exitEditorOpen());
            click(room, "account_rename_1");
            assertEquals("个人", room.accounts.alias.text());
            room.chatText("私人笔记");
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertFalse(room.accounts.alias.active());
            assertEquals(reordered.getFirst(), room.advisor.profiles().getFirst());
            assertEquals("私人笔记", room.advisor.profiles().getLast().alias());
        }
    }

    @Test @Timeout(60)
    void reorderingAndDisablingKeepTheDelegatedOwnerUntilTheUsageStopSettles(@TempDir Path home) throws Exception {
        Path profile = home.resolve("player");
        rules(home);
        var calls = new CopyOnWriteArrayList<String>();
        var finish = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, CATALOG));
        server.createContext("/v1/responses", exchange -> {
            calls.add(exchange.getRequestHeaders().getFirst("Authorization"));
            try {
                if (!finish.await(25, TimeUnit.SECONDS)) throw new IOException();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            reply(exchange, """
                    data: {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}

                    """);
        });
        server.start();
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.nativeAccountInput(new GameWindow(manager));
            var owner = advisor.addAccount("原账号");
            var other = advisor.addAccount("新账号");
            advisor.login(owner);
            advisor.login(other);
            awaitCatalog(room, owner);
            settings(room, true);
            var original = advisor.profiles().getFirst().identity().orElseThrow();
            var forms = new ArrayDeque<Prompt>();
            room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
            press(room, "accounts");
            click(room, "account_logout_0");
            assertTrue(room.accounts.alias.active() && forms.isEmpty());
            room.chatText("退出");
            assertThrows(IllegalArgumentException.class, () -> press(room, "pool"));
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertFalse(room.accounts.alias.active());
            startOne(room, forms);
            settings(room, true);
            changeModelsWithoutRefreshing(room, forms, "暂停递补");
            press(room, "accounts");
            click(room, "account_logout_0");
            assertTrue(room.message.contains("暂停递补") && room.progress.isEmpty(), () -> room.message);
            assertFalse(room.accounts.alias.active());
            assertTrue(forms.isEmpty());
            assertSame(original, advisor.profiles().getFirst().identity().orElseThrow());
            assertTrue(calls.isEmpty());
            // A late Enter from the dismissed confirmation cannot act on the busy account.
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertSame(original, advisor.profiles().getFirst().identity().orElseThrow());
            assertTrue(room.message.contains("暂停递补"), () -> room.message);
            var target = nativePoint(room, "account_drag_1");
            int x = target.get("x").intValue(), y = target.get("y").intValue();
            click(room, "account_drag_0");
            room.hover(x, y);
            assertEquals(owner, advisor.profiles().getFirst().id());
            room.nativeRelease(x, y);
            assertTrue(room.queue.active());
            assertTrue(room.accounts.saving());
            assertTrue(room.progress.isEmpty());
            await(room, () -> !room.accounts.saving());
            assertEquals(other, advisor.profiles().getFirst().id());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());

            await(room, () -> !calls.isEmpty());
            assertFalse(room.queue.active());
            assertTrue(room.researchInProgress() && room.progress.isEmpty());
            click(room, "account_logout_1");
            assertFalse(room.accounts.alias.active());
            assertTrue(forms.isEmpty());
            assertTrue(room.message.contains("暂停自动研究") && room.progress.isEmpty(), () -> room.message);
            saveAccountChange(room, "account_toggle_1");
            assertFalse(advisor.profiles().getLast().enabled());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());
            settings(room, true);
            assertFalse(room.state().path("busy").asBoolean());
            assertFalse(room.automating(), "No paper was opened in the foreground");
            assertSame(original, advisor.profiles().getLast().identity().orElseThrow());
            assertEquals(1, room.delegatedPapers());
            changeModelsWithoutRefreshing(room, forms, "暂停自动研究");
            press(room, "accounts");
            finish.countDown();
            await(room, () -> !room.researchInProgress());
            awaitCatalog(room, other);
            assertFalse(advisor.usageLimited());
            assertFalse(advisor.profiles().getLast().enabled());
            assertTrue(advisor.profiles().getLast().usageLimited());
            saveAccountChange(room, "account_toggle_1");
            assertEquals(other, advisor.selectedAccount().orElseThrow());
            assertTrue(advisor.profiles().getLast().enabled());
            assertTrue(advisor.profiles().getLast().usageLimited());
            saveAccountChange(room, "account_resume_1");
            assertFalse(advisor.profiles().getLast().usageLimited());
            assertEquals(other, advisor.selectedAccount().orElseThrow());
            assertEquals(List.of("Bearer synthetic-" + owner), calls);
            press(room, "settings");
            pickSecond(room, "model");
            pickSecond(room, "effort");
            assertEquals("alternate", advisor.model());
            assertEquals("high", advisor.effort());
        } finally {
            finish.countDown();
            server.stop(0);
        }
    }

    @Test @Timeout(45)
    void pausedBatchDoesNotFollowTheNewlyPreferredAccount(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        rules(home);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            var owner = advisor.addAccount("首位");
            var other = advisor.addAccount("次位");
            server.createContext("/v1/models", exchange -> {
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                reply(exchange, ("Bearer synthetic-" + other).equals(auth)
                        ? CATALOG.replace("alternate", "other-only") : CATALOG);
            });
            server.start();
            advisor.login(owner);
            advisor.login(other);
            awaitCatalog(room, owner);
            assertEquals("alternate", advisor.listModels().getLast().slug());
            var forms = new ArrayDeque<Prompt>();
            room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
            startOne(room, forms);
            // Pause before ticking the save so the unopened card retains its original association.
            press(room, "queue_pause", "settings", "accounts");
            saveAccountChange(room, "account_toggle_0");
            awaitCatalog(room, other);
            assertEquals("other-only", advisor.listModels().getLast().slug());
            press(room, "pool", "queue_open");
            click(room, "queue_start");
            assertTrue(room.message.contains("逐篇复核"), () -> room.message);
            assertTrue(forms.isEmpty());
            assertFalse(room.queue.active());
            assertTrue(room.notebook.store().list().isEmpty());

            press(room, "settings", "accounts");
            saveAccountChange(room, "account_toggle_1");
            await(room, () -> advisor.selectedAccount().isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            assertTrue(advisor.profiles().stream().allMatch(p -> p.identity().isPresent() && !p.enabled()));
            press(room, "pool", "queue_open");
            click(room, "queue_start");
            assertFalse(room.queue.active());
            assertTrue(room.notebook.store().list().isEmpty());
            assertFalse(room.approval.showing());
            assertTrue(forms.isEmpty());
            press(room, "settings", "accounts");
            saveAccountChange(room, "account_toggle_1");
            awaitCatalog(room, other);
            saveAccountChange(room, "account_toggle_0");
            awaitCatalog(room, owner);
            assertEquals("alternate", advisor.listModels().getLast().slug());
            assertFalse(room.researchInProgress());
            press(room, "pool", "queue_open");
            click(room, "queue_start");
            assertTrue(forms.isEmpty());
            assertFalse(room.approval.showing());
            assertTrue(room.queue.active(), () -> room.message);
        } finally {
            server.stop(0);
        }
    }

    @Test @Timeout(40)
    void modelChangesLeaveTheQueueActiveAndPausingDuringOpeningReleasesIt(@TempDir Path home)
            throws Exception {
        Path profile = home.resolve("player");
        rules(home);
        var calls = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            calls.add(exchange.getRequestURI().getPath());
            reply(exchange, CATALOG);
        });
        server.start();
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.nativeAccountInput(new GameWindow(manager));
            var forms = new ArrayDeque<Prompt>();
            room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
            var owner = addAndLogin(room, forms);
            awaitCatalog(room, owner);
            settings(room, true);
            click(room, "step_models");
            var initial = forms.remove();
            initial.submit.accept(initial.text.replace("=继承", "=1 xhigh"));
            startOne(room, forms);
            press(room, "settings");
            pickSecond(room, "model");
            pickSecond(room, "effort");
            assertEquals("alternate", advisor.model());
            assertEquals("high", advisor.effort());

            click(room, "step_models");
            var equivalent = forms.remove();
            equivalent.submit.accept(equivalent.text.replace("0 选题=1 xhigh", "0 选题=2 high")
                    .replace("1 开题=1 xhigh", "1 开题=最新"));
            assertEquals(advisor.resolveChoice(null), room.models.resolve(room, "", 0));
            assertEquals("gpt-6-astra", room.models.resolve(room, "another", 1).slug());
            click(room, "models");
            assertTrue(room.message.contains("暂停递补") && room.progress.isEmpty());
            room.tick();
            assertTrue(room.queue.active());
            click(room, "step_models");
            var changed = forms.remove();
            assertTrue(changed.text.contains("1 开题=最新"));
            changed.submit.accept(changed.text.replace("7 梳理经验与上架=1 xhigh", "7 梳理经验与上架=继承"));
            assertTrue(room.message.contains("下一轮"));
            assertEquals("alternate", room.models.resolve(room, "another", 7).slug());
            assertTrue(room.queue.active());
            press(room, "pool", "queue_open", "queue_pause", "settings");
            assertThrows(IllegalArgumentException.class, () -> press(room, "models"));
            click(room, "models");
            await(room, () -> !room.researchInProgress());
            assertEquals(List.of("/v1/models", "/v1/models"), calls);
        } finally {
            server.stop(0);
        }
    }

    @Test @Timeout(40)
    void unrelatedPapersAndEarlierStepsRemainEditableAndCancelledGrantsDoNotSurviveRestart(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("player");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, CATALOG));
        server.start();
        try {
            try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
                 var room = new ResearchSession(home, profile, true, advisor)) {
                var owner = advisor.addAccount("合成账号");
                advisor.login(owner);
                awaitCatalog(room, owner);
                var forms = new ArrayDeque<Prompt>();
                room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
                press(room, "pool");
                room.execute("add_topic", JSON.createObjectNode().put("title", "Graphs").put("question", "How many vertices?"));
                // The non-desktop command creates a local paper without delegating research.
                press(room, "start", "paper_tools", "research_record");
                String id = room.paper.id();
                assertFalse(room.researchInProgress());
                assertNull(room.consent.binding(id));
                assertTrue(forms.isEmpty());

                // Control the lifecycle of the model guard separately from the real dispatch test.
                var background = new CompletableFuture<Void>();
                room.models.track("another-paper", 2, background);
                click(room, "paper_models");
                var local = forms.remove();
                local.submit.accept(local.text.replace("2 选刊=继承", "2 选刊=2 high"));
                assertEquals("alternate", room.models.resolve(room, id, 2).slug());
                press(room, "settings");
                click(room, "step_models");
                var earlier = forms.remove();
                earlier.submit.accept(earlier.text.replace("1 开题=继承", "1 开题=2 high"));
                assertEquals("alternate", room.models.resolve(room, "another-paper", 1).slug());

                var current = new CompletableFuture<Void>();
                room.models.track(id, 2, current);
                click(room, "step_models");
                var conflicting = forms.remove();
                conflicting.submit.accept(conflicting.text.replace("2 选刊=继承", "2 选刊=1 high"));
                assertTrue(room.message.contains("下一轮"));
                assertEquals("high", room.models.resolve(room, "another-paper", 2).effort());
                assertEquals("alternate", room.models.resolve(room, id, 2).slug());
                background.cancel(false);
                assertFalse(room.models.allowRefresh(room));
                current.completeExceptionally(new IOException());
                assertTrue(room.models.allowRefresh(room));
                room.models.track(id, 3, new CompletableFuture<>());
            }
            try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
                 var room = new ResearchSession(home, profile, true, advisor)) {
                var owner = advisor.profiles().getFirst().id();
                advisor.login(owner);
                awaitCatalog(room, owner);
                press(room, "settings");
                pickSecond(room, "model");
                assertEquals("alternate", advisor.model());
                assertTrue(room.models.allowRefresh(room));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test @Timeout(45)
    void automaticCatalogLeavesAccountActionsFreeButReloginWaitsForQueuePause(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("player");
        rules(home);
        var requests = new CopyOnWriteArrayList<String>();
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            requests.add(exchange.getRequestURI().getPath());
            boolean first = requests.size() == 1;
            try {
                if (!release.await(15, TimeUnit.SECONDS)) throw new IOException();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException(stopped);
            }
            reply(exchange, first ? CATALOG.replace("alternate", "obsolete") : CATALOG);
        });
        server.start();
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.nativeAccountInput(new GameWindow(manager));
            var forms = new ArrayDeque<Prompt>();
            room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
            var owner = addAndLogin(room, forms);
            await(room, () -> !requests.isEmpty());
            assertFalse(room.state().path("busy").asBoolean());
            assertTrue(room.progress.isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            click(room, "account_logout_0");
            assertTrue(room.accounts.alias.active() && forms.isEmpty());
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertFalse(room.accounts.alias.active());
            // The original response must not populate the catalog after disable and re-enable.
            saveAccountChange(room, "account_toggle_0");
            await(room, () -> advisor.selectedAccount().isEmpty());
            saveAccountChange(room, "account_toggle_0");
            await(room, () -> owner.equals(advisor.selectedAccount().orElse(null)));
            assertTrue(room.progress.isEmpty() && advisor.listModels().isEmpty());
            release.countDown();
            awaitCatalog(room, owner);
            assertEquals("alternate", advisor.listModels().getLast().slug());
            assertTrue(advisor.planEnabled());
            startOne(room, forms);

            // Simulate loss of this live grant outside the UI, before the first queue tick.
            assertTrue(advisor.logout(owner));
            assertFalse(advisor.signedIn());
            settings(room, false);
            press(room, "accounts");
            click(room, "account_login_0");
            assertTrue(room.message.contains("暂停递补") && room.progress.isEmpty(), () -> room.message);
            assertTrue(advisor.profiles().getFirst().identity().isEmpty());
            assertTrue(room.queue.active());
            assertEquals(List.of("/v1/models", "/v1/models"), requests);

            press(room, "pool", "queue_open", "queue_pause");
            settings(room, false);
            press(room, "accounts");
            click(room, "account_login_0");
            click(room, "account_login_default");
            awaitCatalog(room, owner);
            assertTrue(advisor.planEnabled());
            assertFalse(room.researchInProgress());
            settings(room, true);
            press(room, "accounts");
            click(room, "account_logout_0");
            room.chatText("取消");
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertTrue(room.accounts.alias.active());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());
            assertTrue(room.progress.isEmpty());
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            click(room, "account_logout_0");
            room.chatText("退出");
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertFalse(room.accounts.alias.active());
            assertTrue(forms.isEmpty());
            await(room, () -> room.progress.isEmpty());
            assertFalse(advisor.signedIn());
            assertTrue(advisor.selectedAccount().isEmpty());
            settings(room, false);
            assertEquals(List.of("/v1/models", "/v1/models", "/v1/models"), requests);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test @Timeout(35)
    void onlyDesktopCancelMayInterruptAManualCatalogRefresh(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var initial = new AtomicBoolean(true);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            if (initial.getAndSet(false)) {
                reply(exchange, CATALOG);
                return;
            }
            try (exchange) {
                started.countDown();
                finish.await(25, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.nativeAccountInput(new GameWindow(manager));
            var forms = new ArrayDeque<Prompt>();
            room.editor = (title, text, accept) -> forms.add(new Prompt(text, accept));
            var owner = addAndLogin(room, forms);
            awaitCatalog(room, owner);
            settings(room, true);
            click(room, "models");
            await(room, () -> started.getCount() == 0);
            assertTrue(room.state().path("busy").asBoolean());
            assertFalse(room.progress.isEmpty());
            press(room, "accounts");
            click(room, "account_logout_0");
            assertFalse(room.accounts.alias.active());
            assertTrue(room.message.contains("等待当前请求") && forms.isEmpty());
            click(room, "cancel");
            assertTrue(room.progress.contains("正在取消"));
            await(room, () -> room.progress.isEmpty());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());
            assertTrue(advisor.listModels().isEmpty());
            click(room, "account_logout_0");
            assertTrue(room.accounts.alias.active());
            assertTrue(forms.isEmpty());
        } finally {
            finish.countDown();
            server.stop(0);
        }
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void saveAccountChange(ResearchSession room, String id) throws InterruptedException {
        click(room, id);
        assertTrue(room.accounts.saving(), id);
        assertTrue(room.progress.isEmpty(), id);
        await(room, () -> !room.accounts.saving());
    }

    private static ObjectNode nativePoint(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(row -> id.equals(row.path("id").textValue())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing " + id + " on " + room.screen));
        assertTrue(button.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
    }

    private static void click(ResearchSession room, String id) {
        var at = nativePoint(room, id);
        if (id.startsWith("account_") || id.equals("cancel") || id.equals("queue_start")) {
            assertThrows(IllegalArgumentException.class, () -> press(room, id));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        }
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> room.message);
    }

    private static void await(ResearchSession room, BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        fail("Room did not settle.");
    }

    private static void reply(HttpExchange exchange, String text) throws IOException {
        try (exchange) {
            byte[] bytes = text.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
