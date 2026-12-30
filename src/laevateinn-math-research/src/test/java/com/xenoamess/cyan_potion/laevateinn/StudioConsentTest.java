package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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

    @Test void disablingTheSelectedAccountBlocksNewPreviewsAndPendingApproval() throws IOException {
        var consent = new StudioConsent(profile);
        var pending = preview(consent, PAPER);
        active = new Profile(A.id(), A.alias(), A.identity(), A.lastVerifiedAt(), true, false,
                A.usageStoppedAt(), A.windows(), false);
        pending.confirm();
        assertTrue(status.contains("未发送"));
        StudioConsent.Dialog blocked = (title, text, accepted) -> fail("Disabled account opened a preview");
        consent.request(() -> List.of(active), blocked, message -> status = message,
                PAPER, "讨论", PAYLOAD, sent::add);
        assertTrue(status.contains("已启用"));
        assertThrows(StudioConsent.Unavailable.class, () -> consent.bindBatch(List.of(UUID.randomUUID().toString()),
                A, () -> List.of(active), () -> sent.add(PAYLOAD)));
        assertTrue(sent.isEmpty());
        assertFalse(Files.exists(index()));
    }

    @Test void aPinnedLoginCannotPreviewNewWorkAfterAnotherAccountMovesAhead() throws IOException {
        var consent = new StudioConsent(profile);
        var preferred = new Profile(B.id(), B.alias(), B.identity(), Optional.empty(), false, false);
        var rows = List.of(preferred, A);
        StudioConsent.Dialog blocked = (title, text, accepted) -> fail("Preview used the previous login");
        consent.request(() -> rows, blocked, message -> status = message, PAPER, "讨论", PAYLOAD, sent::add);
        assertTrue(status.contains("首选"), status);
        var blockedStart = assertThrows(StudioConsent.Unavailable.class, () -> consent.bindBatch(
                List.of(UUID.randomUUID().toString()), A, () -> rows, () -> sent.add(PAYLOAD)));
        assertTrue(blockedStart.getMessage().contains("首选"));
        assertTrue(sent.isEmpty());
        assertFalse(Files.exists(index()));
    }

    @Test void changingPriorityWithoutChangingSelectionInvalidatesEveryOpenPreview() throws IOException {
        var consent = new StudioConsent(profile);
        var other = new Profile(B.id(), B.alias(), B.identity(), Optional.empty(), false, false);
        var rows = new ArrayList<>(List.of(A, other));
        StudioConsent.Dialog editor = (title, text, accepted) -> dialogs.add(new Prompt(title, text, accepted));
        for (String scope : List.of(PAPER, "topics")) {
            consent.request(() -> rows, editor, message -> status = message, scope, "核对", PAYLOAD, sent::add);
            rows.addFirst(rows.removeLast());
            dialogs.getLast().confirm();
            assertTrue(sent.isEmpty());
            assertTrue(status.contains("重新预览"), status);
            rows.addFirst(rows.removeLast());
        }
        rows.addFirst(rows.removeLast());
        assertThrows(StudioConsent.Unavailable.class, () -> consent.bindBatch(
                List.of(UUID.randomUUID().toString()), A, () -> rows, () -> sent.add(PAYLOAD)));
        assertTrue(sent.isEmpty());
        assertFalse(Files.exists(index()));
    }

    @Test void firstApprovalStoresOnlyTheScopeAndRegistrationAndNeverSkipsPreview() throws Exception {
        var dialog = preview(new StudioConsent(profile), PAPER);
        assertEquals(PAYLOAD, dialog.text());
        assertTrue(dialog.title().contains(A.alias()));
        assertTrue(dialog.title().contains("可能消耗 ChatGPT 方案用量"));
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

    private static Profile withUsage(int used) throws IOException {
        var sample = UsageWindows.fromNotification(new ObjectMapper().readTree("""
                {"rateLimits":{"limitId":"codex","primary":{"usedPercent":%d,"windowDurationMins":300}}}
                """.formatted(used)), Instant.now()).orElseThrow();
        return new Profile(A.id(), A.alias(), A.identity(), A.lastVerifiedAt(), true, false,
                A.usageStoppedAt(), Optional.of(sample));
    }

    @Test void updatedCodexWindowsDoNotInvalidateSingleOrBatchApproval() throws Exception {
        var consent = new StudioConsent(profile);
        var single = preview(consent, PAPER);
        active = withUsage(50);
        single.confirm();
        assertEquals(List.of(PAYLOAD), sent);

        String next = UUID.randomUUID().toString();
        var previous = active;
        active = withUsage(100);
        consent.bindBatch(List.of(next), previous, () -> List.of(active), () -> sent.add(PAYLOAD));
        assertEquals(List.of(PAYLOAD, PAYLOAD), sent);
        var data = new ObjectMapper().readTree(index().toFile());
        assertEquals(A.id().toString(), data.path(PAPER).textValue());
        assertEquals(A.id().toString(), data.path(next).textValue());
    }

    @Test void aSingleResearchStartBindsOnlyThePaperAndNeverTransfersItImplicitly() throws Exception {
        var consent = new StudioConsent(profile);
        consent.bind("topics", A, () -> List.of(A), () -> sent.add(PAYLOAD));
        assertEquals(A.id(), consent.binding("topics"));
        assertThrows(StudioConsent.Unavailable.class,
                () -> consent.bind("topics", B, () -> List.of(B), () -> sent.add(PAYLOAD)));
        assertTrue(dialogs.isEmpty());
        assertEquals(List.of(PAYLOAD), sent);
        var data = new ObjectMapper().readTree(index().toFile());
        assertEquals(1, data.size());
        assertEquals(A.id().toString(), data.path("paper:topics").textValue());
    }

    @Test void failedResearchStartsRollBackOnlyNewBindings() throws IOException {
        var consent = new StudioConsent(profile);
        StudioConsent.Transfer failed = () -> { throw new IOException("Cannot start"); };
        assertThrows(IOException.class, () -> consent.bind(PAPER, A, () -> List.of(A), failed));
        assertFalse(Files.exists(index()));
        consent.bind(PAPER, A, () -> List.of(A), () -> sent.add(PAYLOAD));
        assertThrows(IOException.class, () -> consent.bind(PAPER, A, () -> List.of(A), failed));
        assertEquals(A.id(), consent.binding(PAPER));
        assertEquals(List.of(PAYLOAD), sent);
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

    @Test void reauthOrAccountRenameInvalidatesTheDisplayedChoiceWithoutLeakingTheIdentity() throws Exception {
        var consent = new StudioConsent(profile);
        for (var change : List.of(new Profile(A.id(), "新别名", A.identity(), Optional.empty(), true, false),
                new Profile(A.id(), A.alias(), A.identity(), Optional.empty(), false, false),
                new Profile(A.id(), A.alias(), A.identity(), Optional.of(Instant.EPOCH), true, false),
                new Profile(A.id(), A.alias(), Optional.of(new Account("other@example.test", true)),
                        Optional.empty(), true, false))) {
            active = A;
            var dialog = preview(consent, PAPER);
            active = change;
            dialog.confirm();
            assertTrue(sent.isEmpty());
            assertFalse(Files.exists(index()));
            assertTrue(status.contains("重新预览"));
            assertFalse(status.contains("example.test"));
        }
    }

    @Test void sameLabelAndVerificationTimeCannotTransferASingleApprovalToANewLogin() throws Exception {
        var consent = new StudioConsent(profile);
        var verified = Optional.of(Instant.EPOCH);
        var replacement = account(A.id(), A.alias());
        for (String scope : List.of("topics", PAPER)) {
            var first = new Profile(A.id(), A.alias(), A.identity(), verified, true, false);
            active = first;
            Prompt pending = preview(consent, scope);
            active = new Profile(A.id(), A.alias(), replacement.identity(), verified, true, false);
            assertEquals(first, active);
            assertNotSame(first.identity().orElseThrow(), active.identity().orElseThrow());
            pending.confirm();
            assertTrue(sent.isEmpty());
            assertFalse(Files.exists(index()));
            assertTrue(status.contains("重新预览"));
        }
    }

    @Test void reauthenticationAtSwitchHandoffRestoresTheOriginalPaperOwner() throws Exception {
        checkInvalidatedSwitch(account(B.id(), B.alias()));
    }

    @Test void aNewPreviewDuringTheBindingWriteCancelsTheEarlierHandoff() throws Exception {
        var consent = new StudioConsent(profile);
        consent.request(() -> {
            if (Files.exists(index())) {
                try {
                    preview(consent, "topics");
                } catch (IOException error) {
                    throw new AssertionError(error);
                }
            }
            return List.of(A);
        }, (title, text, accepted) -> dialogs.add(new Prompt(title, text, accepted)), message -> status = message,
                PAPER, "检查本次资料", PAYLOAD, sent::add);
        dialogs.getLast().confirm();
        assertEquals(2, dialogs.size());
        assertTrue(sent.isEmpty());
        assertFalse(Files.exists(index()));
        dialogs.getLast().confirm();
        assertEquals(List.of(PAYLOAD), sent);
        assertFalse(Files.readString(index()).contains(PAPER));
    }

    @Test void revokedPlanAtHandoffDoesNotReplaceTheEarlierBinding() throws Exception {
        checkInvalidatedSwitch(new Profile(B.id(), B.alias(), Optional.of(new Account("same@example.test", false)),
                Optional.empty(), true, false));
    }

    private void checkInvalidatedSwitch(Profile replacement) throws Exception {
        var consent = new StudioConsent(profile);
        preview(consent, PAPER).confirm();
        String original = Files.readString(index());
        consent.request(() -> {
            try {
                return List.of(Files.readString(index()).equals(original) ? B : replacement);
            } catch (IOException error) {
                throw new AssertionError(error);
            }
        }, (title, text, accepted) -> dialogs.add(new Prompt(title, text, accepted)), message -> status = message,
                PAPER, "检查本次资料", PAYLOAD, sent::add);
        dialogs.getLast().confirm();
        Prompt switchDialog = dialogs.getLast();
        assertTrue(switchDialog.text().contains("仅本次"));
        assertFalse(switchDialog.text().contains(A.alias()));
        assertFalse(switchDialog.text().contains(PAYLOAD));
        switchDialog.confirm();
        assertTrue(status.contains("未发送"));
        assertEquals(1, sent.size());
        assertEquals(original, Files.readString(index()));
    }

    @Test void revokedInitialApprovalLeavesNoRegistrationBehind() throws Exception {
        var consent = new StudioConsent(profile);
        consent.request(() -> Files.exists(index()) ? List.of() : List.of(A),
                (title, text, accepted) -> dialogs.add(new Prompt(title, text, accepted)), message -> status = message,
                PAPER, "检查本次资料", PAYLOAD, sent::add);
        dialogs.getLast().confirm();
        assertTrue(status.contains("未发送"));
        assertTrue(sent.isEmpty());
        assertFalse(Files.exists(index()));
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

    @Test void switchingAccountsRepeatsTheChannelAndSearchNoticeWithoutTheEditedPaper() throws Exception {
        var consent = new StudioConsent(profile);
        preview(consent, PAPER).confirm();
        active = B;
        String scope = "Codex 只读讨论 · 保留本机会话，不检索";
        consent.request(() -> List.of(active), (title, text, accepted) -> dialogs.add(new Prompt(title, text, accepted)),
                message -> status = message, PAPER, scope, PAYLOAD, sent::add);
        dialogs.getLast().action().accept("edited draft");
        Prompt confirmation = dialogs.getLast();
        assertTrue(confirmation.text().contains(scope), confirmation.text());
        assertTrue(confirmation.text().contains("可能消耗 ChatGPT 方案用量"));
        assertFalse(confirmation.text().contains(PAYLOAD) || confirmation.text().contains("edited draft"));
        confirmation.confirm();
        assertEquals(List.of(PAYLOAD, "edited draft"), sent);
    }

    @Test void aPaperNamedTopicsCanBeEditedWithoutRebindingOrEditingTheTopicHistory() throws Exception {
        var consent = new StudioConsent(profile);
        String pool = StudioConsent.scopeKey(ResearchSession.Screen.POOL, "topics");
        String paper = StudioConsent.scopeKey(ResearchSession.Screen.DESK, "topics");
        assertEquals(paper, StudioConsent.scopeKey(ResearchSession.Screen.RESEARCH, "topics"));
        preview(consent, pool).confirm();
        active = B;
        preview(consent, paper).action().accept("edited paper");
        assertEquals(List.of(PAYLOAD, "edited paper"), sent);
        preview(consent, pool).action().accept("edited history");
        assertTrue(status.contains("选题清单已改动"));
        assertEquals(2, sent.size());
        var data = new ObjectMapper().readTree(index().toFile());
        assertEquals(A.id().toString(), data.path("topics").textValue());
        assertEquals(B.id().toString(), data.path(paper).textValue());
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
