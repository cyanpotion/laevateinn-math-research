package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Cadence;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Scope;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind.PUBLISHED;
import static org.junit.jupiter.api.Assertions.*;

class WatchSettingsTest {
    private static final WatchTarget ACTIVE = WatchTarget.active("paper", "public words");
    private static final WatchTarget JOURNAL = new WatchTarget(PUBLISHED, "paper", "10.1234/math", "Algebra");
    private static final Map<String, String> AUTHORIZED = Map.of(ACTIVE.paperId(), ACTIVE.term());

    private static WatchSettings settings(Scope scope, Set<String> selected, Set<String> paused, Map<String, String> terms) {
        return new WatchSettings(scope, selected, paused, terms, Cadence.WEEKLY, 7, Set.of("crossref"), 10, 0, 0);
    }

    @Test void defaultOffAndExactActiveAuthorizationAreIndependentOfPublicationScope() {
        var off = WatchSettings.disabled();
        assertEquals(settings(Scope.OFF, Set.of(), Set.of(), Map.of()), off);
        assertFalse(off.includes(ACTIVE));
        assertFalse(off.includes(JOURNAL));
        var active = settings(Scope.OFF, Set.of(), Set.of(), AUTHORIZED);
        assertTrue(active.includes(ACTIVE));
        assertFalse(active.includes(WatchTarget.active("paper", "Public words")));
        assertFalse(active.includes(WatchTarget.active("other", ACTIVE.term())));
        assertFalse(active.includes(JOURNAL));
        var all = settings(Scope.ALL, Set.of(), Set.of(), Map.of());
        assertTrue(all.includes(JOURNAL));
        assertFalse(all.includes(ACTIVE));
        var paused = settings(Scope.ALL, Set.of(), Set.of("paper"), AUTHORIZED);
        assertFalse(paused.includes(ACTIVE));
        assertFalse(paused.includes(JOURNAL));
    }

    @Test void paperAndSubjectFiltersNeverMatchAnUnselectedOrMissingValue() {
        var papers = settings(Scope.PAPERS, Set.of("paper"), Set.of(), Map.of());
        var subject = settings(Scope.SUBJECTS, Set.of("Algebra"), Set.of(), Map.of());
        assertTrue(papers.includes(JOURNAL));
        assertTrue(subject.includes(JOURNAL));
        assertFalse(papers.includes(new WatchTarget(PUBLISHED, "second", JOURNAL.term(), "Algebra")));
        assertFalse(subject.includes(new WatchTarget(PUBLISHED, "paper", JOURNAL.term(), "")));
        assertFalse(subject.includes(new WatchTarget(PUBLISHED, "paper", JOURNAL.term(), "Algebraic geometry")));
        assertFalse(settings(Scope.PAPERS, Set.of(), Set.of(), Map.of()).includes(JOURNAL));
    }

    @Test void settingsFreezeTheAuthorizedSnapshotAndProtectLocalDataInDiagnostics() {
        var selected = new HashSet<>(Set.of("paper"));
        var paused = new HashSet<String>();
        var terms = new HashMap<>(AUTHORIZED);
        var sources = new HashSet<>(Set.of("opencitations", "crossref"));
        var snapshot = new WatchSettings(Scope.PAPERS, selected, paused, terms, Cadence.CUSTOM, 365, sources, 100, 23, 0);
        selected.clear();
        paused.add("paper");
        terms.clear();
        sources.clear();
        assertTrue(snapshot.includes(ACTIVE));
        assertTrue(snapshot.includes(JOURNAL));
        assertEquals(2, snapshot.sources().size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.activeTerms().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.selected().clear());
        assertFalse(snapshot.toString().contains("public words"));
        assertFalse(JOURNAL.toString().contains("Algebra"));
    }

    @Test void invalidScopeTermsSourcesAndLimitsAreRejectedAtSaveAndLoadBoundaries() {
        assertThrows(IllegalArgumentException.class, () -> settings(Scope.ALL, Set.of("p"), Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> settings(Scope.OFF, Set.of(), Set.of("../x"), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> settings(Scope.SUBJECTS, Set.of(" "), Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> settings(Scope.PAPERS, Set.of("bad id"), Set.of(), Map.of()));
        for (var term : List.of("https://example.org", "a".repeat(257))) {
            assertThrows(IllegalArgumentException.class, () -> settings(Scope.OFF, Set.of(), Set.of(), Map.of("p", term)));
        }
        for (var source : Set.of(Set.<String>of(), Set.of("unknown"), Set.of("crossref", "third"))) {
            assertThrows(IllegalArgumentException.class, () -> new WatchSettings(Scope.ALL, Set.of(), Set.of(), Map.of(),
                    Cadence.WEEKLY, 7, source, 10, 0, 0));
        }
        for (int[] limits : new int[][]{{0, 1, 0, 0}, {366, 1, 0, 0}, {1, 0, 0, 0},
                {1, 101, 0, 0}, {1, 1, -1, 0}, {1, 1, 0, 24}}) {
            assertThrows(IllegalArgumentException.class, () -> new WatchSettings(Scope.OFF, Set.of(), Set.of(), Map.of(),
                    Cadence.CUSTOM, limits[0], Set.of("crossref"), limits[1], limits[2], limits[3]));
        }
    }
}
