package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Real local reports and consent previews with a synthetic account and a headless dialog. */
@Timeout(120)
final class DeskRestartTest {
    @TempDir Path home;
    private final Profile account = new Profile(UUID.randomUUID(), "Local",
            Optional.of(new Account("local@example.test", true)), Optional.empty(), true, false);

    private record Prompt(String text, ResearchSession.Edit confirm) {}

    @Test void aPendingPreviewCannotReplaceAnotherPapersExcerptOrReappearOnRestart() throws Exception {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String first = write(notebook, profile, "Triangle", "How many edges does K3 have?", "2024-03-07");
        String second = write(notebook, profile, "Unordered pairs", "How many unordered pairs?", "2025-04-08");
        assertNotEquals(first, second);
        assertEquals(notebook.store().readVersion(first, 1), notebook.store().readVersion(second, 1));
        var previews = new StudioConsent(profile);
        try (var room = new ResearchSession(home, profile, false)) {
            var a = preview(room, profile, previews, first);
            assertTrue(a.text.contains("2024-03-07"));
            assertFalse(a.text.contains("2025-04-08"));
            var b = preview(room, profile, previews, second);
            assertTrue(b.text.contains("2025-04-08"));
            assertFalse(b.text.contains("2024-03-07"));
            // The first dialog returns late, after a different preview has superseded it.
            a.confirm.accept(a.text);
            assertFalse(Files.exists(profile.resolve("send-accounts.json")));
            // Exit while the second preview is still unconfirmed.
        }
        try (var room = new ResearchSession(home, profile, false)) {
            assertFalse(room.hasHelper());
            assertTrue(room.report.isBlank());
            assertTrue(room.reply.isBlank());
            var reopened = preview(room, profile, new StudioConsent(profile), first);
            assertTrue(reopened.text.contains("2024-03-07"));
            assertFalse(reopened.text.contains("2025-04-08"));
            assertFalse(Files.exists(profile.resolve("send-accounts.json")));
        }
    }

    private String write(Notebook notebook, Path profile, String topic, String question, String date) throws IOException {
        var card = notebook.topics().add(topic, question);
        String id = notebook.start(card.id(), "").id();
        notebook.saveDraft(id, "Pairs", "There are three pairs in a three-element set.");
        String form = StudioAssistantActions.template("prior", notebook, id, 1, home, profile)
                .replace("检索日期=", "检索日期=" + date)
                .replace("已查渠道=", "已查渠道=LocalBibliography");
        StudioAssistantActions.save("prior", notebook, id, 1, home, profile, form);
        return id;
    }

    private Prompt preview(ResearchSession room, Path profile, StudioConsent consent, String selected) throws Exception {
        press(room, "library");
        int index = room.papers.stream().map(p -> p.id()).toList().indexOf(selected);
        assertTrue(index >= 0);
        press(room, "book_" + index);
        assertEquals(selected, room.paper.id());
        press(room, "research_record");
        press(room, "assistants");
        press(room, "helper_prior");
        while (room.state().path("busy").asBoolean()) {
            room.tick();
            Thread.sleep(10);
        }
        assertTrue(room.hasHelper(), room.message);
        assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                JSON.createObjectNode().put("id", "excerpt")));
        String excerpt = StudioAssistantActions.excerpt("prior", room.notebook, room.paper.id(), room.edition,
                home, profile);
        String checked = StudioAssistantActions.checkedExcerpt(excerpt);
        assertFalse(checked.contains("LocalBibliography"));
        var dialogs = new ArrayList<Prompt>();
        consent.request(() -> List.of(account), (title, text, accepted) -> dialogs.add(new Prompt(text, accepted)),
                message -> fail(message), room.paper.id(), "讨论", checked,
                text -> fail("No preview was approved"));
        assertEquals(1, dialogs.size());
        return dialogs.getFirst();
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
