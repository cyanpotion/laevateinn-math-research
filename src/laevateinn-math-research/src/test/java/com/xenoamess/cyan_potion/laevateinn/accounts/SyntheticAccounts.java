package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Test-only local registrations, sharing an identity label but never a token. */
public final class SyntheticAccounts {
    private SyntheticAccounts() { }

    /** Exercise the real roster without creating an OAuth client or opening a browser. */
    public static ChatGptAccounts open(Path directory) throws IOException {
        return open(directory, false, id -> Refresh.OK);
    }

    public enum Refresh { OK, OFFLINE, EXPIRED }

    /** Model the first token refresh after restoring previously verified local registrations. */
    public static ChatGptAccounts restore(Path directory, Function<UUID, Refresh> refresh) throws IOException {
        return open(directory, true, refresh);
    }

    private static ChatGptAccounts open(Path directory, boolean remember, Function<UUID, Refresh> refresh)
            throws IOException {
        return new ChatGptAccounts(directory, remember, path -> new ChatGptAccounts.Session() {
            private Account current;

            @Override public boolean restore() {
                current = new Account("same@example.test", true);
                return true;
            }

            @Override public boolean remembered() {
                return remember && current != null;
            }

            @Override public Optional<Account> account() {
                return Optional.ofNullable(current);
            }

            @Override public Account login() throws IOException {
                var json = new ObjectMapper();
                var file = path.resolve("chatgpt-registration.json").toFile();
                var binding = (ObjectNode) json.readTree(file);
                if (!binding.hasNonNull("client")) {
                    binding.put("client", "test-" + path.getFileName()).put("subjectHash", "synthetic");
                    json.writeValue(file, binding);
                }
                return current = new Account("same@example.test", true);
            }

            @Override public String accessToken() throws IOException {
                return switch (refresh.apply(UUID.fromString(path.getFileName().toString()))) {
                    case OK -> "synthetic-" + path.getFileName();
                    case OFFLINE -> throw new IOException("SENSITIVE CONNECTION");
                    case EXPIRED -> {
                        current = null;
                        throw new IOException("SENSITIVE GRANT");
                    }
                };
            }

            @Override public boolean logout() {
                current = null;
                return true;
            }
        });
    }
}
