package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioThreadBackendTest {
    @Test void historySelectionTracksTheExactConversationAccountAndToolGrants(@TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("Synthetic registration");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            var account = StudioConsent.previewAccount(advisor.profiles());
            advisor.seedModels(account, List.of(new Model("gpt-5.4", "Test", List.of("high", "low"))));
            var choice = new Advisor.Choice("gpt-5.4", "high");
            room.chat.open(room);
            var dialogue = room.chat.dialogue;
            dialogue.choice(choice);
            var started = dialogue.startedAt();
            boolean search = dialogue.autoSearch();
            String settings = StudioThreadBackend.settings(room, account, choice, search, started);
            assertTrue(settings.matches("[0-9a-f]{64}"));
            assertEquals(settings, StudioThreadBackend.settings(room, account, choice, search, Instant.parse(started.toString())));
            assertNotEquals(settings, StudioThreadBackend.settings(room, account, choice, search, started.plusMillis(1)));
            assertNotEquals(settings, StudioThreadBackend.settings(room, account, choice, !search, started));
            assertNotEquals(settings, StudioThreadBackend.settings(room, account, new Advisor.Choice("gpt-5.4", "low"),
                    search, started));
            boolean approvals = room.questions.approvalsEnabled();
            room.questions.setApprovals(room, !approvals);
            assertNotEquals(settings, StudioThreadBackend.settings(room, account, choice, search, started));
            room.questions.setApprovals(room, approvals);
            var services = new CodexMcpServices(profile, owner);
            services.save(null, new CodexMcpServices.Entry("test", "https://example.org/mcp",
                    true, Set.of("lookup"), Set.of()));
            assertNotEquals(settings, StudioThreadBackend.settings(room, account, choice, search, started));
            services.remove("test");
            assertEquals(settings, StudioThreadBackend.settings(room, account, choice, search, started));

            var selected = new Binding(UUID.randomUUID(), UUID.randomUUID(), "0".repeat(64), settings);
            var pending = dialogue.begin(room, "Question");
            assertTrue(dialogue.completed(room, pending, "Answer", List.of(), false, "", selected));
            assertTrue(dialogue.canRestore(room));
            var task = StudioThreadBackend.open(room, selected, () -> {});
            int original = dialogue.current();
            dialogue.create();
            assertThrows(IOException.class, task::inspect);
            assertTrue(dialogue.select(original));
            advisor.login(owner);
            assertThrows(IOException.class, task::inspect);
            assertFalse(Files.exists(profile.resolve("chat").resolve(owner.toString()).resolve("queues")));
        }
    }
}
