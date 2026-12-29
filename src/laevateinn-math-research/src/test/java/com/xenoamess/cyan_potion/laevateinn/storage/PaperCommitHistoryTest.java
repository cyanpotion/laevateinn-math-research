package com.xenoamess.cyan_potion.laevateinn.storage;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PaperCommitHistoryTest {
    private static final String STATE = "research/workflow/state.json";
    private static final byte[] FIRST = "first".getBytes(UTF_8);
    private static final byte[] LAST = "final".getBytes(UTF_8);
    private PaperStore store;
    private Path git;
    private Path branch;

    @BeforeEach void open(@TempDir Path shelf) throws IOException {
        store = new PaperStore(shelf);
        git = store.create("paper", "Trees").directory().resolve(".git");
        branch = git.resolve("refs/heads/master");
    }

    private Path object(String id) {
        return git.resolve("objects").resolve(id.substring(0, 2)).resolve(id.substring(2));
    }

    private String tree() throws IOException {
        try (var in = new InflaterInputStream(Files.newInputStream(object(Files.readString(branch).strip())))) {
            String commit = new String(in.readAllBytes(), UTF_8);
            int start = commit.indexOf("\0tree ") + 6;
            return commit.substring(start, start + 40);
        }
    }

    // Reuse real trees from the isolated paper and avoid spawning one Git process per commit.
    private void append(int repeats, String... trees) throws Exception {
        String parent = Files.readString(branch).strip();
        var sha = MessageDigest.getInstance("SHA-1");
        String identity = "Research Desk <desk@example.invalid> 1700000000 +0000\n";
        for (int n = 0; n < repeats; n++) {
            for (String tree : trees) {
                String body = "tree " + tree + "\nparent " + parent + "\nauthor " + identity
                        + "committer " + identity + "\nSynthetic history\n";
                byte[] data = ("commit " + body.length() + "\0" + body).getBytes(UTF_8);
                parent = HexFormat.of().formatHex(sha.digest(data));
                Path file = object(parent);
                Files.createDirectories(file.getParent());
                try (var out = new DeflaterOutputStream(Files.newOutputStream(file))) {
                    out.write(data);
                }
            }
        }
        Files.writeString(branch, parent + "\n");
    }

    @Test void reachesTheOriginalCheckpointPastEightThousandUnrelatedCommits() throws Exception {
        store.saveEvidence("paper", STATE, FIRST);
        store.saveEvidence("paper", STATE, LAST);
        append(8192, tree());
        var seen = new ArrayList<String>();
        store.checkWorkflowHistory("paper", Optional.of(LAST), bytes -> seen.add(new String(bytes, UTF_8)));
        assertEquals(List.of("first"), seen);
    }

    @Test void checksEveryTransitionBeyondTheFormerSingleAndCumulativeByteLimits() throws Exception {
        int size = (64 << 20) + 1;
        byte[] large = new byte[size];
        large[size - 1] = 42;
        store.saveEvidence("paper", STATE, large);
        String old = tree();
        store.checkWorkflowHistory("paper", Optional.of(large), _ -> fail());
        store.saveEvidence("paper", STATE, LAST);
        append(7, old, tree());
        var seen = new ArrayList<Integer>();
        store.checkWorkflowHistory("paper", Optional.of(LAST), bytes -> {
            if (seen.size() % 2 == 0) {
                assertEquals(size, bytes.length);
                assertEquals(42, bytes[size - 1]);
            } else {
                assertArrayEquals(LAST, bytes);
            }
            seen.add(bytes.length);
        });
        assertEquals(15, seen.size());
        assertTrue(seen.stream().mapToLong(Integer::longValue).sum() > 512L << 20);
    }

    @Test void aMissingIntermediateCheckpointCannotHideAnEarlierBinding() throws Exception {
        String empty = tree();
        store.saveEvidence("paper", STATE, LAST);
        append(1, empty, tree());
        assertThrows(IOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(LAST), _ -> fail()));
    }

    @Test void changedTipOrInterruptionCannotConfirmAPartialHistory() throws IOException {
        store.saveEvidence("paper", STATE, FIRST);
        String older = Files.readString(branch);
        store.saveEvidence("paper", STATE, LAST);
        assertThrows(IOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(FIRST), _ -> fail()));
        try {
            assertThrows(InterruptedIOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(LAST),
                    _ -> Thread.currentThread().interrupt()));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertThrows(IOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(LAST),
                _ -> Files.writeString(branch, older)));
    }

    @Test void rejectsModifiedAndAliasedHistoricalObjectsBeforeVisitingThem() throws Exception {
        store.saveEvidence("paper", STATE, FIRST);
        store.saveEvidence("paper", STATE, LAST);
        var sha = MessageDigest.getInstance("SHA-1");
        String id = HexFormat.of().formatHex(sha.digest("blob 5\0first".getBytes(UTF_8)));
        Path file = object(id);
        Path original = Files.move(file, git.resolve("original"));
        Files.write(file, Files.readAllBytes(original));
        Path link = Files.createLink(git.resolve("alias"), file);
        assertThrows(IOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(LAST), _ -> fail()));
        Files.delete(link);
        Files.write(file, new byte[]{1}, StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(LAST), _ -> fail()));
        for (String bad : List.of("blob 5\0other", "blob 2147483647\0short", "blob 05\0first", "tree 5\0first")) {
            Files.delete(file);
            try (var out = new DeflaterOutputStream(Files.newOutputStream(file))) {
                out.write(bad.getBytes(UTF_8));
            }
            assertThrows(IOException.class, () -> store.checkWorkflowHistory("paper", Optional.of(LAST), _ -> fail()));
        }
    }
}
