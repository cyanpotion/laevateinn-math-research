package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class WatchExclusionTest {
    @TempDir Path root;

    private Path record(Path profile) throws Exception {
        var watch = new LiteratureWatch(profile, Path.of("."), Clock.systemUTC());
        var target = WatchTarget.active("paper", "Unpublished paths in trees");
        watch.save(watch.settings(), new WatchSettings(WatchSettings.Scope.OFF, Set.of(), Set.of(),
                Map.of(target.paperId(), target.term()), WatchSettings.Cadence.CUSTOM, 11, Set.of("crossref"), 2, 0, 0));
        watch.run(List.of(target), true, (query, permitted) -> new LiteratureWatch.Result(List.of()));
        var hit = new LiteratureWatch.Finding("trees", "v1", "Update", "Paths", "https://example.invalid/trees");
        watch.run(List.of(target), true, (query, permitted) -> new LiteratureWatch.Result(List.of(hit)));
        assertEquals(List.of(hit), watch.status().getFirst().pending());
        return profile.resolve("tracking/watch.json");
    }

    @Test void legacyImportOmitsThePlayerRecordAndRenamedCopiesButKeepsTrackingResearch() throws Exception {
        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Path research = Files.createDirectory(paper.resolve("research"));
        Path tracking = Files.createDirectory(research.resolve("Tracking"));
        Files.writeString(tracking.resolve("WATCH.json"), "incomplete");
        Files.writeString(tracking.resolve("results.json"), "{\"scope\":\"ALL\",\"selected\":[]}");
        Files.writeString(research.resolve("watch.json"), "{\"budget\":3,\"quietStart\":0,\"quietEnd\":0}");
        String saved = Files.readString(record(root.resolve("player")));
        // Split the settings signature across the 8 KiB prefix and the following read.
        Files.writeString(research.resolve("notes.txt"), "x".repeat(8190 - saved.indexOf("\"budget\"")) + saved);

        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex", "research/Tracking/results.json", "research/watch.json"),
                candidate.items().stream().map(LegacyPreview.Item::path).sorted().toList());
        var material = LegacyCopy.prepare(workspace, candidate);
        Path history = Files.createDirectory(root.resolve("history"));
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history));
    }

    @Test void migrationChecksLooseRecordsAndOldBlobsWithoutReservingEveryWatchFilename() throws Exception {
        Path profile = root.resolve("player");
        Path original = record(profile);
        byte[] bytes = Files.readAllBytes(original);
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "Count edges.").id(), "stable");
        book.store().saveEvidence(paper.id(), "research/watch.json", "{\"samples\":[2]}".getBytes(UTF_8));
        Path tracking = Files.createDirectories(paper.directory().resolve("research/tracking"));
        Files.writeString(tracking.resolve("observations.csv"), "time,value\n1,3\n");
        Path destination = root.resolve("copy");
        var copy = CollectionMigration.preview(book.collection(), destination, profile).copy();
        assertEquals(destination, copy.verifyForSwitch());

        Path target = root.resolve("blocked");
        Path misplaced = Files.copy(original, tracking.resolve("watch.json"));
        assertPrivate(book, target, profile);
        Files.delete(misplaced);
        book.store().saveEvidence(paper.id(), "research/details.txt", bytes);
        book.store().saveEvidence(paper.id(), "research/details.txt", "corrected".getBytes(UTF_8));
        assertPrivate(book, target, profile);
        assertArrayEquals(bytes, Files.readAllBytes(original));
    }

    private static void assertPrivate(Notebook book, Path target, Path profile) {
        var error = assertThrows(IOException.class, () -> CollectionMigration.preview(book.collection(), target, profile));
        assertEquals(CollectionMigration.PRIVATE, error.getMessage());
        assertTrue(Files.notExists(target));
    }
}
