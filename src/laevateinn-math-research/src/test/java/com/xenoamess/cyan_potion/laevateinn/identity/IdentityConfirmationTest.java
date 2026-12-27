package com.xenoamess.cyan_potion.laevateinn.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class IdentityConfirmationTest {
    private static final String CARD = "别名=甲\n英文署名=Author A\n机构=Lab A\n邮箱=a@example.invalid\n昵称=Private";
    private static final String CHOICES = "作者=甲|机构,邮箱\n贡献=Writing\n致谢=Team A";
    @TempDir Path profile;

    @Test
    void confirmationNeedsAnActualSignedPreviewAndCannotFreezeAnonymousByMistake() throws IOException {
        var book = new IdentityBook(profile);
        book.save(CARD);
        var preview = book.preview(CHOICES);
        assertThrows(IOException.class, () -> book.bind("p", 1, CHOICES, null));
        assertThrows(IOException.class, () -> book.bind("p", 1, "", book.preview("")));
        assertThrows(IOException.class, () -> book.bind("p", 1, "", preview));
        assertEquals(preview, book.bind("p", 1, CHOICES, preview));
        assertEquals(preview, new IdentityBook(profile).bind("p", 1, CHOICES, preview));
        assertEquals(preview.latex(), book.snapshot("p", 1).latex());
        assertTrue(book.bind("p", 2, "").anonymous());
        assertThrows(IOException.class, () -> book.bind("p", 2, CHOICES, preview));
    }

    @Test
    void reselectsCurrentDisclosuresEvenWhenRetryingAnAlreadyFrozenByline() throws IOException {
        var first = new IdentityBook(profile);
        var second = new IdentityBook(profile);
        first.save(CARD);
        var preview = first.preview(CHOICES);
        second.save(CARD.replace("Private", "New nickname"));
        first.bind("p", 1, CHOICES, preview);
        for (String card : List.of(CARD.replace("Author A", "Author B"), CARD.replace("Lab A", "Lab B"),
                CARD.replace("a@example.invalid", "b@example.invalid"))) {
            second.save(card);
            Path file = profile.resolve("identity/book.json");
            byte[] before = Files.readAllBytes(file);
            assertThrows(IOException.class, () -> first.bind("p", 1, CHOICES, preview));
            var error = assertThrows(IOException.class, () -> first.bind("p", 2, CHOICES, preview));
            assertFalse(error.getMessage().contains("Author"));
            assertFalse(error.getMessage().contains("example.invalid"));
            assertArrayEquals(before, Files.readAllBytes(file));
            assertEquals(preview, second.snapshot("p", 1));
            assertTrue(second.snapshot("p", 2).anonymous());
        }
        var current = first.preview(CHOICES);
        assertThrows(IOException.class, () -> first.bind("p", 1, CHOICES, current));
        assertEquals(current, first.bind("p", 2, CHOICES, current));
    }

    @Test
    void confirmationCoversThePrintedOrderOfBothFieldsAndDeclarations() throws IOException {
        var book = new IdentityBook(profile);
        book.save(CARD);
        var preview = book.preview(CHOICES);
        for (String change : List.of(CHOICES.replace("机构,邮箱", "邮箱,机构"),
                CHOICES.replace("贡献=Writing\n致谢=Team A", "致谢=Team A\n贡献=Writing"))) {
            assertNotEquals(preview.latex(), book.preview(change).latex());
            assertThrows(IOException.class, () -> book.bind("p", 1, change, preview));
        }
        book.bind("p", 1, CHOICES, preview);
        String reordered = CHOICES.replace("机构,邮箱", "邮箱,机构");
        assertThrows(IOException.class, () -> book.bind("p", 1, reordered, book.preview(reordered)));
        assertEquals(preview.preview(), book.snapshot("p", 1).preview());
    }

    @Test
    void simultaneousConflictingConfirmationsFreezeExactlyOnePreview() throws Exception {
        var book = new IdentityBook(profile);
        book.save(CARD);
        book.save("别名=乙\n英文署名=Author B");
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(() -> confirm(start, "作者=甲"));
            var right = executor.submit(() -> confirm(start, "作者=乙"));
            var a = left.get();
            var b = right.get();
            assertNotEquals(a == null, b == null);
            assertEquals(a == null ? b : a, book.snapshot("p", 1));
        }
    }

    private IdentityBook.Snapshot confirm(CyclicBarrier start, String choices) throws Exception {
        var book = new IdentityBook(profile);
        var preview = book.preview(choices);
        start.await();
        try {
            return book.bind("p", 1, choices, preview);
        } catch (IOException conflict) {
            assertTrue(conflict.getMessage().contains("本版已有署名"));
            return null;
        }
    }

    @Test
    void blankCardsAreAllowedButInvisibleNamesCannotBeSelectedOrRestored() throws IOException {
        var book = new IdentityBook(profile);
        for (String name : List.of("", "   ", "　", "\u00a0", "\u202f", "\u200c\u200d", "\u00a0\u200d ")) {
            book.save("别名=甲\n英文署名=" + name);
            assertThrows(IOException.class, () -> book.preview("作者=甲"));
            assertThrows(IllegalArgumentException.class,
                    () -> new IdentityBook.Snapshot(List.of(Map.of("英文署名", name)), Map.of()));
        }
        book.save("别名=甲\n英文署名=A\u200cB");
        assertFalse(book.preview("作者=甲").anonymous());
    }
}
