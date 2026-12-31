package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(240)
final class StudioSignatureTest {
    @TempDir Path home;
    private record Dialog(String text, Consumer<String> accept) {}
    private final ArrayDeque<Dialog> dialogs = new ArrayDeque<>();
    private final ArrayDeque<Path> opened = new ArrayDeque<>();
    private static final String CARD = "别名=乙\n昵称=Cloudbird\n英文署名=Ada Example\n机构=Atlas College\n邮箱=secret@example.test";

    private void waitForResult(ResearchSession s) throws Exception {
        while (s.researchInProgress()) {
            s.tick();
            Thread.sleep(10);
        }
        assertFalse(s.state().toString().contains("Ada Example"));
        assertFalse(s.state().toString().contains("Cloudbird"));
        assertFalse(s.message.contains("Example") || s.message.contains(home.toString()));
    }

    private Dialog request(ResearchSession s) throws Exception {
        var control = s.state().path("controls").valueStream()
                .filter(c -> "signed_copy".equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean());
        var args = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", args));
        assertTrue(dialogs.isEmpty());
        assertTrue(s.input("ui_click", args).path("ok").asBoolean(), s.message);
        waitForResult(s);
        assertEquals(1, dialogs.size(), s.message);
        return dialogs.remove();
    }

    private Dialog preview(ResearchSession s) throws Exception {
        var choose = request(s);
        choose.accept().accept(choose.text().replace("\n作者=\n", "\n作者=乙|机构\n")
                .replace("\n致谢=\n", "\n致谢=Local study group\n"));
        assertEquals(1, dialogs.size(), s.message);
        var preview = dialogs.remove();
        assertTrue(preview.text().contains("Ada Example") && preview.text().contains("Atlas College"));
        assertTrue(preview.text().contains("本版未自动列出模型"));
        assertFalse(preview.text().contains("secret@example.test"));
        return preview;
    }

    private ResearchSession open(Path profile) throws Exception {
        var room = new ResearchSession(home, profile, true);
        room.editor = (title, text, accept) -> dialogs.add(new Dialog(text, accept));
        room.fileManager = opened::add;
        for (var id : new String[]{"library", "book_0", "research_record"}) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), room.message);
        }
        return room;
    }

    @Test void selectedFieldsCompilePrivatelyAndReopenWithoutChangingTheAnonymousEdition() throws Exception {
        assumeTrue(TexCompiler.available());
        var profile = home.resolve("profile");
        var cards = new IdentityBook(profile);
        cards.save(CARD);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Triangle edges", "How many edges does a triangle have?");
        String id = book.start(card.id(), "stable").id();
        // Keep the PDF short while exercising a long archived manuscript and its reversible trailer.
        String body = "A triangle has" + (" ".repeat(2048) + "\n").repeat(900) + "three edges.";
        var paper = book.saveArticle(id, 0, "Triangle edges", body);
        var original = book.store().readPdf(id, 1);
        var source = book.store().readVersion(id, 1);
        assertTrue(source.length() > 4 * 1024 * 1024);
        Path directory;
        try (var s = open(profile)) {
            var changed = preview(s);
            changed.accept().accept(changed.text() + "!");
            assertTrue(cards.snapshot(id, 1).anonymous());
            assertTrue(opened.isEmpty());
            var approved = preview(s);
            approved.accept().accept(approved.text());
            waitForResult(s);
            assertEquals(1, opened.size(), s.message);
            directory = opened.remove();
            assertTrue(directory.startsWith(profile));
            assertFalse(directory.startsWith(paper.directory()));
            var text = Files.readString(directory.resolve("main.tex"));
            assertTrue(text.contains("Ada Example") && text.contains("Atlas College"));
            assertTrue(text.contains("Local study group"));
            assertFalse(text.contains("Cloudbird") || text.contains("secret@example.test"));
            try (var copy = Loader.loadPDF(Files.readAllBytes(directory.resolve("main.pdf")));
                 var blind = Loader.loadPDF(original)) {
                var stripper = new PDFTextStripper();
                String signed = stripper.getText(copy);
                assertTrue(signed.contains("Ada Example") && signed.contains("Atlas College"));
                assertTrue(signed.contains("Local study group"));
                String anonymous = stripper.getText(blind);
                assertFalse(anonymous.contains("Ada Example") || anonymous.contains("Local study group"));
            }
            assertTrue(Files.isRegularFile(directory.resolve("SHA256SUMS")));
            assertFalse(cards.snapshot(id, 1).anonymous());
        }
        cards.save(CARD.replace("Ada Example", "Later Example"));
        try (var s = open(profile)) {
            var frozen = request(s);
            assertTrue(frozen.text().contains("Ada Example") && !frozen.text().contains("Later Example"));
            frozen.accept().accept(frozen.text());
            waitForResult(s);
            assertEquals(directory, opened.remove());
        }
        assertEquals(source, book.store().readVersion(id, 1));
        assertFalse(source.contains("Ada Example"));
        assertArrayEquals(original, book.store().readPdf(id, 1));
        assertTrue(book.articleBuildVerified(id, 1));
        assertEquals(paper, book.store().open(id));
    }
}
