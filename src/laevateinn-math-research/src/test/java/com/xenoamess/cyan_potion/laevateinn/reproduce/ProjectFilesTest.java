package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static java.nio.file.StandardOpenOption.APPEND;
import static org.junit.jupiter.api.Assertions.*;

class ProjectFilesTest {
    @TempDir Path temp;

    @Test void orderedNamesPreserveHiddenFilesHistoryAndBinaryData() throws IOException {
        Path pdf = Files.createDirectories(temp.resolve("editions/v001")).resolve("研究 稿.pdf");
        byte[] bytes = new byte[256 * 1024 + 1];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) i;
        Files.write(pdf, bytes);
        Files.writeString(Files.createDirectory(temp.resolve(".git")).resolve("HEAD"), "abc");
        Files.createFile(temp.resolve(".empty"));
        Files.writeString(temp.resolve("skip"), "excluded");
        var files = ProjectFiles.scan(temp, name -> !name.equals("skip"));
        String name = "editions/v001/研究 稿.pdf";
        assertEquals(List.of(".empty", ".git/HEAD", name), List.copyOf(files.keySet()));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                files.get(".git/HEAD").sha256());
        assertEquals(0, files.get(".empty").size());
        assertEquals(bytes.length, files.get(name).size());
        assertEquals(RecoveryFiles.digest(pdf), files.get(name).sha256());
        var out = new ByteArrayOutputStream() {
            @Override public void close() { fail("The archive writer owns this stream"); }
        };
        files.get(".empty").write(out);
        files.get(name).write(out);
        assertArrayEquals(bytes, out.toByteArray());
        out.reset();
        files.get(name).write(out);
        assertArrayEquals(bytes, out.toByteArray());
        assertThrows(UnsupportedOperationException.class, files::clear);
    }

    @Test void rootMustBeAnUnambiguousDirectory() throws IOException {
        Path root = Files.createDirectory(temp.resolve("project"));
        assertTrue(ProjectFiles.scan(root, name -> true).isEmpty());
        Path file = Files.createFile(root.resolve("paper.json"));
        assertThrows(IOException.class, () -> ProjectFiles.scan(file, name -> true));
        assertThrows(IOException.class, () -> ProjectFiles.scan(root.resolve("../project"), name -> true));
    }

    @Test void skipOnlyTheSpecifiedRuntimeDirectoryBeforeScanningItsContents() throws IOException {
        Path project = Files.createDirectory(temp.resolve("project"));
        Path runtime = Files.createDirectories(project.resolve(".local/threads"));
        Files.createLink(runtime.resolve("active.log"), Files.createFile(temp.resolve("open.log")));
        Files.createFile(Files.createDirectory(runtime.resolveSibling("threads-notes")).resolve("keep"));
        Files.createFile(Files.createDirectories(project.resolve("work/.local/threads")).resolve("keep"));
        assertThrows(IOException.class, () -> ProjectFiles.scan(project, name -> true));
        var files = ProjectFiles.scan(project, name -> true, ".local/threads");
        assertEquals(List.of(".local/threads-notes/keep", "work/.local/threads/keep"), List.copyOf(files.keySet()));
        Files.createFile(project.resolve("regular-file"));
        assertThrows(IOException.class, () -> ProjectFiles.scan(project, name -> true, "regular-file"));
    }

    @Test void hardLinksFailBeforeFilteringAndBeforeWriting() throws IOException {
        Path root = Files.createDirectory(temp.resolve("project"));
        Path file = Files.writeString(root.resolve("data"), "original");
        var source = ProjectFiles.scan(root, name -> true).get("data");
        Files.createLink(temp.resolve("alias"), file);
        assertThrows(IOException.class, () -> ProjectFiles.scan(root, name -> fail("Unsafe entry reached filter")));
        var out = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> source.write(out));
        assertEquals(0, out.size());
    }

    @Test @EnabledOnOs(OS.LINUX)
    void symlinksAndZipSeparatorAliasesCannotHideBehindExclusions() throws IOException {
        Path root = Files.createDirectory(temp.resolve("project"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Files.createFile(outside.resolve("other"));
        Path link = Files.createSymbolicLink(root.resolve("nested"), outside);
        assertThrows(IOException.class, () -> ProjectFiles.scan(link, name -> false));
        assertThrows(IOException.class, () -> ProjectFiles.scan(root, name -> false));
        assertThrows(IOException.class, () -> ProjectFiles.scan(root, name -> false, "nested"));
        Files.delete(link);
        Files.createFile(root.resolve("..\\other"));
        assertThrows(IOException.class, () -> ProjectFiles.scan(root, name -> false));
    }

    @Test void aLaterSelectionCannotInvalidateAnEarlierDigest() throws IOException {
        Path first = Files.writeString(temp.resolve("a"), "before");
        Files.createFile(temp.resolve("b"));
        assertThrows(IOException.class, () -> ProjectFiles.scan(temp, name -> {
            if (name.equals("b")) assertDoesNotThrow(() -> Files.writeString(first, "different"));
            return true;
        }));
    }

    @Test void equalSizesAndRestoredTimestampsCannotHideAReplacedFile() throws IOException {
        Path root = Files.createDirectory(temp.resolve("project"));
        Path file = Files.writeString(root.resolve("draft"), "old");
        var parentTime = Files.getLastModifiedTime(root);
        var fileTime = Files.getLastModifiedTime(file);
        var source = ProjectFiles.scan(root, name -> true).get("draft");
        Files.move(file, temp.resolve("previous"));
        Files.setLastModifiedTime(Files.writeString(file, "new"), fileTime);
        Files.setLastModifiedTime(root, parentTime);
        assertThrows(IOException.class, () -> source.write(OutputStream.nullOutputStream()));
    }

    @Test void unchangedFileAndImmediateParentCannotHideAReplacedAncestor() throws IOException {
        Path root = Files.createDirectory(temp.resolve("project"));
        Path ancestor = Files.createDirectory(root.resolve("editions"));
        Path version = Files.createDirectory(ancestor.resolve("v001"));
        Path file = Files.writeString(version.resolve("main.tex"), "text");
        var rootTime = Files.getLastModifiedTime(root);
        var ancestorTime = Files.getLastModifiedTime(ancestor);
        var key = RecoveryFiles.fileKey(file);
        var source = ProjectFiles.scan(root, name -> true).get("editions/v001/main.tex");
        Path previous = Files.move(ancestor, temp.resolve("previous"));
        Files.createDirectory(ancestor);
        Files.move(previous.resolve("v001"), version);
        Files.setLastModifiedTime(ancestor, ancestorTime);
        Files.setLastModifiedTime(root, rootTime);
        assertEquals(key, RecoveryFiles.fileKey(file));
        var out = new ByteArrayOutputStream();
        assertThrows(IOException.class, source::verifyStable);
        assertThrows(IOException.class, () -> source.write(out));
        assertEquals(0, out.size());
    }

    @Test void writingRechecksTheTopDirectoryAfterTheLastBlock() throws IOException {
        Path project = Files.createDirectory(temp.resolve("project"));
        Path folder = Files.createDirectories(project.resolve("private/workspace/lean"));
        Files.writeString(folder.resolve("Solution.lean"), "test");
        var source = ProjectFiles.scan(project, name -> true).get("private/workspace/lean/Solution.lean");
        source.verifyStable();
        FileTime before = Files.getLastModifiedTime(project);
        var out = new OutputStream() {
            boolean changed;
            @Override public void write(int value) throws IOException {
                if (!changed) {
                    Files.setLastModifiedTime(project, FileTime.fromMillis(before.toMillis() - 60_000));
                    changed = true;
                }
            }
        };
        assertThrows(IOException.class, () -> source.write(out));
        assertTrue(out.changed);
        assertThrows(IOException.class, source::verifyStable);
    }

    @Test void growthDuringStreamingFailsWithoutEmittingTheExtraBytes() throws IOException {
        Path file = Files.write(temp.resolve("data"), new byte[256 * 1024]);
        var source = ProjectFiles.scan(temp, name -> true).get("data");
        var out = new OutputStream() {
            long bytes;
            @Override public void write(int value) { fail("Expected block writes"); }
            @Override public void write(byte[] block, int offset, int size) throws IOException {
                if (bytes == 0) {
                    assertTrue(size < source.size());
                    Files.write(file, new byte[]{1}, APPEND);
                }
                bytes += size;
            }
        };
        assertThrows(IOException.class, () -> source.write(out));
        assertEquals(source.size(), out.bytes);
    }
}
