package com.xenoamess.cyan_potion.laevateinn.identity;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IdentityBlankFieldTest {
    @TempDir Path profile;

    @Test void clearingANameWithInvisibleTextCannotPassContactsToTheNextAuthor() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=First Author\n昵称=Desk\n邮箱=old@example.invalid\nORCID=0000-0000-0000-001X");
        var first = book.bind("paper", 1, "作者=甲|邮箱,ORCID");

        book.save(book.template().replace("First Author", "\u00a0\u200d\u202f"));
        var reopened = new IdentityBook(profile);
        assertTrue(reopened.template().contains("昵称=Desk"));
        assertFalse(reopened.template().contains("old@example.invalid"));
        assertFalse(reopened.template().contains("orcid.org/"));
        reopened.save(reopened.template().replace("英文署名=", "英文署名=Second Author"));
        assertEquals("\\author{Second Author}", reopened.preview("作者=甲").latex());
        assertThrows(IOException.class, () -> reopened.preview("作者=甲|ORCID"));
        assertEquals(first, reopened.snapshot("paper", 1));
        assertTrue(reopened.snapshot("paper", 2).anonymous());
    }

    @Test void emptyChoicesStayAnonymousAndBlankFieldsDoNotCreateDeclarations() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Zoë\u200c-Test\n机构=\u00a0");
        for (String blank : List.of("\u00a0", "\u2007", "\u202f", "\u200c\u200d")) {
            assertEquals("\\author{}", book.preview("作者=" + blank + "\n致谢=" + blank).latex());
            assertEquals("\\author{Zoë\u200c-Test}", book.preview("作者=甲\n致谢=" + blank).latex());
            assertThrows(IOException.class, () -> book.save("新建空卡=" + blank));
        }
        assertThrows(IOException.class, () -> book.preview("作者=甲|机构"));
    }

    @Test void legacyBlankAffiliationDoesNotBlockReadingExistingSignatures() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Example Author");
        var signed = book.bind("paper", 1, "作者=甲");
        byte[] legacy = legacyField("机构", "\u2007");

        var reopened = new IdentityBook(profile);
        assertEquals(signed, reopened.snapshot("paper", 1));
        assertThrows(IOException.class, () -> reopened.preview("作者=甲|机构"));
        assertArrayEquals(legacy, Files.readAllBytes(profile.resolve("identity/book.json")));
        reopened.save(reopened.template());
        assertTrue(reopened.template().contains("\n机构=\n"));
    }

    @Test void namingALegacyInvisibleCardDropsOnlyInheritedAuthorData() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=First Author\n昵称=Desk\n机构=Old Lab"
                + "\n邮箱=old@example.invalid\nORCID=0000-0000-0000-001X");
        var signed = book.bind("paper", 1, "作者=甲|邮箱,ORCID");
        String invisible = "\u00a0\u200c\u200d";
        legacyField("英文署名", invisible);

        var reopened = new IdentityBook(profile);
        assertThrows(IOException.class, () -> reopened.preview("作者=甲"));
        reopened.save(reopened.template().replace(invisible, "Second Author").replace("Old Lab", "New Lab"));
        assertEquals("New Lab", reopened.preview("作者=甲|机构").authors().getFirst().get("机构"));
        assertTrue(reopened.template().contains("昵称=Desk"));
        assertThrows(IOException.class, () -> reopened.preview("作者=甲|邮箱"));
        assertThrows(IOException.class, () -> reopened.preview("作者=甲|ORCID"));
        assertEquals(signed, reopened.snapshot("paper", 1));
    }

    @Test void namingAnEmptyCardPreservesDeliberatelyPrefilledContacts() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=\n邮箱=new@example.invalid\nORCID=0000-0000-0000-001X");
        book.save(book.template().replace("英文署名=", "英文署名=Example Author"));
        var author = book.preview("作者=甲|邮箱,ORCID").authors().getFirst();
        assertEquals("new@example.invalid", author.get("邮箱"));
        assertEquals("https://orcid.org/0000-0000-0000-001X", author.get("ORCID"));
    }

    private byte[] legacyField(String field, String value) throws IOException {
        Path file = profile.resolve("identity/book.json");
        var json = JsonMapper.builder().build();
        var old = json.readTree(Files.readAllBytes(file));
        ((ObjectNode) old.at("/cards/甲")).put(field, value);
        byte[] legacy = json.writeValueAsBytes(old);
        Files.write(file, legacy);
        return legacy;
    }
}
