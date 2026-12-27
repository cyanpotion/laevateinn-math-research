package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.sun.nio.file.ExtendedOpenOption;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery.Issue;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Stop before paper.json is replaced, while the new archive and working files already exist. */
@EnabledOnOs(OS.WINDOWS)
class DraftManifestCrashRecoveryTest {
    private static final String TITLE = "Paths";
    private static final String ORIGINAL = "A path has distinct vertices.";
    private static final String CANDIDATE = "A path with n vertices has n minus one edges.";
    private static final String MARKER = ".local/save-pending.json";
    private static final int INTERRUPTED = 71;

    private static Notebook notebook(Path root) throws IOException {
        return new Notebook(root.resolve("研究室 Læ"), root.resolve("player"));
    }

    @Test @Timeout(120)
    void interruptedManifestReplacementKeepsTheOrphanOutOfHistoryUntilExplicitRecovery(@TempDir Path root)
            throws Exception {
        var book = notebook(root);
        var paper = book.start(book.topics().add(TITLE, "How many edges does a path have?").id(), "stable");
        String id = paper.id();
        book.saveDraft(id, 0, TITLE, ORIGINAL);
        Path repo = paper.directory();
        Path manifest = repo.resolve("paper.json");
        Path marker = repo.resolve(MARKER);
        Path head = repo.resolve(".git/refs/heads/master");
        Path archive = repo.resolve("editions/v001");
        Path orphan = repo.resolve("editions/v002");
        byte[] prior = Files.readAllBytes(manifest);
        String tip = Files.readString(head).strip();

        // Deny only the final rename. The child can still read the manifest and run Git's clean checks.
        try (var held = FileChannel.open(manifest, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE)) {
            child(root, "write", INTERRUPTED);
            assertTrue(held.isOpen());
        }
        assertArrayEquals(prior, Files.readAllBytes(manifest));
        assertArrayEquals(prior, Files.readAllBytes(marker));
        assertEquals(tip, Files.readString(head).strip());
        assertTrue(PaperStore.previousCommitIntact(repo));
        assertFalse(PaperStore.committedDraft(repo));
        Path staged;
        try (var files = Files.list(repo.resolve(".local"))) {
            var drafts = files.filter(p -> p.getFileName().toString().matches("save-.*\\.tmp")).toList();
            assertEquals(1, drafts.size());
            staged = drafts.getFirst();
        }
        byte[] unpublished = Files.readAllBytes(staged);
        assertEquals(2, JSON.readTree(unpublished).path("versions").size());
        String candidate = Files.readString(orphan.resolve("main.tex"));
        assertEquals(CANDIDATE, DraftSource.read(candidate).orElseThrow().body());
        byte[] pdf = Files.readAllBytes(orphan.resolve("main.pdf"));
        assertTrue(pdf.length > 0);

        var reopened = notebook(root);
        var report = CollectionRecovery.inspectPassive(reopened.collection());
        assertEquals(1, report.recognized());
        assertEquals(1, report.intactEditions());
        var issues = report.findings().stream().map(CollectionRecovery.Finding::issue).toList();
        assertTrue(issues.containsAll(List.of(Issue.UNFINISHED_DRAFT, Issue.ORPHAN, Issue.STAGED,
                Issue.WORKING_COPY, Issue.MATCHING_ARCHIVE)), report::chinese);
        assertFalse(issues.contains(Issue.COMMITTED_DRAFT));
        assertEquals(1, reopened.store().open(id).versions().size());
        assertEquals(ORIGINAL, reopened.draft(id, 1).orElseThrow().body());
        assertTrue(reopened.draft(id, 2).isEmpty());
        assertThrows(IOException.class, () -> reopened.draft(id));
        assertThrows(IOException.class, () -> reopened.store().pdf(id, 0));
        assertThrows(IOException.class, () -> reopened.saveDraft(id, 1, TITLE, "Unrelated retry."));
        assertThrows(IOException.class, () -> reopened.store().saveDraft(id, 1, "Unrelated retry.", null));
        assertArrayEquals(prior, Files.readAllBytes(marker));
        assertArrayEquals(prior, Files.readAllBytes(manifest));
        assertArrayEquals(unpublished, Files.readAllBytes(staged));
        assertEquals(tip, Files.readString(head).strip());
        assertEquals(candidate, Files.readString(orphan.resolve("main.tex")));
        assertArrayEquals(pdf, Files.readAllBytes(orphan.resolve("main.pdf")));

        // Model a deliberate manual recovery in the test shelf. Save the candidate outside the
        // collection, restore the working pair and leave the reservation for the next writer.
        Path backup = Files.move(orphan, root.resolve("candidate"));
        Files.move(staged, backup.resolve("manifest.tmp"));
        for (String file : List.of("main.tex", "main.pdf")) {
            Path working = repo.resolve("manuscript").resolve(file);
            assertEquals(-1, Files.mismatch(backup.resolve(file), working));
            Files.copy(archive.resolve(file), working, StandardCopyOption.REPLACE_EXISTING);
        }
        assertTrue(Files.exists(marker));
        child(root, "recover", 0);

        assertTrue(Files.notExists(marker));
        assertArrayEquals(unpublished, Files.readAllBytes(backup.resolve("manifest.tmp")));
        assertEquals(candidate, Files.readString(backup.resolve("main.tex")));
        assertArrayEquals(pdf, Files.readAllBytes(backup.resolve("main.pdf")));
        var recovered = notebook(root);
        assertEquals(ORIGINAL, recovered.draft(id, 1).orElseThrow().body());
        assertEquals(CANDIDATE, recovered.draft(id, 2).orElseThrow().body());
        assertEquals(CANDIDATE, recovered.draft(id).orElseThrow().body());
        assertTrue(recovered.draft(id, 3).isEmpty());
        String next = Files.readString(head).strip();
        assertNotEquals(tip, next);
        String transition = Files.readAllLines(repo.resolve(".git/logs/refs/heads/master")).getLast();
        assertTrue(transition.startsWith(tip + " " + next + " "));
        var finalReport = CollectionRecovery.inspectPassive(recovered.collection());
        assertEquals(2, finalReport.intactEditions());
        assertTrue(finalReport.findings().isEmpty(), finalReport::chinese);
    }

