package com.xenoamess.cyan_potion.laevateinn.staging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;

class StagingReplacementTest {
    private static final String MAIN = "manuscript/main.tex";
    @TempDir Path temp;
    private Path source;
    private Path copies;

    @BeforeEach
    void setup() throws IOException {
        source = Files.createDirectory(temp.resolve("paper"));
        Files.createDirectory(source.resolve("manuscript"));
        Files.writeString(source.resolve(MAIN), "draft");
        copies = Files.createDirectory(temp.resolve("copies"));
    }

    private PaperStaging stage() throws IOException {
        return PaperStaging.prepare(source, copies, Map.of(MAIN, "draft"));
    }

    @Test
    void swappedManuscriptDirectoryCannotBeReviewedOrDiscarded() throws IOException {
        var stage = stage();
        Path folder = stage.directory().resolve("manuscript");
        var review = stage.review();
        Path moved = Files.move(folder, temp.resolve("moved"));
        Files.createDirectory(folder);
        Path replacement = Files.writeString(folder.resolve("main.tex"), "another paper");
        assertAll(() -> assertThrows(IOException.class, stage::review),
                () -> assertThrows(IOException.class, stage::close),
                () -> assertEquals("another paper", Files.readString(replacement)));

        Files.move(folder, temp.resolve("other"));
        Files.move(moved, folder);
        assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        stage.close();
        assertFalse(Files.exists(stage.directory()));
    }

    @Test
    void replacingFilesStillAllowsEditorSavesAndReportsConflictsOnChangedOriginals() throws IOException {
        try (var stage = stage()) {
            Files.move(Files.writeString(temp.resolve("edited"), "proposal"), stage.directory().resolve(MAIN),
                    REPLACE_EXISTING);
            var review = stage.review();
            assertEquals("proposal", stage.verifiedChanges(review).getFirst().proposed());
            Files.move(Files.writeString(temp.resolve("external"), "another paper"), source.resolve(MAIN),
                    REPLACE_EXISTING);
            assertEquals(List.of(MAIN), stage.review().conflicts());
            assertThrows(IOException.class, () -> stage.verifiedChanges(review));
        }
        assertEquals("another paper", Files.readString(source.resolve(MAIN)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"paper.json", ".local/save-pending.json", ".local/evidence-pending.json"})
    void discardStopsAtNestedPaperEvenIfItsManifestWasLost(String name) throws IOException {
        var stage = stage();
        Path nested = Files.createDirectory(stage.directory().resolve("lean"));
        Path marker = nested.resolve(name);
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "recover");
        Path proof = Files.writeString(nested.resolve("Proof.lean"), "previous work");
        assertThrows(IOException.class, stage::review);
        assertThrows(IOException.class, stage::close);
        assertEquals("recover", Files.readString(marker));
        assertEquals("previous work", Files.readString(proof));
        Files.move(nested, temp.resolve("recovered"));
        stage.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"save-pending.json", "evidence-pending.json"})
    void interruptedPaperWithoutManifestCannotHostCopies(String name) throws IOException {
        Path local = Files.createDirectories(temp.resolve("interrupted/.local"));
        Path marker = Files.writeString(local.resolve(name), "recover");
        Path nested = Files.createDirectory(local.resolve("temp"));
        assertThrows(IOException.class, () -> PaperStaging.prepare(source, nested, Map.of(MAIN, "draft")));
        assertEquals("recover", Files.readString(marker));
        try (var entries = Files.list(nested)) {
            assertEquals(0, entries.count());
        }
    }
}
