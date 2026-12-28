package com.xenoamess.cyan_potion.laevateinn.provider;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Capability;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Session;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Immutable, ordered adapters for one approved connection. No retry or discovery at dispatch time. */
public final class ResearchRoutes implements AutoCloseable {
    private record Entry(ResearchProvider provider, String label, Set<Capability> features) { }
    private final List<Entry> entries;
    private boolean closed;

    public ResearchRoutes(List<? extends ResearchProvider> approved) {
        if (approved.isEmpty()) throw new IllegalArgumentException("Missing approved research provider");
        var ids = new HashSet<String>();
        entries = approved.stream().map(provider -> {
            String id = provider.id();
            String label = provider.label();
            if (id == null || !id.matches("[a-z][a-z0-9._-]{0,95}") || !ids.add(id)
                    || label == null || label.isBlank() || label.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid or duplicate research provider");
            }
            return new Entry(provider, label, Set.copyOf(provider.capabilities()));
        }).toList();
    }

    public String description() {
        return entries.stream().map(Entry::label).collect(Collectors.joining(" 与 "));
    }

    /** Preview the same pinned adapter as dispatch without opening a session. */
    public Optional<String> label(boolean search) {
        return select(search).map(Entry::label);
    }

    /** The coordinator's workspace stays on its approved adapter, even when another adapter can search. */
    public boolean coordinatorCanSearch() {
        return entries.getFirst().features().contains(Capability.WEB_SEARCH);
    }

    private Optional<Entry> select(boolean search) {
        return entries.stream().filter(entry -> !search || entry.features().contains(Capability.WEB_SEARCH)).findFirst();
    }

    public record Opened(Session session, boolean steerable) implements AutoCloseable {
        public Opened { java.util.Objects.requireNonNull(session); }
        @Override public void close() { session.close(); }
    }

    public synchronized Opened open(Request request) throws IOException {
        if (closed || request.searchMode() == ResearchProvider.WebSearch.OPTIONAL && !coordinatorCanSearch())
            throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        var entry = select(request.search())
                .orElseThrow(() -> new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED));
        boolean steerable = !request.independent() && entry.features().contains(Capability.LIVE_STEER);
        return new Opened(entry.provider().open(request), steerable);
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        RuntimeException failure = null;
        for (var entry : entries) {
            try {
                entry.provider().close();
            } catch (RuntimeException stopped) {
                if (failure == null) failure = stopped;
                else if (failure != stopped) failure.addSuppressed(stopped);
            }
        }
        if (failure != null) throw failure;
    }
}
