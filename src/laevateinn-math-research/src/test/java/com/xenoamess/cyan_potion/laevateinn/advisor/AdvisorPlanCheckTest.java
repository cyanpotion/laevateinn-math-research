package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class AdvisorPlanCheckTest {
    private static final Model FIRST = new Model("gpt-6.1-astra", "First", List.of("high", "xhigh"));
    private static final Model NEXT = new Model("gpt-6.2-astra", "Next", List.of("xhigh"));

    @TempDir Path home;
    private ChatGptAccounts accounts;
    private Advisor advisor;
    private Profile approved;
    private Choice choice;
    private List<Model> catalog = List.of(FIRST);
    private int requests;
    private Runnable opening = () -> {};
    private Answer answer = () -> "12";

    @BeforeEach void open() throws Exception {
        accounts = SyntheticAccounts.open(home);
        UUID owner = accounts.add("甲");
        accounts.login(owner);
        accounts.login(accounts.add("乙"));
        advisor = new Advisor(home, accounts, id -> {
            opening.run();
            return new Offline(id);
        });
        advisor.selectAccount(owner);
        approved = advisor.profiles().getFirst();
        choice = advisor.resolveChoice(null);
    }

    @AfterEach void close() {
        advisor.close();
    }

    @Test void comparesOnlyTheStrippedFinalAnswerOfOneIsolatedTurn() throws Exception {
        advisor.select(FIRST.slug(), "high");
        choice = advisor.resolveChoice(null);
        answer = () -> "　12\n";
        assertTrue(advisor.checkPlan(approved, choice));
        assertEquals(1, requests);
        answer = () -> "12。";
        assertFalse(advisor.checkPlan(approved, choice));
        assertEquals(2, requests);
        assertEquals(choice, advisor.resolveChoice(null));
    }

    @Test void aCorrectPreviewCannotSubstituteForCompletionOrExposeProviderText() {
        answer = () -> { throw new IOException("PRIVATE response"); };
        var notice = assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertFalse(notice.getMessage().contains("PRIVATE"));
        assertNull(notice.getCause());
        assertEquals(1, requests);
        answer = () -> "  ";
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(2, requests);
    }

    @Test void interruptionCannotExposeTheProviderMessage() {
        answer = () -> { throw new InterruptedException("PRIVATE provider text"); };
        var cancelled = assertThrows(InterruptedException.class, () -> advisor.checkPlan(approved, choice));
        assertNull(cancelled.getMessage());
        assertNull(cancelled.getCause());
        assertEquals(1, requests);
    }

    @Test void aPlanLimitStopsOnlyThisAccountWithoutRetry() throws Exception {
        var constructor = Failure.class.getDeclaredConstructor(Kind.class, String.class);
        constructor.setAccessible(true);
        var limit = constructor.newInstance(Kind.USAGE_LIMIT, "subscription_sharing_usage_limit_exceeded");
        answer = () -> { throw limit; };
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(1, requests);
        assertEquals(approved.id(), advisor.selectedAccount().orElseThrow());
        assertTrue(advisor.usageLimited());
        assertTrue(advisor.profiles().getLast().availableForNewTask());
        assertTrue(SyntheticAccounts.open(home).profiles().getFirst().usageLimited());
    }

    @Test void aDifferentDisplayAliasRequiresANewPreview() throws Exception {
        advisor.renameAccount(approved.id(), "丙");
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(0, requests);
    }

    @Test void aFreshGrantWithTheSameRegistrationAndLabelNeedsItsOwnApproval() throws Exception {
        var replacement = accounts.login(approved.id());
        assertEquals(approved.identity().orElseThrow(), replacement);
        assertNotSame(approved.identity().orElseThrow(), replacement);
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(0, requests);
    }

    @Test void changingPriorityNeverTransfersAnApproval() throws Exception {
        advisor.moveAccount(approved.id(), 1);
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(approved.id(), advisor.selectedAccount().orElseThrow());
        advisor.followPriority();
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(0, requests);
    }

    @Test void aDisableInAnotherWindowBlocksTheFirstRequest() throws Exception {
        SyntheticAccounts.open(home).setEnabled(approved.id(), false);
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertFalse(advisor.profiles().getFirst().enabled());
        assertEquals(0, requests);
    }

    @Test void aUsageStopInAnotherWindowPreventsDispatchWithoutFallback() throws Exception {
        SyntheticAccounts.open(home).markUsageLimited(approved.id());
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertTrue(advisor.usageLimited());
        assertEquals(approved.id(), advisor.selectedAccount().orElseThrow());
        assertEquals(0, requests);
    }

    @Test void aNewDefaultInvalidatesThePreviewEvenIfTheOldChoiceRemainsAvailable() throws Exception {
        catalog = List.of(FIRST, NEXT);
        advisor.refreshModels();
        assertEquals(choice, advisor.resolveChoice(choice));
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        catalog = List.of(NEXT);
        advisor.refreshModels();
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(0, requests);
    }

    @Test void rechecksThePreferredEffortAtDispatchAndBeforeAdoptingAReply() {
        opening = () -> advisor.select(FIRST.slug(), "high");
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(0, requests);
        opening = () -> {};
        advisor.select("", "xhigh");
        answer = () -> {
            advisor.select(FIRST.slug(), "high");
            return "12";
        };
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(1, requests);
    }

    @Test void discardsACompletedAnswerAfterTheLoginIsReplaced() {
        answer = () -> {
            accounts.login(approved.id());
            return "12";
        };
        assertThrows(Advisor.Notice.class, () -> advisor.checkPlan(approved, choice));
        assertEquals(1, requests);
    }

    @FunctionalInterface
    private interface Answer {
        String finish() throws IOException, InterruptedException;
    }

    private final class Offline implements AdvisorService {
        private final UUID owner;
        Offline(UUID owner) { this.owner = owner; }

        @Override public Optional<Account> account() { return fail(); }
        @Override public void login() { fail(); }
        @Override public boolean logout() { return owner == null || accounts.logout(owner); }
        @Override public void close() {}
        @Override public List<Model> models() { return catalog; }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            requests++;
            assertEquals(approved.id(), owner);
            assertEquals(choice, new Choice(slug, effort));
            assertEquals("", instructions);
            assertFalse(search);
            assertEquals("只回答一个整数。三行四列共有多少格？", input);
            delta.accept("12");
            return answer.finish();
        }
    }
}
