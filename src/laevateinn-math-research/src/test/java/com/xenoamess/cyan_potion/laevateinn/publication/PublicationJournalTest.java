package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal.Recovery;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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
        return new Receipt(Site.SANDBOX, PAPER, VERSION, DIGEST, stage,
                stage == Stage.CREATING || stage == Stage.CREATE_REJECTED ? 0 : 71,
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
            for (Stage stage : EnumSet.range(Stage.CREATING, Stage.VERIFIED)) {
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
    void pendingReceiptWithAReservedDoiCannotBePresentedAsPublicOrReleaseTheReservation() throws IOException {
        var reserved = new Receipt(Site.SANDBOX, PAPER, VERSION, DIGEST, Stage.PENDING, 71,
                "10.5072/zenodo.71", "");
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            for (Stage stage : List.of(Stage.CREATING, Stage.DRAFT, Stage.UPLOADED, Stage.PUBLISHING, Stage.PENDING)) {
                save.accept(receipt(stage));
            }
            return reserved;
        }));
        assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> reserved));
        assertEquals(Recovery.CHECK_DOI, reopen().recovery());
        assertFalse(Files.readString(file()).contains(reserved.doi()));
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, ignored -> fail("Repeat release")));
    }

    @Test
    void initialPublicationReturnsTheLatestDurableResultWhileIndexing() throws IOException {
        var result = reopen().publish(DIGEST, save -> {
            for (Stage stage : List.of(Stage.CREATING, Stage.DRAFT, Stage.UPLOADED, Stage.PUBLISHING, Stage.PENDING)) {
                save.accept(receipt(stage));
            }
            reopen().verifyPublic(DIGEST, id -> receipt(Stage.VERIFIED));
            return receipt(Stage.PENDING);
        });
        assertEquals(receipt(Stage.VERIFIED), result);
        assertEquals(6, reopen().history().size());
    }

    @Test
    void latePendingReadUsesTheVerifiedCheckpointInsteadOfRevivingATimeout() throws IOException {
        for (Stage stage : List.of(Stage.CREATING, Stage.DRAFT, Stage.UPLOADED, Stage.PUBLISHING)) {
            reopen().checkpoint(receipt(stage));
        }
        var slow = reopen();
        Receipt finalState = slow.verifyPublic(DIGEST, id -> {
            assertEquals(71, id);
            reopen().verifyPublic(DIGEST, sameId -> receipt(Stage.VERIFIED));
            return receipt(Stage.PENDING);
        });
        assertEquals(receipt(Stage.VERIFIED), finalState);
        assertEquals(5, slow.history().size());
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, ignored -> fail("No second release")));
    }

    @Test
    void restoringAnOlderDraftDuringAnAnonymousCheckRequiresAnotherRead() throws IOException {
        reopen().checkpoint(receipt(Stage.CREATING));
        reopen().checkpoint(receipt(Stage.DRAFT));
        var journal = file();
        var oldDraft = Files.readString(journal);
        for (var response : List.of(Stage.PENDING, Stage.VERIFIED)) {
            reopen().checkpoint(receipt(Stage.UPLOADED));
            reopen().checkpoint(receipt(Stage.PUBLISHING));
            assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> {
                Files.writeString(journal, oldDraft);
                return receipt(response);
            }));
            assertEquals(oldDraft, Files.readString(journal));
            assertThrows(IOException.class, () -> reopen().publish(DIGEST, ignored -> fail("No new draft")));
        }
    }

    @Test
    void anUnreadableNextCheckpointMustStopThePublishRequestBeforeItLeaves() throws IOException {
        var sent = new AtomicInteger();
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            save.accept(receipt(Stage.CREATING));
            save.accept(receipt(Stage.DRAFT));
            save.accept(receipt(Stage.UPLOADED));
            // A restored log may be valid JSON with extra whitespace but too large for one more entry.
            Path log = file();
            Files.writeString(log, " ".repeat(16 * 1024 - Files.readString(log).length()) + Files.readString(log));
            assertEquals(Recovery.INSPECT_UPLOAD, reopen().recovery());
            save.accept(receipt(Stage.PUBLISHING));
            sent.incrementAndGet();
            return receipt(Stage.PUBLISHING);
        }));
        assertEquals(0, sent.get());
        assertEquals(Recovery.INSPECT_UPLOAD, reopen().recovery());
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
    void onlyTheOriginalDraftOrRecordMayBeCheckedAfterAnAmbiguousAttempt() throws IOException {
        for (Stage stage : EnumSet.range(Stage.CREATING, Stage.VERIFIED)) {
            reopen().checkpoint(receipt(stage));
            IOException blocked = assertThrows(IOException.class, () ->
                    reopen().publish(DIGEST, ignored -> fail("A prior release exists")));
            String action = switch (stage) {
                case CREATE_REJECTED -> throw new AssertionError("A rejection is not an ambiguous outcome");
                case CREATING -> "查找草稿";
                case DRAFT, UPLOADED -> "原草稿";
                case PUBLISHING -> "只查询";
                case PENDING, VERIFIED -> "DOI";
            };
            assertTrue(blocked.getMessage().contains(action));
        }
    }

    @Test
    void unknownStateAndCoercedIdsCannotBeUsedEvenForRemoteReads() throws IOException {
        reopen().checkpoint(receipt(Stage.CREATING));
        reopen().checkpoint(receipt(Stage.DRAFT));
        Path journal = file();
        String valid = Files.readString(journal);
        for (String damaged : List.of(valid.replace("DRAFT", "UNKNOWN"),
                valid.replace("\"depositId\":71", "\"depositId\":71.9"),
                valid.replace("\"depositId\":71", "\"depositId\":\"71\""),
                valid.replace("\"depositId\":0", "\"depositId\":null"))) {
            assertNotEquals(valid, damaged);
            Files.writeString(journal, damaged);
            assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> fail("Untrusted ID")));
            IOException error = assertThrows(IOException.class, () ->
                    reopen().publish(DIGEST, ignored -> fail("Unknown publication result")));
            assertTrue(error.getMessage().contains("勿重复"));
            assertEquals(damaged, Files.readString(journal));
        }
    }

    @Test
    void missingPreviouslyObservedReservationIsNotANewEdition() throws IOException {
        var writer = reopen();
        writer.checkpoint(receipt(Stage.CREATING));
        var reader = reopen();
        assertEquals(Recovery.LOCATE_DRAFT, reader.recovery());
        Files.move(file(), directory.resolve("moved"));
        for (var journal : List.of(reader, writer)) {
            assertThrows(IOException.class, journal::recovery);
            assertThrows(IOException.class, () -> journal.publish(DIGEST, ignored -> fail("Lost journal")));
        }
    }

    @Test
    void movedProfileCannotRedirectAReservationBetweenReviewAndCreation() throws IOException {
        Path active = Files.createDirectory(directory.resolve("current"));
        var pending = new PublicationJournal(active, ACCOUNT, Site.SANDBOX, PAPER, VERSION, DIGEST);
        assertEquals(Recovery.CONFIRM_NEW, pending.recovery());
        assertThrows(IOException.class, () -> pending.publish(DIGEST, save -> {
            // Simulate a profile migration while the user is confirming the preview.
            Files.move(active, directory.resolve("original"));
            Files.createDirectory(active);
            save.accept(receipt(Stage.CREATING));
            return fail("Never create a remote draft under the replacement profile");
        }));
        assertThrows(IOException.class, pending::recovery);
        try (var files = Files.list(active)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    @Test
    void sharedJournalCannotLeakLaterCheckpointsToAnotherFolder() throws IOException {
        var journal = reopen();
        journal.checkpoint(receipt(Stage.CREATING));
        Path original = file();
        byte[] before = Files.readAllBytes(original);
        Path copy = Files.createLink(directory.resolve("shared-copy"), original);
        assertThrows(IOException.class, journal::history);
        assertThrows(IOException.class, () -> journal.checkpoint(receipt(Stage.DRAFT)));
        assertArrayEquals(before, Files.readAllBytes(copy));
        Files.delete(copy);
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
    }

    @Test
    void redirectedParentCannotCreateAnOutsideJournal() throws Exception {
        Path outside = Files.createDirectory(directory.resolve("other-profile"));
        Path alias = directory.resolve("current");
        if (java.io.File.separatorChar == '\\') {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), outside.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(alias, outside);
        }
        try {
            var failure = assertThrows(IOException.class, () -> new PublicationJournal(
                    alias.resolve("publications"), ACCOUNT, Site.SANDBOX, PAPER, VERSION, DIGEST));
            assertFalse(failure.toString().contains(directory.toString()));
            assertTrue(Files.notExists(outside.resolve("publications")));
        } finally {
            Files.delete(alias);
        }
    }

    @Test
    void concurrentClientsCanReserveAnEditionOnlyOnce() throws Exception {
        concurrentClients();
    }

    @Test
    void aDeniedCreateAllowsExactlyOneNewReservationAndNeverAStaleDenial() throws Exception {
        var older = deny();
        assertThrows(IOException.class, () -> reopen().verifyPublic(DIGEST, id -> fail("No draft")));
        assertThrows(IOException.class, () -> reopen().publish(CHANGED, save -> fail("Changed PDF")));
        assertThrows(IOException.class, () -> new PublicationJournal(directory, "other", Site.SANDBOX,
                PAPER, VERSION, DIGEST).publish(DIGEST, save -> fail("Other account")));
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            deny();
            save.accept(receipt(Stage.CREATING));
            return fail("Confirmation predates another refusal");
        }));
        assertEquals(4, reopen().history().size());
        concurrentClients();
        assertThrows(java.io.UncheckedIOException.class, () -> older.accept(receipt(Stage.CREATE_REJECTED)));
        assertThrows(IOException.class, () -> reopen().checkpoint(receipt(Stage.CREATE_REJECTED)));
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
        assertEquals(5, reopen().history().size());
    }

    @Test @Timeout(20)
    void competingCheckDuringReadbackCannotTurnTheSuccessfulReservationIntoAFailure() throws Exception {
        deny();
        var path = file();
        var saved = new CountDownLatch(1);
        var reply = new CountDownLatch(1);
        var requests = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> reopen().publish(DIGEST, save -> {
                save.accept(receipt(Stage.CREATING));
                requests.incrementAndGet();
                saved.countDown();
                try {
                    assertTrue(reply.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                return receipt(Stage.CREATING);
            }));
            try {
                assertTrue(saved.await(5, TimeUnit.SECONDS));
                // A stale contender takes the exclusive lock to compare its prior history.
                try (var channel = FileChannel.open(path, StandardOpenOption.WRITE);
                     var ignored = channel.lock()) {
                    reply.countDown();
                    assertThrows(TimeoutException.class, () -> result.get(100, TimeUnit.MILLISECONDS));
                }
                assertEquals(receipt(Stage.CREATING), result.get(5, TimeUnit.SECONDS));
            } finally {
                reply.countDown();
            }
        }
        assertEquals(1, requests.get());
        assertEquals(3, reopen().history().size());
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
    }

    @Test @Timeout(15)
    void cancellingACompetingWriterDoesNotAppendOrDiscardTheExistingReservation() throws Exception {
        reopen().checkpoint(receipt(Stage.CREATING));
        var started = new CountDownLatch(1);
        var writer = new AtomicReference<Thread>();
        try (var channel = FileChannel.open(file(), StandardOpenOption.READ);
             var ignored = channel.lock(0, Long.MAX_VALUE, true);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> {
                var journal = reopen();
                writer.set(Thread.currentThread());
                started.countDown();
                assertThrows(IOException.class, () -> journal.checkpoint(receipt(Stage.DRAFT)));
                return Thread.currentThread().isInterrupted();
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> pending.get(100, TimeUnit.MILLISECONDS));
            writer.get().interrupt();
            assertTrue(pending.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, reopen().history().size());
        assertEquals(Recovery.LOCATE_DRAFT, reopen().recovery());
    }

    @Test
    void repeatedDenialsCannotExhaustTheJournalAfterTheRemoteWrite() throws IOException {
        deny();
        Path log = file();
        String pair = Files.readString(log);
        String almostFull = pair.repeat((16 * 1024 - 500) / pair.length());
        Files.writeString(log, almostFull);
        assertEquals(Recovery.CONFIRM_NEW, reopen().recovery());
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            save.accept(receipt(Stage.CREATING));
            return fail("Do not send a POST when a complete release cannot be persisted");
        }));
        assertEquals(almostFull, Files.readString(log));
        assertEquals(Recovery.CONFIRM_NEW, reopen().recovery());
    }

    private Consumer<Receipt> deny() throws IOException {
        var writer = new AtomicReference<Consumer<Receipt>>();
        assertThrows(IOException.class, () -> reopen().publish(DIGEST, save -> {
            writer.set(save);
            save.accept(receipt(Stage.CREATING));
            save.accept(receipt(Stage.CREATE_REJECTED));
            throw new IOException("denied");
        }));
        assertEquals(Recovery.CONFIRM_NEW, reopen().recovery());
        return writer.get();
    }

    private void concurrentClients() throws Exception {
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
