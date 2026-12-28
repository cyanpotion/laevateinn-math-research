package com.xenoamess.cyan_potion.laevateinn.recovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class ProfileFormalizationTest {
    private static final int PROFILE_LIMIT = 16 * 1024 * 1024;
    @TempDir Path root;

    @Test void completeProofCanGrowPastTheProfileLimitBeEditedAndShrink() throws IOException {
        String category = "proof-scratch", id = "draft.bin";
        int length = PROFILE_LIMIT + 17;
        assertTrue(ProfileFiles.readFormalization(root, category, id).isEmpty());
        assertTrue(Files.notExists(root.resolve(category)));
        ProfileFiles.updateFormalization(root, category, id, old -> {
            assertTrue(old.isEmpty());
            byte[] bytes = new byte[length];
            bytes[0] = 1;
            bytes[length - 1] = 2;
            return bytes;
        });
        assertEquals(length, Files.size(root.resolve(category).resolve(id)));
        assertThrows(IOException.class, () -> ProfileFiles.read(root, category, id, PROFILE_LIMIT));
        assertThrows(IOException.class, () -> ProfileFiles.read(root, category, id, length));
        assertThrows(IOException.class, () -> ProfileFiles.update(root, category, id, old -> new byte[0]));
        ProfileFiles.updateFormalization(root, category, id, old -> {
            byte[] bytes = old.orElseThrow();
            assertEquals(1, bytes[0]);
            assertEquals(2, bytes[length - 1]);
            bytes[length - 1] = 3;
            return bytes;
        });
        assertEquals(3, ProfileFiles.readFormalization(root, category, id).orElseThrow()[length - 1]);
        ProfileFiles.updateFormalization(root, category, id, old -> new byte[]{4});
        assertArrayEquals(new byte[]{4}, ProfileFiles.read(root, category, id, 1).orElseThrow());
    }

    @Test void onlyKnownCategoriesCanUseCompleteRecords() throws IOException {
        Path profile = root.resolve("profile");
        for (String category : List.of("studio", "proof-checks", "proof-registrations", "Claims", "claims/..")) {
            assertThrows(IOException.class, () -> ProfileFiles.readFormalization(profile, category, "a"));
            assertThrows(IOException.class, () ->
                    ProfileFiles.updateFormalization(profile, category, "a", old -> new byte[0]));
        }
        for (String id : List.of("../a", ".profile.lock", "NUL.txt", "a:b")) {
            assertThrows(IOException.class, () ->
                    ProfileFiles.updateFormalization(profile, "claims", id, old -> new byte[0]));
        }
        assertTrue(Files.notExists(profile));
        for (String category : List.of("claims", "claim-candidates", "claim-findings", "proof-batches",
                "proof-scratch", "stage-history")) {
            ProfileFiles.updateFormalization(profile, category, "a", old -> new byte[]{5});
            assertArrayEquals(new byte[]{5}, ProfileFiles.readFormalization(profile, category, "a").orElseThrow());
        }
        assertThrows(IOException.class, () ->
                ProfileFiles.update(profile, "studio", "small", old -> new byte[PROFILE_LIMIT + 1]));
        assertTrue(Files.notExists(profile.resolve("studio/small")));
    }

    @Test void sameSizeTailChangeAndHardLinksCannotBeOverwritten() throws IOException {
        Path file = Files.createDirectory(root.resolve("claims")).resolve("one.txt");
        byte[] original = new byte[RecoveryFiles.BLOCK * 2 + 3];
        Files.write(file, original);
        assertThrows(IOException.class, () -> ProfileFiles.updateFormalization(root, "claims", "one.txt", old -> {
            byte[] editable = old.orElseThrow();
            editable[editable.length - 1] = 9;
            try (var channel = FileChannel.open(file, WRITE)) {
                channel.write(ByteBuffer.wrap(new byte[]{9}), editable.length - 1L);
            }
            return new byte[]{7};
        }));
        original[original.length - 1] = 9;
        assertArrayEquals(original, RecoveryFiles.read(file));
        assertTrue(RecoveryFiles.matches(file, original));
        assertFalse(RecoveryFiles.matches(file, new byte[0]));
        try (var entries = Files.list(file.getParent())) {
            assertTrue(entries.noneMatch(entry -> entry.toString().endsWith(".tmp")));
        }
        Files.createLink(root.resolve("another"), file);
        assertThrows(IOException.class, () -> RecoveryFiles.read(file));
        assertThrows(IOException.class, () -> RecoveryFiles.matches(file, original));
        assertThrows(IOException.class, () -> ProfileFiles.readFormalization(root, "claims", "one.txt"));
        assertThrows(IOException.class, () ->
                ProfileFiles.updateFormalization(root, "claims", "one.txt", old -> new byte[0]));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void aSizeThatCannotFitAJavaArrayFailsBeforeAllocation() {
        assertThrows(IOException.class, () -> RecoveryFiles.allocate((long) Integer.MAX_VALUE + 1));
    }
}
