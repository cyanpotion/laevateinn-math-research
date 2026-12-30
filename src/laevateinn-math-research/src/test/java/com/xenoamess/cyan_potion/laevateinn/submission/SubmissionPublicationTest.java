package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Ranking;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionPublicationTest {
    private static final Evidence LETTER = new Evidence("letter", true);
    private static final Ranking RANK = new Ranking("Synthetic", "Math", 2025, 1, LETTER);
    private final UUID id = UUID.randomUUID();
    @TempDir Path profile;
    private SubmissionLedger ledger;

    @BeforeEach void accept() throws Exception {
        ledger = new SubmissionLedger(profile);
        ledger.open(new Registration(id, "paper", "Journal A", "Article"), new Event(UUID.randomUUID(),
                SUBMITTED, null, new Delivery(1, "", ""), null, LETTER, null));
        ledger.record(id, Event.decision(UUID.randomUUID(), ACCEPTED, null, LETTER));
    }

    private static Event publication(Article article) {
        return new Event(UUID.randomUUID(), PUBLISHED, ZonedDateTime.parse("2025-05-01T01:00Z"),
                null, null, LETTER, article);
    }

    @ParameterizedTest
    @CsvSource({"'', 10.5072/Zenodo.123", "https://doi.org/10.5072/zenodo.123, ''",
            "https://DX.DOI.ORG./10.5072%2FZenodo.123?ref=journal, ''"})
    void sandboxDoiAndResolverCannotConfirmPublication(String page, String doi) throws Exception {
        var accepted = ledger.timelines();
        var sandbox = publication(new Article(page, doi, RANK));
        assertThrows(IllegalArgumentException.class, () -> ledger.record(id, sandbox));
        assertEquals(accepted, ledger.timelines());
    }

    @Test void olderSandboxRecordKeepsAcceptanceButNeedsCorrectionBeforePublicationCredit() throws Exception {
        String doi = "10.5072/algebra.123";
        var article = new Article("https://doi.org/" + doi, doi, RANK);
        var original = publication(article);
        ledger.record(id, original);
        var file = profile.resolve("submissions/ledger.json");
        String legacy = Files.readString(file).replace(doi, "10.5072/zenodo.123");
        Files.writeString(file, legacy);

        var restored = new SubmissionLedger(profile);
        var notebook = new Notebook(profile, profile);
        var career = new Career(profile);
        var summary = career.refresh(notebook);
        assertEquals(Set.of("paper"), summary.accepted());
        assertTrue(summary.published().isEmpty());
        assertTrue(summary.zoneOne().isEmpty());
        assertTrue(summary.achievements().isEmpty());
        assertEquals(0, restored.statistics().publishedPapers());
        assertEquals(legacy, Files.readString(file));

        var fixed = restored.correct(id, original.id(), publication(article), "Checked the journal page");
        assertEquals("10.5072/zenodo.123", fixed.history().get(2).event().article().journalDoi());
        assertEquals(1, restored.statistics().publishedPapers());
        var corrected = career.refresh(notebook);
        assertEquals(Set.of("paper"), corrected.accepted());
        assertEquals(Set.of("paper"), corrected.published());
        assertEquals(Set.of("paper"), corrected.zoneOne());
        assertTrue(corrected.achievements().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"'\u00A0\u200B', Math, Ranking", "Synthetic, '\u200B', Ranking", "Synthetic, Math, '\u00A0'"})
    void invisibleRankingFieldsAndCorrectionReasonsDoNotQualify(String system, String subject, String reason)
            throws Exception {
        var original = publication(new Article("", "10.1234/algebra", null));
        var previous = ledger.record(id, original);
        var rank = new Ranking(system, subject, 2025, 1, LETTER);
        var ranked = publication(new Article("", "10.1234/algebra", rank));
        assertThrows(IllegalArgumentException.class, () -> ledger.correct(id, original.id(), ranked, reason));
        assertEquals(previous, ledger.timelines().getFirst());
    }
}
