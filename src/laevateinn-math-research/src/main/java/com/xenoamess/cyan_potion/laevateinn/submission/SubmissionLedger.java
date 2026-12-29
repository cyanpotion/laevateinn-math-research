package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;

/**
 * Private, manual journal records. No submission, publication, network access or research rewards.
 * Supply stable event IDs when retrying the same registration. Dates are nullable when unknown.
 */
public final class SubmissionLedger {
    private final SubmissionFile file;

    /** Use the player's private profile, never a shareable paper repository. */
    public SubmissionLedger(Path profile) {
        file = new SubmissionFile(profile);
    }

    /** One journal attempt per ID. A transfer starts a new attempt under the original paper ID. */
    public record Registration(UUID id, String paperId, String journal, String articleType) {
        public Registration {
            require(id != null && paperId != null && paperId.matches("[A-Za-z0-9_-]{1,96}"));
            journal = field(journal);
            articleType = field(articleType);
        }
    }

    /** The archive edition is always positive. A blank reference or attachment digest means unavailable. */
    public record Delivery(int edition, String manuscriptNumber, String attachmentSha256) {
        public Delivery {
            require(edition > 0 && manuscriptNumber != null && manuscriptNumber.length() <= 256);
            require(attachmentSha256 != null && attachmentSha256.matches("(?:[0-9a-f]{64})?"));
        }
    }

    /** A local evidence locator. Confirmation is an explicit human action, never inferred from its presence. */
    public record Evidence(String reference, boolean confirmedByPlayer) {
        public Evidence {
            reference = field(reference);
        }

        @Override public String toString() { return "Private submission evidence"; }
    }

    /** Optional ranking evidence, independent of topic-card grades. */
    public record Ranking(String system, String subject, int year, int quartile, Evidence source) {
        public Ranking {
            system = field(system);
            subject = field(subject);
            require(year >= 1000 && year <= 9999 && quartile >= 1 && quartile <= 4 && source != null);
        }
    }

    /** Journal publication identifiers only. Either field may be blank, and the ranking may be unknown. */
    public record Article(String articlePage, String journalDoi, Ranking ranking) {
        public Article {
            require(articlePage != null && journalDoi != null);
            if (!articlePage.isEmpty()) {
                URI url = URI.create(field(articlePage));
                require("https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null && url.getUserInfo() == null);
                String host = url.getHost().toLowerCase(Locale.ROOT);
                require(!host.equals("zenodo.org") && !host.endsWith(".zenodo.org"));
            }
            journalDoi = journalDoi.strip().toLowerCase(Locale.ROOT);
            require(journalDoi.isEmpty() || journalDoi.matches("10\\.[0-9]{4,9}/\\S+")
                    && !journalDoi.startsWith("10.5281/zenodo."));
        }

        /** Flag unsafe or conflicting references while keeping older entries readable for correction. */
        public boolean conflictingReference() {
            if (preprintDoi(journalDoi)) return true;
            if (articlePage.isEmpty()) return false;
            // Only check eligibility. A journal may identify the article by its query or fragment.
            if (ResponsesClient.publicPage(articlePage.strip()).isEmpty()) return true;
            URI url = URI.create(articlePage.strip());
            String host = url.getHost().toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
            if (host.equals("zenodo.org") || host.endsWith(".zenodo.org")
                    || host.equals("arxiv.org") || host.endsWith(".arxiv.org")) return true;
            if (!host.equals("doi.org") && !host.equals("dx.doi.org")) return false;
            // Compare only explicit resolver URLs. A publisher's own path need not contain a DOI.
            String resolved = url.normalize().getPath().replaceFirst("^/+", "").toLowerCase(Locale.ROOT);
            return preprintDoi(resolved) || !journalDoi.isEmpty() && !journalDoi.equals(resolved);
        }

        private static boolean preprintDoi(String doi) {
            return doi.startsWith("10.5281/zenodo.") || doi.startsWith("10.5072/zenodo.")
                    || doi.startsWith("10.48550/arxiv.");
        }
    }

    /** Requests to withdraw retain their place until the journal confirms withdrawal. */
    public enum Type {
        PLANNED, CANCELLED, SUBMITTED, EDITORIAL, PEER_REVIEW, REPLY,
        MINOR_REVISION, MAJOR_REVISION, EXTENSION, RESUBMITTED,
        WITHDRAWAL_REQUESTED, WITHDRAWAL_DENIED, WITHDRAWN, REJECTED, ACCEPTED, PUBLISHED;

        private boolean revision() { return this == MINOR_REVISION || this == MAJOR_REVISION; }
        private boolean inReview() {
            return this == SUBMITTED || this == RESUBMITTED || this == EDITORIAL || this == PEER_REVIEW;
        }
    }

