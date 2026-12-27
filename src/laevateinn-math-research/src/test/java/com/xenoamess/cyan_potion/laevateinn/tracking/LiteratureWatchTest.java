package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Finding;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Result;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Round;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Cadence;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Scope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.*;
import static org.junit.jupiter.api.Assertions.*;

final class LiteratureWatchTest {
    private static final Instant START = Instant.parse("2026-03-01T10:00:00Z");
    private static final String POLICY = "docs/research/LITERATURE_MONITORING.md";
    private static final WatchTarget TERM = WatchTarget.active("paper", "Paths in trees");
    private static final WatchSettings ACTIVE = new WatchSettings(Scope.OFF, Set.of(), Set.of(),
            Map.of(TERM.paperId(), TERM.term()), Cadence.WEEKLY, 7, Set.of("crossref", "opencitations"), 10, 0, 0);
    private static final Round IDLE = new Round(0, 0, 0, 0);
    private static final LiteratureWatch.Service NEVER = (query, permitted) -> fail("Unexpected index query");
    @TempDir Path temp;

    private Path profile() { return temp.resolve("player"); }

    private LiteratureWatch watch(long hours) {
        return new LiteratureWatch(profile(), Path.of("."), Clock.fixed(START.plusSeconds(3600 * hours), ZoneOffset.UTC));
    }

    private static Finding hit(String version) {
        return new Finding("doi:10.1234/trees", version, "引用线索", "Paths", "https://doi.org/10.1234/trees");
    }

    private static Result hits(String version) { return new Result(List.of(hit(version))); }

    private RuleSelection privateRules() throws IOException {
        var choice = new RuleSelection(Path.of("."), profile());
        Path folder = temp.resolve("synthetic-private-library");
        Files.createDirectories(folder.resolve(POLICY).getParent());
        Files.writeString(folder.resolve("rules.json"), """
                {"format":1,"common":[],"optional":{"publication_watch":["%s"]}}
                """.formatted(POLICY));
        Files.writeString(folder.resolve(POLICY), "Hidden local note.\nLook for corrections.\nExamine new proofs.");
        choice.choosePrivate(folder);
        return choice;
    }

    @Test void sameWatcherReadsCurrentSelectionAndRequiresNewConsentAfterEdits() throws Exception {
        var watcher = watch(0);
        watcher.save(watcher.settings(), ACTIVE);
        var choice = privateRules();
        var refused = assertThrows(IOException.class, () -> watcher.run(List.of(TERM), true, NEVER));
        assertFalse(refused.getMessage().contains(POLICY));
        assertTrue(watcher.status().isEmpty());
        choice.approve(choice.preview(POLICY, "2"));
        var first = watcher.run(List.of(TERM), true, (query, gate) -> {
            assertTrue(gate.getAsBoolean());
            assertTrue(query.rules().privateSource());
            assertTrue(query.rules().text().contains("Look for corrections."));
            assertFalse(query.rules().text().contains("Hidden local note."));
            assertFalse(query.rules().text().contains("Examine new proofs."));
            return hits("v1");
        });
        assertEquals(new Round(1, 1, 0, 0), first);
        Files.writeString(choice.status().root().resolve(POLICY), "Hidden local note.\nCheck dates.");
        assertThrows(IOException.class, () -> watcher.run(List.of(TERM), true, NEVER));
        choice.approve(choice.preview(POLICY, "2"));
        var next = watcher.run(List.of(TERM), true, (query, gate) -> {
            assertTrue(query.rules().text().contains("Check dates."));
            assertFalse(query.rules().text().contains("Look for corrections."));
            return hits("v2");
        });
        assertEquals(new Round(1, 1, 0, 1), next);
        choice.useBundled();
        assertEquals(new Round(1, 1, 0, 0), watcher.run(List.of(TERM), true, (query, gate) -> {
            assertFalse(query.rules().privateSource());
            assertTrue(query.rules().paths().contains(POLICY));
            return hits("v2");
        }));
        String stored = Files.readString(profile().resolve("tracking/watch.json"));
        for (String hidden : List.of("Hidden local note", "Look for corrections", "Check dates",
                "synthetic-private-library", POLICY)) assertFalse(stored.contains(hidden));
    }

