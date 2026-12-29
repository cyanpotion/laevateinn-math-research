package com.xenoamess.cyan_potion.laevateinn.lean;

import com.xenoamess.cyan_potion.laevateinn.lean.NativeLeanInventory.Version;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class NativeLeanInventoryTest {
    @TempDir Path home;
    private static final String LOCK = "leanprover/lean4:v4.88.1";

    private Path tools(String name) throws IOException {
        Path root = home.resolve(name);
        Files.createDirectories(root.resolve("bin"));
        Files.createDirectories(root.resolve("lib/lean"));
        for (String namePart : List.of("lean", "lake", "leanexport", "leanchecker")) {
            // No valid executable is needed for a metadata-only check.
            Files.writeString(root.resolve("bin/" + namePart + ".exe"), "synthetic metadata");
        }
        return root;
    }

    private static Path module(Path root, String name) throws IOException {
        var base = root.resolve("lib/lean").resolve(name);
        Files.createDirectories(base.getParent());
        Files.writeString(base.resolveSibling(base.getFileName() + ".olean"), "synthetic module");
        Files.writeString(base.resolveSibling(base.getFileName() + ".ir"), "synthetic IR");
        return Files.writeString(base.resolveSibling(base.getFileName() + ".ir.sig"), "synthetic signature");
    }

    private NativeLeanInventory preparation(Path root) {
        var pin = LeanToolchains.local("4.37.1", root);
        return NativeLeanInventory.discover(home.resolve("shelf/paper"), pin, pin, null, "");
    }

    @Test void preparationReportsMissingTransitiveIrWithoutBlockingOrdinaryProofs() throws IOException {
        Path root = tools("PRIVATE");
        module(root, "Init");
        var signature = module(root, "Init/Data/PrivateDependency");
        assertFalse(preparation(root).incompleteModuleFiles());
        Files.delete(signature);
        var report = preparation(root);
        assertTrue(report.filesPresent());
        assertTrue(report.incompleteModuleFiles());
        for (String message : List.of("module", ".ir.sig", "完整解压官方 Lean 4.37.1 Windows", "lib 下的 lean", "未运行程序"))
            assertTrue(report.summary().contains(message));
        for (String detail : List.of("PRIVATE", "/", "\\", "通过")) assertFalse(report.summary().contains(detail));
        assertFalse(report.toString().contains("PRIVATE"));
        assertTrue(Files.notExists(signature));
        assertTrue(NativeLeanInventory.inspect(root, "4.37.1").filesPresent());
        var other = LeanToolchains.local(LOCK, root);
        assertFalse(NativeLeanInventory.discover(home.resolve("shelf/paper"), other, other, null, "")
                .summary().contains(".ir.sig"));
        Files.writeString(signature, "restored");
        assertFalse(preparation(root).summary().contains(".ir.sig"));
    }

    @Test void optionalStdMustHaveItsOwnReadablePairsWhenInstalled() throws IOException {
        var root = tools("elan/toolchains/leanprover--lean4---v4.37.1");
        module(root, "Init");
        module(root, "Init/Prelude");
        assertFalse(preparation(root).incompleteModuleFiles());
        var top = module(root, "Std");
        var signature = module(root, "Std/Internal");
        assertFalse(preparation(root).incompleteModuleFiles());
        Files.writeString(top, "");
        assertTrue(preparation(root).incompleteModuleFiles());
        Files.writeString(top, "restored");
        var alias = Files.createLink(home.resolve("alias"), signature);
        var pin = LeanToolchains.choose("4.37.1");
        assertTrue(NativeLeanInventory.discover(home.resolve("shelf/paper"), pin, pin, home.resolve("elan"), "")
                .incompleteModuleFiles());
        Files.delete(alias);
        Files.delete(signature.resolveSibling("Internal.ir"));
        assertTrue(NativeLeanInventory.discover(home.resolve("shelf/paper"), pin, pin, null,
                root.resolve("bin").toString()).incompleteModuleFiles());
    }

    @Test void officialDirectoryNamesAndIndependentMarkersDoNotProveTheBinaryVersion() throws IOException {
        Path root = tools("PRIVATE/lean-4.88.1-windows");
        var report = NativeLeanInventory.inspect(root, LOCK);
        assertTrue(report.filesPresent());
        assertEquals(Version.LABEL_MATCH, report.version());
        assertTrue(report.summary().contains("实际版本和编译能力未核实"));
        assertFalse(Files.exists(root.resolve("lean-toolchain")));
        assertEquals(Version.CONFLICT, NativeLeanInventory.inspect(root, "4.88.1-rc1").version());
        var marker = root.resolve("lean-toolchain");
        Files.writeString(marker, "4.88.1-rc2");
        assertEquals(Version.CONFLICT, NativeLeanInventory.inspect(root, LOCK).version());
        Files.writeString(marker, "PRIVATE");
        var invalid = NativeLeanInventory.inspect(root, LOCK);
        assertEquals(Version.UNREADABLE, invalid.version());
        assertFalse(invalid.summary().contains("PRIVATE"));
        assertFalse(invalid.toString().contains(home.toString()));
        assertEquals("PRIVATE", Files.readString(marker));
        assertThrows(IllegalArgumentException.class, () -> NativeLeanInventory.inspect(root, "stable"));
    }

    @Test void customWindowsFolderNamesDoNotOverrideExplicitVersionChecks() throws IOException {
        Path root = tools("lean-local-windows");
        var report = NativeLeanInventory.inspect(root, LOCK);
        assertTrue(report.filesPresent());
        assertEquals(Version.UNMARKED, report.version());
        Files.writeString(root.resolve("lean-toolchain"), LOCK + "-rc1");
        assertEquals(Version.CONFLICT, NativeLeanInventory.inspect(root, LOCK).version());
        assertEquals(Version.UNREADABLE, NativeLeanInventory.inspect(tools("lean-4.bad-windows"), LOCK).version());
    }

    @Test void emptyLibDoesNotSatisfyTheReplayLibraryRequirement() throws IOException {
        Path root = tools("lean-local");
        Path library = root.resolve("lib/lean");
        Files.delete(library);
        assertTrue(Files.isDirectory(root.resolve("lib")));
        var report = NativeLeanInventory.inspect(root, LOCK);
        assertTrue(report.lean() && report.lake() && report.leanexport() && report.leanchecker());
        assertFalse(report.lib());
        assertFalse(report.filesPresent());
        assertTrue(report.summary().contains("lib 下的 lean 目录"));
        Files.writeString(library, "stub");
        assertFalse(NativeLeanInventory.inspect(root, LOCK).filesPresent());
    }

    @Test void incompleteAndAliasedFilesCannotBeCountedAsAnInstallation() throws IOException {
        Path root = tools("PRIVATE generic");
        assertEquals(Version.UNMARKED, NativeLeanInventory.inspect(root, LOCK).version());
        Files.writeString(root.resolve("bin/lean.exe"), "");
        Files.delete(root.resolve("bin/leanchecker.exe"));
        Files.delete(root.resolve("lib/lean"));
        Files.delete(root.resolve("lib"));
        Files.createDirectory(root.resolve("bin/leanchecker.exe"));
        var report = NativeLeanInventory.inspect(root, LOCK);
        assertFalse(report.filesPresent());
        assertTrue(report.lake() && report.leanexport());
        assertFalse(report.lean() || report.leanchecker() || report.lib());
        for (String missing : List.of("lean.exe", "leanchecker.exe", "lib")) {
            assertTrue(report.summary().contains(missing));
        }
        var absent = NativeLeanInventory.inspect(home.resolve("PRIVATE-absent"), LOCK);
        assertEquals(Version.NOT_FOUND, absent.version());
        assertFalse(absent.filesPresent());
        assertFalse(Files.exists(home.resolve("PRIVATE-absent")));
        assertFalse(NativeLeanInventory.inspect(Path.of("relative"), LOCK).filesPresent());
        assertFalse(NativeLeanInventory.inspect(root.resolve("../PRIVATE generic"), LOCK).filesPresent());
    }

    @Test void hardLinkedToolsAndPinsAreNotTrusted() throws IOException {
        Path root = tools("PRIVATE");
        Files.createLink(home.resolve("alias"), root.resolve("bin/lean.exe"));
        Files.createLink(root.resolve("lean-toolchain"), Files.writeString(home.resolve("pin"), LOCK));
        var report = NativeLeanInventory.inspect(root, LOCK);
        assertFalse(report.lean());
        assertFalse(report.filesPresent());
        assertEquals(Version.UNREADABLE, report.version());
    }

    @Test void thePaperLockChoosesOneWholeToolchainAndAnExplicitConflictIsVisible() throws IOException {
        Path paper = home.resolve("shelf/paper-x");
        Path elan = home.resolve("elan");
        var exact = LeanToolchains.choose(LOCK);
        Path selected = tools("elan/toolchains/leanprover--lean4---v4.88.1");
        Files.delete(selected.resolve("bin/leanexport.exe"));
        Path other = tools("PRIVATE/manual");
        Files.writeString(other.resolve("lean-toolchain"), "4.90.0");
        String path = other.resolve("bin").toString();
        var preferred = NativeLeanInventory.discover(paper, LeanToolchains.local("4.90.0", other), exact, elan, path);
        assertEquals(Version.LABEL_MATCH, preferred.version());
        assertFalse(preferred.leanexport());
        assertFalse(preferred.filesPresent());
        var explicit = NativeLeanInventory.discover(paper, LeanToolchains.local(LOCK, other), exact, elan, path);
        assertEquals(Version.CONFLICT, explicit.version());
        assertTrue(explicit.filesPresent());
        assertFalse(explicit.summary().contains("PRIVATE"));
    }

    @Test void aPathEntryMustBeAnIndependentLocalBinOutsideThePaperCollection() throws IOException {
        Path project = tools("shelf/paper-x");
        Path proxies = tools("proxy");
        Files.writeString(proxies.resolve("bin/elan.exe"), "proxy");
        Path missing = home.resolve("no-elan");
        String rejected = String.join(File.pathSeparator, ".", "\\\\server\\PRIVATE\\bin",
                project.resolve("bin").toString(), proxies.resolve("bin").toString());
        var pin = LeanToolchains.choose(LOCK);
        assertFalse(NativeLeanInventory.discover(project, pin, pin, missing, rejected).filesPresent());
        assertFalse(NativeLeanInventory.discover(project, LeanToolchains.local(LOCK, project), pin, missing, "").filesPresent());
        var genuine = tools("offline/lean-4.88.1-windows");
        String path = rejected + File.pathSeparator + genuine.resolve("bin");
        var discovered = NativeLeanInventory.discover(project, pin, pin, missing, path);
        assertTrue(discovered.filesPresent());
        assertEquals(Version.LABEL_MATCH, discovered.version());
    }
}
