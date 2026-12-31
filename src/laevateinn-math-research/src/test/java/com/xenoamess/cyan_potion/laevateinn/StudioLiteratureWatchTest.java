package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Finding;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Result;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** In-memory form callbacks and a synthetic public index. Never opens a desktop or contacts a provider. */
@Timeout(60)
final class StudioLiteratureWatchTest {
    private record Form(String text, Consumer<String> confirm) {}

    @TempDir Path root;
    private ResearchSession room;
    private LiteratureWatch saved;
    private StudioLiteratureWatch controls;
    private final List<Query> requests = new ArrayList<>();
    private final ArrayDeque<Form> forms = new ArrayDeque<>();

    @BeforeEach void open() throws Exception {
        new StudioExecution(root.resolve("profile")).saveAll(StudioExecution.Mode.CODEX);
        room = new ResearchSession(root.resolve("game"), root.resolve("profile"), false);
        room.editor = (title, initial, accept) -> forms.add(new Form(initial, accept));
        saved = new LiteratureWatch(room.profile, Path.of("."), Clock.systemDefaultZone());
        controls = new StudioLiteratureWatch(room.profile, Path.of("."), (query, permitted) -> {
            if (!permitted.getAsBoolean()) throw new IOException("revoked");
            requests.add(query);
            if (requests.size() > 2) throw new IOException("PRIVATE transport diagnostic");
            return new Result(List.of(new Finding("doi:10.1234/lead", "v" + requests.size(),
                    "待查原文", "Public lead", "https://doi.org/10.1234/lead")));
        }, true);
    }

    @AfterEach void close() { room.close(); }

