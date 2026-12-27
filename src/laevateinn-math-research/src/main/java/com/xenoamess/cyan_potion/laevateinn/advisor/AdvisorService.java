package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** Keeps credentials on the service side of the boundary, outside prompts and UI state. */
interface AdvisorService extends AutoCloseable {
    Optional<ChatGptAuth.Account> account();
    void login() throws IOException, InterruptedException;
    boolean logout();
    List<Model> models() throws IOException, InterruptedException;
    String reply(String slug, String effort, String instructions, String input, boolean search,
                 Consumer<String> delta) throws IOException, InterruptedException;
    @Override void close();

    record Direct(ChatGptAuth auth, ResponsesClient responses) implements AdvisorService {
        @Override public Optional<ChatGptAuth.Account> account() {
            return auth.account();
        }

        @Override public void login() throws IOException, InterruptedException {
            auth.login();
        }

        @Override public boolean logout() {
            return auth.logout();
        }

        @Override public List<Model> models() throws IOException, InterruptedException {
            return responses.models(auth.accessToken());
        }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            return request(responses, auth.accessToken(), slug, effort, instructions, input, search, delta);
        }

        @Override public void close() {
            responses.close();
        }
    }

    /** Never look up the currently selected token on behalf of an older task. */
    record Registered(ChatGptAccounts accounts, UUID owner, ResponsesClient responses) implements AdvisorService {
        @Override public Optional<ChatGptAuth.Account> account() {
            return accounts.profiles().stream().filter(p -> p.id().equals(owner))
                    .findFirst().flatMap(ChatGptAccounts.Profile::identity);
        }

        @Override public void login() throws IOException, InterruptedException {
            accounts.login(owner);
        }

        @Override public boolean logout() {
            return owner == null || accounts.logout(owner);
        }

        @Override public List<Model> models() throws IOException, InterruptedException {
            return responses.models(accounts.accessToken(owner));
        }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            return request(responses, accounts.accessToken(owner), slug, effort, instructions, input, search, delta);
        }

        ResponsesClient.Result round(String slug, String effort, String instructions, String input, boolean search,
                                     Consumer<String> delta, Consumer<ResponsesClient.Progress> progress)
                throws IOException, InterruptedException {
            return responses.respondRound(accounts.accessToken(owner), slug, effort, instructions, input,
                    search, delta, progress);
        }

        @Override public void close() {
            responses.close();
        }
    }

    private static String request(ResponsesClient responses, String token, String slug, String effort,
                                  String instructions, String input, boolean search, Consumer<String> delta)
            throws IOException, InterruptedException {
        return (search
                ? responses.respondWithSearch(token, slug, effort, instructions, input, delta)
                : responses.respond(token, slug, effort, instructions, input, false, Map.of(), 1, delta)).text();
    }
}