    /** One player-entered observation. Only a delivery replaces the frozen edition on the timeline. */
    public record Event(UUID id, Type type, ZonedDateTime at, Delivery delivery, ZonedDateTime deadline,
                        Evidence evidence, Article article) {
        public Event {
            require(id != null && type != null);
            require((type == Type.PLANNED || type == Type.SUBMITTED || type == Type.RESUBMITTED) == (delivery != null));
            require(type == Type.PUBLISHED || article == null);
            require(type == Type.EXTENSION || type.revision() || deadline == null);
            require(type != Type.EXTENSION || deadline != null);
            require(deadline == null || at == null || !deadline.isBefore(at));
        }

        /** Register a decision or update with no new edition, deadline or public metadata. */
        public static Event decision(UUID id, Type type, ZonedDateTime at, Evidence evidence) {
            return new Event(id, type, at, null, null, evidence, null);
        }

        /** Known preprints and conflicting article identifiers still need correction. */
        public boolean confirmed() {
            return evidence != null && evidence.confirmedByPlayer() && (article == null || !article.conflictingReference());
        }
    }

    /** Corrections have their own event ID, cite the previous one and preserve the original evidence. */
    public record Change(Event event, UUID corrects, String reason) {
        public Change {
            require(event != null && reason != null);
            if (corrects != null) reason = field(reason);
            else require(reason.isEmpty());
        }

        @Override public String toString() { return "Private submission change"; }
    }

    /** The effective events and full audit history are separate immutable views. */
    public record Timeline(Registration registration, List<Change> history, List<Event> events,
                           Type status, Delivery delivery, int resubmissions, ZonedDateTime deadline,
                           boolean withdrawalRequested) {
        public Timeline {
            history = List.copyOf(history);
            events = List.copyOf(events);
        }

        /** A revision and a withdrawal request do not reserve an additional slot. */
        public boolean occupiesSlot() {
            return status == Type.PLANNED || status.inReview() || status.revision();
        }

        /** Reports only a specific decision that has its own checked evidence. */
        public boolean confirmed(Type decision) {
            return events.stream().anyMatch(event -> event.type() == decision && event.confirmed());
        }

        // A legacy transfer can contain a revision deadline preceding the prior journal's decision.
        Timeline checkedDeadline(ZonedDateTime prior) {
            if (prior == null || deadline == null || !deadline.isBefore(prior)) return this;
            return new Timeline(registration, history, events, status, delivery, resubmissions, null, withdrawalRequested);
        }

        @Override public String toString() { return "Private journal timeline"; }
    }

    /** Counts by journal attempt except for the two distinct-paper totals. */
    public record Statistics(int submissions, int accepted, int rejected, int withdrawn, int pending,
                             int unconfirmed, int acceptedPapers, int publishedPapers) {
        /** Fraction among evidenced decisions. No known decisions means no rate. */
        public OptionalDouble acceptanceRate() {
            return accepted + rejected == 0 ? OptionalDouble.empty()
                    : OptionalDouble.of((double) accepted / (accepted + rejected));
        }
    }

    /** New journal plan or actual submission. Actual historical registrations need no local workflow pass. */
    public Timeline open(Registration registration, Event first) throws IOException {
        require(registration != null && first != null);
        require(first.type() == Type.PLANNED || first.type() == Type.SUBMITTED);
        return file.record(registration.id(), registration, new Change(first, null, ""));
    }

    /** Append a manual entry. Repeating the same event ID and contents is harmless. */
    public Timeline record(UUID id, Event event) throws IOException {
        return file.record(id, null, new Change(event, null, ""));
    }

    /** Revalidate all later events before accepting a correction. */
    public Timeline correct(UUID id, UUID previousEvent, Event replacement, String reason) throws IOException {
        require(previousEvent != null);
        return file.record(id, null, new Change(replacement, previousEvent, reason));
    }

    /** Reconstructed in registration order. */
    public List<Timeline> timelines() throws IOException { return file.read(); }

    /** Corrected state at one instant and the remaining events of that same attempt. */
    public record Attempt(Timeline current, List<Event> deferred) {
        public Attempt { deferred = List.copyOf(deferred); }
        @Override public String toString() { return "Private journal attempt"; }
    }

    /**
     * Read a single archive snapshot in registration order. A future first delivery reserves
     * a plan. At the first future event, defer the rest of that paper, even undated transfers.
     * Full audit history remains available for corrections and never supplies an event date.
     */
    public static List<Attempt> asOf(List<Timeline> history, Instant now) {
        var result = new ArrayList<Attempt>();
        var futurePapers = new HashSet<String>();
        var lastKnown = new HashMap<String, ZonedDateTime>();
        for (var t : history) {
            String paper = t.registration().paperId();
            if (futurePapers.contains(paper)) continue;
            var prior = lastKnown.get(paper);
            var events = t.events();
            int end = 0;
            for (var event : events) {
                if (event.at() != null) {
                    if (event.at().toInstant().isAfter(now)) break;
                    lastKnown.put(paper, event.at());
                }
                end++;
            }
            if (end == events.size()) {
                result.add(new Attempt(t, List.of()));
                continue;
            }
            futurePapers.add(paper);
            var current = end == 0
                    ? new Timeline(t.registration(), t.history(), List.of(), Type.PLANNED,
                            events.getFirst().delivery(), 0, null, false)
                    : evaluate(t.registration(), t.history(), events.subList(0, end)).checkedDeadline(prior);
            result.add(new Attempt(current, events.subList(end, events.size())));
        }
        return List.copyOf(result);
    }