    @Test void withdrawingAnExcerptAbortsQueuedQueriesEvenIfReapprovedWithTheSameText() throws Exception {
        var watcher = watch(0);
        var second = WatchTarget.active("second", "Random walks");
        var both = new WatchSettings(Scope.OFF, Set.of(), Set.of(), Map.of(TERM.paperId(), TERM.term(),
                second.paperId(), second.term()), Cadence.WEEKLY, 7, Set.of("crossref"), 2, 0, 0);
        watcher.save(watcher.settings(), both);
        var choice = privateRules();
        choice.approve(choice.preview(POLICY, "2"));
        var round = watcher.run(List.of(TERM, second), true, (query, gate) -> {
            assertEquals(TERM.term(), query.term());
            assertTrue(gate.getAsBoolean());
            choice.revoke(POLICY);
            assertFalse(gate.getAsBoolean());
            choice.approve(choice.preview(POLICY, "2"));
            assertFalse(gate.getAsBoolean());
            return hits("stale");
        });
        assertEquals(new Round(1, 0, 1, 0), round);
        var items = watcher.status();
        assertEquals(1, items.size());
        assertEquals(0, items.getFirst().lastSuccess());
        assertTrue(items.getFirst().history().isEmpty());
    }

    @Test void selectedPrivateRulesStayLocalForPublicSearchAndDoiLookups() throws Exception {
        publish();
        var watcher = watch(0);
        var choice = privateRules();
        choice.approve(choice.preview(POLICY, "2"));
        watcher.save(watcher.settings(), new WatchSettings(Scope.ALL, Set.of(), Set.of(), ACTIVE.activeTerms(),
                Cadence.WEEKLY, 7, ACTIVE.sources(), 3, 0, 0));
        var sent = new ArrayList<String>();
        var transport = new PublicLiteratureService.Transport((client, request, handler) -> {
            assertEquals("GET", request.method());
            assertTrue(request.bodyPublisher().isEmpty());
            assertEquals(Set.of("Accept", "User-Agent"), request.headers().map().keySet());
            assertFalse(request.headers().toString().contains("Look for corrections"));
            sent.add(request.uri().toASCIIString());
            return CompletableFuture.failedFuture(new IOException("Synthetic offline transport"));
        }, Duration.ofSeconds(1));
        assertEquals(new Round(3, 0, 3, 0), watcher.run(List.of(TERM), true,
                new PublicLiteratureService(HttpClient.Builder.NO_PROXY, transport)));
        assertEquals(Set.of("https://api.crossref.org/v1/works?query.bibliographic=Paths+in+trees"
                        + "&rows=50&sort=published&order=desc&select=DOI,title",
                "https://api.crossref.org/v1/works/10.1234/trees",
                "https://api.opencitations.net/index/v2/citations/doi:10.1234/trees"), Set.copyOf(sent));
    }

    private UUID publish() throws IOException {
        var ledger = new SubmissionLedger(profile());
        var at = START.atZone(ZoneOffset.UTC).minusDays(7);
        var evidence = new Evidence("private evidence", true);
        var registration = new Registration(UUID.randomUUID(), TERM.paperId(), "Private journal", "Article");
        ledger.open(registration, new Event(UUID.randomUUID(), SUBMITTED, at, new Delivery(1, "", ""),
                null, evidence, null));
        ledger.record(registration.id(), Event.decision(UUID.randomUUID(), ACCEPTED, at.plusDays(2), evidence));
        ledger.record(registration.id(), new Event(UUID.randomUUID(), PUBLISHED, at.plusDays(4), null, null,
                evidence, new Article("https://journal.example/hidden", "10.1234/trees", null)));
        return registration.id();
    }

