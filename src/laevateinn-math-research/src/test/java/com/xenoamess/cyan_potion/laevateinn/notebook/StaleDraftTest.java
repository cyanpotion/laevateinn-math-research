package com.xenoamess.cyan_potion.laevateinn.notebook;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class StaleDraftTest {
    @TempDir Path home;

    private Notebook window() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    @Test
    void staleEditorCannotReplaceCurrentFilesOrAppendAnEdition() throws IOException {
        var a = window();
        var b = window();
        String id = a.start(a.topics().add("Bounds", "Is the estimate sharp?").id(), "").id();
        int base = a.saveDraft(id, 0, "Original", "First notes").versions().size();
        var original = a.draft(id).orElseThrow();
        var second = b.saveDraft(id, base, "Revised", "New argument");
        var root = second.directory();
        String head = Files.readString(root.resolve(".git/refs/heads/master"));
        byte[] manifest = Files.readAllBytes(root.resolve("paper.json"));
        byte[] pdf = Files.readAllBytes(b.store().pdf(id, 2).orElseThrow());

        assertThrows(IOException.class, () -> a.saveDraft(id, base, original.title(), original.body() + " edited"));
        assertThrows(IOException.class, () -> a.saveDraft(id, 0, "Wrong", "Old blank editor"));
        assertThrows(IOException.class, () -> a.saveDraft(id, 3, "Wrong", "Future edition"));
        assertThrows(IOException.class, () -> a.saveDraft(id, -1, "Wrong", "No bypass"));
        assertEquals(head, Files.readString(root.resolve(".git/refs/heads/master")));
        assertArrayEquals(manifest, Files.readAllBytes(root.resolve("paper.json")));
        assertArrayEquals(pdf, Files.readAllBytes(a.store().pdf(id, 0).orElseThrow()));
        assertEquals(new Notebook.Draft("Revised", "New argument"), a.draft(id).orElseThrow());
        assertEquals(a.store().readVersion(id, 2), a.store().readDraft(id));
        assertFalse(Files.exists(root.resolve("editions/v003")));

        int reloaded = a.store().open(id).versions().size();
        assertEquals(2, reloaded);
        assertEquals(3, a.saveDraft(id, reloaded, "Merged", "Both arguments").versions().size());
    }

    @Test
    void independentFirstDraftWritersCannotBothSucceed() throws Exception {
        var a = window();
        var b = window();
        String id = a.start(a.topics().add("Question", "What is the range?").id(), "").id();
        var start = new CyclicBarrier(2);
        try (var writers = Executors.newFixedThreadPool(2)) {
            var first = writers.submit(() -> attempt(a, start, id, "First window"));
            var second = writers.submit(() -> attempt(b, start, id, "Second window"));
            boolean aSaved = first.get(45, TimeUnit.SECONDS);
            boolean bSaved = second.get(45, TimeUnit.SECONDS);
            assertNotEquals(aSaved, bSaved);
            assertEquals(1, a.store().open(id).versions().size());
            assertEquals(aSaved ? "First window" : "Second window", b.draft(id).orElseThrow().body());
            assertEquals(a.store().readVersion(id, 1), b.store().readDraft(id));
        }
    }

    private static boolean attempt(Notebook window, CyclicBarrier start, String id, String body) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            window.saveDraft(id, 0, "Notes", body);
            return true;
        } catch (IOException conflict) {
            return false;
        }
    }
}
