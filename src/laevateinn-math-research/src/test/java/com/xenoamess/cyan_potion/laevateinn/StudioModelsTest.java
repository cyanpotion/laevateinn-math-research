package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioModelsTest {
    private static final String CATALOG = """
            {"models":[{"slug":"alternate","display_name":"另一款","visibility":"list",
                        "supported_reasoning_levels":["high","low"]},
                       {"slug":"gpt-6-astra","display_name":"Visible Astra","visibility":"list",
                        "supported_reasoning_levels":["xhigh","medium"]},
                       {"slug":"unspecified","display_name":"Other\\n0 选题=最新","visibility":"list"},
                       {"slug":"hidden","display_name":"Hidden","visibility":"hide"}]}
            """;
    private static final Choice ASTRA = new Choice("gpt-6-astra", "xhigh");
    private static final Choice HIGH = new Choice("alternate", "high");
    private static final Choice LOW = new Choice("alternate", "low");

    private record Prompt(String text, Consumer<String> accept) {
        void replace(String old, String replacement) {
            assertTrue(text.contains(old), old);
            accept.accept(text.replace(old, replacement));
        }
    }

    @TempDir Path home;
    private final AtomicInteger calls = new AtomicInteger();
    private final ArrayDeque<Prompt> dialogs = new ArrayDeque<>();
    private volatile String catalog = CATALOG;
    private volatile int status = 200;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                byte[] bytes = catalog.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.editor = (title, text, accept) -> dialogs.add(new Prompt(text, accept));
        owner = register("private alias");
    }

    private UUID register(String alias) throws Exception {
        var id = room.advisor.addAccount(alias);
        room.advisor.login(id);
        room.advisor.selectAccount(id);
        return id;
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void press(String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private Prompt prompt(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press(id));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(dialogs.isEmpty());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        return dialogs.remove();
    }

    @Test void nativeEditorUsesTheLiveCatalogAndLeavesAccountDefaultsAlone() throws Exception {
        room.advisor.select("alternate", "low");
        press("settings");
        Prompt form = prompt("step_models");
        assertTrue(form.text().contains("0 选题=继承"));
        assertTrue(form.text().contains("7 梳理经验与上架=继承"));
        assertTrue(form.text().contains("# 1  另一款  [alternate]  high / low"));
        assertTrue(form.text().contains("# 2  Visible Astra  [gpt-6-astra]  xhigh / medium"));
        assertTrue(form.text().contains("未列强度，可试 xhigh / high / medium / low"));
        assertFalse(form.text().contains("\n0 选题=最新"));
        assertFalse(form.text().contains("Hidden"));
        assertFalse(form.text().contains("private alias"));
        form.accept().accept(form.text().replace("0 选题=继承", "0 选题=最新")
                .replace("2 选刊=继承", "2 选刊=３ medium").replace("\n", "\r\n"));
        assertEquals(ASTRA, room.models.resolve(room, null, 0));
        assertEquals(new Choice("unspecified", "medium"), room.models.resolve(room, "paper", 2));
        assertEquals(LOW, room.models.resolve(room, "paper", 1));
        assertEquals(LOW, room.advisor.resolveChoice(null));
        assertEquals(1, calls.get());
    }

    @Test void aPaperOverridesOnlyItsOwnLibraryAndThePinnedSnapshotIgnoresTheVisibleDesk() throws Exception {
        press("settings");
        prompt("step_models").replace("1 开题=继承", "1 开题=1 high");
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Private title").put("question", "A path of length n"));
        press("start");
        press("research_record");
        String id = room.paper.id();
        Prompt local = prompt("paper_models");
        assertTrue(local.text().lines().noneMatch(row -> row.startsWith("0 选题=")));
        assertTrue(local.text().contains("第 1 步继承 1 high"));
        local.replace("1 开题=继承", "1 开题=1 low");
        assertEquals(LOW, room.models.resolve(room, id, 1));
        assertEquals(HIGH, room.models.resolve(room, "another", 1));
        var paper = room.models.snapshot(room, id, 1);
        assertEquals(LOW, paper.choice(1));
        assertEquals(ASTRA, paper.choice(7));
        assertThrows(IllegalArgumentException.class, () -> paper.choice(0));
        assertThrows(UnsupportedOperationException.class, () -> paper.choices().clear());
        assertFalse(paper.toString().contains(id));
        assertFalse(paper.toString().contains("example.test"));
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Other title").put("question", "A cycle of length n"));
        press("start");
        assertNotEquals(id, room.paper.id());
        assertTrue(paper.valid(room));
        press("settings");
        var original = room.collection;
        room.switchCollection(Files.createDirectory(home.resolve("other")), false);
        assertFalse(paper.valid(room));
        assertEquals(HIGH, room.models.resolve(room, id, 1));
        room.switchCollection(original, false);
        assertEquals(LOW, room.models.resolve(room, id, 1));
        press("library");
        press("book_0");
        if (!id.equals(room.paper.id())) {
            press("library");
            press("book_1");
        }
        assertEquals(id, room.paper.id());
        press("research_record");
        prompt("paper_models").replace("1 开题=1 low", "1 开题=继承");
        assertEquals(HIGH, room.models.resolve(room, id, 1));
        assertFalse(paper.valid(room));
    }

    @Test void snapshotsCoverOnlyTheAuthorizedStepsAndKeepTheirConcreteChoices() throws Exception {
        var draw = room.models.snapshot(room, "", 0);
        var opening = room.models.snapshot(room, "paper", 1);
        var continuation = room.models.snapshot(room, "paper", 2);
        assertThrows(IllegalArgumentException.class, () -> draw.choice(1));
        assertThrows(IllegalArgumentException.class, () -> continuation.choice(1));
        assertThrows(IllegalArgumentException.class, () -> room.models.snapshot(room, "paper", 0));
        assertThrows(IllegalArgumentException.class, () -> room.models.resolve(room, "", 1));
        assertThrows(IllegalArgumentException.class, () -> room.models.resolve(room, "paper", 8));
        press("settings");
        prompt("step_models").replace("1 开题=继承", "1 开题=1 high");
        assertFalse(opening.valid(room));
        assertTrue(continuation.valid(room));
        assertTrue(draw.valid(room));
        assertEquals(ASTRA, opening.choice(1));
        assertEquals(HIGH, room.models.resolve(room, "paper", 1));
        prompt("step_models").replace("0 选题=继承", "0 选题=1 low");
        assertFalse(draw.valid(room));
        assertTrue(continuation.valid(room));
        room.advisor.select("alternate", "low");
        assertFalse(continuation.valid(room));
    }

    @Test void latestFollowsNewCatalogEntriesWhileANumberedPinRetainsItsSlug() throws Exception {
        room.advisor.select("alternate", "low");
        press("settings");
        var form = prompt("step_models");
        form.accept().accept(form.text().replace("0 选题=继承", "0 选题=最新")
                .replace("1 开题=继承", "1 开题=2 xhigh"));
        var draw = room.models.snapshot(room, "", 0);
        var paper = room.models.snapshot(room, "paper", 1);
        assertEquals(ASTRA, draw.choice(0));
        assertEquals(ASTRA, paper.choice(1));
        catalog = CATALOG.replace("[{", """
                [{"slug":"gpt-7-astra","display_name":"New","visibility":"list",
                  "supported_reasoning_levels":["xhigh"]},{
                """);
        room.advisor.refreshModels();
        assertFalse(draw.valid(room));
        assertTrue(paper.valid(room));
        assertEquals(new Choice("gpt-7-astra", "xhigh"), room.models.resolve(room, "", 0));
        assertEquals(ASTRA, room.models.resolve(room, "paper", 1));
        assertEquals(LOW, room.advisor.resolveChoice(null));
        String reopened = prompt("step_models").text();
        assertTrue(reopened.contains("0 选题=最新"));
        assertTrue(reopened.contains("1 开题=3 xhigh"));
    }

    @Test void withdrawnXhighRequiresManualReselectionWithoutDowngradingLatest() throws Exception {
        room.advisor.select("alternate", "low");
        press("settings");
        var initial = prompt("step_models");
        initial.accept().accept(initial.text().replace("0 选题=继承", "0 选题=最新")
                .replace("1 开题=继承", "1 开题=2 xhigh"));
        var draw = room.models.snapshot(room, "", 0);
        var paper = room.models.snapshot(room, "paper", 1);
        catalog = CATALOG.replace("\"xhigh\",\"medium\"", "\"medium\"").replace("[{", """
                [{"slug":"gpt-5-astra","display_name":"Old","visibility":"list",
                  "supported_reasoning_levels":["xhigh"]},{
                """);
        room.advisor.refreshModels();
        assertFalse(draw.valid(room));
        assertFalse(paper.valid(room));
        assertThrows(IOException.class, () -> room.models.resolve(room, "", 0));
        assertThrows(IOException.class, () -> room.models.resolve(room, "paper", 1));
        var reopened = prompt("step_models");
        assertTrue(reopened.text().contains("0 选题=最新不可用，请重选"));
        assertTrue(reopened.text().contains("1 开题=3 xhigh 不可用，请重选"));
        reopened.accept().accept(reopened.text().replace("最新不可用，请重选", "继承")
                .replace("3 xhigh 不可用，请重选", "3 medium"));
        assertEquals(LOW, room.models.resolve(room, "", 0));
        assertEquals(new Choice(ASTRA.slug(), "medium"), room.models.resolve(room, "paper", 1));
        assertEquals(LOW, room.advisor.resolveChoice(null));
        assertEquals(2, calls.get());
    }

    @Test void unknownLevelsAllowXhighAgainAfterAnExplicitRestrictionIsLifted() throws Exception {
        press("settings");
        prompt("step_models").replace("0 选题=继承", "0 选题=最新");
        catalog = CATALOG.replace("\"xhigh\",\"medium\"", "\"medium\"");
        room.advisor.refreshModels();
        var blocked = prompt("step_models").text();
        assertTrue(blocked.contains("当前不能使用「最新」"));
        assertTrue(blocked.contains("最新 Astra · xhigh（当前不可用）"));
        assertThrows(IOException.class, () -> room.models.resolve(room, "", 0));
        catalog = CATALOG.replace("[\"xhigh\",\"medium\"]", "[]");
        room.advisor.refreshModels();
        var restored = prompt("step_models").text();
        assertFalse(restored.contains("不可用"));
        assertTrue(restored.contains("0 选题=最新\n"));
        assertEquals(ASTRA, room.models.resolve(room, "", 0));
        assertEquals(ASTRA, room.advisor.resolveChoice(null));
        assertEquals(3, calls.get());
    }

    @Test void changingRegistrationsOrReloggingCannotReuseTheActiveAuthorization() throws Exception {
        press("settings");
        prompt("step_models").replace("1 开题=继承", "1 开题=1 low");
        var before = room.models.snapshot(room, "paper", 1);
        var pending = prompt("step_models");
        register("same visible identity");
        assertFalse(before.valid(room));
        pending.replace("1 开题=1 low", "1 开题=1 high");
        assertEquals(ASTRA, room.models.resolve(room, "paper", 1));
        room.advisor.selectAccount(owner);
        assertEquals(LOW, room.models.resolve(room, "paper", 1));
        room.advisor.logout(owner);
        assertFalse(before.valid(room));
        assertThrows(IOException.class, () -> room.models.resolve(room, "paper", 1));
        room.advisor.login(owner);
        room.advisor.selectAccount(owner);
        assertFalse(before.valid(room));
    }

    @Test void resumingTheSameLoginCannotReviveAnOldDrawOrPaperApproval() throws Exception {
        var profile = home.resolve("profile");
        room.execution.save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var advisor = room.advisor;
        var other = advisor.addAccount("backup");
        advisor.login(other);
        var draw = StudioDraw.prepare(room, profile, 1, "图论", 1);
        var original = advisor.profiles().getFirst();
        try (var paper = new StudioChannel(room, "trees", profile, 70, 4)) {
            // This path pauses the same roster without clearing the selected model catalog.
            catalog = """
                    {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}
                    """;
            status = 429;
            assertThrows(IOException.class, () -> advisor.inspectModels(advisor.profiles().getLast()));
            assertTrue(advisor.profiles().getLast().usageLimited());
            advisor.resumeRegistration(other);
            assertTrue(paper.valid());
            assertThrows(IOException.class, () -> advisor.inspectModels(original));
            assertTrue(advisor.usageLimited());
            // Nothing checked this paper or the catalog while the stop was visible.
            advisor.resumeRegistration(owner);
            assertFalse(advisor.usageLimited());
            assertSame(original.identity().orElseThrow(), advisor.profiles().getFirst().identity().orElseThrow());
            assertEquals(ASTRA, advisor.resolveChoice(null));
            assertFalse(paper.valid());
            var rejected = assertThrows(ResearchPilot.Unavailable.class, () -> paper.sendObserved(UUID.randomUUID(),
                    new Message("Synthetic role", "Count leaves."), false, false, 4));
            assertEquals(ResearchPilot.Delivery.REJECTED, rejected.delivery());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
            var stopped = draw.run(draw.preview(), progress -> fail("The old draw must not start"));
            assertTrue(stopped.message().contains("授权"));
            try (var fresh = new StudioChannel(room, "trees", profile, 70, 4)) {
                assertTrue(fresh.valid());
                assertTrue(StudioDraw.prepare(room, profile, 1, "图论", 1).preview().contains("图论"));
            }
            assertEquals(3, calls.get());
        }
    }

    @Test void anObservedExternalStopAlsoRetiresThePreviewAfterLocalResume() throws Exception {
        var draw = room.models.snapshot(room, "", 0);
        var paper = room.models.snapshot(room, "trees", 1);
        SyntheticAccounts.open(home.resolve("profile")).markUsageLimited(owner);
        assertTrue(room.advisor.refreshUsagePause());
        room.advisor.resumeRegistration(owner);
        assertFalse(draw.valid(room));
        assertFalse(paper.valid(room));
        assertTrue(room.models.snapshot(room, "", 0).valid(room));
        assertTrue(room.models.snapshot(room, "trees", 1).valid(room));
        assertEquals(1, calls.get());
    }

    @Test void incompleteOrStaleFormsNeverPartiallyChangePreferences() throws Exception {
        press("settings");
        var pending = prompt("step_models");
        String changed = pending.text().replace("0 选题=继承", "0 选题=1 low");
        for (String invalid : new String[]{"1 xhigh", "5 high", "3 invalid", "", "最新 xhigh"}) {
            pending.accept().accept(changed.replace("1 开题=继承", "1 开题=" + invalid));
            assertEquals(ASTRA, room.models.resolve(room, "", 0));
        }
        pending.accept().accept(changed.replace("1 开题=", "0 选题="));
        pending.accept().accept(changed.replace("另一款", "wrong"));
        assertEquals(ASTRA, room.models.resolve(room, "", 0));
        prompt("step_models").replace("1 开题=继承", "1 开题=1 high");
        pending.accept().accept(changed);
        assertEquals(HIGH, room.models.resolve(room, "paper", 1));
        var stale = prompt("step_models");
        var snapshot = room.models.snapshot(room, "paper", 1);
        catalog = CATALOG.replace("alternate", "replacement");
        room.advisor.refreshModels();
        stale.replace("1 开题=1 high", "1 开题=1 low");
        assertFalse(snapshot.valid(room));
        assertThrows(IOException.class, () -> room.models.resolve(room, "paper", 1));
        prompt("step_models").replace("1 开题=已下架，请重选", "1 开题=继承");
        assertEquals(ASTRA, room.models.resolve(room, "paper", 1));
    }
}