    @Test void noAutomaticRequestsOnFreshProfilesAndNoImplicitPrivateTerms() throws Exception {
        var watcher = watch(0);
        assertEquals(WatchSettings.disabled(), watcher.settings());
        assertEquals(IDLE, watcher.run(List.of(TERM), true, NEVER));
        assertTrue(Files.notExists(profile()));
        watcher.save(watcher.settings(), ACTIVE);
        assertEquals(IDLE, watcher.run(List.of(WatchTarget.active("paper", "Other title")), true, NEVER));
        assertEquals(IDLE, watcher.run(List.of(WatchTarget.active("unknown", TERM.term())), true, NEVER));
        assertEquals(IDLE, watcher.run(List.of(new WatchTarget(Kind.PUBLISHED, "paper", "10.1234/fake", "")),
                true, NEVER));
        var emptyHome = new LiteratureWatch(profile(), temp, Clock.fixed(START, ZoneOffset.UTC));
        assertThrows(IOException.class, () -> emptyHome.run(List.of(TERM), false, NEVER));
        assertTrue(watcher.status().isEmpty());
    }

    @Test void onlyOneCatchUpAndNoDoubleDispatchAfterOfflineFailureOrProcessRestart() throws Exception {
        var watcher = watch(0);
        watcher.save(watcher.settings(), ACTIVE);
        var gate = new AtomicReference<BooleanSupplier>();
        assertEquals(new Round(1, 1, 0, 0), watcher.run(List.of(TERM, TERM), false, (query, permitted) -> {
            assertTrue(permitted.getAsBoolean());
            gate.set(permitted);
            assertEquals(Kind.ACTIVE, query.kind());
            assertEquals(TERM.term(), query.term());
            assertEquals("crossref", query.source());
            assertNull(query.since());
            assertEquals(50, query.limit());
            assertFalse(query.allowModel());
            assertTrue(query.rules().paths().contains("docs/research/LITERATURE_MONITORING.md"));
            assertFalse(query.toString().contains(TERM.term()));
            assertEquals(IDLE, watch(0).run(List.of(TERM), true, NEVER));
            return hits("v1");
        }));
        assertFalse(gate.get().getAsBoolean());
        assertEquals(IDLE, watch(47).run(List.of(TERM), false, NEVER));
        assertEquals(new Round(1, 0, 1, 0), watch(48).run(List.of(TERM), false, (query, permitted) -> {
            assertEquals(START, query.since());
            throw new IOException("PRIVATE network diagnostic");
        }));
        var failed = watch(48).status().getFirst();
        assertEquals(START.toEpochMilli(), failed.lastSuccess());
        assertTrue(failed.pending().isEmpty());
        assertFalse(failed.gap().isBlank());
        assertFalse(Files.readString(profile().resolve("tracking/watch.json")).contains("PRIVATE"));
        assertEquals(IDLE, watch(48).run(List.of(TERM), false, NEVER));
        assertEquals(new Round(1, 1, 0, 1), watch(480).run(List.of(TERM), false, (query, permitted) -> {
            assertEquals(START, query.since());
            return new Result(List.of(hit("v1"), hit("v2"), hit("v2")));
        }));
        assertEquals(IDLE, watch(480).run(List.of(TERM), false, NEVER));
        var saved = watch(480).status().getFirst();
        assertEquals(List.of(hit("v1"), hit("v2")), saved.history());
        assertEquals(List.of(hit("v2")), saved.pending());
        assertEquals("", saved.gap());
    }

    @Test void authorisationRevokedDuringCallStopsOldResultEvenAfterIdenticalReapproval() throws Exception {
        var watcher = watch(0);
        watcher.save(watcher.settings(), ACTIVE);
        watcher.run(List.of(TERM), true, (q, p) -> hits("v1"));
        watch(1).run(List.of(TERM), true, (q, p) -> hits("v2"));
        assertEquals(1, watcher.status().getFirst().pending().size());
        var other = watch(2);
        var result = other.run(List.of(TERM), true, (query, permitted) -> {
            assertTrue(permitted.getAsBoolean());
            watcher.save(ACTIVE, WatchSettings.disabled());
            assertFalse(permitted.getAsBoolean());
            assertTrue(watcher.status().getFirst().pending().isEmpty());
            assertThrows(IOException.class, () -> watcher.save(ACTIVE, ACTIVE));
            watcher.save(WatchSettings.disabled(), ACTIVE);
            assertFalse(permitted.getAsBoolean());
            return hits("v3");
        });
        assertEquals(new Round(1, 0, 1, 0), result);
        var current = other.status().getFirst();
        assertTrue(current.pending().isEmpty());
        assertEquals(List.of(hit("v1"), hit("v2")), current.history());
        assertEquals(START.plusSeconds(3600).toEpochMilli(), current.lastSuccess());
    }

