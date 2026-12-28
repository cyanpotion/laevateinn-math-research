package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

final class StudioCollectionSwitchTest {
    @TempDir Path root;

    @Test void shelfKeepsKindsAlignedAndCountsUnreadableCopiesIndividually() throws Exception {
        Path collection = Files.createDirectory(root.resolve("shelf"));
        var book = new Notebook(root.resolve("game"), root.resolve("player"), collection);
        for (String folder : List.of("a", "b", "c", "d", "e", "f")) {
            String id = switch (folder) {
                case "a" -> "reading";
                case "b", "e" -> "duplicate";
                case "f" -> "notes";
                default -> folder;
            };
            Path paper = Files.createDirectory(collection.resolve(folder));
            Files.writeString(paper.resolve("paper.json"), """
                    {"schema":1,"paper_id":"%s","title":"Title","versions":[]}
                    """.formatted(id));
            if (folder.equals("a") || folder.equals("c") || folder.equals("d")) {
                Path workflow = Files.createDirectories(paper.resolve("research/workflow")).resolve("state.json");
                Files.writeString(workflow, folder.equals("d") ? "bad" : """
                        {"id":"reading","imported":true,"origin":null,"run":null}
                        """);
            }
        }
        var shelf = StudioCollectionSwitch.Shelf.read(book);
        assertEquals(List.of(book.store().open("reading"), book.store().open("notes")), shelf.papers());
        assertEquals(List.of(Notebook.Kind.IMPORTED, Notebook.Kind.NOTES), shelf.kinds());
        assertEquals(4, shelf.unavailable());
    }

    private ResearchSession open() throws IOException {
        var room = new ResearchSession(root.resolve("game"), root.resolve("player"), false);
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", "settings")).path("ok").asBoolean());
        return room;
    }

    private static void await(ResearchSession room) throws InterruptedException {
        long start = System.nanoTime();
        while (room.researchInProgress()) {
            assertTrue(System.nanoTime() - start < Duration.ofSeconds(30).toNanos(), () -> room.progress);
            room.tick();
            Thread.sleep(10);
        }
        assertFalse(room.switchingCollection());
    }

