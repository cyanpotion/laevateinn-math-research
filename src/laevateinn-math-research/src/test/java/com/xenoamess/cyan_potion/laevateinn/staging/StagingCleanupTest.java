package com.xenoamess.cyan_potion.laevateinn.staging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StagingCleanupTest {
    private static final String MAIN = "manuscript/main.tex";
    @TempDir Path root;
    private Path paper;
    private Path copies;

    @BeforeEach
    void prepare() throws IOException {
        paper = root.resolve("paper");
        Files.createDirectories(paper.resolve("manuscript"));
        Files.writeString(paper.resolve(MAIN), "original");
        copies = Files.createDirectory(root.resolve("copies"));
    }

    private PaperStaging stage() throws IOException {
        return PaperStaging.prepare(paper, copies, Map.of(MAIN, "original"));
    }

    @Test
    void rejectedProposalIsDiscardedWithoutTouchingSiblingCopyOrOriginal() throws IOException {
        try (var sibling = stage()) {
            var rejected = stage();
            try (rejected) {
                Files.writeString(rejected.directory().resolve(MAIN), "changed");
                Files.writeString(rejected.directory().resolve("unexpected.bin"), "ignored");
                assertThrows(IOException.class, rejected::review);
            }
            assertFalse(Files.exists(rejected.directory()));
            assertEquals("original", Files.readString(sibling.directory().resolve(MAIN)));
            assertEquals("original", Files.readString(paper.resolve(MAIN)));
            Files.createDirectory(rejected.directory());
            rejected.close();
            assertTrue(Files.isDirectory(rejected.directory()));
            assertThrows(IOException.class, rejected::review);
        }
    }

    @Test
    void cancellationRetainsReviewedTextButInvalidatesOutstandingApprovals() throws IOException {
        var stage = stage();
        Files.writeString(stage.directory().resolve(MAIN), "proposal");
        var review = stage.review();
        stage.close();
        assertFalse(Files.exists(stage.directory()));
        assertEquals("proposal", review.changes().getFirst().proposed());
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        assertEquals("original", Files.readString(paper.resolve(MAIN)));
    }

    @Test
    void replacementCopyIsNeverRemoved() throws IOException {
        var stage = stage();
        Files.move(stage.directory(), root.resolve("old"));
        Files.createDirectory(stage.directory());
        Path replacement = Files.writeString(stage.directory().resolve("keep"), "not ours");
        assertThrows(IOException.class, stage::close);
        assertEquals("not ours", Files.readString(replacement));
        assertEquals("original", Files.readString(paper.resolve(MAIN)));
    }

    @Test
    void blockedCleanupStillRevokesApprovalAndCanBeRetriedAfterRestoringTheCopy() throws IOException {
        var stage = stage();
        Files.writeString(stage.directory().resolve(MAIN), "proposal");
        var approved = stage.review();
        Path moved = Files.move(stage.directory(), root.resolve("moved"));
        assertThrows(IOException.class, stage::close);
        Files.move(moved, stage.directory());
        // The proposal matches exactly, but the player already cancelled this attempt.
        assertThrows(IOException.class, () -> stage.verifiedChanges(approved));
        assertThrows(IOException.class, stage::review);
        stage.close();
        assertFalse(Files.exists(stage.directory()));
        assertEquals("original", Files.readString(paper.resolve(MAIN)));
    }

    @Test
    void neverFollowAliasesToManuscriptDuringDiscard() throws Exception {
        var stage = stage();
        Path link = stage.directory().resolve("point-to-source");
        if (java.io.File.separatorChar == '\\') {
            var create = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    link.toString(), paper.toString()).start();
            assertEquals(0, create.waitFor());
        } else {
            Files.createSymbolicLink(link, paper);
        }
        Files.createLink(stage.directory().resolve("alias"), paper.resolve(MAIN));
        try {
            stage.close();
            assertFalse(Files.exists(stage.directory()));
            assertEquals("original", Files.readString(paper.resolve(MAIN)));
        } finally {
            Files.deleteIfExists(link);
        }
    }
}
