package com.xenoamess.cyan_potion.laevateinn.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class IdentityRedactionTest {
    private static final String ORIGINAL = """
            别名=甲
            英文署名=First Author
            英文称呼=Desk
            姓=Author
            机构=First Institute
            机构地址=Old office
            院系=Old faculty
            实验室=Old lab
            职务=Old position
            邮箱=test@example.invalid
            地址=Home
            通信作者=是
            ORCID=0000-0000-0000-001X
            """;
    @TempDir Path profile;

    @Test void replacingAnAffiliationDropsInheritedFieldsWithoutChangingSignedHistory() throws Exception {
        var book = new IdentityBook(profile);
        book.save(ORIGINAL);
        var old = book.bind("paper", 1, "作者=甲|机构,院系,实验室,机构地址");
        String draft = book.template();
        book.save(draft.replace("First Institute", "Second Institute").replace("Old faculty", "New faculty"));
        var current = new IdentityBook(profile);
        assertFalse(current.template().contains("Old"));
        assertTrue(current.preview("作者=甲|机构,院系").preview().contains("New faculty"));
        assertThrows(IOException.class, () -> current.preview("作者=甲|实验室"));
        assertEquals(old, current.snapshot("paper", 1));
        assertTrue(current.bind("paper", 2, current.disclosureTemplate()).anonymous());
        assertEquals("\\author{}", current.snapshot("paper", 2).latex());
        assertFalse(current.snapshot("paper", 2).preview().contains("Institute"));

        current.save(current.template().replace("机构=Second Institute", "机构="));
        assertFalse(current.template().contains("New faculty"));
        assertThrows(IOException.class, () -> current.preview("作者=甲|机构"));
        assertTrue(current.preview("作者=甲|地址").preview().contains("Home"));
        assertThrows(IOException.class, () -> current.save(draft.replace("别名=甲", "别名=丙")));
    }

    @Test void clearingBylineCannotResurrectPersonalDataOnTheNextByline() throws Exception {
        var book = new IdentityBook(profile);
        book.save(ORIGINAL);
        String stale = book.template();
        book.save(stale.replace("英文署名=First Author", "英文署名="));
        assertThrows(IOException.class, () -> book.preview("作者=甲"));
        assertTrue(book.template().contains("英文称呼=Desk"));
        book.save(book.template().replace("英文署名=", "英文署名=Another Author"));
        assertEquals("\\author{Another Author}", book.preview("作者=甲").latex());
        for (var field : new String[]{"邮箱", "地址", "ORCID", "机构", "通信作者"}) {
            assertThrows(IOException.class, () -> book.preview("作者=甲|" + field));
        }
        assertThrows(IOException.class, () -> book.save(stale));
    }

    @Test void duplicatingForAnotherAuthorDoesNotAttachTheFirstAuthorsContactsOrIdentifiers() throws Exception {
        var book = new IdentityBook(profile);
        book.save(ORIGINAL);
        var signed = book.bind("paper", 1, "作者=甲|邮箱,ORCID,通信作者");
        var source = book.template();
        book.save(source.replace("别名=甲", "别名=乙").replace("First Author", "Second Author")
                .replace("First Institute", "New Institute").replace("Old lab", "New Lab"));

        var reopened = new IdentityBook(profile);
        assertEquals(source, reopened.template("甲"));
        assertEquals(signed, reopened.snapshot("paper", 1));
        for (String field : new String[]{"ORCID", "通信作者", "地址", "邮箱", "机构地址", "院系"}) {
            assertThrows(IOException.class, () -> reopened.preview("作者=乙|" + field), field);
        }
        assertFalse(reopened.template("乙").contains("英文称呼=Desk"));
        var both = reopened.bind("paper", 2, "作者=甲|邮箱,ORCID,通信作者\n作者=乙|机构,实验室");
        assertTrue(both.latex().contains("New Lab"));
        assertEquals("New Institute", both.authors().getLast().get("机构"));
        assertFalse(both.authors().getLast().containsValue("test@example.invalid"));
        assertEquals(both, new IdentityBook(profile).snapshot("paper", 2));
    }

    @Test void explicitlyEnteredNewDetailsAndOtherCardsRemainIndependent() throws Exception {
        var book = new IdentityBook(profile);
        book.save(ORIGINAL);
        var old = book.template("甲");
        book.save(old.replace("别名=甲", "别名=乙").replace("First Institute", "Second Institute")
                .replace("Old lab", "New lab").replace("Old office", "New office"));
        assertEquals(old, book.template("甲"));
        assertFalse(book.template("乙").contains("Old"));
        assertTrue(book.preview("作者=乙|实验室,机构地址").preview().contains("New office"));
        assertTrue(book.preview("作者=甲|实验室").latex().contains("Old lab"));
    }
}
