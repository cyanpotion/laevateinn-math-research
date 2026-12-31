package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class AuthorRestartTest {
    private static final int CRASH = 73;
    private static final String PAPER = "41b490eb-80df-4d56-bb42-afd29c694713";
    private static final String OTHER = "a1480478-b14b-4c74-8e65-bcef5655d804";
    private static final String NOTE = "核对零值情形。\n";
    private static final String BASELINE = "Original baseline.";
    private static final String BODY = "An unfinished argument.\n";
    private static final String CONTINUED = "The zero case follows by reflexivity.\n";
    private static final ProofScratch.Draft PROOF = new ProofScratch.Draft(
            "theorem zero_case : (0 : Nat) = 0 := by sorry\n",
            "theorem zero_case : (0 : Nat) = 0 := by\n  rfl\n",
            "[{\"target\":\"zero_case\"}]\n");

    @Test void abruptExitKeepsWorkForTheNextJvmAndArchivesOnlyTheRevisedPaper(@TempDir Path temp)
            throws Exception {
        Path game = Files.createDirectory(temp.resolve("游戏 目录"));
        Files.createDirectory(game.resolve("researches"));
        Path paper = game.resolve("research-workspaces/paper-" + PAPER);
        Path other = game.resolve("research-workspaces/paper-" + OTHER);

        assertEquals(CRASH, launch(game, "write"));
        assertEquals(BODY, Files.readString(paper.resolve("manuscript/main.tex")));
        assertEquals(NOTE, Files.readString(paper.resolve("notes.txt")));
        var baseline = new Snapshot("patches/manuscript/main.tex", BASELINE);
        assertHistory(paper, baseline);

        assertEquals(0, launch(game, "resume"));
        assertEquals("Second edition.", Files.readString(paper.resolve("manuscript/main.tex")));
        assertEquals("v2", Files.readString(paper.resolve(".workspace-state/revision")));
        assertHistory(paper, baseline, new Snapshot("patches/manuscript/main.tex", BODY),
                new Snapshot("patches/lean/Solution.lean", PROOF.solution()),
                new Snapshot("main.tex", BODY + CONTINUED));
        assertEquals("Other paper.", Files.readString(other.resolve("manuscript/main.tex")));
        assertEquals("Other notes.", Files.readString(other.resolve("notes.txt")));
        assertEquals("unrelated", Files.readString(other.resolve("request.txt")));
        assertTrue(Files.notExists(other.resolve("history")));
    }

    private record Snapshot(String path, String content) {}

    // Overwrites back up the previous file by batch. Only a revision change archives a top-level draft.
    private static void assertHistory(Path paper, Snapshot... expected) throws IOException {
        var remaining = new HashSet<>(List.of(expected));
        Path history = paper.resolve("history");
        try (var paths = Files.walk(history)) {
            for (var file : paths.filter(p -> !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                assertTrue(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS));
                Path relative = history.relativize(file);
                String name = relative.toString().replace('\\', '/');
                if (relative.startsWith("patches") && relative.getNameCount() > 2) {
                    name = "patches/" + relative.subpath(2, relative.getNameCount()).toString().replace('\\', '/');
                } else {
                    assertTrue(name.matches("main-[0-9a-f-]+\\.tex"));
                    name = "main.tex";
                }
                // Reject extra files and mismatched content without printing private text on failure.
                assertTrue(remaining.remove(new Snapshot(name, Files.readString(file))), "Unexpected history entry");
            }
        }
        assertTrue(remaining.isEmpty(), "Missing history entry");
    }

    private static int launch(Path game, String phase) throws Exception {
        Path user = Files.createDirectory(game.getParent().resolve(phase));
        Path scratch = Files.createDirectory(user.resolve("tmp"));
        boolean windows = File.separatorChar == '\\';
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String cp = Arrays.stream(classpath.split(Pattern.quote(File.pathSeparator)))
                .map(part -> Path.of(part).toAbsolutePath().toString()).collect(Collectors.joining(File.pathSeparator));
        var builder = new ProcessBuilder(java.toString(), "--enable-native-access=ALL-UNNAMED",
                "-Djava.io.tmpdir=" + scratch, "-Duser.home=" + user, "-Djava.awt.headless=true",
                Worker.class.getName(), game.toUri().toASCIIString(), phase,
                Long.toString(ProcessHandle.current().pid())).directory(user.toFile());
        var env = builder.environment();
        env.clear();
        if (windows) env.put("SystemRoot", System.getenv("SystemRoot"));
        else env.put("LANG", "C.UTF-8");
        env.put("CLASSPATH", cp);
        for (String name : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA")) env.put(name, user.toString());
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) env.put(name, scratch.toString());
        var child = builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        try {
            assertTrue(child.waitFor(60, TimeUnit.SECONDS), phase);
            return child.exitValue();
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }

    /** Only the child JVM can halt. Neither process starts a shell or uses a model. */
    public static final class Worker {
        public static void main(String[] args) throws Exception {
            assertNotEquals(Long.parseLong(args[2]), ProcessHandle.current().pid());
            Path game = Path.of(URI.create(args[0]));
            if (args[1].equals("write")) {
                try (var other = open(game, OTHER, "v1", "unrelated")) {
                    other.restoreManuscript("Other paper.");
                    write(other, "notes.txt", "Other notes.");
                }
                // Deliberately leave the workspace and file lock open at process termination.
                var first = open(game, PAPER, "v1", "first request");
                first.restoreManuscript(BASELINE);
                write(first, "notes.txt", NOTE);
                write(first, "manuscript/main.tex", BODY);
                write(first, "lean/Challenge.lean", PROOF.challenge());
                write(first, "lean/Solution.lean", PROOF.solution());
                write(first, "lean/claims.json", PROOF.claims());
                Runtime.getRuntime().halt(CRASH);
            }
            assertEquals("resume", args[1]);
            String nextProof = PROOF.solution() + "-- Checked the zero case.\n";
            try (var resumed = open(game, PAPER, "v1", "new request")) {
                resumed.restoreManuscript(BASELINE);
                resumed.restore(new ProofScratch.Draft("old question", "old answer", "[]"));
                assertEquals("new request", read(resumed, "request.txt"));
                assertEquals(NOTE, read(resumed, "notes.txt"));
                assertEquals(PROOF, resumed.draft());
                String body = resumed.manuscript().orElseThrow();
                assertEquals(BODY, body);
                write(resumed, "manuscript/main.tex", body + CONTINUED);
                write(resumed, "lean/Solution.lean", nextProof);
            }
            try (var revised = open(game, PAPER, "v2", "revise")) {
                assertFalse(revised.hasManuscript());
                revised.restoreManuscript("Second edition.");
                assertEquals(NOTE, read(revised, "notes.txt"));
                assertEquals(new ProofScratch.Draft(PROOF.challenge(), nextProof, PROOF.claims()), revised.draft());
            }
            try (var reopened = open(game, PAPER, "v2", "continue")) {
                assertEquals("Second edition.", reopened.manuscript().orElseThrow());
            }
        }

        private static PaperWorkspace open(Path game, String id, String revision, String request) throws Exception {
            return PaperWorkspace.author(game, game.resolve("researches"), id, revision, request, "", () -> true, null);
        }

        private static void write(PaperWorkspace work, String path, String text) throws Exception {
            assertEquals("saved", work.tools().call(UUID.randomUUID().toString(), "write_file",
                    JsonNodeFactory.instance.objectNode().put("path", path).put("content", text)));
        }

        private static String read(PaperWorkspace work, String path) throws Exception {
            return work.tools().call(UUID.randomUUID().toString(), "read_file",
                    JsonNodeFactory.instance.objectNode().put("path", path));
        }
    }
}
