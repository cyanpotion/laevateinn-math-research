package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the author grant, including persistence across turns, with local synthetic files only. */
class WorkspacePatchTest {
    @TempDir Path home;
    private final String id = UUID.randomUUID().toString();
    private Path root;
    private ResearchTools grant;

    private PaperWorkspace author(BooleanSupplier active) throws Exception {
        var shelf = Files.createDirectories(home.resolve("researches"));
        var route = new NetworkProxy(Files.createDirectories(home.resolve("profile")));
        var workspace = PaperWorkspace.author(home, shelf, id, "v1", "request", "", active, route);
        root = home.resolve("research-workspaces/paper-" + id);
        grant = workspace.authorTools(false);
        return workspace;
    }

    private String call(String tool, ObjectNode args) throws Exception {
        return grant.call(UUID.randomUUID().toString(), tool, args);
    }

    private String patch(String sections) throws Exception {
        return call("apply_patch", JsonNodeFactory.instance.objectNode()
                .put("patch", "*** Begin Patch\n" + sections + "\n*** End Patch"));
    }

    private String write(String name, String value) throws Exception {
        return call("write_file", JsonNodeFactory.instance.objectNode().put("path", name).put("content", value));
    }

    private String read(String name) throws Exception {
        return call("read_file", JsonNodeFactory.instance.objectNode().put("path", name));
    }

    @Test void authorCanOrganizeFilesAndRecoverOriginalsOnTheNextTurn() throws Exception {
        byte[] bytes = {0, -1, 3, 5};
        try (var work = author(() -> true)) {
            assertTrue(grant.definitions().stream().anyMatch(d -> d.name().equals("apply_patch")
                    && d.description().contains("*** Move to:") && d.description().contains("*** Delete File:")
                    && d.description().contains("*** Copy Directory:")));
            assertEquals("saved", write("tools/check.py", "old\r\n"));
            assertEquals("saved", write("packages/lib/notes.md", "v1"));
            assertEquals("old\r\n", read("tools/check.py"));
            assertEquals("v1", read("packages/lib/notes.md"));
            Files.write(root.resolve("plot.bin"), bytes);
            Files.write(root.resolve("remove.bin"), bytes);
            assertEquals("patched", patch("""
                    *** Update File: plot.bin
                    *** Move to: figures/一.bin
                    *** Delete File: remove.bin
                    *** Add File: scripts/README
                    +run
                    *** Update File: tools/check.py
                    *** Move to: scripts/test.py
                    @@
                    -old
                    +new
                    *** Update File: packages/lib/notes.md
                    @@
                    -v1
                    +v2"""));
            assertEquals("new\r\n", read("scripts/test.py"));
            assertEquals("run\n", read("scripts/README"));
            assertEquals("v2", read("packages/lib/notes.md"));
            assertArrayEquals(bytes, Files.readAllBytes(root.resolve("figures/一.bin")));
            for (String removed : List.of("plot.bin", "remove.bin", "tools/check.py"))
                assertTrue(Files.notExists(root.resolve(removed)));
        }
        try (var next = author(() -> true);
             var batches = Files.list(root.resolve("history/patches"))) {
            var snapshots = batches.toList();
            assertEquals(1, snapshots.size());
            var snapshot = snapshots.getFirst();
            String path = root.relativize(snapshot).toString().replace('\\', '/');
            assertEquals("old\r\n", read(path + "/tools/check.py"));
            assertEquals("v1", read(path + "/packages/lib/notes.md"));
            assertArrayEquals(bytes, Files.readAllBytes(snapshot.resolve("plot.bin")));
            assertEquals("patched", patch("*** Copy File: " + path + "/remove.bin\n*** Copy to: remove.bin"));
            assertArrayEquals(bytes, Files.readAllBytes(root.resolve("remove.bin")));
            assertArrayEquals(bytes, Files.readAllBytes(snapshot.resolve("remove.bin")));
            assertNotEquals("saved", write(path + "/remove.bin", "replacement"));
            assertNotEquals("patched", patch("*** Delete File: " + path + "/remove.bin"));
            assertArrayEquals(bytes, Files.readAllBytes(snapshot.resolve("remove.bin")));
        }
    }

