package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class AuthorWorkspaceTest {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    @TempDir Path home;
    private final String id = UUID.randomUUID().toString();
    private Path shelf, paper;
    private NetworkProxy proxy;
    private final AtomicBoolean valid = new AtomicBoolean(true);

    @BeforeEach void setup() throws Exception {
        shelf = Files.createDirectory(home.resolve("researches"));
        proxy = new NetworkProxy(Files.createDirectory(home.resolve("profile")));
        paper = home.resolve("research-workspaces/paper-" + id);
    }

    private PaperWorkspace start(String paperId, String version, String input) throws Exception {
        return PaperWorkspace.author(home, shelf, paperId, version, input, "", valid::get, proxy);
    }

    private static ObjectNode args() { return JsonNodeFactory.instance.objectNode(); }

    private static String invoke(PaperWorkspace work, String tool, ObjectNode arguments) throws Exception {
        return work.tools().call(UUID.randomUUID().toString(), tool, arguments);
    }

    private static String shell(PaperWorkspace work, String command, boolean interactive) throws Exception {
        if (!interactive) return invoke(work, "run_shell", args().put("command", command));
        var result = invoke(work, "exec_command", args().put("cmd", command).put("yield_time_ms", 0));
        var out = new StringBuilder();
        while (result.startsWith("session_id=")) {
            var session = result.substring("session_id=".length(), result.indexOf('\n'));
            out.append(result.substring(result.indexOf('\n') + 1));
            result = invoke(work, "write_stdin", args().put("session_id", session)
                    .put("chars", "").putNull("end_input").put("yield_time_ms", 1000));
        }
        return result.lines().findFirst().orElseThrow() + "\n" + out + result.substring(result.indexOf('\n') + 1);
    }

    @Test void aNewTurnKeepsLocalChangesAndOnlyRefreshesItsRequest() throws Exception {
        var initial = new ProofScratch.Draft("challenge", "draft", "[]");
        try (var w = start(id, "v1", "opening")) {
            assertThrows(IOException.class, () -> start(id, "v1", "another writer"));
            assertEquals("opening", Files.readString(paper.resolve("request.txt")));
            w.restoreManuscript("original");
            w.restore(initial);
            w.restoreReference(initial);
            w.restoreReferenceIndex("reference");
            assertTrue(shell(w, "echo keep>note.txt", false).startsWith("exit=0"));
            Files.writeString(paper.resolve("lean/Solution.lean"), "more work");
            Files.writeString(paper.resolve("manuscript/main.tex"), "not submitted");
            valid.set(false);
            assertThrows(IOException.class, w::draft);
        }
        valid.set(true);
        try (var w = start(id, "v1", "next")) {
            w.restoreManuscript("original");
            w.restore(initial);
            w.restoreReference(initial);
            w.restoreReferenceIndex("updated");
            assertEquals("updated", Files.readString(paper.resolve("previous/locations.tsv")));
            assertEquals("more work", w.draft().solution());
            assertEquals("not submitted", w.manuscript().orElseThrow());
            assertEquals("next", Files.readString(paper.resolve("request.txt")));
            assertTrue(shell(w, WINDOWS ? "type note.txt" : "cat note.txt", true).contains("keep"));
            assertFalse(Files.exists(paper.resolve("history")));
            assertNotEquals("saved", invoke(w, "write_file", args().put("path", ".workspace-state/revision").put("content", "v2")));
            assertEquals("v1", Files.readString(paper.resolve(".workspace-state/revision")));
        }
        try (var w = start(id, "v2", "revised")) {
            assertFalse(w.hasManuscript());
            w.restoreManuscript("new edition");
            assertEquals("new edition", w.manuscript().orElseThrow());
            assertEquals("more work", w.draft().solution());
            assertEquals("keep", Files.readString(paper.resolve("note.txt")).strip());
            try (var versions = Files.list(paper.resolve("history"))) {
                assertEquals("not submitted", Files.readString(versions.findFirst().orElseThrow()));
            }
        }
    }

    @Test void unsuccessfulOpenReleasesOnlyItsOwnLock() throws Exception {
        try (var first = start(id, "v1", "first")) {
            var second = UUID.randomUUID().toString();
            try (var other = start(second, "v1", "second")) {
                other.restoreManuscript("other");
                assertFalse(first.hasManuscript());
            }
            assertThrows(IOException.class, () -> start(id, "v1", "third"));
        }
        var request = paper.resolve("request.txt");
        Files.delete(request);
        Files.createDirectory(request);
        assertThrows(IOException.class, () -> start(id, "v1", "fourth"));
        Files.delete(request);
        try (var again = start(id, "v1", "last")) {
            assertEquals("last", Files.readString(request));
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.longAuthor", matches = "true")
    void bothKindsOfAuthorCommandCanRunPastTheOldDeadline() throws Exception {
        String command = WINDOWS ? "powershell.exe -NoProfile -NonInteractive -Command \"Start-Sleep -Seconds 122; Write-Output finished\""
                : "sleep 122 && echo finished";
        try (var single = start(id, "v1", "one");
             var interactive = start(UUID.randomUUID().toString(), "v1", "two");
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> shell(single, command, false));
            var two = pool.submit(() -> shell(interactive, command, true));
            for (var result : java.util.List.of(one, two)) {
                var output = result.get(180, TimeUnit.SECONDS);
                assertTrue(output.startsWith("exit=0") && output.contains("finished"), output);
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void authorUsesExistingToolchainInPlace() throws Exception {
        try (var w = PaperWorkspace.author(home, shelf, id, "v1", "trial", "v4.37.1", valid::get, proxy)) {
            var output = shell(w, "lean --version", false);
            assertTrue(output.startsWith("exit=0\nLean (version 4.37.1,"), output);
            assertFalse(Files.exists(paper.resolve("tools")));
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.authorProxy", matches = "true")
    void curlUsesTheConfiguredLoopbackProxyForBothCommands() throws Exception {
        try (var server = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setSoTimeout(10000);
            proxy.save("127.0.0.1:" + server.getLocalPort());
            try (var w = start(id, "v1", "network")) {
                for (boolean interactive : new boolean[]{false, true}) {
                    var seen = pool.submit(() -> {
                        try (var socket = server.accept()) {
                            socket.setSoTimeout(5000);
                            var in = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), US_ASCII));
                            var line = in.readLine();
                            while (!in.readLine().isEmpty()) { }
                            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nlive".getBytes(US_ASCII));
                            return line;
                        }
                    });
                    String result = shell(w, "curl -q -fsS --max-time 5 http://example.invalid/paper", interactive);
                    assertEquals("exit=0\nlive", result.strip());
                    assertEquals("GET http://example.invalid/paper HTTP/1.1", seen.get());
                }
            }
        }
    }
}
