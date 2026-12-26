package com.xenoamess.cyan_potion.laevateinn.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IdentityManagementTest {
    @TempDir Path profile;

    private IdentityBook signed() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n机构=Lab A\n邮箱=a@example.invalid\n昵称=Nickname A");
        book.bind("draft", 1, "作者=甲|机构");
        return book;
    }

    private static String remove(String form, String from, String to) {
        return "确认删除=" + from + "\n删除后切换=" + to + "\n" + form.lines().toList().getLast();
    }

    @Test void createByAliasStartsBlankInsteadOfCopyingAnotherAuthorsDetails() throws IOException {
        var book = signed();
        assertTrue(book.template().contains("新建空卡="));
        String source = book.template("甲");
        for (String invalid : List.of("新建空卡=", "新建空卡=甲", "新建空卡=乙\n机构=Lab A", "新建空卡=乙|机构")) {
            assertThrows(IOException.class, () -> book.save(invalid));
        }
        book.save("新建空卡=乙");
        var reopened = new IdentityBook(profile);
        assertEquals(List.of("甲", "乙"), reopened.aliases());
        assertEquals(source, reopened.template("甲"));
        String current = reopened.template();
        assertTrue(current.contains("别名=乙"));
        assertFalse(current.contains("Lab A"));
        assertFalse(current.contains("Nickname A"));
        assertFalse(current.contains("a@example.invalid"));
        assertThrows(IOException.class, () -> reopened.preview("作者=乙"));
    }

    @Test void deletionRequiresTheCurrentAliasRevisionAndExplicitNextCard() throws IOException {
        var book = signed();
        book.save("别名=乙\n英文署名=Test B");
        book.save("切换=甲");
        String previous = book.template();
        assertTrue(previous.contains("确认删除="));
        assertTrue(previous.contains("已导出"));
        String request = remove(previous, "甲", "乙");
        for (String invalid : List.of("确认删除=甲", request + "\n其他内容", remove(previous, "乙", "甲"),
                remove(previous, "甲", ""), remove(previous, "甲", "甲"), remove(previous, "甲", "丙"))) {
            assertThrows(IOException.class, () -> book.save(invalid));
        }
        book.save(previous.replace("Lab A", "Lab C"));
        assertThrows(IOException.class, () -> book.save(request));
        var current = book.template();
        book.save(remove(current, "甲", "乙"));
        var reopened = new IdentityBook(profile);
        assertEquals(List.of("乙"), reopened.aliases());
        assertTrue(reopened.template().contains("Test B"));
        assertThrows(IOException.class, () -> reopened.save(current));
        assertThrows(IOException.class, () -> reopened.preview("作者=甲"));
        assertTrue(reopened.snapshot("draft", 1).latex().contains("Lab A"));
        assertTrue(reopened.snapshot("draft", 2).anonymous());
        assertFalse(Files.readString(profile.resolve("identity/book.json")).contains("a@example.invalid"));
        reopened.save(remove(reopened.template(), "乙", ""));
        assertTrue(book.aliases().isEmpty());
        assertTrue(book.template().contains("\n英文署名=\n"));
        assertTrue(book.snapshot("draft", 1).latex().contains("Lab A"));
    }

    @Test void clearingTheEditorOrDroppingItsVersionCannotEraseOrResurrectACard() throws IOException {
        var book = new IdentityBook(profile);
        book.save("英文署名=First Author");
        String before = book.template();
        String truncated = before.substring(0, before.lastIndexOf("# 请保留卡片版本"));
        assertThrows(IOException.class, () -> book.save(""));
        assertThrows(IOException.class, () -> book.save("# 清空输入"));
        assertEquals(before, book.template());
        book.save(remove(before, "默认", ""));
        assertThrows(IOException.class, () -> book.save(truncated));
        assertTrue(book.aliases().isEmpty());
    }
}
