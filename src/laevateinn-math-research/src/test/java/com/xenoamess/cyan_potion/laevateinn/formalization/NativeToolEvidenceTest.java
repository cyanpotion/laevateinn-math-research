package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;

final class NativeToolEvidenceTest {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    @TempDir Path home;
    private Path root;

    private Path tool(String name) {
        return root.resolve("bin").resolve(name + (WINDOWS ? ".exe" : ""));
    }

    @BeforeEach void syntheticPrograms() throws IOException {
        root = home.resolve("PRIVATE local tools");
        Files.createDirectories(root.resolve("bin"));
        for (var name : List.of("lean", "lake", "leanchecker", "leanexport")) {
            var file = Files.writeString(tool(name), name.repeat(40_000));
            if (!WINDOWS) assertTrue(file.toFile().setExecutable(true));
        }
    }

    @Test void recordsOnlyFileNamesAndLowercaseDigestsAcrossSeveralBuffers() throws Exception {
        var expected = new LinkedHashMap<String, String>();
        for (var name : List.of("lean", "lake", "leanchecker", "leanexport")) {
            var file = tool(name);
            var sha = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
            expected.put(file.getFileName().toString(), HexFormat.of().formatHex(sha));
        }
        var before = NativeToolEvidence.capture(root);
        var after = NativeToolEvidence.capture(root);
        assertEquals(expected, before.digests());
        assertEquals(before, after);
        assertEquals(before.hashCode(), after.hashCode());
        assertFalse(before.toString().contains("PRIVATE"));
        assertThrows(UnsupportedOperationException.class, () -> before.digests().clear());
    }

    @Test void sameIdentitySameSizeAndRestoredTimestampCannotHideAContentChange() throws IOException {
        var before = NativeToolEvidence.capture(root);
        var file = tool("leanexport");
        var key = RecoveryFiles.fileKey(file);
        var time = Files.getLastModifiedTime(file);
        var bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 1;
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, time);
        assertEquals(key, RecoveryFiles.fileKey(file));
        var after = NativeToolEvidence.capture(root);
        assertNotEquals(before, after);
        assertNotEquals(before.digests(), after.digests());
    }

    @Test void identicalReplacementStillChangesTheLocalIdentity() throws IOException {
        var before = NativeToolEvidence.capture(root);
        var file = tool("leanchecker");
        var copy = Files.copy(file, home.resolve(file.getFileName()));
        if (!WINDOWS) assertTrue(copy.toFile().setExecutable(true));
        Files.move(copy, file, REPLACE_EXISTING);
        var after = NativeToolEvidence.capture(root);
        assertEquals(before.digests(), after.digests());
        assertNotEquals(before, after);
    }

    private void assertUnavailable(Path directory) {
        var problem = assertThrows(LocalProofVerifier.Diagnostic.class, () -> NativeToolEvidence.capture(directory));
        assertEquals(NativeToolEvidence.MISSING, problem.getMessage());
        assertFalse(problem.getMessage().contains("PRIVATE"));
        assertNull(problem.getCause());
    }

    @Test void missingHardLinkedOrAliasedProgramsNeverYieldPartialEvidence() throws Exception {
        var file = tool("lake");
        var link = Files.createLink(home.resolve("alias"), file);
        assertUnavailable(root);
        Files.delete(link);
        var alias = home.resolve("PRIVATE alias");
        if (WINDOWS) {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), root.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(alias, root);
        }
        try {
            assertUnavailable(alias);
        } finally {
            Files.delete(alias);
        }
        if (!WINDOWS) {
            assertTrue(file.toFile().setExecutable(false, false));
            assertUnavailable(root);
        }
        Files.delete(file);
        assertUnavailable(root);
        Files.createDirectory(file);
        assertUnavailable(root);
    }
}
