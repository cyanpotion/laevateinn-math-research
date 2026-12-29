package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCollectionDraftSwitchTest {
    @TempDir Path root;
    private Path home, profile, target, draft;
    private Notebook source;
    private CollectionMigration.Verified copy;
    private StudioLibraryMark.Mark mark;

    @BeforeEach void copyWithUncommittedNotes() throws IOException {
        home = root.resolve("game");
        profile = root.resolve("player");
        target = root.resolve("copy");
        source = new Notebook(home, profile);
        var paper = source.start(source.topics().add("Paths", "How many edges?").id(), "stable");
        source.saveDraft(paper.id(), "Paths", "A path is connected.");
        draft = source.collection().relativize(paper.directory().resolve("notes.md"));
        Files.writeString(source.collection().resolve(draft), "draft A");
        StudioLibraryMark.save(profile, source.collection(), paper.id(), 1, 0);
        mark = StudioLibraryMark.load(profile, source.collection()).orElseThrow();
        copy = CollectionMigration.preview(source.collection(), target, profile).copy();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEditAfterPreparationInvalidatesTheSwitchOnEitherShelf(boolean editCopy) throws IOException {
        var prepared = StudioCollectionSwitch.prepare(home, profile, source, target, copy);
        Path changed = (editCopy ? target : source.collection()).resolve(draft);
        Path untouched = (editCopy ? source.collection() : target).resolve(draft);
        var timestamp = Files.getLastModifiedTime(changed);
        Files.writeString(changed, "draft B");
        Files.setLastModifiedTime(changed, timestamp);

        assertThrows(IOException.class, () -> prepared.commit(true));
        assertTrue(Preference.COLLECTION.read(profile).isEmpty());
        assertEquals(mark, StudioLibraryMark.load(profile, source.collection()).orElseThrow());
        assertEquals("draft B", Files.readString(changed));
        assertEquals("draft A", Files.readString(untouched));
    }

    @Test void aManualSwitchFlagAloneCannotRebindTheOriginalBookmark() throws IOException {
        var prepared = StudioCollectionSwitch.prepare(home, profile, source, target, null);
        var result = prepared.commit(true);
        assertEquals(target, result.notebook().collection());
        assertEquals(mark, StudioLibraryMark.load(profile, source.collection()).orElseThrow());
        assertThrows(IOException.class, () -> StudioLibraryMark.load(profile, target));
    }
}
