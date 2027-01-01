package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** The original desktop runs in a separate, headless JVM with a synthetic transport and exits before reopen. */
final class StudioTransferRecoveryTest {
    private static final String DRAFT = "Every finite tree with n vertices has n minus one edges.";
    private static final String NOTE = "先检查单顶点情形，再继续选刊。";

    @ParameterizedTest @EnumSource(value = Delivery.class, names = {"ACCEPTED", "UNKNOWN"})
    @Timeout(120)
    void recoveryFollowsTheReceiptAndRegistrationAcrossProcesses(Delivery outcome, @TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"2":["journal.md"]}}
                """);
        Files.writeString(rules.resolve("journal.md"), "项目内同刊在投与已明确的投稿计划合计最多两篇，优先空刊。");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        String paper = book.startReviewed(card, "", ResearchRun.UNLIMITED, Notebook.Harness.DIRECT).id();
        book.saveDraft(paper, 0, "Trees", "First draft.");
        book.saveDraft(paper, 1, "Trees", DRAFT);
        book.saveRun(paper, ResearchRun.start(paper, 2).instruct("scope", "只讨论有限树。"));
        String revision = Stage.revisionOf(book, paper);
        var roster = SyntheticAccounts.open(profile);
        UUID original = roster.add("甲");
        UUID backup = roster.add("乙");
        roster.login(original);
        roster.login(backup);
        roster.disconnect();
        var budget = new StudioBudget(profile);
        budget.save(paper, budget.template(paper).replace("本篇累计请求=不限", "本篇累计请求=0"));
        var before = BudgetLog.load(profile);

        runUntilExit(home, outcome);

        var checkpoint = new Notebook(home, profile).run(paper).orElseThrow();
        assertTrue(checkpoint.unlimited());
        assertEquals(Action.INSTRUCT, checkpoint.history().getLast().action());
        assertEquals(NOTE, checkpoint.instructions().getLast().text());
        assertEquals(2, checkpoint.step());
        assertEquals(original, new StudioConsent(profile).binding(paper));
        try (var room = desktop(home)) {
            var rows = room.advisor.profiles();
            assertEquals(backup, rows.getFirst().id());
            assertEquals(original, rows.getLast().id());
            assertTrue(rows.getLast().usageLimited());
            assertTrue(room.advisor.remembered(original));
            assertTrue(room.advisor.remembered(backup));
            assertEquals(backup, room.advisor.selectedAccount().orElseThrow());
            assertEquals(checkpoint, room.run);
            assertEquals(2, room.edition);
            assertFalse(room.handoff.showing());
            assertFalse(room.researchInProgress());
            assertNull(control(room, "auto_start"));
            assertNull(control(room, "transfer_confirm"));
            boolean accepted = outcome == Delivery.ACCEPTED;
            assertEquals(accepted, control(room, "desk_retry") != null);
            assertEquals(!accepted, control(room, "desk_receipt") != null);
            press(room, "paper_tools");
            press(room, "research_record");
            assertEquals(accepted, control(room, "transfer_open") != null);
            if (accepted) {
                assertNull(control(room, "reconcile"));
                assertEquals(1, checkpoint.used());
                assertEquals(Action.INTERRUPT, StudioHandoff.researchStop(checkpoint));
                click(room, "transfer_open");
                assertEquals(original, room.consent.binding(paper));
                assertEquals(checkpoint, room.notebook.run(paper).orElseThrow());
                assertFalse(room.researchInProgress());
                click(room, "transfer_confirm");
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (room.researchInProgress() && System.nanoTime() < end) {
                    room.tick();
                    Thread.sleep(10);
                }
                room.tick();
                assertFalse(room.researchInProgress());
                var after = room.notebook.run(paper).orElseThrow();
                assertEquals(backup, room.consent.binding(paper));
                int n = checkpoint.history().size();
                assertEquals(checkpoint.history(), after.history().subList(0, n));
                assertEquals(List.of(Action.RECOVER, Action.DISPATCH, Action.REJECT),
                        after.history().stream().skip(n).map(ResearchRun.Event::action).toList());
                var retry = after.history().get(n + 1).attempt();
                assertEquals(revision, retry.revision());
                assertEquals(1, checkpoint.requirementCount());
                assertEquals(checkpoint.requirementCount(), retry.instructionCount());
                assertEquals(NOTE, after.openMessages().getLast().text());
                assertEquals(checkpoint.instructions(), after.instructions());
                assertEquals(checkpoint.step(), after.step());
                assertEquals(checkpoint.group(), after.group());
                assertEquals(checkpoint.used(), after.used());
                assertTrue(after.gaps().stream().anyMatch(gap -> gap.contains("预算")));
            } else {
                assertEquals(ResearchRun.Status.UNKNOWN, checkpoint.status());
                assertEquals(0, checkpoint.used());
                for (String id : List.of("auto_start", "transfer_open", "transfer_confirm", "manual_review")) {
                    assertNull(control(room, id), id);
                }
                room.editor = (title, initial, accept) -> accept.accept(initial.replaceFirst("选择=", "选择=保持未知"));
                click(room, "reconcile");
                assertTrue(room.message.contains("未重发"), room.message);
                assertEquals(checkpoint, room.notebook.run(paper).orElseThrow());
                assertEquals(original, room.consent.binding(paper));
                assertFalse(room.researchInProgress());
                assertNotNull(control(room, "reconcile"));
                assertNull(control(room, "transfer_open"));
            }
            assertEquals(revision, Stage.revisionOf(room.notebook, paper));
            assertEquals(DRAFT, room.notebook.draft(paper).orElseThrow().body());
            assertEquals(before, BudgetLog.load(profile));
        }
    }

    private static void runUntilExit(Path home, Delivery outcome) throws Exception {
        Path tmp = Files.createDirectory(home.resolve("first-session"));
        Path log = tmp.resolve("session.log");
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Dpdfbox.fontcache=" + tmp, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", cp, FirstSession.class.getName(),
                home.toUri().toASCIIString(), outcome.name());
        for (String key : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(key, tmp.toString());
        var process = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "First desktop did not exit");
            var encoding = Charset.forName(System.getProperty("native.encoding", "UTF-8"));
            assertEquals(0, process.exitValue(), new String(Files.readAllBytes(log), encoding));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    public static final class FirstSession {
        public static void main(String[] args) throws Exception {
            Path home = Path.of(URI.create(args[0]));
            Delivery outcome = Delivery.valueOf(args[1]);
            try (var room = desktop(home);
                 var pilot = new ResearchPilot(room.notebook, home, room.profile, 1,
                         Map.of(2, new JournalStage()), event -> { })) {
                var advisor = room.advisor;
                UUID original = advisor.profiles().getFirst().id();
                UUID backup = advisor.profiles().getLast().id();
                assertEquals(original, advisor.selectedAccount().orElseThrow());
                String paper = room.paper.id();
                var offline = new ResearchPilot.Channel() {
                    @Override public boolean valid() { return true; }
                    @Override public String send(UUID request, Message message, boolean search, boolean independent,
                                                 int step) throws IOException {
                        assertEquals(2, step);
                        assertTrue(message.input().contains(DRAFT));
                        SyntheticAccounts.open(room.profile).markUsageLimited(original);
                        throw new ResearchPilot.Unavailable(outcome);
                    }
                };
                var tasks = new ArrayDeque<CompletionStage<ResearchRun>>();
                room.consent.bind(paper, StudioConsent.previewAccount(advisor.profiles()), advisor::profiles, () ->
                        tasks.add(pilot.start(room.run, 70, Stage.revisionOf(room.notebook, paper), offline)));
                var stopped = tasks.remove().toCompletableFuture().get(25, TimeUnit.SECONDS);
                assertEquals(outcome == Delivery.ACCEPTED ? Action.INTERRUPT : Action.UNKNOWN,
                        stopped.history().getLast().action());
                assertTrue(advisor.refreshUsagePause());
                advisor.moveAccount(backup, 0);
                assertTrue(advisor.followPriority());
                seed(room);
                press(room, "library");
                press(room, "book_0");
                click(room, "desk_input");
                room.chatText(NOTE);
                click(room, "desk_send");
                assertEquals(NOTE, room.run.instructions().getLast().text());
                if (outcome == Delivery.ACCEPTED) {
                    press(room, "paper_tools");
                    press(room, "research_record");
                    click(room, "transfer_open");
                    assertNotNull(control(room, "transfer_confirm"));
                }
                assertEquals(original, room.consent.binding(paper));
                assertTrue(room.execute("quit", JSON.createObjectNode()).path("ok").asBoolean());
                assertTrue(room.quitting());
            }
        }
    }

    private static ResearchSession desktop(Path home) throws IOException {
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.remembered(home, profile, 0);
        var room = new ResearchSession(home, profile, true, advisor);
        room.accounts.refresh.close();
        room.editor = (title, initial, submit) -> fail("Unexpected text prompt");
        assertTrue(advisor.followPriority());
        seed(room);
        press(room, "library");
        press(room, "book_0");
        return room;
    }

    private static void seed(ResearchSession room) {
        room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
    }

    private static JsonNode control(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private static void click(ResearchSession room, String id) {
        var button = control(room, id);
        assertNotNull(button, () -> id + " " + room.screen + " " + room.message);
        assertTrue(button.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> id + " " + room.message);
    }
}
