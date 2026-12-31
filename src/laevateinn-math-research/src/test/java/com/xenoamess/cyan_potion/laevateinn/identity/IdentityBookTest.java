package com.xenoamess.cyan_potion.laevateinn.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IdentityBookTest {
    private static final String FIRST = """
            别名=甲
            英文署名=Q. Æ-Test & Co.
            机构=Test Lab_A
            独立研究者=否
            邮箱=fiction+test@example.invalid
            地址=Private place
            ORCID=0000-0000-0000-001X
            Title=Private title
            通信作者=是
            昵称=Private nickname
            """;
    private static final String SECOND = "别名=乙\n英文署名=Z. Unreal\n机构=Test Lab B";
    @TempDir Path root;

    private IdentityBook book() {
        return new IdentityBook(root.resolve("profile"));
    }

    @Test void handwrittenIndependentCardsDiscardEvenExplicitInstitutionalDetails() throws IOException {
        var book = book();
        book.save(FIRST.replace("独立研究者=否", "独立研究者= 是 ") + """
                院系=Old department
                实验室=Old lab
                职务=Old position
                其他机构=Old institute
                机构地址=Old office
                """);
        var saved = book().template();
        for (var key : List.of("机构", "院系", "实验室", "职务", "其他机构", "机构地址")) {
            assertTrue(saved.contains("\n" + key + "=\n"), key);
            assertThrows(IOException.class, () -> book.preview("作者=甲|" + key));
        }
        var data = Files.readString(root.resolve("profile/identity/book.json"));
        assertFalse(data.contains("Old"));
        assertFalse(data.contains("Test Lab_A"));
        var author = book.bind("paper", 1, "作者=甲|独立研究者,通信作者,地址,邮箱").authors().getFirst();
        assertEquals("Independent researcher", author.get("独立研究者"));
        assertEquals("Corresponding author", author.get("通信作者"));
        assertEquals("Private place", author.get("地址"));
        assertEquals("fiction+test@example.invalid", author.get("邮箱"));
        book.save(saved.replace("独立研究者=是", "独立研究者=").replace("\n机构=", "\n机构=New Lab"));
        assertTrue(book.preview("作者=甲|机构").preview().contains("New Lab"));
    }

    @Test
    void cleanProfileIgnoresRulesAndNeedsNoIdentity() throws Exception {
        Files.writeString(root.resolve("AUTHOR_PROFILE.md"), "should never appear");
        var book = book();
        assertTrue(book.aliases().isEmpty());
        assertTrue(book.template().lines().filter(line -> !line.startsWith("#")).allMatch(line -> line.endsWith("=")));
        assertEquals("\\author{}", book.snapshot("p", 1).latex());
        assertTrue(book.preview(book.disclosureTemplate()).anonymous());
        assertFalse(Files.exists(root.resolve("profile")));
        book.bind("p", 1, "");
        book.save(book.template().replace("英文署名=", "英文署名=Unreal"));
        assertTrue(book().snapshot("p", 1).anonymous());
        assertThrows(IOException.class, () -> book.bind("p", 1, "作者=默认"));
        assertThrows(IOException.class, () -> book.bind("../q", 1, ""));
    }

    @Test
    void acceptsSelfEnteredCheckDigitsAndRejectsMalformedFieldsWithoutEcho() throws Exception {
        var book = book();
        book.save(FIRST);
        String saved = book().template();
        assertTrue(saved.contains("ORCID=https://orcid.org/0000-0000-0000-001X"));
        book.save(saved);
        for (String invalid : List.of("ORCID=0000-0000-0000-0011", "ORCID=0000-0000-0000-001x",
                "ORCID=https://example.invalid/0000-0000-0000-001X", "邮箱=personal",
                "邮箱=personal@bad..invalid", "邮箱=personal@-test.invalid", "邮箱=personal@@test.invalid",
                "Title=a\nTitle=b", "个人令牌=personal", "通信作者=maybe")) {
            var failure = assertThrows(IOException.class, () -> book.save(invalid));
            assertFalse(failure.getMessage().contains("personal"));
            assertEquals(saved, book().template());
        }
        book.save("别名=乙\nORCID=0000-0000-0000-0001");
        assertTrue(book.template().contains("https://orcid.org/0000-0000-0000-0001"));
        assertEquals(saved, book.template("甲"));
    }

    @Test
    void disclosureIsExplicitAndFrozenByPaperAndEdition() throws Exception {
        var book = book();
        book.save(FIRST);
        book.save(SECOND);
        assertEquals(List.of("甲", "乙"), book.aliases());
        var first = book.bind("a", 1, "作者=甲|机构");
        var second = book.bind("b", 1, "作者=乙");
        assertTrue(first.latex().contains("Q. Æ-Test \\& Co."));
        assertTrue(first.latex().contains("Test Lab\\_A"));
        assertFalse(first.preview().contains("Private"));
        assertFalse(first.latex().contains("example.invalid"));
        assertFalse(first.latex().contains("ORCID"));
        assertFalse(first.toString().contains("Æ-Test"));
        assertEquals("\\author{Z. Unreal}", second.latex());
        assertThrows(UnsupportedOperationException.class, () -> first.authors().getFirst().clear());
        assertThrows(IOException.class, () -> book.save(FIRST.replace("Lab_A", "Lab_C")));
        book.save("切换=甲");
        assertTrue(book.template().contains("机构=Test Lab_A"));
        book.save(FIRST.replace("Lab_A", "Lab_C"));
        assertEquals(first, book().snapshot("a", 1));
        assertEquals(second, book().snapshot("b", 1));
        assertTrue(book().snapshot("a", 2).anonymous());
        assertThrows(IOException.class, () -> book.bind("a", 1, "作者=甲|机构"));
        assertTrue(book.bind("a", 2, "作者=甲|机构").preview().contains("Lab_C"));
        assertFalse(Files.exists(root.resolve("researches")));
    }

    @Test
    void coauthorsAndDeclarationsStayInOrderAndAreEscaped() throws Exception {
        var book = book();
        book.save(FIRST);
        book.save(SECOND);
        for (String invalid : List.of("作者=甲|Title", "作者=甲|昵称", "作者=甲|独立研究者",
                "作者=甲\n作者=甲", "作者=乙|地址", "作者=丙", "贡献=Test")) {
            assertThrows(IOException.class, () -> book.preview(invalid));
        }
        String choices = "作者=乙\n作者=甲|机构,邮箱,地址,ORCID,通信作者\n致谢=50% #^ $~ \\input{test}\n资金和项目号=None";
        var preview = book.preview(choices);
        assertTrue(book.snapshot("p", 3).anonymous());
        assertEquals(preview, book.bind("p", 3, choices));
        String latex = book().snapshot("p", 3).latex();
        assertTrue(latex.startsWith("\\author{Z. Unreal \\and Q."));
        assertTrue(latex.contains("fiction+test@example.invalid"));
        assertTrue(latex.contains("https://orcid.org/0000-0000-0000-001X"));
        assertTrue(latex.contains("Private place"));
        assertFalse(latex.contains("Private title"));
        assertTrue(latex.contains("50\\% \\#\\textasciicircum{} \\$\\textasciitilde{}"));
        assertTrue(latex.contains("\\textbackslash{}input\\{test\\}"));
        assertFalse(latex.contains("\\input"));
        assertFalse(latex.contains("Conflicts of interest"));
    }

    @Test
    void privateFileHasRestrictedAccessAndDamagedDataIsPreserved() throws Exception {
        book().save(FIRST);
        Path file = root.resolve("profile/identity/book.json");
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file));
        } else {
            var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
            var owner = acl.getOwner();
            assertTrue(acl.getAcl().stream().filter(e -> e.type() == AclEntryType.ALLOW)
                    .allMatch(e -> owner.equals(e.principal())));
        }
        Files.writeString(file, "corrupt personal data");
        var failure = assertThrows(IOException.class, () -> book().save(SECOND));
        assertFalse(failure.getMessage().contains("personal data"));
        assertEquals("corrupt personal data", Files.readString(file));
    }
}
