package com.xenoamess.cyan_potion.laevateinn.lesson;

import com.xenoamess.cyan_potion.laevateinn.lessonsdesk.LessonDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

final class LessonDraftTest {
    @TempDir Path root;
    private Path profile;
    private Path game;
    private Path collection;
    private Notebook notebook;
    private static final List<String> NOTES = List.of("以为有最小元", "空集不成立", "", "有限集合", "");

    @BeforeEach void start() throws IOException {
        profile = root.resolve("player-profile");
        game = Files.createDirectory(root.resolve("game"));
        collection = root.resolve("shelf");
        seed(collection, 1, "original");
        notebook = new Notebook(game, profile, collection);
    }

    private LessonDraft open() throws IOException {
        return LessonDraft.open(notebook, "one", 1, game, profile);
    }

    @Test void draftSurvivesUnavailableSharedDirectoryAndRestartWithoutContributingToIt() throws Exception {
        var shared = Files.writeString(game.resolve("paper_lessons_learned"), "unavailable");
        var first = open();
        assertTrue(first.fields().isEmpty());
        assertFalse(Files.exists(profile.resolve("lesson-drafts")));
        first.save(first.version(), NOTES);
        notebook = new Notebook(game, profile, collection);
        var restored = open();
        assertEquals(NOTES, restored.fields());
        assertNotEquals(first.version(), restored.version());
        assertFalse(Files.readString(record()).contains(root.toString()));
        assertFalse(Files.readString(record()).contains("original"));
        assertEquals("unavailable", Files.readString(shared));
        restored.clear(restored.version());
        assertTrue(open().fields().isEmpty());
        assertFalse(Files.readString(record()).contains(NOTES.getFirst()));
        assertThrows(IOException.class, () -> first.save(first.version(), NOTES));
        assertTrue(open().fields().isEmpty());
    }

    @Test void aBusySharedLibraryKeepsTheFormButNeverReplaysConsentOnRestart() throws Exception {
        Path shared = Files.createDirectory(game.resolve("paper_lessons_learned"));
        String preview = LessonDesk.template(notebook, "one", 1, game, profile)
                .replace("【当时判断】", "【当时判断】以为有最小元")
                .replace("【后来发现】", "【后来发现】空集不成立")
                .replace("【证据位置】", "【证据位置】引理二")
                .replace("【适用边界】", "【适用边界】有限集合")
                .replace("【下次先查什么】", "【下次先查什么】检查非空");
        String approved = preview.substring(0, preview.length() - 1) + "是";
        try (var channel = FileChannel.open(shared.resolve(".writer.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertTrue(lock.isValid());
            String response = LessonDesk.save(notebook, "one", 1, game, profile, approved);
            assertTrue(response.contains("暂存"), response);
            assertFalse(response.contains("已回读"));
        }
        notebook = new Notebook(game, profile, collection);
        String reopened = LessonDesk.template(notebook, "one", 1, game, profile);
        assertTrue(reopened.endsWith("否"));
        assertTrue(reopened.contains("【下次先查什么】检查非空"));
        assertTrue(LessonDesk.save(notebook, "one", 1, game, profile, approved).contains("未保存"));
        assertFalse(Files.exists(shared.resolve("one.md")));
        String retry = reopened.substring(0, reopened.length() - 1) + "是";
        assertTrue(LessonDesk.save(notebook, "one", 1, game, profile, retry).contains("已回读"));
        assertTrue(open().fields().isEmpty());
        assertTrue(Files.readString(shared.resolve("one.md")).contains("检查非空"));
        assertFalse(Files.readString(record()).contains("检查非空"));
    }

    @Test void aLongManualLessonSurvivesRestartAndOnlySharesAfterFreshConsent() throws Exception {
        String note = "先核对退化情形。".repeat(2_000) + "再检查单点树。";
        String preview = LessonDesk.template(notebook, "one", 1, game, profile)
                .replace("【下次先查什么】", "【下次先查什么】" + note);
        String draft = preview.substring(0, preview.length() - 1) + "暂存";
        assertTrue(LessonDesk.save(notebook, "one", 1, game, profile, draft).contains("已暂存"));
        assertTrue(Files.size(record()) > 40 * 1024);
        notebook = new Notebook(game, profile, collection);
        assertEquals(List.of("", "", "", "", note), open().fields());
        String restored = LessonDesk.template(notebook, "one", 1, game, profile);
        assertTrue(restored.endsWith("否"));
        assertTrue(restored.contains("【下次先查什么】" + note));
        String complete = restored.substring(0, restored.length() - 1)
                .replace("【当时判断】", "【当时判断】树都有边")
                .replace("【后来发现】", "【后来发现】单点树没有边")
                .replace("【证据位置】", "【证据位置】引理二")
                .replace("【适用边界】", "【适用边界】有限树") + "是";
        String unsafe = complete.replace(note, note + "owner@example.test");
        String rejected = LessonDesk.save(notebook, "one", 1, game, profile, unsafe);
        assertTrue(rejected.contains("未保存"));
        assertFalse(rejected.contains("owner"));
        assertFalse(Files.exists(game.resolve("paper_lessons_learned/one.md")));
        assertEquals(restored, LessonDesk.template(notebook, "one", 1, game, profile));
        assertTrue(LessonDesk.save(notebook, "one", 1, game, profile, complete).contains("已回读"));
        assertTrue(open().fields().isEmpty());
        var saved = new LessonBook(game).inspect(notebook.store(), "one", 1);
        assertEquals(note, saved.lessons().getFirst().nextCheck());
        assertTrue(saved.indexed() && saved.checklistReady());
    }

    @Test void concurrentWindowsCannotOverwriteEachOtherOrClearAReplacement() throws Exception {
        var barrier = new CyclicBarrier(2);
        var a = open();
        var b = open();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> compete(a, barrier));
            var second = workers.submit(() -> compete(b, barrier));
            assertNotEquals(first.get(), second.get());
        }
        var pending = open();
        var second = List.of("", "新反例", "", "", "");
        pending.save(pending.version(), second);
        assertThrows(IOException.class, () -> pending.clear(pending.version()));
        assertEquals(second, open().fields());
    }

