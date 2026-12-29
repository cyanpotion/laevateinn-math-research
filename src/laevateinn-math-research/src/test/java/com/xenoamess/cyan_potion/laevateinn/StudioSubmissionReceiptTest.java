package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionReceiptTest {
    @TempDir Path home;
    private ResearchSession room;
    private Path profile;
    private String paper;
    private SubmissionLedger ledger;
    private String title, text;
    private Consumer<String> accept;

    @BeforeEach void setup() throws Exception {
        profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
        book.saveDraft(paper, "First", "An old draft.");
        book.saveDraft(paper, "Revised", "A new version.");
        ledger = new SubmissionLedger(profile);
        room = new ResearchSession(home, profile, false);
        for (String id : List.of("library", "book_0", "research_record")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
        }
        room.reportFromHere("Existing workspace");
        room.reportTitle = "帮我投稿";
        room.editor = (heading, input, action) -> {
            title = heading;
            text = input;
            accept = action;
        };
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private String form(String event) throws IOException {
        StudioSubmissionReceipt.open(room);
        assertTrue(title.contains("登记回执"));
        assertTrue(text.contains("事件=投稿\n"));
        assertTrue(text.contains("版本=2\n"));
        return text.replace("事件=投稿", "事件=" + event)
                .replace("\n期刊=\n", "\n期刊=Test Journal\n");
    }

    private SubmissionHistory.Log history() throws IOException {
        return SubmissionHistory.read(home, room.notebook.collection(), paper);
    }

    private void submit(String input) {
        accept.accept(input);
    }

    private void assertWorkspace() {
        assertEquals(ResearchSession.Screen.REPORT, room.screen);
        assertEquals("帮我投稿", room.reportTitle);
        assertEquals("Existing workspace", room.report);
    }

    @Test void recordsTheCommittedDeliveryEvenForDecisionsAndCorrectionsBeforeAResubmission() throws Exception {
        var plan = StudioSubmissions.template(profile, paper).replace("\n事件=", "\n事件=计划")
                .replace("\n版本=", "\n版本=1").replace("\n期刊=", "\n期刊=Current Review")
                .replace("稿型=Article", "稿型=Letter");
        assertTrue(StudioSubmissions.record(profile, paper, plan).startsWith("已在本机登记"));
        var initial = form("投稿");
        assertTrue(initial.contains("期刊=Current Review\n稿型=Letter"));
        accept.accept(null);
        assertEquals(1, ledger.timelines().getFirst().events().size());
        assertNull(history().head());
        String submission = form("投稿").replace("版本=2", "版本=1").replace("\n稿号=", "\n稿号=J-017")
                .replace("\n时间=", "\n时间=2026-03-15T16:30+08:00")
                .replace("\n依据=", "\n依据=private_evidence").replace("\n已核对=否", "\n已核对=是")
                .replace("\n附件摘要=", "\n附件摘要=" + "B".repeat(64));
        accept.accept(submission);
        var sent = history();
        assertEquals(1, sent.size(), room.message);
        var item = sent.entries().getFirst();
        assertEquals(1, item.edition());
        assertEquals("RECORDED", item.kind());
        assertEquals(Integer.MAX_VALUE, room.reportPage);
        for (var expected : List.of("事件=投稿", "期刊=Current Review", "稿型=Letter", "稿号=J-017",
                "时间=2026-03-15T16:30+08:00", "附件摘要=" + "b".repeat(64), "已记录人工核对")) {
            assertTrue(item.text().contains(expected));
        }
        assertFalse(item.text().contains("private_evidence"));
        assertWorkspace();
        accept.accept(submission);
        assertTrue(room.message.contains("未登记"));
        assertEquals(sent, history());
        submit(form("外审").replace("\n依据=", "\n依据=ref").replace("\n已核对=否", "\n已核对=是"));
        submit(form("大修"));
        submit(form("修回").replace("\n稿号=", "\n稿号=J-018")
                .replace("\n依据=", "\n依据=ref").replace("\n已核对=否", "\n已核对=是"));
        assertEquals(SubmissionLedger.Type.RESUBMITTED, ledger.timelines().getFirst().status());
        submit(form("外审").replace("\n更正序号=", "\n更正序号=1.3")
                .replace("\n原因=", "\n原因=private correction"));
        var events = history().entries();
        assertEquals(List.of(1, 1, 1, 2, 1), events.stream().map(SubmissionHistory.Entry::edition).toList(),
                room.message);
        assertEquals(List.of("RECORDED", "RECORDED", "RECORDED", "RECEIPT", "RECORDED"),
                events.stream().map(SubmissionHistory.Entry::kind).toList());
        assertTrue(events.get(3).text().contains("稿号=J-018"));
        assertTrue(events.getLast().text().contains("稿号=J-017"));
        assertTrue(events.getLast().text().contains("更正"));
        assertFalse(events.getLast().text().contains("private correction"));
        assertWorkspace();

        var thread = new StudioSubmissionThread(room);
        assertEquals(1, StudioSubmissionReceipt.sync(thread));
        assertTrue(history().entries().getLast().text().contains("事件=计划"));
        assertEquals(0, StudioSubmissionReceipt.sync(new StudioSubmissionThread(room)));
    }

    @Test void attachmentApprovalIsStillRequiredAndOnlyItsDigestIsCopied() throws Exception {
        Path file = Files.writeString(home.resolve("private-editor.txt"), "private text");
        acceptAfter(form("投稿").replace("\n附件文件=", "\n附件文件=" + file));
        assertTrue(title.contains("核对实际递交的附件"), room.message);
        assertTrue(ledger.timelines().isEmpty());
        assertNull(history().head());
        acceptAfter(text);
        assertWorkspace();
        String digest = ledger.timelines().getFirst().delivery().attachmentSha256();
        assertEquals("RECORDED", history().entries().getFirst().kind());
        String copy = history().entries().getFirst().text();
        assertFalse(digest.isEmpty());
        assertTrue(copy.contains(digest));
        assertFalse(copy.contains("private"));
        assertFalse(copy.contains(home.toString()));
        assertTrue(copy.contains("依据待补充或核对"));
    }

    private void acceptAfter(String value) {
        accept.accept(value);
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            while (!room.progress.isEmpty()) {
                Thread.sleep(10);
                room.tick();
            }
        });
    }

    @Test void evenFreeFormIdentifiersCannotCopyCredentialOrLocalPathValues() throws Exception {
        submit(form("投稿").replace("期刊=Test Journal", "期刊=Bearer privateValue")
                .replace("稿型=Article", "稿型=C:\\private\\article")
                .replace("\n稿号=", "\n稿号=token=privateKey")
                .replace("\n依据=", "\n依据=privateEvidence")
                .replace("\n已核对=否", "\n已核对=是"));
        assertEquals("RECEIPT", history().entries().getFirst().kind());
        var copy = history().entries().getFirst().text();
        assertFalse(copy.contains("private"));
        assertEquals(3, copy.lines().filter(l -> l.endsWith("=已隐藏")).count());
        assertEquals("token=privateKey", ledger.timelines().getFirst().delivery().manuscriptNumber());
        assertWorkspace();
    }

    @Test void anUnavailableCopyNeverUndoesOrRepeatsTheLedgerRegistration() throws Exception {
        var thread = new StudioSubmissionThread(room);
        var input = form("投稿").replace("\n稿号=", "\n稿号=token=privateKey")
                .replace("\n时间=", "\n时间=2025-01-02T13:14+08:00")
                .replace("\n依据=", "\n依据=privateEvidence").replace("\n已核对=否", "\n已核对=是");
        Path broken = Files.writeString(history().directory().resolve("history.json"), "private damaged record");
        accept.accept(input);
        assertTrue(room.message.contains("主账已登记") && room.message.contains("副本")
                && room.message.contains("勿重复登记"), room.message);
        assertFalse(room.message.contains("private"));
        assertWorkspace();
        accept.accept(input);
        assertEquals(1, ledger.timelines().size());
        assertEquals(1, ledger.timelines().getFirst().events().size());
        assertThrows(IOException.class, () -> StudioSubmissionReceipt.sync(thread));
        assertEquals("private damaged record", Files.readString(broken));
        Files.delete(broken);
        thread.note("ACTION_UNKNOWN", "另一次操作待核对");
        assertEquals(1, StudioSubmissionReceipt.sync(thread));
        var reopened = new StudioSubmissionThread(room);
        assertTrue(reopened.uncertain());
        var copy = reopened.history().entries().getLast();
        assertEquals("RECORDED", copy.kind());
        assertEquals(2, copy.edition());
        assertTrue(copy.text().contains("时间=2025-01-02T13:14+08:00"));
        assertTrue(copy.text().contains("稿号=已隐藏"));
        assertTrue(copy.text().contains("已记录人工核对"));
        assertFalse(copy.text().contains("private"));
        assertEquals(0, StudioSubmissionReceipt.sync(reopened));
        assertEquals(reopened.history(), history());
        assertEquals(1, ledger.timelines().getFirst().history().size());
    }

    private void ledgerOnly(String input) throws IOException {
        String result = StudioSubmissions.record(profile, paper, input);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    @Test void replayFollowsEachCorrectionAndFreezesTheDeliveryAtThatPointInTheChain() throws Exception {
        String other = StudioSubmissions.template(profile, "elsewhere").replace("\n事件=", "\n事件=投稿")
                .replace("\n期刊=", "\n期刊=Other journal").replace("\n版本=", "\n版本=1");
        assertTrue(StudioSubmissions.record(profile, "elsewhere", other).startsWith("已在本机登记"));
        ledgerOnly(form("投稿").replace("版本=2", "版本=1").replace("\n稿号=", "\n稿号=A-01"));
        submit(form("外审"));
        ledgerOnly(form("大修").replace("版本=2", "版本=").replace("\n截止=", "\n截止=2025-04-05T00:00Z"));
        submit(form("修回").replace("\n稿号=", "\n稿号=B-02")
                .replace("\n依据=", "\n依据=private").replace("\n已核对=否", "\n已核对=是"));
        String fix = "\n更正序号=1.1\n原因=private correction";
        ledgerOnly(form("投稿").replace("\n稿号=", "\n稿号=A-02").replace("\n更正序号=\n原因=", fix));
        ledgerOnly(form("投稿").replace("\n稿号=", "\n稿号=A-03").replace("版本=2", "版本=1")
                .replace("\n更正序号=\n原因=", fix));
        ledgerOnly(form("外审").replace("版本=2", "版本=").replace("\n更正序号=\n原因=", fix.replace("1.1", "1.2")));
        var original = ledger.timelines();
        var before = history().entries();
        assertEquals(2, before.size());
        assertEquals("RECEIPT", before.getLast().kind());
        assertEquals(5, StudioSubmissionReceipt.sync(new StudioSubmissionThread(room)));
        var entries = history().entries();
        assertEquals(before, entries.subList(0, 2));
        assertEquals(List.of(1, 2, 1, 1, 2, 1, 1), entries.stream().map(SubmissionHistory.Entry::edition).toList());
        assertTrue(entries.get(2).text().contains("稿号=A-01"));
        assertTrue(entries.get(2).text().contains("已由后续更正替代"));
        assertTrue(entries.get(3).text().contains("稿号=A-01"));
        assertTrue(entries.get(3).text().contains("截止=2025-04-05T00:00Z"));
        assertTrue(entries.get(4).text().contains("稿号=A-02"));
        assertTrue(entries.get(4).text().contains("已由后续更正替代"));
        assertTrue(entries.get(5).text().contains("稿号=A-03"));
        assertTrue(entries.getLast().text().contains("投稿记录 1.2 · 第 7 项登记（更正）"));
        assertTrue(entries.getLast().text().contains("稿号=A-03"));
        assertTrue(entries.getLast().text().contains("时间=未填写"));
        assertTrue(entries.stream().noneMatch(e -> e.text().contains("Other journal") || e.text().contains("private")));
        assertEquals(0, StudioSubmissionReceipt.sync(new StudioSubmissionThread(room)));
        assertEquals(entries, history().entries());
        assertEquals(original, ledger.timelines());
    }

    @Test void conflictingLegacyCopyBlocksAllBackfillWithoutChangingTheLedgerOrWorkspace() throws Exception {
        ledgerOnly(form("投稿"));
        ledgerOnly(form("外审").replace("版本=2", "版本="));
        var thread = new StudioSubmissionThread(room);
        thread.note("RECORDED", "投稿记录 1.2 · 第 2 项登记\n事件=拒稿");
        assertThrows(IOException.class, () -> StudioSubmissionReceipt.sync(thread));
        assertEquals(thread.history(), history());
        assertEquals(2, ledger.timelines().getFirst().history().size());
    }

    @Test void invalidInputAndAnUnavailableLedgerNeverCreateAReceipt() throws Exception {
        submit(form("投稿").replace("版本=2", "版本=3"));
        assertTrue(room.message.contains("只保存到第 2 版"));
        assertNull(history().head());
        var input = form("投稿");
        Files.createDirectories(profile.resolve("submissions/ledger.json"));
        accept.accept(input);
        assertTrue(room.message.contains("无法确认投稿主账") && room.message.contains("未写工作区副本"), room.message);
        assertNull(history().head());
        assertWorkspace();
    }
}
