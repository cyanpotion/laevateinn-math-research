package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Simulate removable storage by renaming only directories inside a disposable local shelf. */
final class CollectionReconnectTest {
    @TempDir Path root;

    @Test @EnabledOnOs(OS.WINDOWS)
    void aDestinationDirectlyUnderADriveUsesItsVolumeSerial() throws IOException {
        Path drive = root.getRoot();
        assertEquals(Files.getFileStore(drive).getAttribute("volume:vsn"), CollectionMigration.parentKey(drive));
    }

    @Test void aDisconnectedSourceConsumesTheCopyApprovalWithoutRecreatingTheShelf() throws IOException {
        Path source = root.resolve("原库");
        Path profile = root.resolve("玩家");
        Path target = root.resolve("新库");
        var book = new Notebook(root, profile, source);
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable");
        book.saveDraft(paper.id(), "Trees", "A tree has no cycles.");
        Preference.COLLECTION.save(profile, source.toString());
        var plan = CollectionMigration.preview(source, target, profile);
        Path offline = Files.move(source, root.resolve("离线"));
        var denied = assertThrows(IOException.class, plan::copy);
        assertTrue(denied.getMessage().contains("盘符"), denied.getMessage());
        assertFalse(denied.getMessage().contains(root.toString()));
        assertTrue(Files.notExists(source));
        assertTrue(Files.notExists(target));
        Files.move(offline, source);
        assertThrows(IOException.class, plan::copy);
        assertTrue(Files.notExists(target));
        var copy = CollectionMigration.preview(source, target, profile).copy();
        Files.move(source, offline);
        assertThrows(IOException.class, copy::verifyForSwitch);
        assertTrue(Files.notExists(source));
        assertEquals(source.toString(), Preference.COLLECTION.read(profile).orElseThrow());
        Files.createDirectory(source);
        assertEquals(CollectionMigration.CHANGED, assertThrows(IOException.class, copy::verifyForSwitch).getMessage());
        Files.delete(source);
        Files.move(offline, source);
        assertEquals(target, copy.verifyForSwitch());
        assertEquals(book.draft(paper.id(), 1).orElseThrow(),
                new Notebook(root, profile, target).draft(paper.id(), 1).orElseThrow());
    }

    @Test void aReplacementAtTheSameAddressCannotReceiveACopyOrAuthorizeASwitch() throws IOException {
        Path profile = root.resolve("玩家");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Paths", "How many edges?").id(), "stable");
        Path source = book.collection();
        Path drive = Files.createDirectory(root.resolve("移动盘"));
        Path target = drive.resolve("新库");
        var plan = CollectionMigration.preview(source, target, profile);
        Path offline = Files.move(drive, root.resolve("离线"));
        Files.createDirectory(drive);
        assertTrue(assertThrows(IOException.class, plan::copy).getMessage().startsWith(CollectionMigration.CHANGED));
        assertTrue(Files.notExists(target));
        Files.delete(drive);
        Files.move(offline, drive);
        var copy = CollectionMigration.preview(source, target, profile).copy();

        Files.move(drive, offline);
        var denied = assertThrows(IOException.class, copy::verifyForSwitch);
        assertTrue(denied.getMessage().contains("盘符"), denied.getMessage());
        assertTrue(Files.notExists(drive));
        // Even an identical freshly verified duplicate at the old address has a different identity.
        Files.createDirectory(drive);
        var other = CollectionMigration.preview(source, target, profile).copy();
        assertEquals(target, other.verifyForSwitch());
        assertEquals(CollectionMigration.CHANGED, assertThrows(IOException.class, copy::verifyForSwitch).getMessage());
        Path parked = Files.move(drive, root.resolve("另一块盘"));
        Files.move(offline, drive);
        assertEquals(target, copy.verifyForSwitch());
        assertThrows(IOException.class, other::verifyForSwitch);
        assertEquals(paper.id(), new Notebook(root, profile, parked.resolve("新库")).store().list().getFirst().id());
        assertTrue(Preference.COLLECTION.read(profile).isEmpty());
    }
}
