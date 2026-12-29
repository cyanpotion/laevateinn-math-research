package com.xenoamess.cyan_potion.laevateinn.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class DesktopPathsTest {
    @TempDir Path root;

    @Test void automationRequiresTwoExplicitIsolatedDirectories() {
        String descriptor = "run/session.json";
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--session", descriptor));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--headless",
                "--session", descriptor, "--home", "run/game"));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--session", descriptor,
                "--profile", "run/profile"));
        for (String profile : new String[]{"run", "run/../outside", "run2/sibling", "run/game", "run/game/profile",
                "run/session.json", "run/session.json/child"}) {
            assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--session", descriptor,
                    "--home", "run/game", "--profile", profile));
        }
    }

    @Test void automationConfinesBothStoredAndLaterSelections() throws IOException {
        Path run = root.resolve("测试 Lævateinn");
        Path profile = Files.createDirectories(run.resolve("个人档案"));
        Path home = run.resolve("game");
        Path session = run.resolve("session.json");
        Path setting = profile.resolve("collection.txt");
        Path outside = root.resolve("elsewhere");
        Files.writeString(setting, outside.toString());
        assertThrows(IOException.class, () -> DesktopPaths.open(home, profile, session));
        assertFalse(DesktopPaths.automated(profile));
        assertFalse(Files.exists(outside));
        Files.writeString(setting, run.resolve("papers").toString());
        try (var _ = DesktopPaths.open(home, profile, session)) {
            assertTrue(DesktopPaths.automated(profile.resolve(".")));
            assertFalse(DesktopPaths.automated(run.resolve("other-profile")));
            DesktopPaths.checkCollection(home, profile, home.resolve("researches"));
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, profile, outside));
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, profile, profile.resolve("papers")));
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, profile, run));
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, profile, Path.of("relative")));
        }
        assertFalse(DesktopPaths.automated(profile));
        try (var _ = DesktopPaths.open(home, profile, null)) {
            assertFalse(DesktopPaths.automated(profile));
        }
        DesktopPaths.checkCollection(home, profile, outside);
        assertFalse(Files.exists(run.resolve("papers")));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void automationCannotReopenTheDefaultPlayersShelfUnderTheSameParent() throws IOException {
        Path game = root.resolve("demo");
        Path profile = Files.createDirectory(root.resolve("profile"));
        Path descriptor = root.resolve("session.json");
        Path settings = profile.resolve("collection.txt");
        Path personal = Files.createDirectories(root.resolve(".laevateinn/papers"));
        String original = System.setProperty("user.home", root.toString());
        try {
            Files.writeString(settings, personal.toString());
            assertThrows(IOException.class, () -> DesktopPaths.open(game, profile, descriptor));
            Files.writeString(settings, root.resolve("demo-papers").toString());
            try (var _ = DesktopPaths.open(game, profile, descriptor)) {
                assertThrows(IOException.class, () -> DesktopPaths.checkCollection(game, profile, personal));
            }
            DesktopPaths.checkCollection(game, profile, personal);
        } finally {
            System.setProperty("user.home", original);
        }
    }

    @Test void playerDataCannotBecomePackagedResources() throws IOException {
        Path home = root.resolve("game");
        Path profile = root.resolve("profile");
        for (String reserved : new String[]{"src/main/resources", "target/classes", "math_research_public"}) {
            Path folder = home.resolve(reserved);
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, profile, folder));
            assertThrows(IOException.class, () -> DesktopPaths.open(home, folder.resolve("player"), null));
            Path inCheckout = DesktopPaths.DEFAULT_HOME.resolve(reserved).resolve("example");
            assertThrows(IOException.class, () -> DesktopPaths.open(inCheckout, profile, null));
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, profile, inCheckout.toAbsolutePath()));
        }
        DesktopPaths.checkCollection(home, profile, home.resolve("researches"));
        DesktopPaths.checkCollection(home, profile, root.resolve("external/notes"));
    }

    @Test void settingsAreCheckedBeforeLoadingAnExistingDesktopLibrary() throws IOException {
        Path home = root.resolve("game");
        Path profile = Files.createDirectories(root.resolve("profile"));
        Path setting = profile.resolve("collection.txt");
        Files.writeString(setting, home.resolve("target/library").toString());
        assertThrows(IOException.class, () -> DesktopPaths.open(home, profile, null));
        Files.writeString(setting, root.resolve("external").toString());
        try (var _ = DesktopPaths.open(home, profile, null)) {
            DesktopPaths.checkCollection(home, profile, root.resolve("different"));
        }
    }

    @Test void authorFilesCannotBeSelectedAsAShelfEvenThroughAnAlias() throws Exception {
        Path game = root.resolve("game");
        Path player = Files.createDirectory(root.resolve("profile"));
        Path base = game.resolve("research-workspaces");
        Path paper = Files.createDirectories(base.resolve("paper-A"));
        Path notes = Files.writeString(paper.resolve("notes.txt"), "local");
        Path setting = Files.writeString(player.resolve("collection.txt"), paper.toString());
        assertThrows(IOException.class, () -> DesktopPaths.open(game, player, null));
        assertEquals(paper.toString(), Files.readString(setting));
        assertThrows(IOException.class, () -> DesktopPaths.checkCollection(game, player, base));
        Path redirect = root.resolve("alias");
        linkDirectory(redirect, paper);
        try {
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(game, player, redirect.resolve("new")));
        } finally {
            Files.delete(redirect);
        }
        assertEquals("local", Files.readString(notes));
        DesktopPaths.checkCollection(game, player, game.resolve("researches"));
        DesktopPaths.checkCollection(game, player, root.resolve("external/research-workspaces"));
    }

    @Test void redirectedAncestorsAndLinkedPreferencesAreRejected() throws Exception {
        Path run = Files.createDirectories(root.resolve("run"));
        Path outside = Files.createDirectory(root.resolve("other"));
        Path home = run.resolve("game");
        Path player = Files.createDirectory(run.resolve("profile"));
        Path descriptor = run.resolve("session.json");
        Path alias = run.resolve("alias");
        linkDirectory(alias, outside);
        try {
            assertThrows(IOException.class, () -> DesktopPaths.open(alias.resolve("home"), player, descriptor));
            assertThrows(IOException.class, () -> DesktopPaths.open(home, alias.resolve("player"), descriptor));
            Path setting = player.resolve("collection.txt");
            Files.writeString(setting, alias.resolve("papers").toString());
            assertThrows(IOException.class, () -> DesktopPaths.open(home, player, descriptor));
            Files.delete(setting);
            if (java.io.File.separatorChar == '\\') {
                linkDirectory(setting, outside);
            } else {
                Files.createSymbolicLink(setting, Files.writeString(outside.resolve("pref"), run.resolve("papers").toString()));
            }
            try {
                assertThrows(IOException.class, () -> DesktopPaths.open(home, player, descriptor));
                assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, player, run.resolve("papers")));
            } finally {
                Files.delete(setting);
            }
        } finally {
            Files.delete(alias);
        }
        Path resources = Files.createDirectories(home.resolve("src/main/resources"));
        Path redirect = root.resolve("collection");
        linkDirectory(redirect, resources);
        try {
            assertThrows(IOException.class, () -> DesktopPaths.checkCollection(home, player, redirect.resolve("new")));
        } finally {
            Files.delete(redirect);
        }
    }

    private static void linkDirectory(Path link, Path target) throws Exception {
        if (java.io.File.separatorChar == '\\') {
            // Creating a junction in the synthetic run requires no symlink privilege.
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", link.toString(),
                    target.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(link, target);
        }
    }
}
