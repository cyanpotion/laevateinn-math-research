package com.xenoamess.cyan_potion.laevateinn.rules;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelectionStore.Entry;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelectionStore.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleSelectionStore.*;
import static org.junit.jupiter.api.Assertions.*;

class RuleSelectionStoreTest {
    private static final String ID = "a1".repeat(32), HASH = "b2".repeat(32);
    private static final String NAME = "docs/私人规范.md";
    private static final Entry ENTRY = new Entry(HASH, "1,3-6");
    @TempDir Path home;

    private Path profile() { return home.resolve("profile"); }
    private Path file() { return profile().resolve("rules/selection.json"); }

    private State choose() throws IOException {
        select(profile(), Files.createDirectory(home.resolve("私人目录")), ID);
        return read(profile());
    }

    @Test void privateApprovalsSurviveReopeningAndAreIsolatedAndImmutable() throws Exception {
        var initial = read(profile());
        assertEquals(new State(null, "", Map.of(), ""), initial);
        assertFalse(Files.exists(file()));
        var selected = choose();
        assertEquals(home.resolve("私人目录"), selected.root());
        assertEquals(ID, selected.identity());
        var edits = new HashMap<>(Map.of(NAME, ENTRY));
        save(profile(), selected, edits);
        edits.clear();
        var saved = read(profile());
        assertNotEquals(selected.revision(), saved.revision());
        assertEquals(Map.of(NAME, ENTRY), saved.approvals());
        assertThrows(UnsupportedOperationException.class, saved.approvals()::clear);
        assertEquals(initial, read(home.resolve("other")));
        for (String value : List.of(ID, HASH, NAME, "私人目录", "1,3-6", saved.revision())) {
            assertFalse((saved.toString() + ENTRY).contains(value));
        }
    }

    @Test void reselectingEvenTheSameDirectoryInvalidatesOldPreviews() throws Exception {
        var first = choose();
        save(profile(), first, Map.of(NAME, ENTRY));
        var accepted = read(profile());
        select(profile(), first.root(), ID);
        var again = read(profile());
        assertTrue(again.approvals().isEmpty());
        assertNotEquals(first.revision(), again.revision());
        assertThrows(IOException.class, () -> save(profile(), first, Map.of(NAME, ENTRY)));
        assertThrows(IOException.class, () -> save(profile(), accepted, accepted.approvals()));
        assertEquals(again, read(profile()));
        select(profile(), null, "");
        var reset = read(profile());
        assertNull(reset.root());
        assertTrue(reset.identity().isEmpty() && reset.approvals().isEmpty() && !reset.revision().isEmpty());
        assertThrows(IOException.class, () -> save(profile(), reset, Map.of(NAME, ENTRY)));
        assertEquals(reset, read(profile()));
    }

    @Test void competingSavesFromOnePreviewHaveExactlyOneWinner() throws Exception {
        var selected = choose();
        var start = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> jobs = Stream.of("one.md", "two.md").map(name -> threads.submit(() -> {
                start.await();
                try {
                    save(profile(), selected, Map.of(name, ENTRY));
                    return true;
                } catch (IOException stale) {
                    return false;
                }
            })).toList();
            start.countDown();
            assertNotEquals(jobs.getFirst().get(), jobs.getLast().get());
            assertEquals(Map.of(jobs.getFirst().get() ? "one.md" : "two.md", ENTRY), read(profile()).approvals());
        }
    }

    @Test void invalidMetadataCannotOverwriteExistingConsent() throws Exception {
        var selected = choose();
        for (String digest : List.of("", " ", "a".repeat(63), HASH.toUpperCase(), "g".repeat(64))) {
            assertThrows(IllegalArgumentException.class, () -> new Entry(digest, "1"));
            assertThrows(IOException.class, () -> select(profile(), selected.root(), digest));
        }
        for (String ranges : List.of("", " ", "0", "01", "-1", "1, 2", "1,", "1--3", "1\n2", "１")) {
            assertThrows(IllegalArgumentException.class, () -> new Entry(HASH, ranges));
        }
        for (String key : List.of("", "/a", "a/", "../a.md", "a/./b", "a//b", "a\\b", "C:/a", "aux.md", "a. ")) {
            assertThrows(IOException.class, () -> save(profile(), selected, Map.of(key, ENTRY)));
        }
        assertThrows(IOException.class, () -> select(profile(), null, ID));
        for (Path root : List.of(Path.of("relative"), home.resolve("../other"), home.getRoot())) {
            assertThrows(IOException.class, () -> select(profile(), root, ID));
        }
        if (java.io.File.separatorChar == '\\') {
            for (Path root : List.of(home.resolve("nul"), home.resolve("trailing."), Path.of("\\\\host\\share\\dir"))) {
                assertThrows(IOException.class, () -> select(profile(), root, ID));
            }
        }
        var error = assertThrows(IllegalArgumentException.class,
                () -> new State(selected.root(), ID, Map.of(), "私人目录"));
        assertFalse(error.getMessage().contains("私人目录"));
        assertEquals(selected, read(profile()));
    }

    @Test void malformedExcerptDigestsCannotFallBackToAWholeFileApproval() throws IOException {
        var selected = choose();
        var approved = new Entry(HASH, "1,3-6", "c3".repeat(32));
        save(profile(), selected, Map.of(NAME, approved));
        assertEquals(approved, read(profile()).approvals().get(NAME));
        var valid = Files.readString(file());
        for (String bad : List.of("null", "1", "\"\"", "\"invalid\"")) {
            Files.writeString(file(), valid.replace("\"" + approved.excerptDigest() + "\"", bad));
            assertThrows(IOException.class, () -> read(profile()));
        }
    }

    @Test void corruptedRecordsFailClosedUntilAnExplicitReturnToPublicRules() throws Exception {
        var selected = choose();
        save(profile(), selected, Map.of(NAME, ENTRY));
        var saved = read(profile());
        var mapper = new ObjectMapper();
        String valid = Files.readString(file());
        var node = (ObjectNode) mapper.readTree(valid);
        var wrongType = node.deepCopy();
        ((ObjectNode) wrongType.path("approvals").path(NAME)).put("ranges", 1);
        for (String bad : List.of("", "私人目录", valid + " {}", valid.replaceFirst("\\{", "{\"root\":null,"),
                node.deepCopy().putNull("root").toString(), node.deepCopy().put("identity", "").toString(),
                node.deepCopy().put("revision", "").toString(), node.deepCopy().put("extra", "私人目录").toString(),
                node.deepCopy().put("root", "relative").toString(), wrongType.toString())) {
            Files.writeString(file(), bad);
            IOException failure = assertThrows(IOException.class, () -> read(profile()));
            assertFalse(failure.getMessage().contains("私人目录"));
            assertNull(failure.getCause());
            assertThrows(IOException.class, () -> save(profile(), saved, Map.of()));
            assertThrows(IOException.class, () -> select(profile(), home, ID));
            assertEquals(bad, Files.readString(file()));
        }
        select(profile(), null, "");
        assertNull(read(profile()).root());
        assertTrue(read(profile()).approvals().isEmpty());
    }
}
