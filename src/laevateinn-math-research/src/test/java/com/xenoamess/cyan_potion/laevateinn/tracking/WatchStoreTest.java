package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Finding;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchStore.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class WatchStoreTest {
    @TempDir Path root;

    private Path profile() { return root.resolve("player"); }
    private Path recordFile() { return profile().resolve("tracking/watch.json"); }

    private static WatchSettings subscription() {
        return new WatchSettings(WatchSettings.Scope.ALL, Set.of(), Set.of(), Map.of(),
                WatchSettings.Cadence.WEEKLY, 7, Set.of("crossref"), 10, 0, 0);
    }

    private static WatchStatus status() {
        var target = WatchTarget.active("paper-1", "Published title");
        var history = List.of(new Finding("work-1", "v1", "citation", "A title", "https://example.org/article"));
        return new WatchStatus(target, "crossref", 30, 20, WatchStatus.FAILED, history, history);
    }

    @Test void absentProfileIsDisabledAndNoOpDoesNotPublishARecord() throws IOException {
        var store = new WatchStore(profile());
        var empty = new State(0, WatchSettings.disabled(), List.of());
        assertEquals(empty, store.read());
        assertFalse(Files.exists(profile()));
        assertEquals(empty, store.update(current -> current));
        assertFalse(Files.exists(recordFile()));
    }

    @Test void restartRetainsHistoryAndStatusChangesLeaveSubscriptionRevisionAlone() throws IOException {
        var store = new WatchStore(profile());
        var items = new ArrayList<>(List.of(status()));
        var saved = store.update(old -> new State(old.revision() + 1, subscription(), items));
        items.clear();
        assertEquals(List.of(status()), saved.items());
        assertThrows(UnsupportedOperationException.class, () -> saved.items().clear());
        var reopened = new WatchStore(profile());
        assertEquals(saved, reopened.read());
        var acknowledged = reopened.update(old -> new State(old.revision(), old.settings(),
                List.of(old.items().getFirst().withoutPending())));
        assertEquals(1, acknowledged.revision());
        assertTrue(acknowledged.items().getFirst().pending().isEmpty());
        assertEquals(saved.items().getFirst().history(), acknowledged.items().getFirst().history());
        var stopped = store.update(old -> new State(old.revision() + 1, WatchSettings.disabled(), old.items()));
        assertEquals(acknowledged.items(), stopped.items());
        assertEquals(stopped, reopened.read());
    }

    @Test void distinctTargetAndSourcePairsMayShareOnePaperAndNoOpKeepsOriginalFile() throws IOException {
        var store = new WatchStore(profile());
        var published = new WatchTarget(LiteratureWatch.Kind.PUBLISHED, "paper-1", "10.1000/article", "Algebra");
        var items = List.of(status(),
                new WatchStatus(published, "crossref", 1, 1, "", List.of(), List.of()),
                new WatchStatus(published, "opencitations", 2, 2, "", List.of(), List.of()));
        var saved = store.update(old -> new State(1, subscription(), items));
        Files.setLastModifiedTime(recordFile(), FileTime.fromMillis(1_600_000_000_000L));
        var prior = Files.getLastModifiedTime(recordFile());
        assertEquals(saved, new WatchStore(profile()).update(old -> old));
        assertEquals(prior, Files.getLastModifiedTime(recordFile()));
    }

    @Test void staleSubscriptionAndAbortedEditCannotOverwriteAnotherWindow() throws IOException {
        var store = new WatchStore(profile());
        var stale = store.read();
        var current = new WatchStore(profile()).update(old -> new State(1, subscription(), old.items()));
        byte[] original = Files.readAllBytes(recordFile());
        assertThrows(IOException.class, () -> store.update(old -> stale));
        assertThrows(IOException.class, () -> store.update(old -> new State(1, stale.settings(), old.items())));
        assertThrows(IOException.class, () -> store.update(old -> new State(3, stale.settings(), old.items())));
        assertThrows(IOException.class, () -> store.update(old ->
                new State(old.revision(), old.settings(), List.of(status(), status().withoutPending()))));
        var conflict = new IOException("stale");
        assertSame(conflict, assertThrows(IOException.class, () -> store.update(old -> {
            assertEquals(current, old);
            throw conflict;
        })));
        assertArrayEquals(original, Files.readAllBytes(recordFile()));
    }

    @Test void malformedRecordsAreNeverDiscardedOrQuoted() throws IOException {
        var store = new WatchStore(profile());
        store.update(old -> new State(1, subscription(), List.of(status())));
        String valid = Files.readString(recordFile());
        String item = new ObjectMapper().writeValueAsString(status());
        for (String invalid : List.of(
                valid + "{}",
                valid.replace("\"schema\":1", "\"schema\":2"),
                valid.replace("\"schema\":1", "\"schema\":1,\"schema\":1"),
                valid.replace("\"revision\":1", "\"revision\":-1"),
                valid.replace("\"revision\":1", "\"revision\":1.5"),
                valid.replace("\"revision\":1", "\"revision\":\"1\""),
                valid.replace("\"revision\":1", "\"revision\":null"),
                valid.replace("\"revision\":1,", ""),
                valid.replace("\"sources\":[\"crossref\"]", "\"sources\":[\"crossref\",\"crossref\"]"),
                valid.replace("\"lastAttempt\":30", "\"lastAttempt\":-1"),
                valid.replace("\"Published title\"", "42"),
                valid.replace(item, item + "," + item.replace("\"lastAttempt\":30", "\"lastAttempt\":31")),
                valid.replace("\"items\":", "\"private-marker\":true,\"items\":"))) {
            assertNotEquals(valid, invalid);
            Files.writeString(recordFile(), invalid);
            var failure = assertThrows(IOException.class, store::read);
            assertFalse(failure.getMessage().contains("private-marker"));
            assertFalse(failure.getMessage().contains("Published title"));
            assertNull(failure.getCause());
            assertThrows(IOException.class, () -> store.update(old -> fail("Invalid state reached the edit")));
            assertEquals(invalid, Files.readString(recordFile()));
        }
    }
}
