package com.xenoamess.cyan_potion.laevateinn.identity;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class IdentityIntegrityTest {
    @TempDir Path profile;

    @Test void conflictingLegacyCardCannotDiscloseAffiliationsOrRewriteFrozenBylines() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n机构=Old Lab\n院系=Old Dept\n实验室=Old Group"
                + "\n其他机构=Old Institute\n机构地址=Old Office\n职务=Old Role\n地址=Home");
        book.bind("paper", 1, "作者=甲|机构,院系,实验室,其他机构,机构地址");
        // The old editor allowed both a card and a frozen byline with conflicting roles.
        Path file = profile.resolve("identity/book.json");
        var json = JsonMapper.builder().build();
        var legacy = json.readTree(Files.readAllBytes(file));
        ((ObjectNode) legacy.at("/cards/甲")).put("独立研究者", "是");
        ((ObjectNode) legacy.at("/bindings/paper~11/authors/0")).put("独立研究者", "Independent researcher");
        byte[] bytes = json.writeValueAsBytes(legacy);
        Files.write(file, bytes);

        var reopened = new IdentityBook(profile);
        var frozen = reopened.snapshot("paper", 1);
        assertTrue(frozen.preview().contains("Old Lab"));
        assertTrue(frozen.preview().contains("Independent researcher"));
        var draft = reopened.template();
        assertEquals(draft, reopened.template("甲"));
        assertFalse(draft.contains("Old"));
        for (var key : List.of("机构", "院系", "实验室", "其他机构", "机构地址")) {
            assertThrows(IOException.class, () -> reopened.preview("作者=甲|" + key));
            assertThrows(IOException.class, () -> reopened.bind("paper", 2, "作者=甲|独立研究者," + key));
        }
        assertArrayEquals(bytes, Files.readAllBytes(file));
        var current = reopened.bind("paper", 2, "作者=甲|独立研究者,地址");
        assertTrue(current.preview().contains("Home"));
        assertFalse(current.preview().contains("Old"));
        reopened.save(draft);
        assertFalse(json.readTree(Files.readAllBytes(file)).at("/cards/甲").toString().contains("Old"));
        assertThrows(IOException.class, () -> reopened.save(draft));
        assertEquals(frozen.preview(), new IdentityBook(profile).snapshot("paper", 1).preview());
        assertEquals(legacy.at("/bindings/paper~11"), json.readTree(Files.readAllBytes(file)).at("/bindings/paper~11"));
    }

    @Test
    void singleLineValuesCannotIntroduceAnotherApparentAuthorOrReverseThePreview() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\r\n英文署名=J. O’Neil\r\n机构=R&D\r\n通信作者=是");
        book.save("别名=乙\r\n英文署名=Test-\u200cÆ\r\n邮箱=private@example.invalid");
        String choices = "作者=乙\r\n作者=甲|机构,通信作者\r\n致谢=Team #1";
        var signed = book.bind("test", 1, choices);
        assertEquals(List.of("英文署名　Test-\u200cÆ", "英文署名　J. O’Neil", "机构　R&D",
                "通信作者　Corresponding author", "致谢　Team #1"), signed.preview().lines().toList());
        assertTrue(signed.latex().startsWith("\\author{Test-\u200cÆ \\and J. O’Neil"));
        assertTrue(signed.latex().contains("R\\&D"));
        assertFalse(signed.latex().contains("private"));
        for (String control : List.of("\u2028", "\u2029", "\u202e", "\u2066", "\u200b")) {
            String extra = control + "英文署名　Hidden";
            assertThrows(IOException.class, () -> book.save("别名=乙\n英文署名=Test" + extra));
            assertThrows(IOException.class, () -> book.preview(choices + extra));
        }
        assertEquals(signed, book.preview(choices));
    }

    @Test
    void frozenBylineMustRespectTheSameAuthorAndDisplayRulesAsTheEditor() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\n通信作者=是");
        book.save("别名=乙\n英文署名=Test B\n独立研究者=是");
        book.bind("paper", 1, "作者=甲|通信作者\n作者=乙|独立研究者");
        Path data = profile.resolve("identity/book.json");
        var mapper = JsonMapper.builder().build();
        var original = mapper.readTree(Files.readAllBytes(data));
        for (String field : List.of("英文署名", "通信作者", "独立研究者")) {
            var altered = original.deepCopy();
            var second = (ObjectNode) altered.at("/bindings/paper~11/authors/1");
            second.put(field, switch (field) {
                case "英文署名" -> "Test B\u2029Hidden";
                case "通信作者" -> "Corresponding author";
                default -> "private@example.invalid";
            });
            Files.write(data, mapper.writeValueAsBytes(altered));
            IOException failure = assertThrows(IOException.class, () -> book.snapshot("paper", 1));
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @Test
    void identicalDisplayNamesDoNotShareAffiliationsAndIdentifiers() throws IOException {
        var book = new IdentityBook(profile);
        String name = "É. Test-𠮷";
        book.save("别名=在校\n英文署名=" + name + "\n原文姓名=試作 𠮷\n机构=Test Lab\nORCID=0000-0000-0000-001X");
        book.save("别名=在家\n英文署名=" + name + "\n原文姓名=試作 𠮷\n机构=");
        assertEquals("\\author{" + name + "}", book.preview("作者=在家").latex());
        assertThrows(IOException.class, () -> book.preview("作者=在家|机构"));
        assertThrows(IOException.class, () -> book.preview("作者=在家|ORCID"));
        assertThrows(IOException.class, () -> book.save("切换=" + name));
        book.save("切换=在校");
        assertTrue(book.template().contains("原文姓名=試作 𠮷"));
        assertTrue(book.preview("作者=在校|机构,ORCID").latex().contains("https://orcid.org/0000-0000-0000-001X"));
        assertThrows(IOException.class, () -> book.save("别名=在校\nORCID=0000-0000-0000-0019"));
        assertTrue(book.template().contains("机构=Test Lab"));
    }

    @Test
    void twoFirstEditsFromOneBlankTemplateCanCreateDistinctCards() throws Exception {
        var blank = new IdentityBook(profile).template();
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                start.await();
                new IdentityBook(profile).save(blank.replace("别名=", "别名=甲"));
                return null;
            });
            var second = executor.submit(() -> {
                start.await();
                new IdentityBook(profile).save(blank.replace("别名=", "别名=乙"));
                return null;
            });
            first.get();
            second.get();
        }
        assertEquals(Set.of("甲", "乙"), Set.copyOf(new IdentityBook(profile).aliases()));
    }

    @Test
    void staleFormDoesNotOverwriteAnUpdatedOrSwitchedToCard() throws IOException {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A");
        String earlier = book.template();
        new IdentityBook(profile).save(earlier.replace("Test A", "New A"));
        assertThrows(IOException.class, () -> book.save(earlier.replace("Test A", "Old edit")));
        assertTrue(book.template().contains("New A"));
        var editA = book.template();
        new IdentityBook(profile).save("别名=乙\n英文署名=Test B");
        assertThrows(IOException.class, () -> book.save(editA.replace("别名=甲", "别名=乙")));
        assertTrue(book.template().contains("Test B"));
    }

    @Test
    void damagedIdentitiesCannotBeSilentlyCoercedOrReused() throws Exception {
        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Test A\nORCID=0000-0000-0000-0001");
        book.bind("paper", 1, "作者=甲|ORCID");
        book.save("别名=乙\n英文署名=Test B");
        Path data = profile.resolve("identity/book.json");
        String original = Files.readString(data);
        var mapper = JsonMapper.builder().build();
        for (int damage = 0; damage < 3; damage++) {
            var node = (ObjectNode) mapper.readTree(original);
            switch (damage) {
                case 0 -> node.put("current", "未登记");
                case 1 -> ((ObjectNode) node.at("/cards/乙")).put("英文署名", 17);
                case 2 -> ((ObjectNode) node.at("/bindings/paper~11/authors/0")).put("ORCID", "0000-0000-0000-0009");
                default -> fail();
            }
            String damaged = mapper.writeValueAsString(node);
            Files.writeString(data, damaged);
            assertThrows(IOException.class, book::template);
            assertThrows(IOException.class, () -> book.snapshot("paper", 1));
            assertThrows(IOException.class, () -> book.preview("作者=甲"));
            assertThrows(IOException.class, () -> book.save("切换=甲"));
            assertEquals(damaged, Files.readString(data));
        }
    }
}
