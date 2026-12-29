package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class RestoredLibraryTest {
    @TempDir Path profile;
    private static final String FIRST = "@misc{KeyA,title={First title},doi={10.1234/one}}";
    private static final String NEW = "@misc{KeyB,title={Next title}}";

    private String save(String input) throws IOException {
        return BibDesk.save(null, "", 0, profile, profile, input);
    }

    @Test void windowsRestoreReadsWithoutRewritingUntilAnActualAddition() throws IOException {
        save(FIRST);
        var file = profile.resolve("bibdesk/library.bib");
        String canonical = Files.readString(file);
        for (String prefix : new String[]{"", "\ufeff"}) {
            String restored = prefix + canonical.replace("\n", "\r\n");
            Files.writeString(file, restored);
            assertTrue(save("查看=KeyA").contains("First title"));
            assertTrue(save(FIRST).contains("新增 0 条"));
            assertEquals(restored, Files.readString(file));
        }
        assertTrue(save(NEW).contains("新增 1 条"));
        assertTrue(save("引用=KeyA,KeyB").contains("\\cite{KeyA,KeyB}"));
        assertTrue(Files.readString(file).startsWith(canonical));
    }

    @Test void largerLibrarySurvivesReopenAndAppendButAConflictingTailStillBlocksWrites() throws IOException {
        String title = "合成文献".repeat(72);
        var works = IntStream.rangeClosed(1, 10_001).mapToObj(i ->
                new BibText.Work("book", "Key" + i, Map.of("title", title + i))).toList();
        assertTrue(new LocalLibrary(profile).add(works).contains("新增 10001 条"));
        var file = profile.resolve("bibdesk/library.bib");
        assertTrue(Files.size(file) > 8L * 1024 * 1024);
        assertEquals(works, List.copyOf(new LocalLibrary(profile).read().values()));
        assertTrue(save(NEW).contains("现有 10002 条"));
        assertTrue(save("引用=Key10001,KeyB").endsWith("\\cite{Key10001,KeyB}"));
        var conflict = new BibText.Work("book", "key10001", Map.of("title", "Another title"));
        Files.writeString(file, conflict.bib() + "\n\n", StandardOpenOption.APPEND);
        long damaged = Files.size(file);
        var failure = assertThrows(IOException.class, () -> save(FIRST));
        assertTrue(failure.getMessage().contains("冲突"));
        assertEquals(damaged, Files.size(file));
    }

    @Test void strictRestoresCheckTheWholeRecordAndItsSeparatorWithoutRewritingDamage() throws IOException {
        save(FIRST);
        var file = profile.resolve("bibdesk/library.bib");
        String record = Files.readString(file);
        for (String damaged : List.of("", record.stripTrailing(), record + "\n", record.replace("\n", "\r"),
                record + "\ufeff" + record, record.stripTrailing() + record, record + "\u0000",
                record.replace("First title", "First   title"))) {
            Files.writeString(file, damaged);
            assertThrows(IOException.class, () -> save(NEW));
            assertEquals(damaged, Files.readString(file));
        }
        Files.writeString(file, record);
        Files.write(file, new byte[]{(byte) 0xc3}, StandardOpenOption.APPEND);
        var malformed = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> save(NEW));
        assertArrayEquals(malformed, Files.readAllBytes(file));
    }

    @Test void failedRoundTripOfTheLastRecordLeavesNoPartialReplacement() throws IOException {
        save(FIRST);
        var file = profile.resolve("bibdesk/library.bib");
        var before = Files.readAllBytes(file);
        var first = new BibText(NEW).parse().getFirst();
        var bad = new BibText.Work("book", "Other", Map.of("title", "a},author={hidden"));
        assertThrows(BibText.Invalid.class, () -> new LocalLibrary(profile).add(List.of(first, bad)));
        assertArrayEquals(before, Files.readAllBytes(file));
        try (var siblings = Files.list(file.getParent())) {
            assertFalse(siblings.anyMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    @Test void fieldInsertionOrderCannotCreateALibraryThatFailsTheNextCanonicalRead() throws IOException {
        var fields = new LinkedHashMap<String, String>();
        fields.put("year", "2025");
        fields.put("title", "Example");
        var entry = new BibText.Work("book", "Book", fields);
        new LocalLibrary(profile).add(List.of(entry));
        assertEquals(entry, new LocalLibrary(profile).read().get("Book"));
    }

    @Test void conflictingRestoredCopiesCannotBeMistakenForDistinctValidKeys() throws IOException {
        save(FIRST);
        var file = profile.resolve("bibdesk/library.bib");
        String canonical = Files.readString(file);
        for (String appended : new String[]{
                canonical.replace("KeyA", "keya").replace("one", "two").replace("First", "Other"),
                canonical.replace("KeyA", "Other").replace("First", "Another")}) {
            String damaged = canonical + appended;
            Files.writeString(file, damaged);
            assertThrows(IOException.class, () -> save(NEW));
            assertThrows(IOException.class, () -> save("引用=KeyA"));
            assertEquals(damaged, Files.readString(file));
        }
    }
}