    /** Same key for a manual journal name and a planner name, alias or ISSN. */
    public static String journalKey(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** Count each occupied manual attempt once, including firm plans. */
    public long slots(String journal) throws IOException {
        String key = journalKey(field(journal));
        require(!key.isEmpty());
        return asOf(timelines(), Instant.now()).stream().map(Attempt::current).filter(Timeline::occupiesSlot)
                .filter(t -> journalKey(t.registration().journal()).equals(key)).count();
    }

    /** Current outcomes only. Unconfirmed decisions remain outside both numerator and denominator. */
    public Statistics statistics() throws IOException {
        Instant now = Instant.now();
        int count = 0, accepted = 0, rejected = 0, withdrawn = 0, pending = 0, unconfirmed = 0;
        Set<String> successes = new HashSet<>(), publications = new HashSet<>();
        for (var attempt : asOf(timelines(), now)) {
            var t = attempt.current();
            String paper = t.registration().paperId();
            boolean submitted = false;
            Event decision = null;
            for (Event event : t.events()) {
                switch (event.type()) {
                    case SUBMITTED -> submitted = true;
                    case ACCEPTED, REJECTED, WITHDRAWN -> decision = event;
                    case PUBLISHED -> { if (event.confirmed()) publications.add(paper); }
                    default -> { }
                }
            }
            if (!submitted) continue;
            count++;
            if (decision == null) pending++;
            else if (!decision.confirmed()) unconfirmed++;
            else if (decision.type() == Type.ACCEPTED) {
                accepted++;
                successes.add(paper);
            } else if (decision.type() == Type.REJECTED) rejected++;
            else withdrawn++;
        }
        return new Statistics(count, accepted, rejected, withdrawn, pending, unconfirmed,
                successes.size(), publications.size());
    }

    static Timeline replay(Registration registration, List<Change> changes) {
        require(registration != null && !changes.isEmpty());
        var indices = new LinkedHashMap<UUID, Integer>();
        var events = new ArrayList<Event>();
        for (Change change : changes) {
            Event event = change.event();
            int index;
            if (change.corrects() == null) {
                index = events.size();
                events.add(event);
            } else {
                Integer target = indices.remove(change.corrects());
                require(target != null);
                index = target;
                events.set(index, event);
            }
            indices.put(event.id(), index);
        }
        return evaluate(registration, changes, events);
    }

    private static Timeline evaluate(Registration registration, List<Change> changes, List<Event> events) {
        ZonedDateTime latest = null, deadline = null;
        Type status = null;
        Delivery delivery = null;
        int round = 0;
        boolean withdrawal = false;
        for (Event e : events) {
            if (e.at() != null) {
                require(latest == null || !e.at().isBefore(latest));
                latest = e.at();
            }
            // An undated decision still follows the last dated event on this submission.
            require(e.deadline() == null || latest == null || !e.deadline().isBefore(latest));
            Type type = e.type();
            boolean review = status != null && status.inReview();
            boolean revision = status != null && status.revision();
            boolean active = review || revision;
            switch (type) {
                case PLANNED -> require(status == null);
                case CANCELLED -> require(status == Type.PLANNED);
                case SUBMITTED -> require(status == null || status == Type.PLANNED);
                case EDITORIAL, PEER_REVIEW, MAJOR_REVISION, MINOR_REVISION -> require(review);
                case REPLY -> {
                    require(active || status == Type.ACCEPTED);
                    continue;
                }
                case EXTENSION -> {
                    require(revision && (deadline == null || e.deadline().isAfter(deadline)));
                    deadline = e.deadline();
                    continue;
                }
                case RESUBMITTED -> {
                    require(revision && !withdrawal);
                    round++;
                }
                case WITHDRAWAL_REQUESTED, WITHDRAWAL_DENIED -> {
                    require(active && withdrawal == (type == Type.WITHDRAWAL_DENIED));
                    withdrawal = !withdrawal;
                    continue;
                }
                case WITHDRAWN -> require(active && e.confirmed());
                case ACCEPTED, REJECTED -> require(active);
                case PUBLISHED -> require(status == Type.ACCEPTED);
            }
            if (e.delivery() != null) delivery = e.delivery();
            deadline = e.deadline();
            status = type;
            if (!status.inReview() && !status.revision()) withdrawal = false;
        }
        return new Timeline(registration, changes, events, status, delivery, round, deadline, withdrawal);
    }

    private static String field(String value) {
        require(value != null && !value.isBlank() && value.codePoints().noneMatch(Character::isISOControl));
        return value.strip();
    }

    static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("请核对稿件、投稿事件顺序、日期和证据");
    }
}
