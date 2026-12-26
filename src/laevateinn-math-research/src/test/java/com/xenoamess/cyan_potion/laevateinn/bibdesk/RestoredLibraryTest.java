package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
