package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicPoolCorruptionTest {
    @TempDir Path root;

    @Test void startupAndEditsDoNotExposeBrokenTopicTextOrOverwriteTheArchive() throws IOException {
        Path home = root.resolve("home"), profile = root.resolve("profile");
        var pool = new TopicPool(profile, home.resolve("math_research_public"));
        String marker = "PrivateQuestionCanary";
        pool.add("Tree paths", marker);
        Path archive = profile.resolve("topics/pool.json");
        String valid = Files.readString(archive);
        for (String damaged : List.of(valid.replace("\"" + marker + "\"", marker),
                valid.replace("\"manual\":true", "\"manual\":\"" + marker + "\""))) {
            assertNotEquals(valid, damaged);
            Files.writeString(archive, damaged);
            byte[] before = Files.readAllBytes(archive);
            var startup = assertThrows(IOException.class, () -> {
                try (var _ = new ResearchSession(home, profile, false)) { /* read the actual pool on startup */ }
            });
            assertArrayEquals(before, Files.readAllBytes(archive));
            var edit = assertThrows(IOException.class, () -> pool.add("New question", "Any cycles?"));
            for (var failure : List.of(startup, edit)) {
                var trace = new StringWriter();
                failure.printStackTrace(new PrintWriter(trace));
                assertFalse(trace.toString().contains(marker));
                assertTrue(failure.getMessage().contains("思维池"));
            }
            assertArrayEquals(before, Files.readAllBytes(archive));
        }
        Files.writeString(archive, valid);
        assertEquals(marker, pool.cards().getFirst().question());
    }

    @Test void incompleteOrAmbiguousStateIsNeverTreatedAsAnEmptyPool() throws IOException {
        var pool = new TopicPool(root, root.resolve("math_research_public"));
        Path archive = root.resolve("topics/pool.json");
        for (String invalid : List.of("null", "{\"cards\":[]}",
                "{\"cards\":[null],\"batches\":[],\"frozen\":[]}",
                "{\"cards\":[{}],\"batches\":[],\"frozen\":[]}",
                "{\"cards\":[null],\"cards\":[],\"batches\":[],\"frozen\":[]}")) {
            Files.writeString(archive, invalid);
            byte[] before = Files.readAllBytes(archive);
            assertThrows(IOException.class, pool::cards);
            assertThrows(IOException.class, () -> pool.add("Tree paths", "Any cycles?"));
            assertArrayEquals(before, Files.readAllBytes(archive));
        }
    }
}
