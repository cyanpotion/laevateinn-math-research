package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class StudioAccountActionsTest {
    @TempDir Path root;
    private final StudioAccountActions actions = new StudioAccountActions();

    private ResearchSession open() throws IOException {
        return new ResearchSession(root, root.resolve("profile"), false);
    }

    private static List<String> aliases(ResearchSession s) {
        return s.advisor.profiles().stream().map(Profile::alias).toList();
    }

    @Test void localAliasOnlyChangesTheChosenRegistration() throws IOException {
        try (var s = open()) {
            for (int i = 1; i <= 5; i++) actions.saveAlias(s, null, "研究组 " + i);
            assertEquals(1, actions.page());
            var id = s.advisor.profiles().getFirst().id();
            actions.saveAlias(s, id, "研究组 2");
            assertEquals("研究组 1", aliases(s).getFirst());
            actions.saveAlias(s, id, "  自用  ");
            assertEquals("自用", aliases(s).getFirst());
            assertTrue(s.advisor.profiles().stream().allMatch(row -> row.identity().isEmpty()));
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void movingAcrossPagesPreservesTheRegistrationAndOrderOnDisk() throws IOException {
        try (var s = open()) {
            for (int i = 0; i < 6; i++) s.advisor.addAccount("A" + i);
            actions.press(s, "account_down_3");
            assertEquals(1, actions.page());
            assertEquals("A3", aliases(s).get(4));
            actions.press(s, "account_up_4");
            assertEquals(0, actions.page());
            assertEquals("A3", aliases(s).get(3));
            actions.press(s, "account_next");
            actions.press(s, "account_next");
            assertEquals(1, actions.page());
            assertThrows(IllegalArgumentException.class, () -> actions.press(s, "account_down_0"));
            actions.press(s, "account_drag_5");
            actions.release(s, 160, 250);
            actions.release(s, 160, 330);
            actions.press(s, "account_previous");
            assertEquals(0, actions.page());
        }
        try (var s = open()) {
            assertEquals(List.of("A0", "A1", "A2", "A3", "A5", "A4"), aliases(s));
            assertTrue(s.advisor.selectedAccount().isEmpty());
        }
    }

    @Test void staleDragOrDropOutsideTheListNeverMovesAnotherRegistration() throws IOException {
        try (var s = open()) {
            for (int i = 0; i < 5; i++) s.advisor.addAccount("A" + i);
            actions.press(s, "account_drag_1");
            actions.release(s, 160, 307);
            actions.press(s, "account_drag_1");
            actions.cancelDrag();
            actions.release(s, 160, 250);
            actions.press(s, "account_drag_1");
            actions.press(s, "account_next");
            actions.release(s, 160, 250);
            assertEquals(List.of("A0", "A1", "A2", "A3", "A4"), aliases(s));
            actions.press(s, "account_previous");
            actions.press(s, "account_drag_1");
            s.advisor.moveAccount(s.advisor.profiles().get(2).id(), 0);
            actions.release(s, 160, 250);
            assertEquals(List.of("A2", "A0", "A1", "A3", "A4"), aliases(s));
        }
    }

    @Test void busyRequestPreventsAccountActivationAndInvalidatesPendingDrag() throws Exception {
        var finish = new CountDownLatch(1);
        try (var s = open()) {
            s.advisor.addAccount("one");
            s.advisor.addAccount("two");
            actions.press(s, "account_drag_1");
            s.async("测试处理中", () -> {
                finish.await(10, TimeUnit.SECONDS);
                return () -> { };
            });
            actions.release(s, 160, 250);
            actions.press(s, "account_select_1");
            actions.press(s, "account_down_0");
            actions.saveAlias(s, null, "three");
            assertEquals("测试处理中", s.progress);
            assertTrue(s.advisor.selectedAccount().isEmpty());
            assertEquals(List.of("one", "two"), aliases(s));
        } finally {
            finish.countDown();
        }
    }

    @Test void unsignedProfilesCannotBeActivatedOrResumed() throws IOException {
        try (var s = open()) {
            s.advisor.addAccount("one");
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_select_0"));
            assertThrows(IllegalStateException.class, () -> actions.press(s, "account_resume_0"));
            assertTrue(s.advisor.selectedAccount().isEmpty());
            assertTrue(s.progress.isEmpty());
        }
    }
}
