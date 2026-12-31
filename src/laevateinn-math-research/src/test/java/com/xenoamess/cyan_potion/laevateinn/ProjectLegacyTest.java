package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ProjectLegacyTest {
    @TempDir Path home;
    private final String writer = UUID.randomUUID().toString();
    private Path profile, archive;
    private Notebook book;
    private Paper paper;

    @BeforeEach void start() throws IOException {
        profile = home.resolve("原档案");
        book = new Notebook(home, profile);
        var card = book.topics().add("Paths and trees", "How many paths join two vertices of a tree?");
        paper = book.start(card.id(), "stable");
        archive = paper.directory().resolve("private/handoff/stages.md");
        Files.writeString(profile.resolve("send-accounts.json"), "{\"" + paper.id() + "\":\"" + writer + "\"}");
    }

    private void adopt() throws IOException {
        ProjectLegacy.adopt(book, profile, paper.id());
    }

    private void save(UUID request, String answer, String notes) throws IOException {
        StageHistory.append(profile, paper.id(), 4, writer, "CODEX", request.toString(), "v1", answer, notes);
    }

    private Path capture(UUID id, int step, String answer) throws IOException {
        var request = new ResearchProvider.Request(id, new Message("本篇任务", "本轮材料"),
                "fixture", "high", false, false);
        var turn = new ProjectConversation(paper, request, StudioExecution.Mode.CODEX, step);
        if (answer != null) turn.received(new ResearchProvider.Result(answer, List.of(), 1, 1), false);
        return turn.save(null);
    }

    @Test void savesExactUtf8OnceAndDoesNotConsultTheNewSystemsAccountIndex() throws IOException {
        save(UUID.randomUUID(), "  原文𝔸\r\n~~~\n## 文中标题\n~~~\n  ", "  复核意见\r\n");
        var original = book.run(paper.id()).orElseThrow();
        String expected = ProjectStageHistory.render(profile, paper.id(), original);
        adopt();
        assertArrayEquals(expected.getBytes(UTF_8), Files.readAllBytes(archive));
        var initial = RecoveryFiles.fileKey(archive);
        save(UUID.randomUUID(), "后续内容不能覆盖原档", "");
        adopt();
        Path other = Files.createDirectory(home.resolve("新系统"));
        Files.writeString(other.resolve("send-accounts.json"), "{");
        var reopened = new Notebook(home, other, book.collection());
        ProjectLegacy.adopt(reopened, other, paper.id());
        assertEquals(initial, RecoveryFiles.fileKey(archive));
        assertEquals(expected, Files.readString(archive));
        assertEquals(original, reopened.run(paper.id()).orElseThrow());
        try (var files = Files.list(archive.getParent())) {
            assertEquals(List.of(archive), files.toList());
        }
    }

    @Test void noResearchOrNoRecoverableTextDoesNotCreatePrivateFolders() throws IOException {
        var notes = book.store().create("notes", "Notes");
        ProjectLegacy.adopt(book, profile, notes.id());
        assertFalse(Files.exists(notes.directory().resolve("private")));
        adopt();
        save(UUID.randomUUID(), "", "  ");
        adopt();
        assertFalse(Files.exists(paper.directory().resolve("private")));
    }

    @Test void capturedRequestsAreRemovedByIdAndChannelEvenAmongIdenticalReplies() throws IOException {
        var duplicate = UUID.randomUUID();
        save(duplicate, "重复的文字", "已随工程保存");
        capture(duplicate, 4, "重复的文字");
        adopt();
        assertFalse(Files.exists(archive.getParent()));

        var unknown = UUID.randomUUID();
        capture(unknown, 4, null);
        save(unknown, "重复的文字", "未确认来源仍须保留");
        var otherStep = UUID.randomUUID();
        capture(otherStep, 5, "其他步骤");
        save(otherStep, "旧步骤仍保留", "");
        StageHistory.append(profile, paper.id(), 4, writer, "DIRECT", duplicate.toString(),
                "v1", "直连原文", "第 4 步 · 第 2 轮\n稿件版本　v1\n本轮答复\n这是原文");
        adopt();
        String text = Files.readString(archive);
        assertTrue(text.contains("重复的文字"));
        assertEquals(text.indexOf("重复的文字"), text.lastIndexOf("重复的文字"));
        assertFalse(text.contains("已随工程保存"));
        assertTrue(text.contains("未确认来源仍须保留"));
        assertTrue(text.contains("旧步骤仍保留"));
        assertTrue(text.contains("直连原文"));
        assertTrue(text.contains("本轮答复\n这是原文"));
        assertTrue(StageHistory.read(profile, paper.id(), 4, writer, "CODEX").contains("已随工程保存"));
    }

    private ResearchRun opening(ResearchRun ready, UUID id, String answer) throws IOException {
        var pending = ready.dispatch("draft", "rules");
        StageHistory.opening(profile, ready, "draft", "rules", writer, "CODEX")
                .append(pending, id, answer, "开题意见");
        var report = new StepReport("draft", answer, StepReport.Meaning.INCOMPLETE, answer,
                List.of("待补充"), List.of());
        return pending.finish(pending.pending().id(), report)
                .withInstructionReceipt(pending.pending(), new ResearchRun.InstructionReceipt(id, true, List.of()));
    }

    @Test void openingUsesCompositeKeysWithoutChangingTheLivePreview() throws IOException {
        var current = UUID.randomUUID();
        var run = opening(book.run(paper.id()).orElseThrow(), UUID.randomUUID(), "第一轮旧回答");
        run = opening(run, current, "第二轮已归档");
        capture(current, 1, "第二轮已归档");
        book.saveRun(paper.id(), run);
        adopt();
        String text = Files.readString(archive);
        assertTrue(text.contains("第一轮旧回答"));
        assertFalse(text.contains("第二轮已归档"));
        assertTrue(StageHistory.opening(profile, run, "draft", "rules", writer, "CODEX").preview()
                .contains("第二轮已归档"));
    }

    @Test void evenAnExcludedRoundMustPassTheWholeRecordIntegrityCheck() throws IOException {
        var id = UUID.randomUUID();
        save(id, "归档答复", "");
        capture(id, 4, "归档答复");
        Path source;
        try (var files = Files.list(profile.resolve("stage-history"))) {
            source = files.filter(f -> f.toString().endsWith(".bin")).findFirst().orElseThrow();
        }
        var bytes = Files.readAllBytes(source);
        bytes[bytes.length - 1] ^= 1;
        Files.write(source, bytes);
        assertThrows(IOException.class, this::adopt);
        assertFalse(Files.exists(archive.getParent()));
        assertArrayEquals(bytes, Files.readAllBytes(source));
    }

    @Test void rejectsDamagedConversationBeforeWritingAnything() throws IOException {
        save(UUID.randomUUID(), "旧回答", "");
        var file = capture(UUID.randomUUID(), 4, "新回答");
        Files.writeString(file, "{");
        assertThrows(IOException.class, this::adopt);
        assertFalse(Files.exists(archive.getParent()));
        assertEquals("{", Files.readString(file));
    }

    @Test void refusesAliasedTargetsAndNeverReplacesTheOtherFile() throws IOException {
        save(UUID.randomUUID(), "旧回答", "");
        Path external = Files.writeString(home.resolve("other.md"), "别处文件");
        Files.createDirectories(archive.getParent());
        Files.createLink(archive, external);
        assertThrows(IOException.class, this::adopt);
        assertEquals("别处文件", Files.readString(external));
        assertTrue(Files.isSameFile(external, archive));
    }

    @Test void invalidDirectoryComponentDoesNotGetReplaced() throws IOException {
        save(UUID.randomUUID(), "旧回答", "");
        Path blocker = Files.writeString(paper.directory().resolve("private"), "保留");
        assertThrows(IOException.class, this::adopt);
        assertEquals("保留", Files.readString(blocker));
    }
}
