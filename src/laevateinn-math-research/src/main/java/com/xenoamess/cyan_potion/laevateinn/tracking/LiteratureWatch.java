package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchStore.State;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** One offline-first coordinator per profile. No background thread, provider credentials or model calls. */
public final class LiteratureWatch {
    private static final Set<Path> RUNNING = ConcurrentHashMap.newKeySet();
    private static final int LIMIT = 50;
    private final Path profile;
    private final RuleLoader rules;
    private final Clock clock;
    private final WatchStore store;

    public LiteratureWatch(Path profile, Path gameHome, Clock clock) {
        this.profile = profile.toAbsolutePath().normalize();
        this.rules = RuleLoader.selected(gameHome, this.profile);
        this.clock = Objects.requireNonNull(clock);
        this.store = new WatchStore(this.profile);
    }

    public enum Kind { ACTIVE, PUBLISHED }

    /** Only the explicitly approved term may be sent to the index. Rules are local context. */
    public record Query(Kind kind, String term, String source, Instant since, int limit,
                        boolean allowModel, RuleLoader.Snapshot rules) {
        @Override public String toString() { return "Literature query"; }
    }

    /** A lead from an index, never itself an accepted mathematical conclusion or a verified citation. */
    public record Finding(String work, String version, String change, String title, String url) {
        public Finding {
            if (!valid(work, 512) || !valid(version, 128) || !valid(change, 512)
                    || !valid(title, 1024) || !valid(url, 512) || !link(url)) {
                throw new IllegalArgumentException("公开文献条目无效。");
            }
        }

        private static boolean valid(String text, int limit) {
            if (text == null || text.isBlank() || text.length() > limit || !text.equals(text.strip())
                    || text.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE)) return false;
            try {
                OutboundMaterial.check(text, false);
                return true;
            } catch (IOException unsafe) {
                return false;
            }
        }

        private static boolean link(String value) {
            try {
                var uri = URI.create(value);
                return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                        && uri.getUserInfo() == null && uri.getFragment() == null && uri.getQuery() == null;
            } catch (IllegalArgumentException unsafe) {
                return false;
            }
        }

        List<String> identity() { return List.of(work, version, change); }

