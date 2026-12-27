package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.LocalReproduction;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** A private shelf copy carries local history. The reader receives only one anonymous edition. */
class PaperDeliveryJourneyTest {
    private static final Path GAME = Path.of(".");
    private static final String HEAD = ".git/refs/heads/master";
    private static final String WORKFLOW = "research/workflow/state.json";

    @Test void rebuildsAnEarlierEditionAfterMovingTheLibraryAndDisconnectingBothCopies(@TempDir Path root)
            throws Exception {
        assumeTrue(TexCompiler.available());
        Path profile = root.resolve("旧档案");
        Path source = root.resolve("原始 论文 Læ");
        Path target = root.resolve("迁入 书架");
        var author = new Notebook(GAME, profile, source);
        var card = author.topics().add("Private research question", "What is the sum of degrees?");
        var paper = author.start(card.id(), "stable");
        String id = paper.id();
        author.saveArticle(id, 0, "Counting incidences",
                "Each edge has two endpoints. A path on $n$ vertices has degree sum $2(n-1)$.");
        String tex = author.store().readVersion(id, 1);
        byte[] build = author.store().readBuildRecord(id, 1, 65536).orElseThrow();
        byte[] workflow = author.store().readCommittedEvidence(id, WORKFLOW, 65536).orElseThrow();
        String originalHead = Files.readString(paper.directory().resolve(HEAD));
        Files.writeString(Files.createDirectory(paper.directory().resolve("private")).resolve("note.txt"),
                "Personal margin note");
        Files.writeString(profile.resolve("player.txt"), "Profile marker");

        var copy = CollectionMigration.preview(source, target, profile).copy();
        assertEquals(target, copy.verifyForSwitch());
        Path offline = Files.move(source, root.resolve("原库离线"));
        Files.move(profile, root.resolve("旧档案离线"));
        var moved = new Notebook(GAME, root.resolve("新档案"), target);
        var shelf = moved.store().readShelf(1).getFirst();
        assertFalse(shelf.incomplete());
        assertEquals(id, shelf.id());
        assertEquals(tex, shelf.source().orElseThrow());
        assertArrayEquals(workflow, shelf.workflow().orElseThrow());
        assertArrayEquals(workflow, moved.store().readCommittedEvidence(id, WORKFLOW, 65536).orElseThrow());
        assertArrayEquals(build, moved.store().readBuildRecord(id, 1, 65536).orElseThrow());
        assertTrue(moved.articleBuildVerified(id, 1));
        assertEquals(card, moved.origin(id).orElseThrow());
        Path restored = moved.store().open(id).directory();
        assertEquals(originalHead, Files.readString(restored.resolve(HEAD)));
        assertEquals("Personal margin note", Files.readString(restored.resolve("private/note.txt")));
        assertTrue(moved.topics().cards().isEmpty());
        assertTrue(Files.notExists(target.resolve("player.txt")));

        // A local commit after migration must leave the disconnected repository untouched.
        moved.saveDraft(id, 1, "Private second edition", "Unpublished follow-up.");
        assertNotEquals(originalHead, Files.readString(restored.resolve(HEAD)));
        assertEquals(originalHead, Files.readString(offline.resolve(paper.directory().getFileName()).resolve(HEAD)));
        var approved = LocalReproduction.preview(moved, id, 1, GAME);
        assertTrue(approved.compiled());
        Path output = root.resolve("article.zip");
        String report = LocalReproduction.export(moved, id, GAME, approved, output);
        String digest = LocalReproduction.archiveDigest(output);
        assertTrue(report.contains(digest));

        Files.move(target, root.resolve("副本离线"));
        Path room = Files.createDirectory(root.resolve("独立 复编"));
        Path archive = Files.copy(output, room.resolve("received.zip"));
        try (var zip = new ZipFile(archive.toFile(), UTF_8)) {
            assertEquals(List.of("manifest.json", "README.md", "paper/main.tex", "paper/main.pdf"),
                    zip.stream().map(ZipEntry::getName).toList());
            for (var entry : zip.stream().toList()) {
                String contents = new String(zip.getInputStream(entry).readAllBytes(), UTF_8);
                if (entry.getName().equals("paper/main.tex")) assertEquals(tex, contents);
                for (String hidden : List.of(id, card.id(), card.title(), "Profile marker", "Personal margin note",
                        "Private second edition", "Unpublished follow-up.", root.toString(), originalHead.strip())) {
                    assertFalse(contents.contains(hidden), entry.getName());
                }
            }
        }
        String verification = LocalReproduction.verify(GAME, archive, digest);
        assertTrue(verification.contains("第 1 版") && verification.contains("96 DPI 下渲染一致"), verification);
        try (var files = Files.list(room)) {
            assertEquals(List.of(archive), files.toList());
        }
    }
}