    @Test void readReceiptDuringLookupClearsOnlyPreviouslyDisplayedChanges() throws Exception {
        var watcher = watch(0);
        watcher.save(watcher.settings(), ACTIVE);
        watcher.run(List.of(TERM), false, (q, p) -> hits("v1"));
        watch(48).run(List.of(TERM), false, (q, p) -> hits("v2"));
        var shown = watcher.status();
        var round = watch(96).run(List.of(TERM), false, (query, permitted) -> {
            watcher.acknowledge(shown);
            assertTrue(permitted.getAsBoolean());
            return hits("v3");
        });
        assertEquals(new Round(1, 1, 0, 1), round);
        watcher.acknowledge(shown);
        assertEquals(List.of(hit("v3")), watcher.status().getFirst().pending());
        watcher.acknowledge(watcher.status());
        assertTrue(watcher.status().getFirst().pending().isEmpty());
    }

    @Test void distinctPublicationAndResearchClocksKeepPerSourceCursorsAndDoNotSendPrivateEvidence() throws Exception {
        publish();
        var watcher = watch(0);
        var both = new WatchSettings(Scope.ALL, Set.of(), Set.of(), ACTIVE.activeTerms(), Cadence.WEEKLY,
                7, ACTIVE.sources(), 3, 0, 0);
        watcher.save(watcher.settings(), both);
        var queries = new ArrayList<String>();
        var baseline = watcher.run(List.of(TERM), false, (q, p) -> {
            assertTrue(p.getAsBoolean());
            queries.add(q.source() + " " + q.term());
            return hits("v1");
        });
        assertEquals(new Round(3, 3, 0, 0), baseline);
        assertEquals(Set.of("crossref Paths in trees", "crossref 10.1234/trees", "opencitations 10.1234/trees"),
                Set.copyOf(queries));
        assertFalse(Files.readString(profile().resolve("tracking/watch.json")).contains("private evidence"));
        assertEquals(new Round(1, 1, 0, 1), watch(48).run(List.of(TERM), false, (q, p) -> {
            assertEquals(Kind.ACTIVE, q.kind());
            return hits("v2");
        }));
        assertEquals(new Round(2, 1, 1, 1), watch(168).run(List.of(), false, (q, p) -> {
            assertEquals(Kind.PUBLISHED, q.kind());
            if (q.source().equals("opencitations")) throw new IOException("offline");
            return hits("v2");
        }));
        assertEquals(new Round(1, 1, 0, 1), watch(169).run(List.of(), false, (q, p) -> {
            assertEquals("opencitations", q.source());
            assertEquals(START, q.since());
            return hits("v2");
        }));
        assertEquals(IDLE, watch(169).run(List.of(), false, NEVER));
    }

    @Test void correctedPublicationEvidenceInvalidatesAnInFlightDoiAndReminders() throws Exception {
        var paper = publish();
        var watcher = watch(0);
        var config = new WatchSettings(Scope.ALL, Set.of(), Set.of(), Map.of(), Cadence.WEEKLY, 7,
                Set.of("crossref"), 1, 0, 0);
        watcher.save(watcher.settings(), config);
        watcher.run(List.of(), true, (q, p) -> hits("v1"));
        watch(1).run(List.of(), true, (q, p) -> hits("v2"));
        assertFalse(watcher.status().getFirst().pending().isEmpty());
        var round = watch(2).run(List.of(), true, (query, permitted) -> {
            var ledger = new SubmissionLedger(profile());
            var old = ledger.timelines().getFirst().events().getLast();
            var unconfirmed = new Event(UUID.randomUUID(), PUBLISHED, old.at(), null, null,
                    new Evidence("changed decision", false), old.article());
            ledger.correct(paper, old.id(), unconfirmed, "撤回核对");
            assertFalse(permitted.getAsBoolean());
            return hits("v3");
        });
        assertEquals(new Round(1, 0, 1, 0), round);
        assertTrue(watcher.status().getFirst().pending().isEmpty());
        assertEquals(IDLE, watch(1000).run(List.of(), true, NEVER));
    }

