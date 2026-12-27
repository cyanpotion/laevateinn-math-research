package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Recreate the state at a process exit after a real commit but before reservation cleanup. */
final class CommittedPublicationTest {
    @TempDir Path shelf;
    private static final String WORKFLOW = "research/workflow/state.json";
    private static final byte[] BEFORE = "{\"step\":1}".getBytes(UTF_8);
    private static final byte[] AFTER = "{\"step\":2}".getBytes(UTF_8);

    @Test void committedEditionWithAnOldMarkerReopensAndTheNextSaveDoesNotOverwriteIt() throws IOException {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveEvidence("notes", WORKFLOW, BEFORE);
        store.saveDraft("notes", "first", BEFORE);
        byte[] previous = Files.readAllBytes(root.resolve("paper.json"));
        store.saveDraft("notes", 1, "second", AFTER, AFTER);
        Path marker = Files.write(root.resolve(".local/save-pending.json"), previous);
        String head = Files.readString(root.resolve(".git/refs/heads/master"));

        var reopened = new PaperStore(shelf);
        assertEquals(2, reopened.open("notes").versions().size());
        assertEquals("second", reopened.readDraft("notes"));
        assertEquals("second", reopened.readVersion("notes", 2));
        assertArrayEquals(AFTER, reopened.readPdf("notes", 2, 1024));
        assertArrayEquals(AFTER, reopened.readBuildRecord("notes", 2, 1024).orElseThrow());
        assertTrue(reopened.pdf("notes", 0).isPresent());
        var item = reopened.readShelf(1).getFirst();
        assertFalse(item.incomplete());
        assertEquals(Optional.of("second"), item.source());
        assertArrayEquals(BEFORE, item.workflow().orElseThrow());
        assertArrayEquals(previous, Files.readAllBytes(marker));
        assertEquals(head, Files.readString(root.resolve(".git/refs/heads/master")));
        assertThrows(IOException.class, () -> reopened.saveDraft("notes", 1, "stale", null));
        assertEquals(3, reopened.saveDraft("notes", 2, "third", null).versions().size());
        assertFalse(Files.exists(marker));
        assertEquals("second", reopened.readVersion("notes", 2));
    }