    private void press(String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private void finish() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private Form form() throws InterruptedException {
        controls.settings(room);
        finish();
        assertEquals(1, forms.size(), room.message);
        return forms.remove();
    }

    private void publish() throws IOException {
        var ledger = new SubmissionLedger(room.profile);
        var evidence = new Evidence("PRIVATE receipt", true);
        var registration = new Registration(UUID.randomUUID(), "published", "PRIVATE journal", "Article");
        ledger.open(registration, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "PRIVATE number", ""), null, evidence, null));
        ledger.record(registration.id(), Event.decision(UUID.randomUUID(), Type.ACCEPTED, null, evidence));
        ledger.record(registration.id(), new Event(UUID.randomUUID(), Type.PUBLISHED, null, null, null,
                evidence, new Article("https://journal.example/articles/42", "10.1234/Original", null)));
    }

    @Test void onlyDirectDesktopMayGrantOrQueryEvenWithAStoredSubscription() throws Exception {
        publish();
        press("settings");
        press("literature_watch");
        var view = form();
        view.confirm.accept(view.text.replace("范围=关闭", "范围=全部"));
        finish();
        assertEquals(WatchSettings.Scope.ALL, saved.settings().scope());
        assertTrue(requests.isEmpty());
        for (String id : List.of("watch_settings", "watch_check", "watch_history")) {
            var button = room.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
            assertTrue(button.path("nativeOnly").asBoolean());
            var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
            assertThrows(IllegalArgumentException.class, () -> press(id));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
            room.input("ui_click", at);
            assertTrue(room.progress.isEmpty());
            assertTrue(forms.isEmpty());
        }
        assertFalse(room.watch.due(Instant.now()));
        assertEquals(0, room.watch.run(room.notebook, true).attempted());
        assertTrue(saved.status().isEmpty());
        var start = Instant.parse("2026-05-01T12:00:00Z");
        assertTrue(controls.due(start));
        assertFalse(controls.due(start.plusSeconds(59)));
        assertTrue(controls.due(start.plusSeconds(60)));
        press("watch_back");
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
    }

    @Test void historyIsOfflineAndOnlyAnOpenedReportClearsAChange() throws Exception {
        publish();
        press("settings");
        press("literature_watch");
        controls.history(room);
        finish();
        assertTrue(room.report.contains("暂无跟踪记录"));
        press("report_close");
        controls.check(room);
        finish();
        assertTrue(room.report.contains("本次未发出新查询"));
        assertTrue(requests.isEmpty());
        press("report_close");
        var view = form();
        assertFalse(view.text.contains("PRIVATE"));
        view.confirm.accept(view.text.replace("范围=关闭", "范围=指定论文").replace("订阅 published=否", "订阅 published=是"));
        finish();
        controls.check(room);
        finish();
        assertEquals(1, requests.size(), room.message);
        assertEquals("10.1234/original", requests.getFirst().term());
        assertFalse(requests.getFirst().allowModel());
        assertTrue(room.report.contains("新增 0 条"));
        assertFalse(room.report.contains("PRIVATE"));
        assertEquals(0, controls.pending());
        press("report_close");
        assertEquals(1, controls.run(room.notebook, true).fresh());
        assertEquals(1, controls.pending());
        controls.history(room);
        press("watch_back");
        finish();
        assertEquals(1, controls.pending());
        press("literature_watch");
        controls.history(room);
        finish();
        assertTrue(room.report.contains("【新增】Public lead"));
        assertTrue(room.report.contains("https://doi.org/10.1234/lead"));
        assertEquals(2, requests.size());
        assertEquals(0, controls.pending());
        press("report_close");
        controls.check(room);
        finish();
        assertTrue(room.report.contains("缺口"));
        assertTrue(room.report.contains("Public lead"));
        assertFalse(room.report.contains("PRIVATE"));
    }

    @Test void fromPaperNeverUsesItsPrivateTitleAndRechecksResearchState() throws Exception {
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "PRIVATE title").put("question", "PRIVATE note"));
        press("start");
        press("paper_tools");
        press("literature_watch");
        var view = form();
        String id = room.paper.id();
        assertTrue(view.text.contains("# 当前论文  " + id));
        assertFalse(view.text.contains("PRIVATE"));
        view.confirm.accept(view.text.replace("在研 " + id + "=", "在研 " + id + "=paths in trees"));
        finish();
        assertEquals(WatchSettings.Scope.OFF, saved.settings().scope());
        assertEquals(1, controls.run(room.notebook, false).succeeded());
        assertEquals("paths in trees", requests.getFirst().term());
        var changed = form();
        room.notebook.saveRun(id, room.run.pause());
        changed.confirm.accept(changed.text.replace("paths in trees", "another term"));
        finish();
        assertEquals("paths in trees", saved.settings().activeTerms().get(id));
        assertEquals(0, controls.run(room.notebook, true).attempted());
        assertEquals(1, requests.size());
        var cancel = form();
        cancel.confirm.accept(cancel.text.replace("paths in trees", ""));
        finish();
        assertEquals(WatchSettings.disabled(), saved.settings());
        press("watch_back");
        assertEquals(ResearchSession.Screen.PAPER_TOOLS, room.screen);
    }

    @Test void staleEditorCannotRestoreAnEarlierScope() throws Exception {
        press("settings");
        press("literature_watch");
        var old = form();
        var newer = form();
        newer.confirm.accept(newer.text.replace("预算=10", "预算=1"));
        finish();
        old.confirm.accept(old.text.replace("范围=关闭", "范围=全部"));
        finish();
        assertEquals(1, saved.settings().budget());
        assertEquals(WatchSettings.Scope.OFF, saved.settings().scope());
    }

    @Test void unreadablePublicationLedgerStillAllowsExplicitRevocationAndLocalHistory() throws Exception {
        publish();
        press("settings");
        press("literature_watch");
        var initial = form();
        initial.confirm.accept(initial.text.replace("范围=关闭", "范围=全部"));
        finish();
        assertEquals(1, controls.run(room.notebook, false).succeeded());
        Path ledger = room.profile.resolve("submissions/ledger.json");
        Files.writeString(ledger, "broken");
        var unchanged = form();
        unchanged.confirm.accept(unchanged.text);
        finish();
        assertEquals(WatchSettings.Scope.ALL, saved.settings().scope());
        var revoke = form();
        revoke.confirm.accept("停止全部跟踪=是");
        finish();
        assertEquals(WatchSettings.disabled(), saved.settings());
        controls.history(room);
        finish();
        assertTrue(room.report.contains("Public lead"));
        assertEquals(1, requests.size());
        assertEquals("broken", Files.readString(ledger));
    }
}
