package com.xenoamess.cyan_potion.laevateinn.toolcheck;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.toolcheck.ResearchTools.*;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static org.junit.jupiter.api.Assertions.*;

@Isolated("The synthetic laevateinn.python must never be visible to concurrent scoring or topic tests")
class ResearchToolsTest {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    @TempDir Path root;

    private static byte[] syntheticPe(boolean hasVersion) {
        var image = ByteBuffer.allocate(1024).order(LITTLE_ENDIAN);
        image.putShort(0, (short) 0x5a4d).putInt(60, 128);
        image.putInt(128, 0x4550).putShort(134, (short) 1).putShort(148, (short) 224);
        int section = 128 + 24 + 224;
        image.put(section, ".rsrc".getBytes(US_ASCII)).putInt(section + 16, 512).putInt(section + 20, 512);
        if (hasVersion) {
            image.putShort(512, (short) 92).putShort(514, (short) 52);
            image.put(518, "VS_VERSION_INFO\0".getBytes(UTF_16LE));
            image.putInt(552, 0xfeef04bd).putInt(560, 2 << 16 | 12).putInt(564, 40 << 16 | 1);
        }
        return image.array();
    }

    private static byte[] syntheticElf() {
        return ByteBuffer.allocate(64).putInt(0x7f454c46).array();
    }

    private static Path write(Path directory, String name, byte[] bytes) throws IOException {
        Files.createDirectories(directory);
        Path file = Files.write(directory.resolve(name + (WINDOWS ? ".exe" : "")), bytes);
        if (!WINDOWS) {
            assertTrue(file.toFile().setExecutable(true));
        }
        return file;
    }

    private static Path binary(Path directory, String name) throws IOException {
        return write(directory, name, WINDOWS ? syntheticPe(false) : syntheticElf());
    }

    private static Finding find(List<Finding> inventory, Tool tool) {
        return inventory.stream().filter(f -> f.tool() == tool).findFirst().orElseThrow();
    }

    private Search search(Path... bins) {
        return new Search(List.of(root.resolve("system")), List.of(bins),
                List.of(root.resolve("workspace")), root.resolve("managed"));
    }

    @Test
    void passivePeInspectionReadsVersionWithoutLoadingOrStartingImage() throws IOException {
        Path file = Files.write(root.resolve("synthetic.exe"), syntheticPe(true));
        assertEquals("2.12.40.1", BinaryInfo.inspect(file, true).orElseThrow());
        assertTrue(BinaryInfo.inspect(file, false).isEmpty());
        Files.write(file, syntheticPe(false));
        assertEquals("", BinaryInfo.inspect(file, true).orElseThrow());
        Files.write(file, syntheticElf());
        assertTrue(BinaryInfo.inspect(file, true).isEmpty());
        assertEquals("", BinaryInfo.inspect(file, false).orElseThrow());
        byte[] malformed = syntheticPe(true);
        ByteBuffer.wrap(malformed).order(LITTLE_ENDIAN).putInt(60, -1);
        Files.write(file, malformed);
        assertTrue(BinaryInfo.inspect(file, true).isEmpty());
    }

    @Test
    void passivePeVersionsRespectPrereleaseFlagsAndResourceBoundaries() throws IOException {
        Path file = root.resolve("probe.exe");
        var image = ByteBuffer.wrap(syntheticPe(true)).order(LITTLE_ENDIAN);
        image.putInt(552 + 24, 0x3f).putInt(552 + 28, 2);
        assertEquals("2.12.40.1（预发布）", BinaryInfo.inspect(Files.write(file, image.array()), true).orElseThrow());
        image.putInt(552 + 24, 0);
        assertEquals("2.12.40.1", BinaryInfo.inspect(Files.write(file, image.array()), true).orElseThrow());
        image.putShort(512, (short) 60);
        assertEquals("", BinaryInfo.inspect(Files.write(file, image.array()), true).orElseThrow());
        image.putShort(512, (short) 92).put(128 + 24 + 224 + 5, (byte) 'X');
        assertEquals("", BinaryInfo.inspect(Files.write(file, image.array()), true).orElseThrow());
    }