    @Test void committedEvidenceIsVisibleBeforeCleanupAndRemainsTheCompareAndSetBase() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveEvidence("notes", WORKFLOW, BEFORE);
        store.saveEvidence("notes", WORKFLOW, AFTER);
        Path marker = evidenceMarker(root, BEFORE);
        var reopened = new PaperStore(shelf);
        assertArrayEquals(AFTER, reopened.readEvidence("notes", WORKFLOW).orElseThrow());
        assertArrayEquals(AFTER, reopened.readShelf(1).getFirst().workflow().orElseThrow());
        assertTrue(Files.exists(marker));
        assertThrows(IOException.class, () -> reopened.saveEvidence("notes", WORKFLOW, Optional.of(BEFORE), BEFORE));
        reopened.saveEvidence("notes", WORKFLOW, Optional.of(AFTER), BEFORE);
        assertArrayEquals(BEFORE, reopened.readEvidence("notes", WORKFLOW).orElseThrow());
        assertFalse(Files.exists(marker));
        assertFalse(Files.exists(root.resolve(".local/evidence-prior")));
    }

    @Test void committedFirstEvidenceIsNotLostBehindAnAbsentPriorMarker() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveEvidence("notes", WORKFLOW, AFTER);
        Path marker = evidenceMarker(root, null);
        var reopened = new PaperStore(shelf);
        assertArrayEquals(AFTER, reopened.readEvidence("notes", WORKFLOW).orElseThrow());
        assertTrue(Files.exists(marker));
        assertThrows(IOException.class, () -> reopened.readEvidence("notes", WORKFLOW, AFTER.length - 1));
        reopened.saveEvidence("notes", WORKFLOW, Optional.of(AFTER), BEFORE);
        assertFalse(Files.exists(marker));
    }

    @Test void aDetachedBranchAnActiveRefLockOrChangedArchiveCannotConfirmPublication() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveDraft("notes", "one", BEFORE);
        byte[] manifest = Files.readAllBytes(root.resolve("paper.json"));
        store.saveDraft("notes", 1, "two", AFTER, AFTER);
        Path marker = Files.write(root.resolve(".local/save-pending.json"), manifest);
        Path lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        assertFalse(PaperStore.committedDraft(root));
        assertFalse(PaperStore.previousCommitIntact(root));
        assertEquals(1, store.open("notes").versions().size());
        Files.delete(lock);

        Path head = root.resolve(".git/HEAD");
        String original = Files.readString(head);
        Files.writeString(head, Files.readString(root.resolve(".git/refs/heads/master")));
        assertFalse(PaperStore.committedDraft(root));
        assertThrows(IOException.class, () -> store.saveDraft("notes", 1, "bad", null));
        Files.writeString(head, original);
        Path archive = root.resolve("editions/v002/build.json");
        Files.write(archive, BEFORE);
        assertFalse(PaperStore.committedDraft(root));
        assertEquals("one", store.readVersion("notes", 1));
        assertThrows(IOException.class, () -> store.readVersion("notes", 2));
        assertThrows(IOException.class, () -> store.saveDraft("notes", 1, "stale", null));
        assertTrue(Files.exists(marker));
        Files.write(archive, AFTER);
        assertTrue(PaperStore.committedDraft(root));
        assertFalse(PaperStore.previousCommitIntact(root));
    }

    @Test void stagedChangesPreventMarkerCleanupEvenWhenTheTargetWasCommitted() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        store.saveEvidence("notes", WORKFLOW, BEFORE);
        store.saveEvidence("notes", WORKFLOW, AFTER);
        Path marker = evidenceMarker(root, BEFORE);
        Files.writeString(root.resolve("mine.txt"), "player's work");
        var stage = new ProcessBuilder("git", "-c", "core.hooksPath=/dev/null", "add", "--", "mine.txt")
                .directory(root.toFile());
        stage.environment().keySet().removeIf(k -> k.toUpperCase(java.util.Locale.ROOT).startsWith("GIT_"));
        stage.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        stage.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        assertEquals(0, stage.start().waitFor());
        assertTrue(PaperStore.committedEvidence(root));
        assertThrows(IOException.class, () -> store.saveEvidence("notes", WORKFLOW, BEFORE));
        assertTrue(Files.exists(marker));
        assertArrayEquals(BEFORE, Files.readAllBytes(root.resolve(".local/evidence-prior")));
        assertArrayEquals(AFTER, Files.readAllBytes(root.resolve(WORKFLOW)));
        assertEquals("player's work", Files.readString(root.resolve("mine.txt")));
    }

    @Test void failedCommitAndUnreadableHistoryAreDistinguishableWithoutPublishingEither() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        Path lock = Files.createFile(root.resolve(".git/refs/heads/master.lock"));
        assertThrows(IOException.class, () -> store.saveEvidence("notes", WORKFLOW, AFTER));
        Files.delete(lock);
        assertFalse(PaperStore.committedEvidence(root));
        assertTrue(PaperStore.previousCommitIntact(root));
        assertTrue(store.readEvidence("notes", WORKFLOW).isEmpty());
        Path master = root.resolve(".git/refs/heads/master");
        String tip = Files.readString(master);
        Files.writeString(master, "0".repeat(40) + "\n");
        assertFalse(PaperStore.committedEvidence(root));
        assertFalse(PaperStore.previousCommitIntact(root));
        assertTrue(store.readEvidence("notes", WORKFLOW).isEmpty());
        Files.writeString(master, tip);
        assertArrayEquals(AFTER, Files.readAllBytes(root.resolve(WORKFLOW)));
    }

    @Test void strictEvidenceReaderRequiresAnIntactBlobAndTheExactPublishedWorkingCopy() throws Exception {
        var store = new PaperStore(shelf);
        Path root = store.create("notes", "A tree").directory();
        String path = "research/选刊/检查.json";
        assertTrue(store.readCommittedEvidence("notes", path, 0).isEmpty());
        store.saveEvidence("notes", path, AFTER);
        assertArrayEquals(AFTER, store.readCommittedEvidence("notes", path, AFTER.length).orElseThrow());
        assertThrows(IOException.class, () -> store.readCommittedEvidence("notes", path, AFTER.length - 1));
        assertThrows(IOException.class, () -> store.readCommittedEvidence("notes", "research/../paper.json", 1024));

        Files.write(root.resolve(path), BEFORE);
        assertThrows(IOException.class, () -> store.readCommittedEvidence("notes", path, 1024));
        assertArrayEquals(BEFORE, store.readEvidence("notes", path).orElseThrow());
        Files.delete(root.resolve(path));
        assertThrows(IOException.class, () -> store.readCommittedEvidence("notes", path, 1024));
        Files.write(root.resolve(path), AFTER);
        var sha = MessageDigest.getInstance("SHA-1");
        sha.update(("blob " + AFTER.length + "\0").getBytes(UTF_8));
        String blob = HexFormat.of().formatHex(sha.digest(AFTER));
        Path object = root.resolve(".git/objects").resolve(blob.substring(0, 2)).resolve(blob.substring(2));
        assertTrue(Files.isRegularFile(object));
        Files.move(object, root.resolve(".local/unavailable-blob"));
        assertThrows(IOException.class, () -> store.readCommittedEvidence("notes", path, 1024));
        assertArrayEquals(AFTER, store.readEvidence("notes", path).orElseThrow());
    }

    private static Path evidenceMarker(Path root, byte[] prior) throws Exception {
        if (prior != null) Files.write(root.resolve(".local/evidence-prior"), prior);
        String digest = prior == null ? "-" : HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(prior));
        return Files.writeString(root.resolve(".local/evidence-pending.json"),
                "{\"relative\":\"" + WORKFLOW + "\",\"sha256\":\"" + digest + "\"}");
    }
}
