package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StudioIdentityFieldsTest {
    @TempDir Path profile;

    @Test void independentDraftHidesAffiliationsUntilRevertedOrSaved() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n独立研究者=否\n机构=Old Lab\n地址=Home\n通信作者=是");
        var fields = new StudioIdentityFields(book);
        var keys = List.of("机构", "院系", "实验室", "职务", "其他机构", "机构地址");
        for (String key : keys) fields.set(key, "草稿" + key);
        fields.set("独立研究者", "是");
        assertTrue(fields.independent());
        for (String key : keys) {
            assertFalse(fields.enabled(key));
            assertEquals("", fields.get(key));
            assertEquals("", fields.values().get(key));
            assertEquals("", fields.preview().get(key));
            assertThrows(IllegalArgumentException.class, () -> fields.set(key, "late edit"));
        }
        assertTrue(fields.enabled("地址"));
        assertTrue(fields.enabled("通信作者"));
        var expected = Map.of("别名", "甲", "英文署名", "Test A", "独立研究者", "是", "地址", "Home", "通信作者", "是");
        var card = StudioIdentityCard.render(fields.preview(), false, true);
        var clean = StudioIdentityCard.render(expected, false, true);
        assertArrayEquals(clean.getRGB(0, 0, 1600, 1000, null, 0, 1600),
                card.getRGB(0, 0, 1600, 1000, null, 0, 1600));
        assertTrue(book.template().contains("机构=Old Lab"));
        fields.set("邮箱", "incomplete");
        assertThrows(IOException.class, fields::save);
        fields.set("邮箱", "");
        for (String choice : List.of("否", "")) {
            fields.set("独立研究者", choice);
            assertFalse(fields.independent());
            for (String key : keys) {
                assertTrue(fields.enabled(key));
                assertEquals("草稿" + key, fields.get(key));
            }
            fields.set("独立研究者", "是");
        }
        fields.save();
        assertFalse(fields.dirty());
        var reopened = new StudioIdentityFields(new IdentityBook(profile));
        for (var editor : List.of(fields, reopened)) {
            expected.forEach((key, value) -> assertEquals(value, editor.get(key)));
            editor.set("独立研究者", "否");
            for (String key : keys) assertEquals("", editor.get(key));
        }
    }

    @Test void theLegacySheetAndTheFieldEditorShareAllKeysAndValues() throws IOException {
        var book = new IdentityBook(profile);
        var fields = new StudioIdentityFields(book);
        var names = book.template().lines().filter(line -> !line.startsWith("#") && line.contains("="))
                .map(line -> line.substring(0, line.indexOf('='))).toList();
        assertEquals(25, names.size());
        assertEquals(names, List.copyOf(fields.values().keySet()));
        assertTrue(fields.alias().isEmpty() && fields.aliases().isEmpty());
        assertFalse(fields.dirty());
        assertFalse(Files.exists(profile.resolve("identity")));
        assertThrows(UnsupportedOperationException.class, () -> fields.values().put("Title", "Dr."));
        for (var name : names) fields.set(name, switch (name) {
            case "别名" -> "本机";
            case "Title" -> "Dr.";
            case "邮箱" -> "author+abc=one@example.invalid";
            case "ORCID" -> "0000-0000-0000-001X";
            case "独立研究者" -> "否";
            case "通信作者" -> "是";
            default -> name + " #1 = Example";
        });
        assertTrue(fields.dirty());
        fields.save();
        assertFalse(fields.dirty());
        assertEquals("本机", fields.alias());
        assertEquals("https://orcid.org/0000-0000-0000-001X", fields.get("ORCID"));
        assertEquals("Dr.", fields.get("Title"));
        assertEquals("地址 #1 = Example", fields.get("地址"));
        assertEquals("author+abc=one@example.invalid", fields.get("邮箱"));
        assertEquals(fields.values(), new StudioIdentityFields(new IdentityBook(profile)).values());
        assertTrue(book.template().contains("\nTitle=Dr.\n"));
        fields.set("Title", "Prof.");
        assertTrue(fields.dirty());
        fields.set("Title", "Dr.");
        assertFalse(fields.dirty());
    }

    @Test void blankAndInvalidNewCardsNeverTouchTheSavedCard() throws IOException {
        var book = new IdentityBook(profile);
        book.save("英文署名=Test A\n邮箱=a@example.invalid\n昵称=Alias A");
        var before = book.template();
        var fields = new StudioIdentityFields(book);
        fields.blank();
        assertTrue(fields.alias().isEmpty());
        assertTrue(fields.values().values().stream().allMatch(String::isEmpty));
        assertFalse(fields.dirty());
        assertEquals(List.of("默认"), fields.aliases());
        assertEquals(before, book.template());
        fields.set("英文署名", "Test B");
        assertThrows(IOException.class, fields::save); // Empty alias resolves to the existing default card.
        fields.set("别名", "乙");
        fields.set("邮箱", "not an address");
        assertThrows(IOException.class, fields::save);
        assertTrue(fields.dirty());
        assertEquals(before, book.template());
        assertEquals(List.of("默认"), book.aliases());
        fields.set("邮箱", "");
        fields.save();
        assertEquals(List.of("默认", "乙"), fields.aliases());
        assertTrue(fields.get("昵称").isEmpty());
        assertEquals("Test B", fields.get("英文署名"));
        fields.select("默认");
        assertEquals("a@example.invalid", fields.get("邮箱"));
        assertEquals("默认", new StudioIdentityFields(book).alias());
        fields.blank();
        assertThrows(IOException.class, () -> fields.delete("乙"));
        fields.set("别名", " 乙 ");
        assertThrows(IOException.class, fields::save);
        assertEquals("默认", new StudioIdentityFields(book).alias());
    }

    @Test void staleEditsAndDeletesDoNotUseARefreshedRevision() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Old Author");
        var stale = new StudioIdentityFields(book);
        var current = new StudioIdentityFields(new IdentityBook(profile));
        stale.set("英文署名", "My edit");
        current.set("英文署名", "Other edit");
        current.save();
        assertThrows(IOException.class, stale::save);
        assertThrows(IOException.class, () -> stale.delete(""));
        assertTrue(stale.dirty());
        assertEquals("My edit", stale.get("英文署名"));
        stale.set("别名", "另存");
        assertThrows(IOException.class, stale::save);
        assertEquals(List.of("甲"), book.aliases());
        stale.select("甲");
        assertEquals("Other edit", stale.get("英文署名"));
        current.delete("");
        assertThrows(IOException.class, stale::save);
        assertTrue(book.aliases().isEmpty());
    }

    @Test void aBlankDraftCannotOverwriteACardCreatedInAnotherWindow() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=A");
        var fields = new StudioIdentityFields(book);
        fields.blank();
        fields.set("别名", "乙");
        fields.set("英文署名", "B");
        new IdentityBook(profile).save("别名=乙\n英文署名=Other");
        assertThrows(IOException.class, fields::save);
        assertEquals("Other", new StudioIdentityFields(book).get("英文署名"));
        assertEquals("B", fields.get("英文署名"));
        fields.set("别名", "丙");
        fields.save();
        assertEquals(List.of("甲", "乙", "丙"), fields.aliases());
        assertEquals("B", fields.get("英文署名"));
    }

    @Test void switchingAndDeletingUseSavedAliasesAndKeepTheFrozenByline() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n机构=Lab");
        var frozen = book.bind("paper", 1, "作者=甲|机构");
        book.save("别名=乙\n英文署名=Test B");
        var fields = new StudioIdentityFields(book);
        fields.select("甲");
        assertEquals("甲", new StudioIdentityFields(book).alias());
        fields.set("别名", "乙");
        assertThrows(IOException.class, fields::save);
        assertEquals("甲", fields.alias());
        assertThrows(IOException.class, () -> fields.delete(""));
        assertThrows(IOException.class, () -> fields.delete("甲"));
        fields.delete("乙");
        assertEquals("乙", fields.alias());
        assertEquals("Test B", fields.get("英文署名"));
        assertFalse(fields.dirty());
        assertThrows(IOException.class, () -> fields.select("甲"));
        fields.delete("");
        assertTrue(fields.aliases().isEmpty());
        assertTrue(fields.values().values().stream().allMatch(String::isEmpty));
        assertEquals(frozen, new IdentityBook(profile).snapshot("paper", 1));
    }

    @Test void inheritedContactsAreClearedByTheExistingBookRules() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n机构=Lab\n院系=Department\n邮箱=a@example.invalid");
        var fields = new StudioIdentityFields(book);
        fields.set("机构", "New Lab");
        fields.save();
        assertEquals("", fields.get("院系"));
        assertEquals("a@example.invalid", fields.get("邮箱"));
        fields.set("别名", "乙");
        fields.set("英文署名", "Test B");
        fields.save();
        assertEquals("乙", fields.alias());
        assertEquals("", fields.get("邮箱"));
        assertEquals("", fields.get("机构"));
        fields.select("甲");
        assertEquals("New Lab", fields.get("机构"));
    }

    @Test void artworkForANewAuthorCannotCarryOverTheOldNameOrContacts() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n原文姓名=原作者\n昵称=原昵称\n机构=Lab\n职务=Researcher"
                + "\n邮箱=a@example.invalid\nORCID=0000-0000-0000-001X");
        var before = book.template();
        var fields = new StudioIdentityFields(book);
        fields.set("别名", " 乙 ");
        fields.set("英文署名", " Test B ");
        fields.set("ORCID", " 0000-0000-0000-001X "); // Same identifier as the stored URL.
        fields.set("邮箱", " a@example.invalid ");
        var preview = fields.preview();
        assertEquals(" 乙 ", preview.get("别名"));
        assertEquals(" Test B ", preview.get("英文署名"));
        for (var key : List.of("原文姓名", "昵称", "机构", "职务", "邮箱", "ORCID")) assertEquals("", preview.get(key));
        assertThrows(UnsupportedOperationException.class, () -> preview.put("原文姓名", "乙"));
        assertEquals("原作者", fields.get("原文姓名"));
        assertEquals(" a@example.invalid ", fields.get("邮箱"));
        assertTrue(fields.dirty());
        assertEquals(before, book.template());
        fields.save();
        preview.forEach((key, value) -> assertEquals(value.strip(), fields.get(key)));
    }

    @Test void artworkDropsOldAffiliationDetailsAndAcceptsIncompleteReplacementContacts() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n机构=Lab\n院系=Old department\n实验室=Old lab"
                + "\n职务=Researcher\n机构地址=Old address\n邮箱=a@example.invalid\nORCID=0000-0000-0000-001X");
        var fields = new StudioIdentityFields(book);
        fields.set("机构", " Lab ");
        assertEquals("Researcher", fields.preview().get("职务"));
        fields.set("机构", " New Lab ");
        fields.set("院系", " New department ");
        fields.set("邮箱", " b@ ");
        fields.set("ORCID", " 0000- ");
        var artwork = fields.preview();
        assertEquals(" New Lab ", artwork.get("机构"));
        assertEquals(" New department ", artwork.get("院系"));
        for (var key : List.of("实验室", "职务", "机构地址")) assertEquals("", artwork.get(key));
        assertEquals(" b@ ", artwork.get("邮箱"));
        assertEquals(" 0000- ", artwork.get("ORCID"));
        assertThrows(IOException.class, fields::save);
        fields.set("邮箱", "b@example.invalid");
        assertThrows(IOException.class, fields::save);
        fields.set("ORCID", "");
        assertEquals(" 0000- ", artwork.get("ORCID"));
        var valid = fields.preview();
        fields.save();
        valid.forEach((key, value) -> assertEquals(value.strip(), fields.get(key)));
    }

    @Test void clearingTheBylineWithInvisibleTextAlsoHidesInheritedContactsBeforeSaving() throws IOException {
        var book = new IdentityBook(profile);
        book.save("英文署名=Test A\n机构=Lab\n原文姓名=原作者\n昵称=昵称\n邮箱=a@example.invalid");
        var fields = new StudioIdentityFields(book);
        fields.set("别名", "   ");
        fields.set("英文署名", " \u200c\u00a0\u200d ");
        var preview = fields.preview();
        assertEquals("", preview.get("别名"));
        assertEquals("昵称", preview.get("昵称"));
        for (var key : List.of("英文署名", "机构", "原文姓名", "邮箱")) assertEquals("", preview.get(key));
        fields.save();
        assertEquals("默认", fields.alias());
        assertEquals("", fields.get("邮箱"));
    }

    @Test void valuesAndCommandsCannotIntroduceAnotherRow() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A");
        var before = book.template();
        var fields = new StudioIdentityFields(book);
        for (var separator : List.of("\n", "\r", "\r\n", "\u0085", "\u2028", "\u2029", "\u000B", "\f",
                "\u202e", "\u2066", "\u200b", "\ud800")) {
            String attack = "甲" + separator + "切换=private";
            var error = assertThrows(IllegalArgumentException.class, () -> fields.set("昵称", attack));
            assertFalse(error.getMessage().contains("private"));
            assertThrows(IOException.class, () -> fields.select(attack));
            assertThrows(IOException.class, () -> fields.delete(attack));
        }
        for (var key : List.of("切换", "确认删除", "新建空卡", "别名=甲\n邮箱", "# 请保留卡片版本")) {
            assertThrows(IllegalArgumentException.class, () -> fields.set(key, "private"));
        }
        assertFalse(fields.dirty());
        assertEquals(before, book.template());
        fields.set("原文姓名", "Zoë\u200c-Test\u200d");
        fields.save();
        assertEquals("Zoë\u200c-Test\u200d", fields.get("原文姓名"));
    }
}