    private static boolean compete(LessonDraft draft, CyclicBarrier barrier) throws Exception {
        barrier.await();
        try {
            draft.save(draft.version(), NOTES);
            return true;
        } catch (IOException conflict) {
            return false;
        }
    }

    @Test void draftBelongsToOnePlayerOneWorkspaceAndOneExactSource() throws Exception {
        var first = open();
        first.save(first.version(), NOTES);
        var saved = open();
        var otherShelf = root.resolve("other-shelf");
        seed(otherShelf, 1, "original");
        var other = new Notebook(game, profile, otherShelf);
        assertTrue(LessonDraft.open(other, "one", 1, game, profile).fields().isEmpty());
        assertTrue(LessonDraft.open(notebook, "one", 1, game, root.resolve("other-profile")).fields().isEmpty());
        assertTrue(LessonDraft.open(notebook, "one", 1, root.resolve("other-game"), profile).fields().isEmpty());
        seed(collection, 2, "original");
        assertTrue(LessonDraft.open(notebook, "one", 2, game, profile).fields().isEmpty());
        assertEquals(NOTES, open().fields());
        assertThrows(IOException.class, () -> saved.save(saved.version(), NOTES));
        seed(collection, 1, "corrected");
        assertTrue(open().fields().isEmpty());
        assertThrows(IOException.class, () -> saved.clear(saved.version()));
    }

    @Test void malformedFieldsAndAlteredRecordsCannotOverwriteOrLeakContent() throws Exception {
        var draft = open();
        for (var fields : List.of(List.of("", "", "", "", ""), List.of("one"),
                List.of("owner@example.test", "", "", "", ""), List.of("两行\n文本", "", "", "", ""),
                List.of("1 ".repeat(16_000), "", "", "", ""))) {
            assertThrows(IOException.class, () -> draft.save(draft.version(), fields));
        }
        assertFalse(Files.exists(profile.resolve("lesson-drafts")));
        draft.save(draft.version(), NOTES);
        var snapshot = open();
        var file = record();
        String changed = Files.readString(file).replace(NOTES.getFirst(), "private-mark");
        Files.writeString(file, changed);
        IOException invalid = assertThrows(IOException.class, this::open);
        assertFalse(invalid.getMessage().contains("private-mark"));
        assertThrows(IOException.class, () -> snapshot.save(snapshot.version(), NOTES));
        assertEquals(changed, Files.readString(file));
    }

    private Path record() throws IOException {
        try (var stream = Files.list(profile.resolve("lesson-drafts"))) {
            return stream.filter(file -> file.toString().endsWith(".txt")).findFirst().orElseThrow();
        }
    }

    private static void seed(Path shelf, int count, String source) throws IOException {
        Path paper = shelf.resolve("paper-one");
        var rows = new java.util.ArrayList<String>();
        for (int edition = 1; edition <= count; edition++) {
            Path version = Files.createDirectories(paper.resolve("editions/v00" + edition));
            Files.writeString(version.resolve("main.tex"), source);
            rows.add("""
                    {"number":%d,"created":"2026-12-01T00:00:00Z","sourceSha256":"%s","pdfSha256":null}
                    """.formatted(edition, LessonBook.digest(source)));
        }
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"one","title":"Example","versions":[%s]}
                """.formatted(String.join(",", rows)));
    }
}