    @Test
    void choosingTheSameElanImageRetainsThePrereleaseWarningForLeanAndLake() throws IOException {
        Path toolchain = root.resolve("system/Tool Chain");
        Path bin = toolchain.resolve("bin");
        Path lean = write(bin, "lean", WINDOWS ? syntheticPe(true) : syntheticElf());
        Path lake = write(bin, "lake", WINDOWS ? syntheticPe(true) : syntheticElf());
        for (String version : List.of("v4.20.1-rc2", "nightly-2026-01-31")) {
            var inventory = search(bin).collect(Map.of(Tool.LEAN, lean), Map.of(Tool.LAKE, lake),
                    List.of(LeanToolchains.local(version, toolchain)));
            for (Tool tool : List.of(Tool.LEAN, Tool.LAKE)) {
                Finding finding = find(inventory, tool);
                assertEquals(1, finding.candidates().size());
                Candidate item = finding.candidates().getFirst();
                assertEquals(tool == Tool.LEAN ? Origin.PLAYER : Origin.PAPER, item.origin());
                assertEquals(version, item.version());
                assertTrue(item.versionSource().contains("预发布"));
                assertTrue(finding.description().contains("未验证"));
                assertFalse(finding.description().contains("通过"));
            }
        }
    }

    @Test
    void malformedPathLinesCannotBecomeInventoryRowsAndWindowsNameCaseKeepsTheHint() throws IOException {
        Path bin = root.resolve("system/Python 工具");
        for (String invalid : List.of(bin + "\r\n", bin + "\u2028next", "\n\"" + bin + "\"")) {
            assertNull(searchDirectory(invalid));
        }
        Path python = binary(bin, WINDOWS ? "PyThOn3.13" : "python3.13");
        var tools = search().collect(Map.of(Tool.PYTHON, python), Map.of(), List.of());
        assertEquals("3.13", find(tools, Tool.PYTHON).candidates().getFirst().version());
    }

    @Test
    void recordsEachOriginOnceInPreferenceOrder() throws IOException {
        Path system = root.resolve("system/bin");
        Path git = binary(system, "git");
        Path chosen = binary(root.resolve("selected"), "git");
        Path pinned = binary(root.resolve("system/old"), "git");
        binary(root.resolve("managed"), "git");
        var inventory = search(system, system).collect(Map.of(Tool.GIT, chosen), Map.of(Tool.GIT, pinned), List.of());
        var candidates = find(inventory, Tool.GIT).candidates();
        assertEquals(List.of(Origin.PLAYER, Origin.PAPER, Origin.MANAGED, Origin.SYSTEM),
                candidates.stream().map(Candidate::origin).toList());
        assertEquals(git, candidates.getLast().path());
        assertEquals(chosen, candidates.getFirst().path());
        assertTrue(find(inventory, Tool.GIT).description().contains("未验证"));
        assertEquals(Arrays.stream(Tool.values()).toList(), inventory.stream().map(Finding::tool).toList());
    }

    @Test
    void quotedPathEntriesKeepSpacesWithoutFallingBackToTheWorkingDirectory() throws IOException {
        Path bin = root.resolve("system/Python Tools/Native 3");
        Path python = binary(bin, "python");
        String entry = WINDOWS ? "  \"" + bin + "\"  " : bin.toString();
        assertEquals(bin, searchDirectory(entry));
        assertEquals(python, find(search(searchDirectory(entry)).collect(Map.of(), Map.of(), List.of()),
                Tool.PYTHON).candidates().getFirst().path());
        for (String invalid : List.of("", ".", "bin path", "\"\"", "\".\"", "\"bin path\"",
                "\"" + bin + "\" --option", bin + "/../other")) {
            assertNull(searchDirectory(invalid));
        }
    }

    @Test
    void sameNamedLinksPreferExplicitSelectionButDistinctInstallsRemainVisible() throws IOException {
        Path chosen = binary(root.resolve("selected tools"), "git");
        Path copy = binary(root.resolve("system/other tools"), "git");
        Path aliasBin = Files.createDirectories(root.resolve("system/linked tools"));
        Path alias = Files.createLink(aliasBin.resolve(chosen.getFileName()), chosen);
        var inventory = search(aliasBin, copy.getParent()).collect(
                Map.of(Tool.GIT, chosen), Map.of(Tool.GIT, alias), List.of());
        var candidates = find(inventory, Tool.GIT).candidates();
        assertEquals(List.of(chosen, copy), candidates.stream().map(Candidate::path).toList());
        assertEquals(Origin.PLAYER, candidates.getFirst().origin());
    }