    public static final class Writer {
        public static void main(String[] args) throws Exception {
            assertEquals(Long.parseLong(args[2]), ProcessHandle.current().parent().orElseThrow().pid());
            Path root = Path.of(URI.create(args[0]));
            for (String property : List.of("java.io.tmpdir", "user.home")) {
                assertTrue(Files.isSameFile(root.resolve(args[1]), Path.of(System.getProperty(property))));
            }
            var book = notebook(root);
            var paper = book.store().list().getFirst();
            if ("write".equals(args[1])) {
                var failed = assertThrows(FileSystemException.class,
                        () -> book.saveDraft(paper.id(), 1, TITLE, CANDIDATE));
                assertEquals(paper.directory().resolve("paper.json"), Path.of(failed.getOtherFile()));
                Runtime.getRuntime().halt(INTERRUPTED);
            }
            assertEquals("recover", args[1]);
            assertEquals(ORIGINAL, book.draft(paper.id()).orElseThrow().body());
            var draft = DraftSource.read(Files.readString(root.resolve("candidate/main.tex"))).orElseThrow();
            assertEquals(2, book.saveDraft(paper.id(), 1, draft.title(), draft.body()).versions().size());
        }
    }

    private static void child(Path root, String phase, int expectedExit) throws Exception {
        Path tmp = Files.createDirectory(root.resolve(phase));
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Dpdfbox.fontcache=" + tmp, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", cp, Writer.class.getName(), root.toUri().toASCIIString(),
                phase, Long.toString(ProcessHandle.current().pid()));
        for (String key : List.of("TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE")) {
            command.environment().put(key, tmp.toString());
        }
        Path log = tmp.resolve("writer.log");
        var child = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(50, TimeUnit.SECONDS), phase);
            assertEquals(expectedExit, child.exitValue(), new String(Files.readAllBytes(log), UTF_8));
        } finally {
            if (child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                assertTrue(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS));
            }
        }
    }
}
