package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PublicationJournalRecoveryTest {
    private static final String HASH = "ab".repeat(32);
    @TempDir Path directory;

    private PublicationJournal open() throws IOException {
        return new PublicationJournal(directory, "account", Site.SANDBOX, "paper", "v2", HASH);
    }

    private static Receipt receipt(Stage stage) {
        return new Receipt(Site.SANDBOX, "paper", "v2", HASH, stage, stage == Stage.CREATING ? 0 : 71,
                stage == Stage.VERIFIED ? "10.5072/zenodo.71" : "",
                stage == Stage.VERIFIED ? "10.5072/zenodo." + Long.MAX_VALUE : "");
    }

    private Path journalFile() throws IOException {
        try (var files = Files.list(directory)) {
            return files.findFirst().orElseThrow();
        }
    }

    @Test void aLegacyPdfOnlyDraftCanStillBeVerifiedWithoutRewritingItsHistory() throws IOException {
        // Fixed format 1 fixture, independent of today's writer and account binding calculation.
        var file = directory.resolve("cf7999b3f89d47ac7011b9430101cab26e1a9c5632e4bc7c6675ebb5b3b6e568.jsonl");
        String binding = "78a8ca67a6778a1a3247d5cb43c978f206f95192e7d79ad9f52dfdbca754b479";
        String draft = """
                {"format":1,"millis":1000,"binding":"%s","stage":"CREATING","depositId":0,"doi":"","conceptDoi":""}
                {"format":1,"millis":1001,"binding":"%s","stage":"DRAFT","depositId":71,"doi":"","conceptDoi":""}
                """.formatted(binding, binding);
        Files.writeString(file, draft);
        assertEquals("", open().supplementSha256());
        assertEquals(receipt(Stage.VERIFIED), open().verifyPublic(HASH, id -> receipt(Stage.VERIFIED)));
        assertEquals(PublicationJournal.Recovery.OPEN_RECORD, open().recovery());
        assertTrue(Files.readString(file).startsWith(draft));
        assertFalse(Files.readString(file).contains("supplementSha256"));
    }

    @ParameterizedTest
    @EnumSource(value = Stage.class, names = { "PENDING", "VERIFIED" })
    void publicVerificationCanFinishBeforeThePublishAcknowledgement(Stage response) throws IOException {
        var result = open().publish(HASH, save -> {
            for (Stage stage : EnumSet.range(Stage.CREATING, Stage.PUBLISHING)) save.accept(receipt(stage));
            open().verifyPublic(HASH, id -> receipt(Stage.VERIFIED));
            save.accept(receipt(Stage.PENDING));
            if (response == Stage.VERIFIED) save.accept(receipt(response));
            return receipt(response);
        });
        assertEquals(receipt(Stage.VERIFIED), result);
        assertEquals(List.of(Stage.CREATING, Stage.DRAFT, Stage.UPLOADED, Stage.PUBLISHING, Stage.VERIFIED),
                open().history().stream().map(row -> row.receipt().stage()).toList());
        assertThrows(IOException.class, () -> open().publish(HASH, save -> fail("No second release")));
    }

    @Test void matchingDepositInARestoredHistoryCannotConfirmThisAttempt() {
        assertThrows(IOException.class, () -> open().publish(HASH, save -> {
            for (Stage stage : EnumSet.range(Stage.CREATING, Stage.PENDING)) save.accept(receipt(stage));
            open().verifyPublic(HASH, id -> receipt(Stage.VERIFIED));
            // Restore a valid history with the same ID but no acknowledgement from this attempt.
            Path file = journalFile();
            var rows = Files.readAllLines(file);
            rows.remove(Stage.PENDING.ordinal());
            Files.write(file, rows);
            assertEquals(PublicationJournal.Recovery.OPEN_RECORD, open().recovery());
            return receipt(Stage.PENDING);
        }));
    }

    @Test void oversizedSeriesIdCannotBeReplayedAsAVerifiedDoi() throws IOException {
        for (Stage stage : EnumSet.range(Stage.CREATING, Stage.VERIFIED)) open().checkpoint(receipt(stage));
        assertEquals(PublicationJournal.Recovery.OPEN_RECORD, open().recovery());
        Path file = journalFile();
        String original = Files.readString(file);
        Files.writeString(file, original.replace(Long.toString(Long.MAX_VALUE), "9223372036854775808"));
        assertThrows(IOException.class, () -> open().history());
        assertThrows(IOException.class, () -> open().verifyPublic(HASH, id -> fail("Invalid series")));
    }
}