    @Test
    void exclusionWinsInsideSystemRootEvenWithChosenManagedAndPinnedPaths() throws IOException {
        Path working = root.resolve("system/working area");
        Path bin = working.resolve("bin");
        Path git = binary(bin, "git");
        Path other = binary(root.resolve("system/working area tools"), "git");
        var plan = new Search(List.of(root.resolve("system")), List.of(bin, other.getParent()), List.of(working), bin);
        var inventory = plan.collect(Map.of(Tool.GIT, git), Map.of(Tool.GIT, git), List.of());
        var candidates = find(inventory, Tool.GIT).candidates();
        assertEquals(List.of(other), candidates.stream().map(Candidate::path).toList());
    }

    @Test
    void realCollectionRemainsExcludedWhenOpenedThroughAnAlias() throws Exception {
        Path working = root.resolve("system/working area");
        Path git = binary(working.resolve("bin"), "git");
        Path alias = root.resolve("collection alias");
        if (WINDOWS) {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), working.toString()).start();
            assertEquals(0, process.waitFor());
        } else Files.createSymbolicLink(alias, working);
        try {
            var plan = new Search(List.of(root.resolve("system")), List.of(git.getParent()), List.of(alias), null);
            assertFalse(find(plan.collect(Map.of(), Map.of(), List.of()), Tool.GIT).found());
        } finally {
            Files.delete(alias);
        }
    }

    @Test
    void pathInjectionPaperPathsScriptsAndWorkspaceNeverAuthorizeDiscovery() throws IOException {
        Path workspace = root.resolve("workspace");
        Path python = binary(workspace, "python");
        Path unknown = root.resolve("untrusted");
        Path git = binary(unknown, "git");
        Path safe = root.resolve("system/bin");
        write(safe, "xelatex", "#!/bin/sh\nexit 1\n".getBytes(US_ASCII));
        Files.writeString(safe.resolve("git.cmd"), "echo script");
        Path relative = Path.of("bin", "biber");
        Path traversal = root.resolve("system/../untrusted");
        var inventory = search(unknown, workspace, safe, traversal, Path.of(".")).collect(
                Map.of(Tool.PYTHON, python, Tool.BIBER, relative), Map.of(Tool.GIT, git), List.of());
        assertTrue(inventory.stream().noneMatch(Finding::found));
        assertTrue(find(inventory, Tool.COMPARATOR).description().contains("本机比较未执行"));
    }

    @Test
    void texAndBibliographyAreIndependentOfCompilerAvailability() throws IOException {
        Path bin = root.resolve("system/texlive/2025/bin/native");
        binary(bin, "xelatex");
        binary(bin, "pdflatex");
        binary(bin, "bibtex");
        binary(bin, "biber");
        var inventory = search(bin).collect(Map.of(), Map.of(), List.of());
        assertEquals(2, find(inventory, Tool.TEX).candidates().size());
        assertEquals("2025", find(inventory, Tool.TEX).candidates().getFirst().version());
        assertTrue(find(inventory, Tool.BIBTEX).found());
        assertTrue(find(inventory, Tool.BIBER).found());
        assertFalse(find(inventory, Tool.CPP).found());
    }

    @Test
    void installedElanLabelsAreHintsAndLakeAloneDoesNotProveComparatorAvailability() throws IOException {
        Path first = root.resolve("elan/new");
        Path second = root.resolve("elan/old");
        binary(first.resolve("bin"), "lean");
        Path selected = binary(second.resolve("bin"), "lean");
        binary(second.resolve("bin"), "lake");
        var inventory = search().collect(Map.of(), Map.of(Tool.LEAN, selected),
                List.of(LeanToolchains.local("4.20.1-rc1", first), LeanToolchains.local("4.9.0", second)));
        var lean = find(inventory, Tool.LEAN).candidates();
        assertEquals(Origin.PAPER, lean.getFirst().origin());
        assertEquals("v4.9.0", lean.getFirst().version());
        assertEquals("v4.20.1-rc1", lean.getLast().version());
        assertTrue(find(inventory, Tool.LAKE).found());
        assertFalse(find(inventory, Tool.COMPARATOR).found());
    }

    @Test
    void cancellingAnInventoryCannotTurnUnfinishedChecksIntoMissingTools() throws IOException {
        Path bin = root.resolve("system/bin");
        binary(bin, "git");
        binary(bin, "comparator");
        Search plan = search(bin);
        // The player cancels after the earlier tools have been examined, just before the final header read.
        Map<Tool, Path> preferences = new java.util.AbstractMap<>() {
            @Override public java.util.Set<Entry<Tool, Path>> entrySet() { return java.util.Set.of(); }
            @Override public Path get(Object key) {
                if (key == Tool.COMPARATOR) Thread.currentThread().interrupt();
                return null;
            }
        };
        try {
            assertThrows(java.util.concurrent.CancellationException.class,
                    () -> plan.collect(preferences, Map.of(), List.of()));
            assertTrue(Thread.currentThread().isInterrupted());
            assertThrows(java.util.concurrent.CancellationException.class, ResearchTools::discover);
        } finally {
            Thread.interrupted();
        }
        var inventory = plan.collect(Map.of(), Map.of(), List.of());
        assertTrue(find(inventory, Tool.GIT).found());
        assertTrue(find(inventory, Tool.COMPARATOR).found());
    }

    @Test
    void versionedPythonNameIsExplicitlyOnlyAHint() throws IOException {
        Path python = binary(root.resolve("chosen"), "python3.13");
        var inventory = search().collect(Map.of(Tool.PYTHON, python), Map.of(), List.of());
        var finding = find(inventory, Tool.PYTHON);
        assertEquals("3.13", finding.candidates().getFirst().version());
        assertTrue(finding.description().contains("文件名推测"));
        assertTrue(finding.description().contains("未验证"));
    }

    @Test
    void reviewInterpreterPropertyIsVisibleButCannotOverrideTheCollectionExclusion() throws IOException {
        Path configured = binary(root.resolve("selected tools"), "python");
        Path explicit = binary(root.resolve("another"), "python");
        String previous = System.setProperty("laevateinn.python", configured.toString());
        try {
            var discovered = find(discover(), Tool.PYTHON);
            assertEquals(configured, discovered.candidates().getFirst().path());
            assertEquals(Origin.PLAYER, discovered.candidates().getFirst().origin());
            if (WINDOWS) {
                System.setProperty("laevateinn.python", "  \"" + configured + "\"  ");
                assertEquals(configured, find(discover(), Tool.PYTHON).candidates().getFirst().path());
            }
            var preferred = discover(null, null, Map.of(Tool.PYTHON, explicit), Map.of());
            assertEquals(explicit, find(preferred, Tool.PYTHON).candidates().getFirst().path());
            var blocked = discover(root, null, Map.of(), Map.of());
            assertTrue(find(blocked, Tool.PYTHON).candidates().stream()
                    .noneMatch(candidate -> candidate.path().startsWith(root)));
        } finally {
            if (previous == null) System.clearProperty("laevateinn.python");
            else System.setProperty("laevateinn.python", previous);
        }
    }

    @Test
    void userInstallsOutsidePathAreRecognizedOnlyAtExpectedLocations() throws IOException {
        Path programs = root.resolve("system/Programs");
        Path git = binary(programs.resolve("Git/cmd"), "git");
        Path tex = binary(programs.resolve("MiKTeX/miktex/bin/x64"), "xelatex");
        Path python = binary(programs.resolve("Python/Python312"), "python");
        binary(programs.resolve("Python/other-project"), "python");
        Path onPath = binary(root.resolve("system/bin"), "python");
        var plan = search(onPath.getParent()).withUserInstalls(programs);
        var found = plan.collect(Map.of(), Map.of(), List.of());
        assertEquals(git, find(found, Tool.GIT).candidates().getFirst().path());
        assertEquals(tex, find(found, Tool.TEX).candidates().getFirst().path());
        assertEquals(List.of(onPath, python),
                find(found, Tool.PYTHON).candidates().stream().map(Candidate::path).toList());
        var hidden = new Search(plan.systemRoots(), List.of(), List.of(programs), null).withUserInstalls(programs);
        assertTrue(hidden.collect(Map.of(), Map.of(), List.of()).stream().noneMatch(Finding::found));
    }

    @Test
    void installedLeanDoesNotPromiseTheExportHelperOrLocalComparison() throws IOException {
        Path directory = root.resolve("elan/selected");
        binary(directory.resolve("bin"), "lean");
        var local = List.of(LeanToolchains.local("4.24.0", directory));
        var plan = search();
        assertFalse(find(plan.collect(Map.of(), Map.of(), local), Tool.LEAN_EXPORT).found());
        Path export = binary(directory.resolve("bin"), "leanexport");
        var found = plan.collect(Map.of(), Map.of(), local);
        var helper = find(found, Tool.LEAN_EXPORT).candidates().getFirst();
        assertEquals(export, helper.path());
        assertEquals("v4.24.0", helper.version());
        assertEquals(Origin.ELAN, helper.origin());
        assertFalse(find(found, Tool.COMPARATOR).found());
    }
}
