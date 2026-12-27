package com.xenoamess.cyan_potion.laevateinn.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ReviewPythonPathTest {
    @TempDir Path home;

    private Path interpreter(String directory) throws IOException {
        Path bin = Files.createDirectory(home.resolve(directory));
        Path file = Files.writeString(bin.resolve(File.separatorChar == '\\' ? "python.exe" : "python3"), "fixture");
        if (!Files.isExecutable(file)) assertTrue(file.toFile().setExecutable(true));
        return file;
    }

    private static String entry(Path path) {
        return File.separatorChar == '\\' ? "  \"" + path + "\"  " : path.toString();
    }

    @Test void aPlayerSelectionBeatsAnotherInterpreterOnPath() throws IOException {
        Path selected = interpreter("Chosen Python");
        Path fallback = interpreter("Other Python");
        String search = fallback.getParent().toString();
        assertEquals(selected, ReviewTool.python(entry(selected), search));
        for (String invalid : new String[]{entry(selected) + " -V", entry(selected.getParent()), "\"" + selected}) {
            var failure = assertThrows(IOException.class, () -> ReviewTool.python(invalid, search));
            assertFalse(failure.getMessage().contains(home.toString()));
        }
    }

    @Test void searchKeepsTheFirstValidDirectoryWithSpaces() throws IOException {
        Path first = interpreter("First Python");
        Path second = interpreter("Second Python");
        String search = String.join(File.pathSeparator, "bad\0path", entry(first.getParent()), second.getParent().toString());
        assertEquals(first, ReviewTool.python("", search));
    }
}
