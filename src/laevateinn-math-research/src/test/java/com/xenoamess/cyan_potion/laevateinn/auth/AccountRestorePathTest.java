package com.xenoamess.cyan_potion.laevateinn.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledOnOs(OS.WINDOWS)
class AccountRestorePathTest {
    @TempDir Path home;

    @Test void caseOnlyChangesToProfilePathKeepProtectedLoginsWithTheirRenamedRows() throws Exception {
        Path profile = Files.createDirectory(home.resolve("ResearchDesk"));
        Path reopened = home.resolve("researchdesk");
        assumeTrue(Files.exists(reopened) && Files.isSameFile(profile, reopened));
        var setup = SyntheticAccounts.open(profile);
        UUID first = setup.add("常用");
        UUID second = setup.add("备用");
        setup.login(first);
        setup.login(second);
        setup.disconnect();
        save(profile, first, "first");
        save(reopened, second, "second");

        var editor = new ChatGptAccounts(profile, HttpClient.Builder.NO_PROXY, true);
        try {
            assertTrue(editor.remembered(first));
            assertTrue(editor.remembered(second));
            assertEquals(first, editor.preferredForNewTask().orElseThrow());
            editor.rename(first, "个人");
            editor.rename(second, "常用");
            editor.move(second, 0);
            assertEquals(second, editor.preferredForNewTask().orElseThrow());
            editor.setEnabled(second, false);
        } finally {
            editor.disconnect();
        }

        var accounts = new ChatGptAccounts(reopened, HttpClient.Builder.NO_PROXY, true);
        try {
            var rows = accounts.profiles();
            assertTrue(accounts.remembered(first));
            assertTrue(accounts.remembered(second));
            assertEquals(second, rows.getFirst().id());
            assertEquals("常用", rows.getFirst().alias());
            assertEquals("second", rows.getFirst().identity().orElseThrow().label());
            assertFalse(rows.getFirst().enabled());
            assertEquals(first, rows.getLast().id());
            assertEquals("个人", rows.getLast().alias());
            assertEquals("first", rows.getLast().identity().orElseThrow().label());
            assertEquals(first, accounts.preferredForNewTask().orElseThrow());
            assertTrue(rows.stream().noneMatch(ChatGptAccounts.Profile::selected));
        } finally {
            accounts.disconnect();
        }
    }

    @Test void previousPathSpellingRemainsReadableOnlyInTheSameDirectory() throws IOException {
        var original = Files.createDirectory(home.toRealPath().resolve("Desk"));
        var actual = home.resolve("desk");
        assumeTrue(Files.exists(actual) && Files.isSameFile(original, actual));
        var data = new byte[]{1, 2, 3};
        try (var vault = new SessionVault(original)) {
            vault.save("host", "client", "subject", data);
        }
        // Model a pre-update record created with the caller's spelling instead of the stored case.
        var staging = Files.move(original, home.resolve("staged"));
        Files.move(staging, actual);
        var renewed = new byte[]{4, 5, 6};
        try (var reopened = new SessionVault(original)) {
            assertArrayEquals(data, reopened.load("host", "client", "subject").orElseThrow());
            assertThrows(IOException.class, () -> reopened.load("host", "client", "other"));
            reopened.save("host", "client", "subject", renewed);
        }
        try (var again = new SessionVault(home.resolve("DESK"))) {
            assertArrayEquals(renewed, again.load("host", "client", "subject").orElseThrow());
        }
        var copy = Files.createDirectory(home.resolve("Copy"));
        Files.createDirectory(copy.resolve("session"));
        Files.copy(actual.resolve("session/renewal.bin"), copy.resolve("session/renewal.bin"));
        try (var other = new SessionVault(home.resolve("copy"))) {
            assertThrows(IOException.class, () -> other.load("host", "client", "subject"));
        }
    }

    private static void save(Path profile, UUID id, String label) throws IOException {
        var json = new ObjectMapper();
        var directory = profile.resolve("accounts").resolve(id.toString());
        var binding = json.readTree(directory.resolve("chatgpt-registration.json").toFile());
        var renewal = json.writeValueAsBytes(Map.of("version", 1, "binding", binding, "label", label,
                "scopes", List.of("chatgpt.tokens.use.direct"), "refresh", "synthetic-" + label));
        try (var vault = new SessionVault(directory)) {
            vault.save(binding.get("host").textValue(), binding.get("client").textValue(),
                    binding.get("subjectHash").textValue(), renewal);
        }
    }
}
