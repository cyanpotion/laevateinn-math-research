package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioQueueDisabledTest {
    private record Preview(String title, String text, Consumer<String> accept) {
        void confirm() { accept.accept(text); }
    }

    private final ArrayDeque<Preview> previews = new ArrayDeque<>();
    private ResearchSession room;
    private Path profile;
    private Path bindings;
    private UUID owner;
    private UUID other;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        profile = home.resolve("player");
        bindings = profile.resolve("send-accounts.json");
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the synthetic question.");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        room.editor = (title, text, accept) -> previews.add(new Preview(title, text, accept));
        owner = advisor.addAccount("账号甲");
        other = advisor.addAccount("账号乙");
        advisor.login(owner);
        advisor.login(other);
        selectPreferred(owner);
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
        room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count leaves."));
        room.queue.act("queue_open");
        room.queue.act("queue_add_all");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void selectPreferred(UUID id) {
        assertTrue(room.advisor.followPriority());
        assertEquals(id, room.advisor.selectedAccount().orElseThrow());
        var selected = room.advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElseThrow();
        room.advisor.seedModels(selected, List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    private Preview preview(String alias) throws Exception {
        room.queue.act("queue_start");
        assertEquals(1, previews.size(), () -> room.message);
        var preview = previews.remove();
        assertTrue(preview.title.contains(alias));
        return preview;
    }

    @Test void disablingDuringPreviewDoesNotBindANewCardOrBlockTheNextAccount() throws Exception {
        var stale = preview("账号甲");
        SyntheticAccounts.open(profile).setEnabled(owner, false);
        stale.confirm();
        assertFalse(room.queue.active(), () -> room.message);
        assertFalse(room.queue.tick());
        assertTrue(Files.notExists(bindings));
        selectPreferred(other);
        preview("账号乙").confirm();
        assertTrue(room.queue.active());
        String id = room.queue.approvedPapers().getFirst();
        assertEquals(other.toString(), JSON.readTree(bindings.toFile()).path(id).textValue());
    }

    @Test void aDisabledOwnerNeedsAFreshPreviewForAPreviouslyPausedBatch() throws Exception {
        preview("账号甲").confirm();
        room.queue.act("queue_pause");
        var original = Files.readAllBytes(bindings);
        var stale = preview("账号甲");
        SyntheticAccounts.open(profile).setEnabled(owner, false);
        stale.confirm();
        assertFalse(room.queue.active(), () -> room.message);
        selectPreferred(other);
        room.queue.act("queue_start");
        assertTrue(previews.isEmpty());
        assertTrue(room.message.contains("逐篇复核"));
        room.advisor.enableAccount(owner, true);
        selectPreferred(owner);
        stale.confirm();
        assertFalse(room.queue.tick());
        assertArrayEquals(original, Files.readAllBytes(bindings));
        assertTrue(room.notebook.store().list().isEmpty());
        preview("账号甲").confirm();
        assertTrue(room.queue.active());
    }

    @Test void aUsageStopDuringPreviewLeavesTheCardUnbound() throws Exception {
        var stale = preview("账号甲");
        SyntheticAccounts.open(profile).markUsageLimited(owner);
        stale.confirm();
        assertFalse(room.queue.active());
        assertTrue(Files.notExists(bindings));
        selectPreferred(other);
        preview("账号乙").confirm();
        assertTrue(room.queue.active());
    }

    @Test void onlyNewApprovalsRequireTheOwnerToRemainEnabled() throws Exception {
        var current = preview("账号甲");
        var settings = SyntheticAccounts.open(profile);
        settings.markUsageLimited(other);
        current.confirm();
        var approved = room.queue.approvedPapers();
        assertEquals(1, approved.size());
        settings.setEnabled(owner, false);
        assertTrue(room.queue.tick()); // Begin local creation, before the next tick can dispatch a request.
        assertFalse(room.advisor.profiles().getFirst().enabled());
        assertEquals(approved, room.queue.approvedPapers());
        assertEquals(owner.toString(), JSON.readTree(bindings.toFile()).path(approved.getFirst()).textValue());
        room.queue.act("queue_pause");
    }
}