    @Test void directoryCopyKeepsLocalSourcesAndFiltersProjectMetadata() throws Exception {
        try (var work = author(() -> true)) {
            Files.createDirectories(root.resolve("materials/figures"));
            var image = Files.write(root.resolve("materials/figures/chart.bin"), new byte[]{1, -1, 0, 4});
            Files.writeString(root.resolve("materials/notes"), "notes");
            Files.createDirectories(root.resolve("materials/.Git"));
            Files.writeString(root.resolve("materials/.Git/config"), "private");
            Files.writeString(root.resolve("materials/.env"), "private");
            assertEquals("patched", patch("*** Copy Directory: materials\n*** Copy to: research/inputs"));
            assertEquals("notes", read("research/inputs/notes"));
            assertEquals(-1, Files.mismatch(image, root.resolve("research/inputs/figures/chart.bin")));
            assertTrue(Files.notExists(root.resolve("research/inputs/.Git")));
            assertTrue(Files.notExists(root.resolve("research/inputs/.env")));
            Files.writeString(root.resolve("materials/notes"), "changed");
            assertNotEquals("patched", patch("*** Copy Directory: materials\n*** Copy to: research/inputs"));
            assertEquals("notes", read("research/inputs/notes"));
            var outside = Files.writeString(home.resolve("external"), "unrelated");
            Files.createLink(root.resolve("materials/alias"), outside);
            assertNotEquals("patched", patch("*** Copy Directory: materials\n*** Copy to: second"));
            assertTrue(Files.notExists(root.resolve("second")));
            assertEquals("unrelated", Files.readString(outside));
        }
    }

    @Test void protectedInputsCannotBeChangedAndMovingADraftCannotBypassValidation() throws Exception {
        try (var work = author(() -> true)) {
            work.restoreReferenceIndex("frozen");
            assertEquals("saved", write("scratch", "private\tnote"));
            for (String name : List.of("request.txt", "previous/locations.tsv", "history/main.tex",
                    ".workspace-state/revision", "tools/.git/config", ".hg/config", "nested/.svn/db",
                    ".env", "accounts/secret", "auth.json", "packages/.author-tmp/x", "../outside")) {
                assertNotEquals("saved", write(name, "bad"), name);
                assertNotEquals("patched", patch("*** Delete File: " + name), name);
                assertNotEquals("patched", patch("*** Update File: scratch\n*** Move to: " + name), name);
            }
            Files.writeString(root.resolve("existing"), "keep");
            for (String target : List.of("lean/Solution.lean", "existing", "request.txt")) {
                assertNotEquals("patched", patch("*** Update File: scratch\n*** Move to: " + target));
                assertNotEquals("patched", patch("*** Copy File: scratch\n*** Copy to: " + target));
            }
            assertEquals("keep", read("existing"));
            assertEquals("request", read("request.txt"));
            assertEquals("frozen", read("previous/locations.tsv"));
            assertEquals("v1", Files.readString(root.resolve(".workspace-state/revision")));
            assertEquals("private\tnote", Files.readString(root.resolve("scratch")));
            assertTrue(Files.notExists(root.resolve("lean")));
            assertTrue(Files.notExists(root.resolve("history")));
        }
    }

    @Test void lateConflictRollsBackOnlyThisBatchAndPreservesTheConcurrentEdit() throws Exception {
        var armed = new AtomicBoolean();
        try (var work = author(() -> {
            if (armed.get() && Files.notExists(root.resolve("source")) && armed.compareAndSet(true, false)) {
                try { Files.writeString(root.resolve("later"), "external change"); }
                catch (IOException error) { throw new AssertionError(error); }
            }
            return true;
        })) {
            Files.writeString(root.resolve("source"), "old");
            Files.writeString(root.resolve("later"), "before");
            Files.writeString(root.resolve("remove"), "untouched");
            armed.set(true);
            assertNotEquals("patched", patch("""
                    *** Delete File: remove
                    *** Update File: source
                    *** Move to: new/folder/renamed
                    *** Update File: later
                    @@
                    -before
                    +after"""));
            assertFalse(armed.get());
            assertEquals("old", read("source"));
            assertEquals("untouched", read("remove"));
            assertEquals("external change", read("later"));
            assertTrue(Files.notExists(root.resolve("new")));
            assertTrue(Files.notExists(root.resolve("history")));
        }
    }

    @Test void revocationAfterRemovalRestoresTheDeletedFileAndKeepsPriorSnapshots() throws Exception {
        var armed = new AtomicBoolean();
        var valid = new AtomicBoolean(true);
        try (var work = author(() -> {
            if (armed.get() && Files.notExists(root.resolve("notes"))) valid.set(false);
            return valid.get();
        })) {
            assertEquals("saved", write("notes", "first"));
            assertEquals("saved", write("notes", "second"));
            armed.set(true);
            assertThrows(IOException.class, () -> patch("*** Delete File: notes"));
            assertEquals("second", Files.readString(root.resolve("notes")));
            try (var batches = Files.list(root.resolve("history/patches"))) {
                var snapshots = batches.toList();
                assertEquals(1, snapshots.size());
                assertEquals("first", Files.readString(snapshots.getFirst().resolve("notes")));
            }
        }
    }
}
