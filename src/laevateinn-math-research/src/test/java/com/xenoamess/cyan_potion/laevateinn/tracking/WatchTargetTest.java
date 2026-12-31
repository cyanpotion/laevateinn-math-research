package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Ranking;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.ACCEPTED;
import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.SUBMITTED;
import static com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind.ACTIVE;
import static com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind.PUBLISHED;
import static org.junit.jupiter.api.Assertions.*;

class WatchTargetTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Evidence CHECKED = new Evidence("private letter", true);
    private static final Evidence PENDING = new Evidence("index hint", false);
    @TempDir Path profile;

    private static Event publication(Instant at, Evidence evidence, Article article) {
        return new Event(UUID.randomUUID(), SubmissionLedger.Type.PUBLISHED, at.atZone(ZoneOffset.UTC),
                null, null, evidence, article);
    }

    private UUID publish(String paper, Event event) throws IOException {
        var ledger = new SubmissionLedger(profile);
        var id = UUID.randomUUID();
        ledger.open(new Registration(id, paper, "Test journal", "Article"), new Event(UUID.randomUUID(), SUBMITTED,
                null, new Delivery(1, "private manuscript id", ""), null, CHECKED, null));
        ledger.record(id, Event.decision(UUID.randomUUID(), ACCEPTED, null, CHECKED));
        ledger.record(id, event);
        return id;
    }

    @Test void checksPublicationAndRankingSeparatelyAndKeepsDistinctPapersWithTheSameDoi() throws Exception {
        var confirmed = new Ranking("Test", "Algebra", 2025, 1, CHECKED);
        var unverified = new Ranking("Test", "Algebra", 2025, 1, PENDING);
        publish("one", publication(NOW, CHECKED, new Article("", "10.1234/AbC", confirmed)));
        publish("two", publication(NOW, CHECKED, new Article("", "10.1234/abc", unverified)));
        publish("later", publication(NOW.plusNanos(1), CHECKED, new Article("", "10.1234/later", null)));
        publish("pending", publication(NOW, PENDING, new Article("", "10.1234/unchecked", confirmed)));
        publish("page", publication(NOW, CHECKED, new Article("https://example.org/1", "", confirmed)));
        publish("empty", publication(NOW, CHECKED, null));
        var targets = WatchTarget.publications(profile, NOW);
        assertEquals(List.of(new WatchTarget(PUBLISHED, "one", "10.1234/abc", "Algebra"),
                new WatchTarget(PUBLISHED, "two", "10.1234/abc", "")), targets);
        assertThrows(UnsupportedOperationException.class, targets::clear);
        assertEquals(3, WatchTarget.publications(profile, NOW.plusNanos(1)).size());
    }

    @Test void correctionsReplaceTheOldDoiAndCanWithdrawPublicationEvidence() throws Exception {
        var ledger = new SubmissionLedger(profile);
        Event first = publication(NOW, CHECKED, new Article("", "10.1234/first", null));
        var id = publish("one", first);
        var replacement = publication(NOW, CHECKED, new Article("", "10.1234/second", null));
        ledger.correct(id, first.id(), replacement, "Journal correction");
        assertEquals("10.1234/second", WatchTarget.publications(profile, NOW).getFirst().term());
        ledger.correct(id, replacement.id(), publication(NOW, PENDING, replacement.article()), "Checking evidence");
        assertTrue(WatchTarget.publications(profile, NOW).isEmpty());
    }

    @Test void invalidQueriesDoNotBlockTheOtherPapersOrChangeTheLedger() throws Exception {
        publish("invalid", publication(NOW, CHECKED, new Article("", "10.1234/abc?key=secret", null)));
        publish("old", publication(NOW, CHECKED, new Article("", "10.5072/example.1", null)));
        publish("ok", publication(NOW, CHECKED, new Article("", "10.1234/valid",
                new Ranking("Index", "a".repeat(257), 2025, 1, CHECKED))));
        var file = profile.resolve("submissions/ledger.json");
        var saved = Files.readString(file).replace("10.5072/example.1", "10.5072/zenodo.1");
        Files.writeString(file, saved);
        assertEquals(List.of(new WatchTarget(PUBLISHED, "ok", "10.1234/valid", "")),
                WatchTarget.publications(profile, NOW));
        assertEquals(saved, Files.readString(file));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u00a0", "\u200b", "x\nnotes", "x\u2028notes", "www.example.org", "example.org/file",
            "ｈｔｔｐｓ：／／example.org", "mailto:someone@example.org", "F:\\personal\\draft", "/tmp/draft",
            "localhost:8000/log", "127.0.0.1/notes", "researches/paper/draft",
            "api_key=test", "Bearer example", "作者：张三", "affiliation: private school", "../private"})
    void rejectsPrivateOrInvalidActiveTermsInBothConstructionPaths(String term) {
        assertThrows(IllegalArgumentException.class, () -> WatchTarget.active("paper", term));
        assertThrows(IllegalArgumentException.class, () -> new WatchTarget(ACTIVE, "paper", term, ""));
    }

    @Test void oneTimePreprintChecksDoNotTurnIntoPublicationSubscriptions() {
        for (var doi : List.of("10.48550/arXiv.2101.00001", "10.48550/arXiv.math/0601001", "10.5281/Zenodo.123")) {
            assertEquals(doi.toLowerCase(java.util.Locale.ROOT), WatchTarget.publicationDoi(doi));
            assertThrows(IllegalArgumentException.class, () -> WatchTarget.validatedTerm(PUBLISHED, doi));
        }
        for (var unsafe : List.of("10.5072/zenodo.1", "10.5281/zenodo.private", "10.48550/arxiv.2101.00001v2",
                "10.48550/arxiv.9913.002", "10.1234/a/../b", "10.1234/sk-privatesynthetic", "10.1234/access-token"))
            assertThrows(IllegalArgumentException.class, () -> WatchTarget.publicationDoi(unsafe));
    }

    @Test void publicationQueriesAreCanonicalAndIncomingPreprintsAreNotSubscriptions() {
        assertEquals("10.1234/vol.2(a);n+/1", WatchTarget.validatedTerm(PUBLISHED, "10.1234/Vol.2(A);n+/1"));
        for (String doi : List.of("10.5281/zenodo.1", "10.5072/Zenodo.1", "10.48550/arXiv.123")) {
            assertTrue(WatchTarget.validDoi(doi));
            assertThrows(IllegalArgumentException.class, () -> new WatchTarget(PUBLISHED, "id", doi, ""));
        }
        for (String doi : List.of("10.1/a", "10.1234/", "10.1234/../abc", "10.1234/abc//def", "10.1234/abc/.",
                "10.1234/abc#token", "10.1234/abc?x", "10.1234/" + "a".repeat(249))) {
            assertFalse(WatchTarget.validDoi(doi));
        }
        assertThrows(IllegalArgumentException.class, () -> WatchTarget.active("../paper", "graphs"));
        assertThrows(IllegalArgumentException.class, () -> new WatchTarget(ACTIVE, "paper", "graphs", "Algebra"));
        assertEquals("环论 L² / π", WatchTarget.active("paper", "环论 L² / π").term());
    }
}
