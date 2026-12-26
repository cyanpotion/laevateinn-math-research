package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** Test-only local registrations, sharing an identity label but never a token. */
public final class SyntheticAccounts {
    private SyntheticAccounts() { }

    /** Exercise the real roster without creating an OAuth client or opening a browser. */
    public static ChatGptAccounts open(Path directory) throws IOException {
        return new ChatGptAccounts(directory, path -> new ChatGptAccounts.Session() {
            private Account current;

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

            @Override public String accessToken() {
                return "synthetic-" + path.getFileName();
            }

            @Override public boolean logout() {
                current = null;
                return true;
            }
        });
    }
}
