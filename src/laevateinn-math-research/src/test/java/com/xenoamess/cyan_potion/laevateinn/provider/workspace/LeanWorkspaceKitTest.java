package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class LeanWorkspaceKitTest {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String EXE = WINDOWS ? "lean.exe" : "lean";
    private static final String LOCK = "leanprover/lean4:v4.37.1";
    private static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final String PROGRAM = WINDOWS ? "MZ synthetic" : "\177ELF synthetic";
    private final String previous = System.getProperty(ROOT);
    @TempDir Path temp;

    @AfterEach void restore() {
        if (previous == null) System.clearProperty(ROOT);
        else System.setProperty(ROOT, previous);
    }

    private static void module(Path dir, String name) throws IOException {
        for (String suffix : List.of(".olean", ".olean.server", ".olean.private"))
            Files.writeString(dir.resolve(name + suffix), "olean\004\0014.37.1\0" + name);
    }

    private Path fixture() throws IOException {
        Path root = Files.createDirectory(temp.resolve("synthetic lean"));
        Path bin = Files.createDirectory(root.resolve("bin"));
        var exe = Files.writeString(bin.resolve(EXE), PROGRAM);
        if (!WINDOWS) assertTrue(exe.toFile().setExecutable(true, true));
        Path lib = Files.createDirectories(root.resolve("lib/lean"));
        for (String name : List.of("libInit_shared", "libleanshared", "libleanshared_1",
                "libleanshared_2", "libleanshared_3"))
            Files.writeString((WINDOWS ? bin : lib).resolve(name + (WINDOWS ? ".dll" : ".so")), PROGRAM);
        module(lib, "Init");
        module(Files.createDirectory(lib.resolve("Init")), "Prelude");
        System.setProperty(ROOT, root.toString());
        return root;
    }

    private Path workspace() throws IOException {
        return Files.createTempDirectory(temp, "research-");
    }

    @Test void copiesOnlyIndependentModulesAndRuntimeToFreshTools() throws Exception {
        var root = fixture();
        var lib = root.resolve("lib/lean");
        module(lib, "Std");
        module(Files.createDirectories(lib.resolve("Std/Data")), "HashMap");
        for (var file : List.of("auth.json", "bin/settings.toml", "bin/lake", "bin/private.dll",
                "lib/lean/Init/Prelude.lean", "lib/lean/Std/Data/HashMap.ilean", "lib/lean/Std/Data/Token.ir",
                "lib/lean/Init/.env", "lib/lean/Lean.olean"))
            Files.writeString(root.resolve(file), "private");
        var work = workspace();
        LeanWorkspaceKit.install(work, LOCK);
        var tools = work.resolve("tools");
        assertTrue(Files.isExecutable(tools.resolve("bin").resolve(EXE)));
        assertEquals(-1, Files.mismatch(lib.resolve("Std/Data/HashMap.olean.private"),
                tools.resolve("lib/lean/Std/Data/HashMap.olean.private")));
        try (var entries = Files.walk(tools)) {
            var files = entries.filter(Files::isRegularFile).toList();
            assertEquals(6 + 4 * 3, files.size());
            for (var file : files) {
                assertFalse(Files.isSymbolicLink(file));
                assertFalse(Files.isSameFile(file, root.resolve(tools.relativize(file))));
                assertNotEquals("private", Files.readString(file));
            }
        }
        Files.writeString(tools.resolve("bin").resolve(EXE), "edited in sandbox");
        assertEquals(PROGRAM, Files.readString(root.resolve("bin").resolve(EXE)));
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        assertEquals("edited in sandbox", Files.readString(tools.resolve("bin").resolve(EXE)));
    }

    @Test void minimalInitKitWorksWithoutStd() throws Exception {
        var source = fixture();
        var work = workspace();
        LeanWorkspaceKit.install(work, "4.37.1");
        assertTrue(Files.notExists(work.resolve("tools/lib/lean/Std.olean")));
        assertEquals(-1, Files.mismatch(source.resolve("lib/lean/Init/Prelude.olean.server"),
                work.resolve("tools/lib/lean/Init/Prelude.olean.server")));
    }

    @Test void localElanInstallationWithoutLaunchingElanOrFallingBackFromAnInvalidOverride() throws Exception {
        assumeTrue(System.getenv("ELAN_HOME") == null || System.getenv("ELAN_HOME").isBlank());
        String home = System.getProperty("user.home");
        try {
            System.setProperty("user.home", temp.toString());
            var installed = Files.createDirectories(temp.resolve(".elan/toolchains"));
            Files.move(fixture(), installed.resolve("leanprover--lean4---v4.37.1"));
            var work = workspace();
            assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
            System.clearProperty(ROOT);
            LeanWorkspaceKit.install(work, LOCK);
            assertTrue(Files.isExecutable(work.resolve("tools/bin").resolve(EXE)));
        } finally {
            System.setProperty("user.home", home);
        }
    }

    @Test void refusesUnpinnedOrDifferentVersionsElanShimsAndPaperRoots() throws Exception {
        var root = fixture();
        var work = workspace();
        for (var bad : List.of("", "stable", "4.37.0", "4.37.1-rc1", "nightly-2026-12-01"))
            assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, bad));
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(root, LOCK));
        var pin = Files.writeString(root.resolve("lean-toolchain"), "leanprover/lean4:v4.37.0");
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        Files.writeString(pin, LOCK);
        var shim = Files.createFile(root.resolve(WINDOWS ? "bin/elan.exe" : "bin/elan"));
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        Files.delete(shim);
        Files.createFile(root.resolve("paper.json"));
        var refused = assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        assertFalse(refused.getMessage().contains(root.toString()));
        assertTrue(Files.notExists(work.resolve("tools")));
    }

    @Test void rejectsReplacedModuleAndHardLinkedInputs() throws Exception {
        var source = fixture();
        var module = source.resolve("lib/lean/Init/Prelude.olean");
        var work = workspace();
        Files.writeString(module, "olean\004\0014.37.0\0other release");
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        assertTrue(Files.notExists(work.resolve("tools")));
        Files.writeString(module, "olean\004\0014.37.1\0not independent");
        Files.createLink(temp.resolve("alias"), module);
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        assertTrue(Files.notExists(work.resolve("tools")));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void rejectsDirectoryAliases() throws Exception {
        var root = fixture();
        var dir = root.resolve("lib/lean/Init");
        var moved = Files.move(dir, temp.resolve("elsewhere"));
        Files.createSymbolicLink(dir, moved);
        assertThrows(IOException.class, () -> LeanWorkspaceKit.install(workspace(), LOCK));
    }

    @Test void cancellationDoesNotReachInstallation() throws Exception {
        fixture();
        var work = workspace();
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> LeanWorkspaceKit.install(work, LOCK));
        } finally {
            Thread.interrupted();
        }
        assertTrue(Files.notExists(work.resolve("tools")));
    }

    @FunctionalInterface
    private interface Run {
        String run(String command) throws Exception;
    }

    private void checkLean(Path work, Run isolated) throws Exception {
        LeanWorkspaceKit.install(work, LOCK);
        String imports = Files.exists(work.resolve("tools/lib/lean/Std.olean")) ? "Std" : "Init";
        Files.writeString(work.resolve("Probe.lean"), "import " + imports
                + "\n#check Nat.succ\nexample (n : Nat) : n = n := by rfl\n", CREATE_NEW, NOFOLLOW_LINKS);
        assertTrue(isolated.run("lean --version").contains("Lean (version 4.37.1,"));
        assertTrue(isolated.run("lean --root=. Probe.lean").contains("Nat.succ"));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void realLeanInAppContainer() throws Exception {
        try (var isolated = WindowsResearchProcess.create(temp)) {
            checkLean(isolated.workspace(), command -> {
                var result = isolated.run(command, 30000, 4096);
                assertEquals(0, result.exitCode());
                return result.output();
            });
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void realLeanInBubblewrap() throws Exception {
        try (var isolated = LinuxResearchProcess.create(temp)) {
            checkLean(isolated.workspace(), command -> {
                var result = isolated.run(command, 30000, 4096);
                assertEquals(0, result.exitCode());
                return result.output();
            });
        }
    }
}
