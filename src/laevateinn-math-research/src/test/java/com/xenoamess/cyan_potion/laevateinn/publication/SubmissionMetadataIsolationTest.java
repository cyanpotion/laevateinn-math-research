package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionMetadataIsolationTest {
    private static final String DIGEST = "ab".repeat(32);
    private static final Evidence LETTER = new Evidence("synthetic-letter", true);
    @TempDir Path profile;

    private PublicationJournal preprint() throws IOException {
        return new PublicationJournal(profile.resolve("publications"), "local", Site.PRODUCTION, "paper", "v1", DIGEST);
    }

    private static Event publication(String page, String doi) {
        return new Event(UUID.randomUUID(), PUBLISHED, null, null, null, LETTER, new Article(page, doi, null));
    }

    @Test void journalCorrectionsPreserveBothPreprintIdentifiersForTheSamePaperAndEdition() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var id = UUID.randomUUID();
        ledger.open(new Registration(id, "paper", "Journal A", "Article"),
                new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(1, "", DIGEST), null, LETTER, null));
        ledger.record(id, Event.decision(UUID.randomUUID(), ACCEPTED, null, LETTER));
        var original = publication("", "10.1234/first");
        var before = ledger.record(id, original);

        // Synthetic local checkpoints only. No client, credentials or remote publication.
        var journal = preprint();
        for (Stage stage : List.of(Stage.CREATING, Stage.DRAFT, Stage.VERIFIED)) {
            boolean verified = stage == Stage.VERIFIED;
            journal.checkpoint(new Receipt(Site.PRODUCTION, "paper", "v1", DIGEST, stage,
                    stage == Stage.CREATING ? 0 : 71, verified ? "10.5281/zenodo.71" : "",
                    verified ? "10.5281/zenodo.70" : ""));
        }
        var checkpoints = preprint().history();
        var receipt = checkpoints.getLast().receipt();
        for (String doi : List.of(receipt.doi(), receipt.conceptDoi())) {
            var copy = publication("https://doi.org/" + doi, "");
            assertThrows(IllegalArgumentException.class, () -> ledger.correct(id, original.id(), copy, "Copied link"));
        }
        assertEquals(List.of(before), new SubmissionLedger(profile).timelines());

        var correction = publication("https://doi.org/10.1234/revised", "10.1234/revised");
        ledger.correct(id, original.id(), correction, "Checked journal DOI");
        var restored = new SubmissionLedger(profile).timelines().getFirst();
        assertEquals(correction, restored.events().getLast());
        assertEquals(original, restored.history().get(2).event());
        assertEquals(checkpoints, preprint().history());
    }
}
