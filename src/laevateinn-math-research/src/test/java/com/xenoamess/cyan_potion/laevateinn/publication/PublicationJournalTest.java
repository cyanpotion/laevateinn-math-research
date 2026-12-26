package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal.Recovery;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PublicationJournalTest {
    private static final String ACCOUNT = "private-account";
    private static final String PAPER = "private-paper/../1";
    private static final String VERSION = "v1";
    private static final String DIGEST = "ab".repeat(32);
    private static final String CHANGED = "cd".repeat(32);
    private static final String SECRET = "synthetic-access-token";
    @TempDir
    Path directory;

    private PublicationJournal reopen() throws IOException {
        return new PublicationJournal(directory, ACCOUNT, Site.SANDBOX, PAPER, VERSION, DIGEST);
    }

    private static Receipt receipt(Stage stage) {
        return new Receipt(Site.SANDBOX, PAPER, VERSION, DIGEST, stage, stage == Stage.CREATING ? 0 : 71,
                stage == Stage.VERIFIED ? "10.5072/zenodo.71" : "",
                stage == Stage.VERIFIED ? "10.5072/zenodo.70" : "");
    }

    private Path file() throws IOException {
        try (var files = Files.list(directory)) {
            List<Path> entries = files.toList();
            assertEquals(1, entries.size());
            return entries.getFirst();
        }
    }

    @Test
    void eachCheckpointIsDurableBeforeTheNextOperation() throws IOException {
        assertEquals(Recovery.CONFIRM_NEW, reopen().recovery());
        List<Recovery> expected = List.of(Recovery.LOCATE_DRAFT, Recovery.INSPECT_DRAFT, Recovery.INSPECT_UPLOAD,
                Recovery.CHECK_PUBLICATION, Recovery.CHECK_DOI, Recovery.OPEN_RECORD);
        Receipt result = reopen().publish(DIGEST, save -> {
            for (Stage stage : Stage.values()) {
                save.accept(receipt(stage));
                assertEquals(expected.get(stage.ordinal()), reopen().recovery());
                assertEquals(receipt(stage), reopen().history().getLast().receipt());
                assertThrows(IOException.class, () -> reopen().publish(DIGEST, ignored -> fail("Second POST")));
            }
            return receipt(Stage.VERIFIED);
        });
        assertEquals(receipt(Stage.VERIFIED), result);
        assertEquals(6, reopen().history().size());
        assertEquals(result, reopen().verifyPublic(DIGEST, id -> fail("Already verified")));
        assertThrows(UnsupportedOperationException.class, () -> reopen().history().clear());
        String log = Files.readString(file());
        assertFalse(log.contains(ACCOUNT));
        assertFalse(log.contains(PAPER));
        assertFalse(log.contains("Authorization"));
    }

    @Test
    void lostCreationResponseCannotCauseASecondPostOrSecretPersistence() throws IOException {
        AtomicInteger writes = new AtomicInteger();
        PublicationJournal.Release lost = save -> {
            save.accept(receipt(Stage.CREATING));
            writes.incrementAndGet();
            throw new IOException("Bearer " + SECRET);
        };
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, lost));
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, lost));
        assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> fail("Unknown ID")));
        assertEquals(1, writes.get());
        assertThrows(IOException.class, () -> reopen().checkpoint(new Receipt(
                Site.SANDBOX, PAPER, VERSION, DIGEST, Stage.DRAFT, 71, SECRET, "")));
        String content = Files.readString(file());
        assertFalse(content.contains(SECRET));
        assertFalse(content.contains("Bearer"));
    }

    @Test
    void lostPublishResponsePreservesUncertaintyUntilAnonymousVerificationSucceeds() throws IOException {
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            for (Stage stage : List.of(Stage.CREATING, Stage.DRAFT, Stage.UPLOADED, Stage.PUBLISHING)) {
                save.accept(receipt(stage));
            }
            throw new IOException("connection lost");
        }));
        assertEquals(Recovery.CHECK_PUBLICATION, reopen().recovery());
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, ignored -> fail("Duplicate publication")));
        assertThrows(IOException.class, () -> reopen().verifyPublic(CHANGED, id -> fail("Wrong PDF")));
        assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> {
            throw new IOException("still offline");
        }));
        assertEquals(Stage.PUBLISHING, reopen().verifyPublic(DIGEST, id -> receipt(Stage.PENDING)).stage());
        assertEquals(4, reopen().history().size());
        Receipt checked = reopen().verifyPublic(DIGEST, id -> {
            assertEquals(71, id);
            return receipt(Stage.VERIFIED);
        });
        assertEquals(receipt(Stage.VERIFIED), checked);
        assertEquals(Recovery.OPEN_RECORD, reopen().recovery());
        assertEquals(5, reopen().history().size());
    }

    @Test
    void switchedAccountAndChangedDigestCannotBypassTheReservation() throws IOException {
        reopen().checkpoint(receipt(Stage.CREATING));
        PublicationJournal other = new PublicationJournal(directory, "other", Site.SANDBOX, PAPER, VERSION, DIGEST);
        PublicationJournal changed = new PublicationJournal(directory, ACCOUNT, Site.SANDBOX, PAPER, VERSION, CHANGED);
        for (PublicationJournal conflict : List.of(other, changed)) {
            assertThrows(IOException.class, conflict::history);
            assertThrows(IOException.class, conflict::recovery);
            assertThrows(IOException.class, () -> conflict.publish(DIGEST, ignored -> fail("Misbound release")));
        }
        for (PublicationJournal independent : List.of(
                new PublicationJournal(directory, ACCOUNT, Site.PRODUCTION, PAPER, VERSION, DIGEST),
                new PublicationJournal(directory, ACCOUNT, Site.SANDBOX, PAPER, "v2", DIGEST),
                new PublicationJournal(directory, ACCOUNT, Site.SANDBOX, "other", VERSION, DIGEST))) {
            assertEquals(Recovery.CONFIRM_NEW, independent.recovery());
        }
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
    }

    @Test
    void rejectsMisboundReceiptsStageJumpsAndChangedRemoteIds() throws IOException {
        reopen().checkpoint(receipt(Stage.CREATING));
        assertThrows(IOException.class, () -> reopen().checkpoint(receipt(Stage.PUBLISHING)));
        reopen().checkpoint(receipt(Stage.DRAFT));
        for (Receipt wrong : List.of(
                new Receipt(Site.PRODUCTION, PAPER, VERSION, DIGEST, Stage.PENDING, 71, "", ""),
                new Receipt(Site.SANDBOX, "other", VERSION, DIGEST, Stage.PENDING, 71, "", ""),
                new Receipt(Site.SANDBOX, PAPER, "v2", DIGEST, Stage.PENDING, 71, "", ""),
                new Receipt(Site.SANDBOX, PAPER, VERSION, CHANGED, Stage.PENDING, 71, "", ""),
                new Receipt(Site.SANDBOX, PAPER, VERSION, DIGEST, Stage.VERIFIED, 72, "10.5072/zenodo.72", ""),
                new Receipt(Site.SANDBOX, PAPER, VERSION, DIGEST, Stage.VERIFIED, 71, "10.5072/zenodo.72", ""))) {
            assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> wrong));
        }
        assertThrows(IOException.class, () -> reopen().checkpoint(new Receipt(
                Site.SANDBOX, PAPER, VERSION, DIGEST, Stage.UPLOADED, 72, "", "")));
        assertEquals(Recovery.INSPECT_DRAFT, reopen().recovery());
        assertEquals(receipt(Stage.VERIFIED), reopen().verifyPublic(DIGEST, id -> receipt(Stage.VERIFIED)));
        assertThrows(IOException.class, () -> reopen().checkpoint(receipt(Stage.UPLOADED)));
    }

    @Test
    void emptyTornAndCorruptFilesFailClosedWithoutLoggingTheirPayload() throws IOException {
        reopen().checkpoint(receipt(Stage.CREATING));
        Path journal = file();
        String valid = Files.readString(journal);
        for (String damaged : List.of("", valid.stripTrailing(), valid + "{" + SECRET + "}\n", valid + valid)) {
            Files.writeString(journal, damaged, StandardOpenOption.TRUNCATE_EXISTING);
            IOException failure = assertThrows(IOException.class, () -> reopen().recovery());
            assertFalse(failure.toString().contains(SECRET));
            assertNull(failure.getCause());
            assertThrows(IOException.class, () -> reopen().publish(DIGEST, ignored -> fail("Must not create")));
            assertEquals(damaged, Files.readString(journal));
        }
    }

    @Test
    void callerReceivesCheckpointFailureBeforeRemoteWrites() throws IOException {
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            save.accept(new Receipt(Site.PRODUCTION, PAPER, VERSION, DIGEST, Stage.CREATING, 0, "", ""));
            return fail("Wrong site must stop creation");
        }));
        assertEquals(Recovery.CONFIRM_NEW, reopen().recovery());
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            save.accept(receipt(Stage.CREATING));
            save.accept(receipt(Stage.DRAFT));
            save.accept(receipt(Stage.UPLOADED));
            Files.writeString(file(), "interrupted write", StandardOpenOption.APPEND);
            save.accept(receipt(Stage.PUBLISHING));
            return fail("Corrupt history must stop publication");
        }));
        assertThrows(IOException.class, () -> reopen().recovery());
    }

    @Test
    void concurrentClientsCanReserveAnEditionOnlyOnce() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        AtomicInteger requests = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var operation = (java.util.concurrent.Callable<Boolean>) () -> {
                try {
                    reopen().publish(DIGEST, save -> {
                        ready.countDown();
                        try {
                            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            throw new AssertionError(e);
                        }
                        save.accept(receipt(Stage.CREATING));
                        requests.incrementAndGet();
                        return receipt(Stage.CREATING);
                    });
                    return true;
                } catch (IOException rejected) {
                    return false;
                }
            };
            Future<Boolean> first = executor.submit(operation);
            Future<Boolean> second = executor.submit(operation);
            assertNotEquals(first.get(), second.get());
        }
        assertEquals(1, requests.get());
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
    }
}
