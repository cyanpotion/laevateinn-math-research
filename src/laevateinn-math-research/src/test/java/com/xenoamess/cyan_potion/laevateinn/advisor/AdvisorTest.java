package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class AdvisorTest {
    private static final Model FIRST = new Model("gpt-6.9-astra", "First", List.of("high", "xhigh"));
    private static final Model SECOND = new Model("gpt-6.10-astra", "Second", List.of("xhigh"));
    private static final Consumer<String> IGNORE = text -> { };

    @TempDir Path home;
    private final Offline service = new Offline();

    @Test void loginWithoutConsentNeverFetchesModelsOrSendsText() throws Exception {
        service.enabled = false;
        try (var advisor = new Advisor(home, service)) {
            assertFalse(advisor.signedIn());
            advisor.login();
            assertTrue(advisor.signedIn());
            assertFalse(advisor.planEnabled());
            assertThrows(IOException.class, advisor::refreshModels);
            assertThrows(IOException.class, () -> advisor.chat("hello", IGNORE));
            assertEquals(0, service.fetches);
            assertEquals(0, service.calls);
        }
    }

    @Test void explicitChoiceSurvivesRefreshWithoutDowngrading() throws Exception {
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            assertEquals(List.of(FIRST, SECOND), advisor.listModels());
            assertEquals(SECOND.slug(), advisor.model());
            assertEquals("xhigh", advisor.effort());
            assertThrows(IllegalArgumentException.class, () -> advisor.select(SECOND.slug(), "high"));
            assertThrows(IllegalArgumentException.class, () -> advisor.select("hidden", "high"));
            advisor.select(FIRST.slug(), "high");
            advisor.chat("hi", IGNORE);
            assertEquals(FIRST.slug(), service.slug);
            assertEquals("high", service.effort);
            service.catalog = List.of(SECOND);
            advisor.refreshModels();
            assertThrows(IOException.class, () -> advisor.chat("hi", IGNORE));
            assertEquals(1, service.calls);
            advisor.select("", "xhigh");
            advisor.chat("hello", IGNORE);
            assertEquals(SECOND.slug(), service.slug);
            assertTrue(advisor.logout());
            assertTrue(advisor.listModels().isEmpty());
            assertFalse(advisor.signedIn());
        }
    }

    @Test void incompatibleDefaultLeavesCatalogAvailableForManualSelection() throws Exception {
        service.catalog = List.of(FIRST, new Model("gpt-7-astra", "New", List.of("high")));
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            assertThrows(IOException.class, () -> advisor.chat("hello", IGNORE));
            assertEquals(0, service.calls);
            advisor.select("gpt-7-astra", "high");
            advisor.chat("hello", IGNORE);
            assertEquals("gpt-7-astra", service.slug);
        }
    }

    @Test void serverRefusalStopsResendingTheSameChoiceButKeepsAlternativesAvailable() throws Exception {
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            service.rejectModel = true;
            assertThrows(Advisor.Notice.class, () -> advisor.chat("approved", IGNORE));
            assertEquals(SECOND.slug(), advisor.model());
            assertEquals(List.of(FIRST, SECOND), advisor.listModels());
            service.rejectModel = false;
            assertThrows(Advisor.Notice.class, () -> advisor.chat("do not resend", IGNORE));
            advisor.select(SECOND.slug(), "xhigh");
            assertThrows(Advisor.Notice.class, () -> advisor.chat("still the same choice", IGNORE));
            assertEquals(1, service.calls);
            advisor.select(FIRST.slug(), "high");
            assertEquals(service.answer, advisor.chat("alternate", IGNORE));
            advisor.refreshModels();
            advisor.select("", "xhigh");
            assertEquals(service.answer, advisor.chat("refreshed", IGNORE));
            assertEquals(SECOND.slug(), service.slug);
            assertEquals(3, service.calls);
        }
    }

    @Test void delayedRefusalCannotDisableARefreshedCatalogWithTheSameNames() throws Exception {
        try (var advisor = new Advisor(home, service);
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            advisor.login();
            service.rejectModel = true;
            var ready = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var prior = workers.submit(() -> advisor.chat("old", text -> {
                ready.countDown();
                try {
                    assertTrue(resume.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    throw new AssertionError(error);
                }
            }));
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                advisor.refreshModels();
            } finally {
                resume.countDown();
            }
            assertInstanceOf(Advisor.Notice.class, assertThrows(ExecutionException.class,
                    () -> prior.get(5, TimeUnit.SECONDS)).getCause());
            service.rejectModel = false;
            assertEquals(service.answer, advisor.chat("new", IGNORE));
            assertEquals(SECOND.slug(), service.slug);
        }
    }

    @Test void rulesAreFreshSearchIsScopedAndChatKeepsNoContext() throws Exception {
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],
                "steps":{"0":["draw.md"],"1":["paper.md"],"7":["closing.md"]}}
                """);
        Files.writeString(root.resolve("common.md"), "PUBLIC_RULE");
        Files.writeString(root.resolve("draw.md"), "DRAW_ONLY");
        Files.writeString(root.resolve("paper.md"), "RESEARCH_ONLY");
        Files.writeString(root.resolve("closing.md"), "LESSONS_ONLY");
        Files.writeString(home.resolve("private.md"), "NEVER_READ");
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            service.answer = "{\"candidates\":[]}";
            assertEquals(service.answer, advisor.draw("TOPIC_DATA", IGNORE));
            assertTrue(service.search);
            assertTrue(service.instructions.contains("DRAW_ONLY"));
            assertTrue(service.instructions.contains("PUBLIC_RULE"));
            assertFalse(service.instructions.contains("RESEARCH_ONLY"));
            assertTrue(service.instructions.contains(new RuleLoader(root)
                    .snapshot(0, RuleLoader.Role.COORDINATOR).digest()));
            assertEquals("TOPIC_DATA", service.input);

            service.answer = "提议";
            String result = advisor.research(1, "APPROVED_DRAFT", IGNORE);
            assertTrue(service.search);
            assertTrue(service.instructions.contains("RESEARCH_ONLY"));
            assertFalse(service.instructions.contains("DRAW_ONLY"));
            assertEquals("APPROVED_DRAFT", service.input);
            assertTrue(result.startsWith("待复核提案"));
            assertTrue(result.endsWith("提议"));
            assertTrue(result.contains(new RuleLoader(root).snapshot(1, RuleLoader.Role.COORDINATOR).digest()));
            Files.writeString(root.resolve("paper.md"), "UPDATED_TEXT");
            assertNotEquals(result, advisor.research(1, "APPROVED_DRAFT", IGNORE));
            assertTrue(service.instructions.contains("UPDATED_TEXT"));

            advisor.research(7, "MY_RECORD", IGNORE);
            assertFalse(service.search);
            assertTrue(service.instructions.contains("LESSONS_ONLY"));
            var preview = new StringBuilder();
            assertEquals("提议", advisor.chat("莱雯婷好", preview::append));
            assertEquals("预览", preview.toString());
            assertEquals("莱雯婷好", service.input);
            assertFalse(service.search);
            assertTrue(service.instructions.contains("莱雯婷"));
            for (String privateText : List.of("PUBLIC_RULE", "MY_RECORD", "TOPIC_DATA", "APPROVED_DRAFT")) {
                assertFalse(service.instructions.contains(privateText));
            }
        }
    }

    @Test void aLiveProfileUsesOnlyApprovedExcerptsAndRejectsAnEarlierDraw() throws Exception {
        var profile = home.resolve("profile");
        var bundled = Files.createDirectory(home.resolve("math_research_public"));
        var library = Files.createDirectory(home.resolve("local-rules"));
        for (Path directory : List.of(bundled, library)) {
            Files.writeString(directory.resolve("rules.json"), """
                    {"format":1,"name":"math_research_public","common":[],"steps":{"0":["MEMORY.md"],"1":["MEMORY.md"]}}
                    """);
        }
        Files.writeString(bundled.resolve("MEMORY.md"), "Bundled opening.");
        Files.writeString(library.resolve("MEMORY.md"), "Keep local.\nCheck all assumptions.");
        var choice = new RuleSelection(home, profile);
        var rules = RuleLoader.selected(home, profile);
        var reserved = rules.snapshot(0, RuleLoader.Role.COORDINATOR).digest();
        try (var advisor = new Advisor(home, profile, service)) {
            advisor.login();
            choice.choosePrivate(library);
            assertThrows(Advisor.Notice.class, () -> advisor.research(1, "question", IGNORE));
            var excerpt = choice.preview("MEMORY.md", "2");
            choice.approve(excerpt);
            assertThrows(Advisor.Notice.class, () -> advisor.draw(null, "topic", IGNORE, null, reserved));
            assertEquals(0, service.calls);
            advisor.research(1, "question", IGNORE);
            assertTrue(service.instructions.contains("Check all assumptions."));
            for (var withheld : List.of("Keep local.", "Bundled opening.", "MEMORY.md", library.toString(),
                    excerpt.digest(), rules.snapshot(1, RuleLoader.Role.COORDINATOR).digest())) {
                assertFalse(service.instructions.contains(withheld));
            }
            choice.revoke("MEMORY.md");
            assertThrows(Advisor.Notice.class, () -> advisor.research(1, "next", IGNORE));
            assertEquals(1, service.calls);
            choice.useBundled();
            advisor.research(1, "next", IGNORE);
            assertTrue(service.instructions.contains("Bundled opening."));
            assertFalse(service.instructions.contains("Check all assumptions."));
        }
    }

    @Test void missingRulesAndInvalidStepsBlockTransmission() throws Exception {
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            assertThrows(IOException.class, () -> advisor.draw("topic", IGNORE));
            assertThrows(IOException.class, () -> advisor.research(2, "draft", IGNORE));
            assertThrows(IllegalArgumentException.class, () -> advisor.research(0, "topic", IGNORE));
            assertThrows(IllegalArgumentException.class, () -> advisor.chat("  ", IGNORE));
            assertEquals(0, service.calls);
        }
    }

    @Test void headerCannotPromoteInvisibleTextOrAnUnclosedDraftToAProposal() throws Exception {
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"3":["revise.md"]}}
                """);
        Files.writeString(root.resolve("common.md"), "PUBLIC_RULE");
        Files.writeString(root.resolve("revise.md"), "REVISION_RULE");
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            String fragment = "待核对。\r\n<<<DRAFT>>>\r\nTrees\r\nA tree is";
            for (String answer : List.of("\u200b\u00a0 \t", fragment, fragment + "\r\n<<<END_DRA")) {
                service.answer = answer;
                var preview = new StringBuilder();
                assertThrows(Advisor.Notice.class, () -> advisor.research(3, "version one", preview::append));
                assertEquals("预览", preview.toString());
            }
            service.answer = fragment + " connected.\r\n<<<END_DRAFT>>>";
            assertTrue(advisor.research(3, "version two", IGNORE).endsWith(service.answer));
            service.answer = "只提供审阅建议，不附英文稿。";
            assertTrue(advisor.research(3, "version three", IGNORE).endsWith(service.answer));
            service.answer = fragment;
            assertEquals(fragment, advisor.chat("讨论标记", IGNORE));
        }
    }

    @Test void partialDeltasCannotTurnFailuresIntoAnswersAndMessagesAreSafe() throws Exception {
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            var preview = new StringBuilder();
            service.fail = true;
            IOException failure = assertThrows(IOException.class, () -> advisor.chat("hello", preview::append));
            assertEquals("预览", preview.toString());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("PRIVATE_PAYLOAD"));
            assertThrows(IOException.class, advisor::refreshModels);
            assertTrue(advisor.listModels().isEmpty());
        }
    }

    @Test void catalogNetworkFailuresKeepLoginAndReportOnlyTheFailureClass() throws Exception {
        try (var advisor = new Advisor(home, service)) {
            advisor.login();
            var identity = service.account;
            for (var failure : List.of(new java.net.http.HttpTimeoutException("PRIVATE_PAYLOAD"),
                    new java.net.SocketTimeoutException("PRIVATE_PAYLOAD"),
                    new java.net.UnknownHostException("PRIVATE_PAYLOAD"),
                    new java.net.SocketException("PRIVATE_PAYLOAD"),
                    new javax.net.ssl.SSLHandshakeException("PRIVATE_PAYLOAD"))) {
                service.catalogFailure = failure;
                var notice = assertThrows(Advisor.Notice.class, advisor::refreshModels);
                String expected = switch (failure) {
                    case java.net.http.HttpTimeoutException _, java.net.SocketTimeoutException _ -> "获取模型目录超时";
                    case javax.net.ssl.SSLException _ -> "模型目录的安全连接未通过";
                    default -> "无法连接模型目录";
                };
                assertTrue(notice.getMessage().contains(expected));
                assertFalse(notice.getMessage().contains("PRIVATE"));
                assertNull(notice.getCause());
                assertSame(identity, service.account);
                assertTrue(advisor.signedIn() && advisor.planEnabled());
                assertTrue(advisor.listModels().isEmpty());
                service.catalogFailure = null;
                assertEquals(List.of(FIRST, SECOND), advisor.refreshModels());
            }
            assertEquals(0, service.calls);
        }
    }

    @Test void logoutCancelsAnInFlightTurn() throws Exception {
        service.started = new CountDownLatch(1);
        try (var advisor = new Advisor(home, service);
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            advisor.login();
            var preview = new StringBuilder();
            var future = workers.submit(() -> advisor.chat("hello", preview::append));
            assertTrue(service.started.await(5, TimeUnit.SECONDS));
            advisor.logout();
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class,
                    () -> future.get(5, TimeUnit.SECONDS)).getCause());
            assertEquals("预览", preview.toString());
        }
    }

    private static final class Offline implements AdvisorService {
        List<Model> catalog = List.of(FIRST, SECOND);
        boolean enabled = true, fail, search, rejectModel;
        int fetches, calls;
        IOException catalogFailure;
        Account account;
        String slug, effort, input, instructions, answer = "完成";
        CountDownLatch started;

        @Override public Optional<Account> account() { return Optional.ofNullable(account); }
        @Override public void login() { account = new Account("PRIVATE_ACCOUNT", enabled); }
        @Override public boolean logout() { account = null; return true; }
        @Override public void close() { }

        @Override public List<Model> models() throws IOException {
            fetches++;
            if (catalogFailure != null) throw catalogFailure;
            if (fail) {
                throw new IOException("PRIVATE_PAYLOAD");
            }
            return catalog;
        }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            calls++;
            this.slug = slug;
            this.effort = effort;
            this.instructions = instructions;
            this.input = input;
            this.search = search;
            assertFalse(instructions.contains("PRIVATE_ACCOUNT") || instructions.contains("NEVER_READ"));
            delta.accept("预览");
            if (rejectModel) {
                // Produce the actual MODEL failure type without starting a transport.
                ResponsesClient.latestAstra(List.of());
            }
            if (fail) {
                throw new IOException("PRIVATE_PAYLOAD");
            }
            if (started != null) {
                started.countDown();
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException ignored) {
                    // Simulate an already-buffered response arriving after sign-out.
                    delta.accept("迟到的文字");
                }
            }
            return answer;
        }
    }
}