    @Test void canceledAttemptIsNotReissuedOnRestartAndManualRetryKeepsCursor() throws Exception {
        var watcher = watch(0);
        watcher.save(watcher.settings(), ACTIVE);
        watcher.run(List.of(TERM), false, (q, p) -> hits("v1"));
        assertThrows(InterruptedException.class, () -> watch(48).run(List.of(TERM), false,
                (q, p) -> { throw new InterruptedException(); }));
        assertEquals(IDLE, watch(48).run(List.of(TERM), false, NEVER));
        assertEquals(new Round(1, 1, 0, 1), watch(48).run(List.of(TERM), true, (q, p) -> {
            assertEquals(START, q.since());
            return hits("v2");
        }));
    }

    @Test void aSmallBudgetDoesNotPermanentlyStarveTheSecondPaper() throws Exception {
        var a = WatchTarget.active("a", "Walks");
        var b = WatchTarget.active("b", "Cycles");
        var config = new WatchSettings(Scope.OFF, Set.of(), Set.of(), Map.of("a", "Walks", "b", "Cycles"),
                Cadence.WEEKLY, 7, Set.of("crossref"), 1, 0, 0);
        watch(0).save(WatchSettings.disabled(), config);
        var seen = new ArrayList<String>();
        LiteratureWatch.Service service = (q, p) -> { seen.add(q.term()); return hits("v1"); };
        var first = watch(0).run(List.of(a, b), false, service);
        var second = watch(50).run(List.of(a, b), false, service);
        assertEquals(1, first.attempted());
        assertEquals(1, second.attempted());
        assertEquals(List.of("Walks", "Cycles"), seen);
    }

    @Test void onePaperCannotKeepAnIdenticalSearchTermAuthorizedForAnotherPaper() throws Exception {
        var other = WatchTarget.active("other", TERM.term());
        var grants = new WatchSettings(Scope.OFF, Set.of(), Set.of(), Map.of(TERM.paperId(), TERM.term(),
                other.paperId(), other.term()), Cadence.WEEKLY, 7, Set.of("crossref"), 5, 0, 0);
        var watcher = watch(0);
        watcher.save(watcher.settings(), grants);
        var eligible = new ArrayList<>(List.of(TERM, other));
        var report = watcher.run(List.copyOf(eligible), true, eligible::contains, (q, p) -> {
            assertTrue(p.getAsBoolean());
            if (eligible.remove(TERM)) {
                assertFalse(p.getAsBoolean());
                return hits("stale");
            }
            return hits("approved");
        });
        assertEquals(new Round(2, 1, 1, 0), report);
        var statuses = watcher.status();
        assertTrue(statuses.getFirst().history().isEmpty());
        assertEquals(other, statuses.getLast().target());
        assertEquals(List.of(hit("approved")), statuses.getLast().history());
    }

    @Test void becomingQuietDuringARoundDefersTheNextPaperWithoutConsumingItsAttempt() throws Exception {
        var now = new AtomicReference<>(START);
        var clock = new Clock() {
            @Override public Instant instant() { return now.get(); }
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return Clock.fixed(instant(), zone); }
        };
        var watcher = new LiteratureWatch(profile(), Path.of("."), clock);
        var other = WatchTarget.active("other", "Cycles");
        var grants = new WatchSettings(Scope.OFF, Set.of(), Set.of(), Map.of(TERM.paperId(), TERM.term(),
                other.paperId(), other.term()), Cadence.WEEKLY, 7, Set.of("crossref"), 5, 11, 14);
        watcher.save(watcher.settings(), grants);
        var targets = List.of(TERM, other);
        var report = watcher.run(targets, false, (q, p) -> {
            assertTrue(p.getAsBoolean());
            assertEquals(TERM.term(), q.term());
            now.set(START.plusSeconds(3600));
            assertFalse(p.getAsBoolean());
            return hits("v1");
        });
        assertEquals(new Round(1, 1, 0, 0), report);
        assertEquals(1, watcher.status().size());
        now.set(START.plusSeconds(4 * 3600));
        assertEquals(new Round(1, 1, 0, 0), watcher.run(targets, false, (q, p) -> {
            assertEquals(other.term(), q.term());
            return hits("v2");
        }));
    }
}