        @Override public String toString() { return "Public literature lead"; }
    }

    public record Result(List<Finding> findings) {
        public Result {
            findings = List.copyOf(findings);
            if (findings.size() > LIMIT) throw new IllegalArgumentException("本轮文献条目过多。");
        }
    }

    public record Round(int attempted, int succeeded, int failed, int fresh) { }

    @FunctionalInterface
    public interface Service {
        /** Re-check the supplied gate before every outbound request, including retries. */
        Result check(Query query, BooleanSupplier permitted) throws IOException, InterruptedException;
    }

    public WatchSettings settings() throws IOException { return store.read().settings(); }

    public List<WatchTarget> publications() throws IOException {
        return WatchTarget.publications(profile, clock.instant());
    }

    public void save(WatchSettings expected, WatchSettings updated) throws IOException {
        Objects.requireNonNull(updated);
        store.update(state -> {
            if (!state.settings().equals(expected)) throw new IOException("追踪设置已变化，请刷新后再试。");
            if (updated.equals(expected)) return state;
            var items = state.items().stream().map(item -> authorized(updated, item)
                    ? item : item.withoutPending()).toList();
            return new State(Math.incrementExact(state.revision()), updated, items);
        });
    }

    private static boolean authorized(WatchSettings settings, WatchStatus item) {
        return settings.includes(item.target()) && settings.sources().contains(item.source());
    }

    /** Re-check publication evidence before exposing reminders, even without any network check. */
    public List<WatchStatus> status() throws IOException {
        var state = store.read();
        boolean check = state.items().stream().anyMatch(s -> !s.pending().isEmpty()
                && s.target().kind() == Kind.PUBLISHED && authorized(state.settings(), s));
        Set<WatchTarget> published = check ? Set.copyOf(publications()) : Set.of();
        return state.items().stream().map(item -> authorized(state.settings(), item)
                && (item.target().kind() == Kind.ACTIVE || published.contains(item.target()))
                ? item : item.withoutPending()).toList();
    }

    /** A report opened before a fresh result must not clear the new notification. */
    public void acknowledge(List<WatchStatus> seen) throws IOException {
        var shown = new LinkedHashMap<Key, Set<Finding>>();
        for (var item : seen) if (!item.pending().isEmpty()) {
            shown.put(new Key(item.target(), item.source()), Set.copyOf(item.pending()));
        }
        if (shown.isEmpty()) return;
        store.update(state -> {
            var items = state.items().stream().map(s -> {
                var delivered = shown.get(new Key(s.target(), s.source()));
                if (delivered == null) return s;
                var pending = new ArrayList<>(s.pending());
                if (!pending.removeAll(delivered)) return s;
                return new WatchStatus(s.target(), s.source(), s.lastAttempt(), s.lastSuccess(), s.gap(),
                        s.history(), pending);
            }).toList();
            return items.equals(state.items()) ? state : new State(state.revision(), state.settings(), items);
        });
    }

    /** Caller supplies only currently active papers. Neither private drafts nor submission evidence are sent. */
    public Round run(List<WatchTarget> active, boolean now, Service service) throws IOException, InterruptedException {
        return run(active, now, ignored -> true, service);
    }

    /** Re-check this specific paper locally, even if another active paper uses the same public term. */
    public Round run(List<WatchTarget> active, boolean now, Predicate<WatchTarget> eligible, Service service)
            throws IOException, InterruptedException {
        Objects.requireNonNull(eligible);
        Objects.requireNonNull(service);
        if (!RUNNING.add(profile)) return new Round(0, 0, 0, 0);
        try {
            var state = store.read();
            var due = due(state, List.copyOf(active), now);
            if (due.isEmpty()) return new Round(0, 0, 0, 0);
            var policy = watchRules();
            int attempted = 0, succeeded = 0, fresh = 0;
            for (var item : due) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (attempted >= state.settings().budget() || store.read().revision() != state.revision()) break;
                if (!WatchSchedule.due(state.settings(), item.target().kind(), item.lastSuccess(), item.lastAttempt(),
                        clock.instant(), clock.getZone(), now)) continue;
                if (!eligible.test(item.target()) || !confirmed(item)) continue;
                var reservation = reserve(state.revision(), item);
                if (reservation == null) continue;
                var open = new AtomicBoolean(true);
                BooleanSupplier permitted = () -> open.get() && eligible.test(item.target())
                        && allowed(state.revision(), reservation, now) && current(policy);
                Result result;
                try {
                    if (!permitted.getAsBoolean()) {
                        if (!current(policy)) break;
                        continue;
                    }
                    attempted++;
                    result = service.check(new Query(item.target().kind(), item.target().term(), item.source(),
                            item.lastSuccess() == 0 ? null : Instant.ofEpochMilli(item.lastSuccess()),
                            LIMIT, false, policy.snapshot()), permitted);
                } catch (IOException | RuntimeException unavailable) {
                    result = null;
                } finally {
                    open.set(false);
                }
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (!current(policy)) {
                    finish(state.revision(), reservation, null);
                    break;
                }
                if (!eligible.test(item.target()) || !confirmed(item)) continue;
                int count = finish(state.revision(), reservation, result);
                if (count >= 0) {
                    succeeded++;
                    fresh += count;
                }
            }
            return new Round(attempted, succeeded, attempted - succeeded, fresh);
        } finally {
            RUNNING.remove(profile);
        }
    }

    private record Policy(String revision, RuleLoader.Snapshot snapshot) {}

    private Policy watchRules() throws IOException {
        try {
            String revision = rules.selectionRevision();
            var snapshot = rules.snapshot("publication_watch", RuleLoader.Role.COORDINATOR);
            if (!revision.equals(rules.selectionRevision())) throw new IOException();
            return new Policy(revision, snapshot);
        } catch (IOException invalid) {
            throw new IOException("无法核对文献跟踪规范，请检查当前规范来源及核准段落。");
        }
    }

    // Index rate limits can delay dispatch. The bundled rules are frozen for one round.
    // Private excerpts additionally require an unchanged document at each permission check.
    private boolean current(Policy approved) {
        try {
            return approved.snapshot().privateSource() ? approved.equals(watchRules())
                    : approved.revision().equals(rules.selectionRevision());
        } catch (IOException invalid) {
            return false;
        }
    }

    private boolean confirmed(WatchStatus item) throws IOException {
        return item.target().kind() == Kind.ACTIVE || publications().contains(item.target());
    }

    private boolean allowed(long revision, WatchStatus reservation, boolean manual) {
        if (Thread.currentThread().isInterrupted()) return false;
        try {
            var state = store.read();
            int at = index(state.items(), reservation);
            return state.revision() == revision && authorized(state.settings(), reservation)
                    && at >= 0 && sameAttempt(reservation, state.items().get(at))
                    && WatchSchedule.due(state.settings(), reservation.target().kind(), 0, 0,
                    clock.instant(), clock.getZone(), manual) && confirmed(reservation);
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private record Key(WatchTarget target, String source) {}

    // Reading a report during I/O can only remove pending notifications.
    private static boolean sameAttempt(WatchStatus reservation, WatchStatus current) {
        return current.gap().equals(WatchStatus.PENDING) && current.lastAttempt() == reservation.lastAttempt()
                && current.lastSuccess() == reservation.lastSuccess() && current.history().equals(reservation.history());
    }

    private List<WatchStatus> due(State state, List<WatchTarget> active, boolean manual) throws IOException {
        var settings = state.settings();
        var targets = new ArrayList<WatchTarget>();
        for (var target : active) {
            if (target.kind() == Kind.ACTIVE && settings.includes(target)) targets.add(target);
        }
        if (settings.scope() != WatchSettings.Scope.OFF) {
            for (var target : publications()) if (settings.includes(target)) targets.add(target);
        }
        var previous = new LinkedHashMap<Key, WatchStatus>();
        for (var item : state.items()) previous.put(new Key(item.target(), item.source()), item);
        var due = new ArrayList<WatchStatus>();
        Instant now = clock.instant();
        for (var target : targets.stream().distinct().toList()) {
            for (String source : settings.sources().stream().sorted().toList()) {
                if (target.kind() == Kind.ACTIVE && !source.equals("crossref")) continue;
                var item = previous.getOrDefault(new Key(target, source),
                        new WatchStatus(target, source, 0, 0, "", List.of(), List.of()));
                if (WatchSchedule.due(settings, target.kind(), item.lastSuccess(), item.lastAttempt(),
                        now, clock.getZone(), manual)) due.add(item);
            }
        }
        // Never starve later papers when the budget is smaller than the selected scope.
        due.sort(Comparator.comparingLong(WatchStatus::lastAttempt));
        return due;
    }

    private static int index(List<WatchStatus> items, WatchStatus wanted) {
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (item.source().equals(wanted.source()) && item.target().equals(wanted.target())) return i;
        }
        return -1;
    }

    /** Persist the attempt before dispatch. A restart during I/O cannot immediately dispatch it again. */
    private WatchStatus reserve(long revision, WatchStatus previous) throws IOException {
        var reservation = new WatchStatus(previous.target(), previous.source(), clock.millis(), previous.lastSuccess(),
                WatchStatus.PENDING, previous.history(), previous.pending());
        var acquired = new AtomicBoolean();
        store.update(state -> {
            if (state.revision() != revision) return state;
            var items = new ArrayList<>(state.items());
            int at = index(items, previous);
            if (at < 0 && previous.lastAttempt() == 0) items.add(reservation);
            else if (at >= 0 && previous.equals(items.get(at))) items.set(at, reservation);
            else return state;
            acquired.set(true);
            return new State(revision, state.settings(), items);
        });
        return acquired.get() ? reservation : null;
    }

    private int finish(long revision, WatchStatus reservation, Result result) throws IOException {
        var history = new ArrayList<>(reservation.history());
        var known = new HashSet<List<String>>();
        for (var prior : history) known.add(prior.identity());
        var changes = new ArrayList<Finding>();
        if (result != null) {
            for (var finding : result.findings()) {
                if (!known.add(finding.identity())) continue;
                history.add(finding);
                if (reservation.lastSuccess() != 0) changes.add(finding);
            }
        }
        var accepted = new AtomicBoolean();
        store.update(state -> {
            if (state.revision() != revision) return state;
            var items = new ArrayList<>(state.items());
            int at = index(items, reservation);
            if (at < 0 || !sameAttempt(reservation, items.get(at))) return state;
            var pending = new ArrayList<>(items.get(at).pending());
            pending.addAll(changes);
            items.set(at, new WatchStatus(reservation.target(), reservation.source(), reservation.lastAttempt(),
                    result == null ? reservation.lastSuccess() : clock.millis(),
                    result == null ? WatchStatus.FAILED : "", history, pending));
            accepted.set(true);
            return new State(revision, state.settings(), items);
        });
        return result != null && accepted.get() ? changes.size() : -1;
    }
}