    @Test void cancellationBeforeTheNextTickVetoesEvenACompletedPreview() throws Exception {
        Path target = Files.createDirectory(root.resolve("new"));
        try (var room = open()) {
            var original = room.notebook;
            room.beginCollectionSwitch(target, null);
            assertTrue(room.researchInProgress());
            var controls = room.state().path("controls");
            assertEquals(1, controls.size());
            var cancel = controls.get(0);
            assertEquals("cancel", cancel.path("id").asText());
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", cancel.get("x").asInt())
                    .put("y", cancel.get("y").asInt())).path("ok").asBoolean());
            await(room);
            assertSame(original, room.notebook);
            assertTrue(room.message.contains("已取消"), room.message);
            assertTrue(Preference.COLLECTION.read(root.resolve("player")).isEmpty());
        }
    }

    @Test void closingBeforeTheNextTickCannotPublishAPreparedShelf() throws Exception {
        Path target = Files.createDirectory(root.resolve("new"));
        try (var room = open()) {
            room.beginCollectionSwitch(target, null);
            assertTrue(room.switchingCollection());
        }
        assertTrue(Preference.COLLECTION.read(root.resolve("player")).isEmpty());
    }

    @Test void aLockedPreferenceKeepsTheOldShelfAndAllowsRetryAfterUnlock() throws Exception {
        Path target = Files.createDirectory(root.resolve("new"));
        Path profile = root.resolve("player");
        try (var room = open()) {
            var old = room.notebook;
            try (var file = FileChannel.open(profile.resolve(".profile.lock"), CREATE, WRITE);
                 var lock = file.lock()) {
                assertTrue(lock.isValid());
                room.beginCollectionSwitch(target, null);
                await(room);
                assertSame(old, room.notebook);
                assertEquals(old.collection(), room.collection);
                assertTrue(Preference.COLLECTION.read(profile).isEmpty());
            }
            room.beginCollectionSwitch(target, null);
            await(room);
            assertEquals(target, room.collection, room.message);
            assertEquals(target.toString(), Preference.COLLECTION.read(profile).orElseThrow());
        }
    }

    @Test void aSwitchInAnotherWindowInvalidatesThePreparedSelection() throws IOException {
        Path home = root.resolve("game");
        Path profile = root.resolve("player");
        Path other = Files.createDirectory(root.resolve("other"));
        Path target = Files.createDirectory(root.resolve("target"));
        var prepared = StudioCollectionSwitch.prepare(home, profile, new Notebook(home, profile), target, null);
        Preference.COLLECTION.save(profile, other.toString());
        assertThrows(IOException.class, () -> prepared.commit(false));
        assertEquals(other.toString(), Preference.COLLECTION.read(profile).orElseThrow());
    }

    // An overlapping same-JVM file lock throws immediately. Only a second process exercises the wait.
    public static final class HoldPreference {
        public static void main(String[] args) throws Exception {
            Path folder = Path.of(args[0]);
            Path path = folder.resolve(args[1].equals("pool") ? "player/topics/pool.lock" : "player/.profile.lock");
            Files.createDirectories(path.getParent());
            try (var file = FileChannel.open(path, CREATE, WRITE);
                 var lock = file.lock()) {
                if (!lock.isValid()) throw new IOException();
                Files.createFile(folder.resolve("locked"));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (Files.notExists(folder.resolve("release")) && System.nanoTime() < until) Thread.sleep(10);
            }
        }
    }

    private Process hold(String lock) throws Exception {
        var classes = HoldPreference.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + root, "-Duser.home=" + root, "-cp", Path.of(classes).toString(),
                HoldPreference.class.getName(), root.toString(), lock);
        for (String name : java.util.List.of("TEMP", "TMP", "TMPDIR")) builder.environment().put(name, root.toString());
        return builder.start();
    }

    private void waitForLock(Process child) throws InterruptedException {
        long start = System.nanoTime();
        while (Files.notExists(root.resolve("locked"))) {
            assertTrue(child.isAlive() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(15));
            Thread.sleep(10);
        }
    }

    @Test void aCancelledPreviewFinishesBeforeAnotherProcessReleasesTheTopicLock() throws Exception {
        Path target = Files.createDirectory(root.resolve("new"));
        try (var room = open()) {
            var original = room.notebook;
            var child = hold("pool");
            try {
                waitForLock(child);
                room.beginCollectionSwitch(target, null);
                Thread.sleep(200);
                room.tick();
                assertTrue(room.switchingCollection());
                assertFalse(room.committingCollection());
                var cancel = room.state().path("controls").get(0);
                assertEquals("cancel", cancel.path("id").asText());
                assertTimeout(Duration.ofSeconds(5), () -> {
                    assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", cancel.get("x").asInt())
                            .put("y", cancel.get("y").asInt())).path("ok").asBoolean());
                    await(room);
                });
                assertTrue(child.isAlive());
                assertSame(original, room.notebook);
                assertTrue(room.message.contains("已取消"), room.message);
                assertTrue(Preference.COLLECTION.read(root.resolve("player")).isEmpty());
            } finally {
                Files.createFile(root.resolve("release"));
                if (!child.waitFor(5, TimeUnit.SECONDS)) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test void aDriveLostWhileWaitingForTheProfileLockCannotBecomeTheNextShelf() throws Exception {
        Path target = Files.createDirectory(root.resolve("new"));
        Path profile = root.resolve("player");
        try (var room = open()) {
            var old = room.notebook;
            var child = hold("profile");
            try {
                waitForLock(child);
                room.beginCollectionSwitch(target, null);
                while (!room.committingCollection()) {
                    room.tick();
                    assertTrue(child.isAlive() && room.researchInProgress());
                    Thread.sleep(10);
                }
                // The UI remains available, but cancellation cannot race the preference write.
                assertTrue(room.state().path("controls").isEmpty());
                assertTrue(room.state().path("busy").asBoolean());
                assertSame(old, room.notebook);
                assertTrue(Preference.COLLECTION.read(profile).isEmpty());
                Files.move(target, root.resolve("offline"));
                Files.createDirectory(target);
                Files.createFile(root.resolve("release"));
                assertTrue(child.waitFor(10, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
                await(room);
                assertSame(old, room.notebook);
                assertTrue(Preference.COLLECTION.read(profile).isEmpty());
            } finally {
                if (child.isAlive()) assertTrue(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test void switchingRequiresTheSameDirectoriesAtCommitAndManualRecoveryCanLeaveAnOfflineShelf()
            throws Exception {
        Path profile = root.resolve("player");
        Path home = root.resolve("game");
        var source = new Notebook(home, profile);
        var paper = source.start(source.topics().add("Path", "How long?").id(), "stable");
        Path target = root.resolve("copy");
        var copy = CollectionMigration.preview(source.collection(), target, profile).copy();
        var prepared = StudioCollectionSwitch.prepare(home, profile, source, target, copy);
        Path other = Files.move(target, root.resolve("moved"));
        Files.createDirectory(target);
        assertThrows(IOException.class, () -> prepared.commit(true));
        assertTrue(Preference.COLLECTION.read(profile).isEmpty());
        Files.delete(target);
        Files.move(other, target);
        Files.move(source.collection(), root.resolve("offline"));
        assertThrows(IOException.class, () -> prepared.commit(true));
        assertTrue(Preference.COLLECTION.read(profile).isEmpty());
        try (var room = open()) {
            room.beginCollectionSwitch(target, null);
            await(room);
            assertEquals(target, room.collection, room.message);
            assertEquals(paper.id(), room.papers.getFirst().id());
            assertTrue(Files.notExists(source.collection()));
        }
    }
}
