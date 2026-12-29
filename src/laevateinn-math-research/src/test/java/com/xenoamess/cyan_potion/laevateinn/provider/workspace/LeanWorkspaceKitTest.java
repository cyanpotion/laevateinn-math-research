package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.LeanWorkspaceKit.Verifier;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    @Test @EnabledOnOs(OS.WINDOWS)
    void versionAndKernelKitsHaveOnlyTheSelectedRuntimeAndExecutable() throws Exception {
        Path root = fixture();
        for (String name : List.of("libLake_shared.dll", "lake.exe", "leanexport.exe", "leanchecker.exe", "private.dll"))
            Files.writeString(root.resolve("bin").resolve(name), PROGRAM);
        // Version queries and standalone replay do not read modules. A full verifier still checks them.
        Files.writeString(root.resolve("lib/lean/Init.olean"), "bad module");
        for (var kit : List.of(Verifier.LEAN_VERSION, Verifier.LAKE_VERSION, Verifier.REPLAY)) {
            var work = workspace();
            LeanWorkspaceKit.installVerifier(work, root, kit);
            var tools = work.resolve("tools");
            assertTrue(Files.notExists(tools.resolve("lib")));
            var expected = new HashSet<>(Set.of("libInit_shared.dll", "libleanshared.dll", "libleanshared_1.dll",
                    "libleanshared_2.dll", "libleanshared_3.dll"));
            if (kit == Verifier.LEAN_VERSION) expected.add("lean.exe");
            else if (kit == Verifier.REPLAY) expected.addAll(Set.of("leanchecker.exe", "libLake_shared.dll"));
            else expected.addAll(Set.of("lake.exe", "libLake_shared.dll"));
            try (var entries = Files.list(tools.resolve("bin"))) {
                for (var file : entries.toList()) {
                    assertTrue(expected.remove(file.getFileName().toString()));
                    var original = root.resolve(tools.relativize(file));
                    assertEquals(-1, Files.mismatch(original, file));
                    assertFalse(Files.isSameFile(original, file));
                }
            }
            assertTrue(expected.isEmpty());
        }
        var work = workspace();
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root));
        assertTrue(Files.notExists(work.resolve("tools")));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void onlyTheFixedComparisonDriverCanOmitStdAndModuleIr() throws Exception {
        Path root = fixture();
        var lib = root.resolve("lib/lean");
        Files.writeString(root.resolve("bin/libLake_shared.dll"), PROGRAM);
        module(lib, "Std");
        module(Files.createDirectory(lib.resolve("Std")), "Internal");
        for (var name : List.of("Init", "Init/Prelude", "Std", "Std/Internal"))
            Files.writeString(lib.resolve(name + ".ir"), "olean\004\0014.37.1\0" + name);
        for (var name : List.of("Init", "Init/Prelude", "Std/Internal"))
            Files.writeString(lib.resolve(name + ".ir.sig"), "olean\004\0014.37.1\0sig" + name);
        Files.writeString(lib.resolve("Init/Unrelated.ir.sig"), "not part of a module");
        for (var kit : List.of(Verifier.COMPILE, Verifier.EXPORT, Verifier.COMPARE)) {
            var work = workspace();
            LeanWorkspaceKit.installVerifier(work, root, kit);
            var tools = work.resolve("tools");
            assertTrue(Files.isRegularFile(tools.resolve("bin/lean.exe")));
            assertEquals(kit != Verifier.COMPILE, Files.exists(tools.resolve("bin/libLake_shared.dll")));
            for (var suffix : List.of(".olean", ".olean.server", ".olean.private"))
                assertTrue(Files.isRegularFile(tools.resolve("lib/lean/Init/Prelude" + suffix)));
            assertEquals(kit != Verifier.COMPARE, Files.exists(tools.resolve("lib/lean/Init/Prelude.ir")));
            assertEquals(kit != Verifier.COMPARE, Files.exists(tools.resolve("lib/lean/Std")));
            assertEquals(kit != Verifier.COMPARE, Files.exists(tools.resolve("lib/lean/Std/Internal.ir")));
            assertTrue(Files.notExists(tools.resolve("lib/lean/Init/Unrelated.ir.sig")));
            assertTrue(Files.notExists(tools.resolve("lib/lean/Std.ir.sig")));
            for (var name : List.of("Init", "Init/Prelude", "Std/Internal")) {
                var source = lib.resolve(name + ".ir.sig");
                var copy = tools.resolve("lib/lean").resolve(name + ".ir.sig");
                if (kit == Verifier.COMPARE) assertTrue(Files.notExists(copy));
                else {
                    assertEquals(-1, Files.mismatch(source, copy));
                    assertFalse(Files.isSameFile(source, copy));
                }
            }
        }
        Files.writeString(lib.resolve("Init/Prelude.ir"), "bad IR");
        for (var kit : List.of(Verifier.COMPILE, Verifier.EXPORT)) {
            var work = workspace();
            assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root, kit));
            assertTrue(Files.notExists(work.resolve("tools")));
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void moduleCopiesRollBackTogetherAndRetryWithIndependentBuffersAndFiles() throws Exception {
        var root = fixture();
        var lib = root.resolve("lib/lean");
        var dir = Files.createDirectory(lib.resolve("Init/Data"));
        for (var name : List.of("Init", "Init/Prelude"))
            Files.writeString(lib.resolve(name + ".ir"), "olean\004\0014.37.1\0" + name);
        for (int i = 0; i < 16; i++) {
            String name = "Item" + i;
            module(dir, name);
            Files.writeString(dir.resolve(name + ".ir"), "olean\004\0014.37.1\0" + name.repeat(30000));
        }
        var work = workspace();
        var marker = Files.writeString(work.resolve("existing"), "keep");
        var signature = Files.writeString(dir.resolve("Item7.ir.sig"), "olean\004\0014.37.0\0invalid");
        var failure = assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root, Verifier.COMPILE));
        assertFalse(failure.getMessage().contains(root.toString()));
        assertTrue(Files.notExists(work.resolve("tools")));
        assertEquals("keep", Files.readString(marker));

        Files.writeString(signature, "olean\004\0014.37.1\0signature");
        var other = workspace();
        for (Path target : List.of(work, other)) {
            LeanWorkspaceKit.installVerifier(target, root, Verifier.COMPILE);
            var copy = target.resolve("tools/lib/lean");
            try (var paths = Files.walk(lib)) {
                for (var file : paths.filter(Files::isRegularFile).toList()) {
                    Path output = copy.resolve(lib.relativize(file));
                    assertEquals(-1, Files.mismatch(file, output));
                    assertFalse(Files.isSameFile(file, output));
                }
            }
        }
        Files.writeString(work.resolve("tools/lib/lean/Init/Data/Item7.ir"), "edited");
        assertEquals(-1, Files.mismatch(dir.resolve("Item7.ir"), other.resolve("tools/lib/lean/Init/Data/Item7.ir")));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void aNewCommandRechecksTheCurrentDirectoryAndEveryModuleRegion() throws Exception {
        var root = fixture();
        var lib = root.resolve("lib/lean");
        for (String name : List.of("Init", "Init/Prelude"))
            Files.writeString(lib.resolve(name + ".ir"), "olean\004\0014.37.1\0" + name);
        var first = workspace();
        LeanWorkspaceKit.installVerifier(first, root, Verifier.COMPILE);
        Path original = first.resolve("tools/lib/lean/Init/Prelude.olean.private");
        String saved = Files.readString(original);

        var directory = lib.resolve("Init");
        Files.move(directory, temp.resolve("previous"));
        module(Files.createDirectory(directory), "Prelude");
        Files.writeString(directory.resolve("Prelude.ir"), "olean\004\0014.37.1\0new IR");
        var region = Files.writeString(directory.resolve("Prelude.olean.private"), saved + "changed");
        var otherLink = Files.createLink(temp.resolve("other"), region);
        var second = workspace();
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(second, root, Verifier.COMPILE));
        assertTrue(Files.notExists(second.resolve("tools")));
        Files.delete(otherLink);
        LeanWorkspaceKit.installVerifier(second, root, Verifier.COMPILE);
        var fresh = second.resolve("tools/lib/lean/Init/Prelude.olean.private");
        assertEquals(saved, Files.readString(original));
        assertEquals(saved + "changed", Files.readString(fresh));
        assertFalse(Files.isSameFile(fresh, region));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void presentIrSignaturesMustPassTheSameChecksAsModules() throws Exception {
        var root = fixture();
        var lib = root.resolve("lib/lean");
        var work = workspace();
        for (var name : List.of("Init", "Init/Prelude"))
            Files.writeString(lib.resolve(name + ".ir"), "olean\004\0014.37.1\0" + name);
        var signature = Files.writeString(lib.resolve("Init/Prelude.ir.sig"), "olean\004\0014.37.0\0wrong");
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root, Verifier.COMPILE));
        assertTrue(Files.notExists(work.resolve("tools")));
        Files.writeString(signature, "olean\004\0014.37.1\0signature");
        Files.createLink(temp.resolve("alias"), signature);
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root, Verifier.COMPILE));
        assertTrue(Files.notExists(work.resolve("tools")));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void metaImportNeedsThePrivateDependencySignatureInLean4371() throws Exception {
        var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        try (var process = WindowsResearchProcess.create(temp)) {
            var work = process.workspace();
            LeanWorkspaceKit.installVerifier(work, tools, Verifier.COMPILE);
            Files.writeString(work.resolve("Challenge.lean"), """
                    module
                    prelude
                    public section
                    inductive Sample where
                      | demo
                    public def one : Sample := Sample.demo
                    """, CREATE_NEW, NOFOLLOW_LINKS);
            Files.writeString(work.resolve("Solution.lean"), "module\nprelude\nimport Challenge\n", CREATE_NEW, NOFOLLOW_LINKS);
            Files.writeString(work.resolve("Audit.lean"), "module\nprelude\npublic meta import Solution\n", CREATE_NEW, NOFOLLOW_LINKS);
            for (String module : List.of("Challenge", "Solution")) {
                var command = List.of("lean.exe", "-o", module + ".olean", module + ".lean");
                assertEquals(0, process.runVerifier(command, 30000, 4096).exitCode());
            }
            var audit = List.of("lean.exe", "Audit.lean");
            assertEquals(0, process.runVerifier(audit, 30000, 4096).exitCode());
            var signature = work.resolve("Challenge.ir.sig");
            var held = Files.move(signature, work.resolve("held.sig"));
            var without = process.runVerifier(audit, 30000, 4096);
            assertEquals(1, without.exitCode());
            assertTrue(without.output().contains("missing data file for module Challenge"));
            Files.move(held, signature);
            assertEquals(0, process.runVerifier(audit, 30000, 4096).exitCode());
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void probesRejectInvalidRuntimeFilesAndRollBackPartialCopies() throws Exception {
        Path root = fixture();
        Path work = workspace();
        Files.writeString(root.resolve("bin/libLake_shared.dll"), "bad DLL");
        Files.writeString(root.resolve("bin/lake.exe"), PROGRAM);
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root, Verifier.LAKE_VERSION));
        assertTrue(Files.notExists(work.resolve("tools")));
        Files.createLink(temp.resolve("alias"), root.resolve("bin/libleanshared_3.dll"));
        assertThrows(IOException.class, () -> LeanWorkspaceKit.installVerifier(work, root, Verifier.LEAN_VERSION));
        assertTrue(Files.notExists(work.resolve("tools")));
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
