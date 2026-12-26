package com.xenoamess.cyan_potion.laevateinn.identity;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class IdentityIntegrityTest {
    @TempDir Path profile;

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
