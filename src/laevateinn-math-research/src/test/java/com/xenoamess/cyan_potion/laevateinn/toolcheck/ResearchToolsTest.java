package com.xenoamess.cyan_potion.laevateinn.toolcheck;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
    void versionedPythonNameIsExplicitlyOnlyAHint() throws IOException {
        Path python = binary(root.resolve("chosen"), "python3.13");
        var inventory = search().collect(Map.of(Tool.PYTHON, python), Map.of(), List.of());
        var finding = find(inventory, Tool.PYTHON);
        assertEquals("3.13", finding.candidates().getFirst().version());
        assertTrue(finding.description().contains("文件名推测"));
        assertTrue(finding.description().contains("未验证"));
    }
}
