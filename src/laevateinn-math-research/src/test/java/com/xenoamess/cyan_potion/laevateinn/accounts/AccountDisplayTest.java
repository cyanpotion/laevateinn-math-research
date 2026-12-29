package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpHeaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AccountDisplayTest {
    @TempDir Path home;

    @Test void newAliasesMustStillBeDistinctNonemptySingleLinesOnTheAccountCard() throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("Ｌａｂ");
        var other = accounts.add("个人");
        var path = home.resolve("accounts/roster.json");
        var initial = Files.readAllBytes(path);
        for (String invalid : List.of("lab", "\u00a0LAB\u00a0", "\u00a0", "\u200b",
                "甲\u2028乙", "甲\u2029乙")) {
            assertThrows(IllegalArgumentException.class, () -> accounts.add(invalid));
            assertThrows(IllegalArgumentException.class, () -> accounts.rename(other, invalid));
            assertArrayEquals(initial, Files.readAllBytes(path));
        }
        accounts.rename(owner, "Lab");
        assertEquals("Lab", SyntheticAccounts.open(home).profiles().getFirst().alias());
    }

    @Test void reorderingAndRenamingNeverReassignReadingsBetweenEqualLoginLabels() throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var a = accounts.add("A");
        var b = accounts.add("B");
        var loginA = accounts.login(a);
        var loginB = accounts.login(b);
        assertEquals(loginA, loginB);
        assertNotSame(loginA, loginB);
        var now = Instant.now();
        var readingA = reading(now, "25");
        var readingB = reading(now, "75");
        var later = reading(now.plusSeconds(1), "90");
        accounts.select(a);
        accounts.observeWindows(a, loginA, readingA);
        accounts.rename(a, "C");
        accounts.rename(b, "A");
        accounts.move(b, 0);
        assertTrue(accounts.profiles().getLast().selected());
        assertEquals(b, accounts.preferredForNewTask().orElseThrow());
        accounts.select(b);
        accounts.observeWindows(b, loginB, readingB);
        accounts.observeWindows(a, loginA, later);
        accounts.observeWindows(b, loginA, later);
        var rows = accounts.profiles();
        assertSame(later, rows.getLast().windows().orElseThrow());
        assertSame(readingB, rows.getFirst().windows().orElseThrow());
        accounts.setEnabled(a, false);
        accounts.observeWindows(a, loginA, reading(now.plusSeconds(2), "5"));
        accounts.login(b);
        accounts.observeWindows(b, loginB, later);
        assertTrue(accounts.profiles().getFirst().windows().isEmpty());
        assertSame(later, accounts.profiles().getLast().windows().orElseThrow());
        var reopened = SyntheticAccounts.open(home).profiles();
        assertEquals(List.of("A", "C"), reopened.stream().map(ChatGptAccounts.Profile::alias).toList());
        assertTrue(reopened.stream().allMatch(row -> row.windows().isEmpty()));
    }

    @Test void aClockCorrectionCannotPreventNewReadingsOrAllowOlderRepliesToReplaceThem() throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("A");
        var login = accounts.login(owner);
        accounts.select(owner);
        var now = Instant.now();
        accounts.observeWindows(owner, login, reading(now.plusSeconds(3600), "25"));
        var fresh = reading(now, "75");
        accounts.observeWindows(owner, login, fresh);
        accounts.observeWindows(owner, login, reading(now.minusSeconds(2), "90"));
        assertSame(fresh, accounts.profiles().getFirst().windows().orElseThrow());
    }

    @Test void sparseNotificationsKeepTheOtherWindowOnlyForTheSameLogin() throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("A");
        var login = accounts.login(owner);
        var start = Instant.now().minusSeconds(120);
        var primary = reading(start, "25");
        var secondary = UsageWindows.fromNotification(new ObjectMapper().readTree("""
                {"rateLimits":{"limitId":"codex","primary":null,
                  "secondary":{"usedPercent":40,"windowDurationMins":10080}}}
                """), start.plusSeconds(60)).orElseThrow();
        accounts.observeWindows(owner, login, primary);
        accounts.observeWindows(owner, login, secondary);
        var combined = accounts.profiles().getFirst().windows().orElseThrow();
        var now = secondary.observedAt();
        assertEquals(List.of(primary.details(now).getFirst(), secondary.details(now).getFirst()), combined.details(now));
        assertEquals(now, combined.observedAt());
        assertEquals(start.plusSeconds(300), combined.nextChangeAfter(now).orElseThrow());
        assertEquals(secondary.rows(start.plusSeconds(300)), combined.rows(start.plusSeconds(300)));
        assertTrue(combined.rows(now.plusSeconds(300)).isEmpty());

        var nextLogin = accounts.login(owner);
        accounts.observeWindows(owner, nextLogin, primary);
        accounts.observeWindows(owner, login, secondary);
        assertSame(primary, accounts.profiles().getFirst().windows().orElseThrow());
    }

    private static UsageWindows reading(Instant time, String used) {
        return UsageWindows.fromHeaders(HttpHeaders.of(Map.of(
                "x-codex-primary-used-percent", List.of(used),
                "x-codex-primary-window-minutes", List.of("300")), (k, v) -> true), time).orElseThrow();
    }
}
