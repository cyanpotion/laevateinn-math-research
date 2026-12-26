package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioConsentTest {
    private static final String PAPER = "paper_1";
    private static final String PAYLOAD = "private manuscript";
    private static final Profile A = account(UUID.randomUUID(), "个人账号");
    private static final Profile B = account(UUID.randomUUID(), "实验室账号");
    @TempDir Path profile;

    private record Prompt(String title, String text, ResearchSession.Edit action) {
        void confirm() throws IOException { action.accept(text); }
    }

    private final List<Prompt> dialogs = new ArrayList<>();
    private final List<String> sent = new ArrayList<>();
    private Profile active = A;
    private String status;

    private static Profile account(UUID id, String alias) {
        return new Profile(id, alias, Optional.of(new Account("same@example.test", true)), Optional.empty(), true, false);
    }

    private Path index() { return profile.resolve("send-accounts.json"); }

    private Prompt preview(StudioConsent consent, String scope) throws IOException {
        int before = dialogs.size();
        consent.request(() -> List.of(active), (title, text, accepted) -> dialogs.add(new Prompt(title, text, accepted)),
                message -> status = message, scope, "只发送预览内容", PAYLOAD, sent::add);
        assertEquals(before + 1, dialogs.size());
        return dialogs.getLast();
    }

    @Test void unsignedDesktopSessionDoesNotOpenAnEditor() throws IOException {
        try (var session = new ResearchSession(profile.resolve("game"), profile, false)) {
            new StudioConsent(profile).request(session, PAPER, "讨论", PAYLOAD, sent::add);
            assertTrue(session.message.contains("已授权"));
            assertTrue(sent.isEmpty());
            assertFalse(Files.exists(index()));
        }
    }

    @Test void firstApprovalStoresOnlyTheScopeAndRegistrationAndNeverSkipsPreview() throws Exception {
        var dialog = preview(new StudioConsent(profile), PAPER);
        assertEquals(PAYLOAD, dialog.text());
        assertTrue(dialog.title().contains(A.alias()));
        assertFalse(dialog.title().contains("example.test"));
        assertFalse(Files.exists(index()));
        dialog.action().accept("edited");
        dialog.confirm();
        assertEquals(List.of("edited"), sent);
        var data = new ObjectMapper().readTree(index().toFile());
        assertEquals(1, data.size());
        assertEquals(A.id().toString(), data.path(PAPER).textValue());
        active = account(A.id(), "换过别名");
        var next = preview(new StudioConsent(profile), PAPER);
        assertTrue(next.title().contains(active.alias()));
        assertEquals(1, sent.size());
        next.confirm();
        assertEquals(2, dialogs.size());
        assertEquals(List.of("edited", PAYLOAD), sent);
    }

    @Test void switchedAccountNeedsIndependentApprovalOfTheEditedSelection() throws Exception {
        var consent = new StudioConsent(profile);
        preview(consent, PAPER).confirm();
        String initial = Files.readString(index());
        active = B;
        preview(consent, PAPER).action().accept("approved excerpt");
        var switched = dialogs.getLast();
        assertTrue(switched.title().contains("新账号"));
        assertTrue(switched.text().contains(B.alias()));
        assertFalse(switched.text().contains("approved excerpt"));
        assertEquals(initial, Files.readString(index()));
        assertEquals(1, sent.size());
        // A cancelled dialog has no callback. Its restart must still require confirmation.
        preview(consent, PAPER).action().accept("new excerpt");
        switched.confirm();
        assertEquals(1, sent.size());
        var confirmation = dialogs.getLast();
        confirmation.confirm();
        confirmation.confirm();
        assertEquals(List.of(PAYLOAD, "new excerpt"), sent);
        assertTrue(Files.readString(index()).contains(B.id().toString()));
        assertFalse(Files.readString(index()).contains(A.id().toString()));
    }

    @Test void changesDuringEitherDialogBlockTransmissionAndPreservePreviousBinding() throws Exception {
        var consent = new StudioConsent(profile);
        Prompt original = preview(consent, PAPER);
        active = B;
        original.confirm();
        assertTrue(sent.isEmpty());
        assertFalse(Files.exists(index()));
        preview(consent, PAPER).confirm();
        String saved = Files.readString(index());
        active = A;
        preview(consent, PAPER).confirm();
        active = B;
        dialogs.getLast().confirm();
        assertTrue(status.contains("未发送"));
        assertEquals(1, sent.size());
        assertEquals(saved, Files.readString(index()));
        var latest = preview(consent, PAPER);
        active = new Profile(B.id(), B.alias(), B.identity(), Optional.empty(), true, true);
        latest.confirm();
        assertEquals(1, sent.size());
    }

    @Test void topicsAndPapersHaveSeparateOwnersAndChangedTopicRequestsAreBlocked() throws Exception {
        var consent = new StudioConsent(profile);
        preview(consent, PAPER).confirm();
        active = B;
        preview(consent, "topics").action().accept("partial history");
        assertEquals(1, sent.size());
        preview(consent, "topics").confirm();
        preview(consent, "paper_2").confirm();
        var data = new ObjectMapper().readTree(index().toFile());
        assertEquals(A.id().toString(), data.path(PAPER).textValue());
        assertEquals(B.id().toString(), data.path("topics").textValue());
        assertEquals(B.id().toString(), data.path("paper_2").textValue());
        active = A;
        preview(consent, "topics").confirm();
        dialogs.getLast().action().accept("改过确认说明");
        assertEquals(3, sent.size());
        assertTrue(status.contains("未发送"));
    }

    @Test void staleIndexAndMalformedStorageDoNotBypassAccountCheck() throws Exception {
        var pending = preview(new StudioConsent(profile), PAPER);
        active = B;
        preview(new StudioConsent(profile), PAPER).confirm();
        active = A;
        pending.confirm();
        assertEquals(1, sent.size());
        assertTrue(Files.readString(index()).contains(B.id().toString()));
        Files.writeString(index(), "{\"paper_1\":\"broken\"}");
        assertThrows(IOException.class, () -> preview(new StudioConsent(profile), PAPER));
        assertEquals("{\"paper_1\":\"broken\"}", Files.readString(index()));
    }
}
