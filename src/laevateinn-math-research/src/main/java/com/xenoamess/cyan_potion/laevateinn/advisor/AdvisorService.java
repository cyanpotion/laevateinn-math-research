package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.AccessToken;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ReconnectCheck;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.WebSearch;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** Keeps credentials on the service side of the boundary, outside prompts and UI state. */
interface AdvisorService extends AutoCloseable {
    Optional<ChatGptAuth.Account> account();
    void login() throws IOException, InterruptedException;
    default void login(ChatGptAuth.Browser browser) throws IOException, InterruptedException { login(); }
    boolean logout();
    List<Model> models() throws IOException, InterruptedException;

    /** Only network adapters can reconnect. An in-memory catalog has no extra dispatch. */
    default List<Model> models(ReconnectCheck reconnect) throws IOException, InterruptedException {
        return models();
    }

    /** Inspect only the login captured for this catalog and usage check. */
    default List<Model> inspectModels(ChatGptAuth.Account expected) throws IOException, InterruptedException {
        if (expected == null || account().orElse(null) != expected) {
            throw new IOException("账号登录状态已变更，请重新核对。");
        }
        return models();
    }

    String reply(String slug, String effort, String instructions, String input, boolean search,
                 Consumer<String> delta) throws IOException, InterruptedException;

    /** A text-only adapter cannot attest that a specific page was opened. */
    default ResponsesClient.DrawResult draw(String slug, String effort, String instructions, String input,
                                            Consumer<String> delta) throws IOException, InterruptedException {
        return new ResponsesClient.DrawResult(reply(slug, effort, instructions, input, true, delta),
                List.of(), List.of());
    }

    /** A single-turn adapter must never silently discard history or flatten the speaker roles. */
    default String reply(String slug, String effort, String instructions, List<Turn> history, String input,
                         boolean search, Consumer<String> delta) throws IOException, InterruptedException {
        if (!history.isEmpty()) throw new IOException("当前连接不支持多轮对话。");
        return reply(slug, effort, instructions, input, search, delta);
    }

    /** Never substitute a required search or a plain reply that would drop history or sources. */
    default ResponsesClient.Result chatWithSearch(String slug, String effort, String instructions, List<Turn> history,
                                                  String input, Consumer<String> delta)
            throws IOException, InterruptedException {
        throw new IOException("当前连接不支持按需检索的多轮对话。");
    }

    default ResponsesClient.Result chat(String slug, String effort, String instructions, List<Turn> history,
                                        String input, boolean allowSearch, Consumer<String> delta, Runnable verify)
            throws IOException, InterruptedException {
        return chat(slug, effort, instructions, history, input, allowSearch, delta, verify, null);
    }

    default ResponsesClient.Result chat(String slug, String effort, String instructions, List<Turn> history,
                                        String input, boolean allowSearch, Consumer<String> delta, Runnable verify,
                                        ChatMaterials materials) throws IOException, InterruptedException {
        if (materials != null) throw new IOException("当前连接不支持聊天附件。");
        verify.run();
        if (allowSearch) return chatWithSearch(slug, effort, instructions, history, input, delta);
        return new ResponsesClient.Result(reply(slug, effort, instructions, history, input, false, delta),
                "", 1, -1, -1, List.of());
    }

    /** A sourced round cannot be downgraded to a plain text reply. */
    default ResponsesClient.Result round(String slug, String effort, String instructions, String input,
                                         boolean search, Consumer<String> delta, Consumer<ResponsesClient.Progress> progress)
            throws IOException, InterruptedException {
        throw new IOException("当前连接不支持核对检索来源。");
    }

    @Override void close();

    record Direct(ChatGptAuth auth, ResponsesClient responses) implements AdvisorService {
        @Override public Optional<ChatGptAuth.Account> account() {
            return auth.account();
        }

        @Override public void login() throws IOException, InterruptedException {
            auth.login();
        }

        @Override public void login(ChatGptAuth.Browser browser) throws IOException, InterruptedException {
            auth.loginWith(browser);
        }

        @Override public boolean logout() {
            return auth.logout();
        }

        private AccessToken token() {
            var login = account().orElse(null);
            return () -> {
                if (login == null || account().orElse(null) != login) throw new IOException("账号登录状态已变更。");
                String token = auth.accessToken();
                if (account().orElse(null) != login) throw new IOException("账号登录状态已变更。");
                return token;
            };
        }

        @Override public List<Model> models() throws IOException, InterruptedException {
            var expected = account().orElse(null);
            return models(() -> {
                if (expected == null || account().orElse(null) != expected) throw new IOException("账号登录状态已变更。");
            });
        }

        @Override public List<Model> models(ReconnectCheck reconnect) throws IOException, InterruptedException {
            return responses.models(token(), null, reconnect);
        }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            return reply(slug, effort, instructions, List.of(), input, search, delta);
        }

        @Override public String reply(String slug, String effort, String instructions, List<Turn> history,
                                      String input, boolean search, Consumer<String> delta)
                throws IOException, InterruptedException {
            return responses.respondOnce(token(), slug, effort, instructions, history, input,
                    search, delta, null).text();
        }

        @Override public ResponsesClient.Result chatWithSearch(String slug, String effort, String instructions,
                                                               List<Turn> history, String input, Consumer<String> delta)
                throws IOException, InterruptedException {
            return chat(slug, effort, instructions, history, input, true, delta, () -> {});
        }

        @Override public ResponsesClient.Result chat(String slug, String effort, String instructions, List<Turn> history,
                                                      String input, boolean allowSearch, Consumer<String> delta,
                                                      Runnable verify, ChatMaterials materials)
                throws IOException, InterruptedException {
            return responses.respondChat(token(), slug, effort, instructions, history, input,
                    allowSearch, delta, null, verify, materials);
        }

        @Override public ResponsesClient.DrawResult draw(String slug, String effort, String instructions,
                                                         String input, Consumer<String> delta)
                throws IOException, InterruptedException {
            return responses.respondDraw(token(), slug, effort, instructions, input, delta, null);
        }

        @Override public void close() {
            responses.close();
        }

        @Override public ResponsesClient.Result round(String slug, String effort, String instructions, String input,
                                                       boolean search, Consumer<String> delta, Consumer<ResponsesClient.Progress> progress)
                throws IOException, InterruptedException {
            return responses.respondRound(token(), slug, effort, instructions, input, search, delta, progress, null);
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

        @Override public void login(ChatGptAuth.Browser browser) throws IOException, InterruptedException {
            accounts.login(owner, browser);
        }

        @Override public boolean logout() {
            return owner == null || accounts.logout(owner);
        }

        // Capture the verified login before token retrieval. A later sign-in, even under the same
        // local UUID and display name, must never receive this request's meter data.
        private record Dispatch(AccessToken token, Consumer<UsageWindows> meter) {}

        private Dispatch dispatch() {
            long revision = accounts.selectedGrantRevision();
            var login = account().filter(ChatGptAuth.Account::planEnabled).orElse(null);
            AccessToken token = () -> {
                requireLogin(login, revision);
                String current = accounts.accessToken(owner);
                requireLogin(login, revision);
                return current;
            };
            return new Dispatch(token, windows -> accounts.observeWindows(owner, login, windows));
        }

        private void requireLogin(ChatGptAuth.Account login, long revision) throws IOException {
            if (login == null || login != account().orElse(null) || revision != accounts.selectedGrantRevision())
                throw new IOException("本次请求的账号或授权已变化。");
        }

        @Override public List<Model> models() throws IOException, InterruptedException {
            var check = accounts.meterCheck(owner, account().orElse(null));
            return models(check::check);
        }

        @Override public List<Model> models(ReconnectCheck reconnect) throws IOException, InterruptedException {
            var request = dispatch();
            return responses.models(request.token(), request.meter(), reconnect);
        }

        @Override public List<Model> inspectModels(ChatGptAuth.Account expected)
                throws IOException, InterruptedException {
            var check = accounts.meterCheck(owner, expected);
            var catalog = responses.models(() -> accounts.meterToken(owner, expected),
                    windows -> accounts.observeWindows(owner, expected, windows), check::check);
            if (account().orElse(null) != expected) {
                throw new IOException("账号登录状态已变更，本次模型目录未采用。");
            }
            return catalog;
        }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            return reply(slug, effort, instructions, List.of(), input, search, delta);
        }

        @Override public String reply(String slug, String effort, String instructions, List<Turn> history,
                                      String input, boolean search, Consumer<String> delta)
                throws IOException, InterruptedException {
            var request = dispatch();
            return responses.respondOnce(request.token(), slug, effort, instructions, history, input,
                    search, delta, request.meter()).text();
        }

        @Override public ResponsesClient.Result chatWithSearch(String slug, String effort, String instructions,
                                                               List<Turn> history, String input, Consumer<String> delta)
                throws IOException, InterruptedException {
            return chat(slug, effort, instructions, history, input, true, delta, () -> {});
        }

        @Override public ResponsesClient.Result chat(String slug, String effort, String instructions, List<Turn> history,
                                                      String input, boolean allowSearch, Consumer<String> delta,
                                                      Runnable verify, ChatMaterials materials)
                throws IOException, InterruptedException {
            var request = dispatch();
            return responses.respondChat(request.token(), slug, effort, instructions, history, input,
                    allowSearch, delta, request.meter(), verify, materials);
        }

        @Override public ResponsesClient.DrawResult draw(String slug, String effort, String instructions,
                                                         String input, Consumer<String> delta)
                throws IOException, InterruptedException {
            var request = dispatch();
            return responses.respondDraw(request.token(), slug, effort, instructions, input, delta, request.meter());
        }

        @Override public ResponsesClient.Result round(String slug, String effort, String instructions, String input,
                                                       boolean search, Consumer<String> delta, Consumer<ResponsesClient.Progress> progress)
                throws IOException, InterruptedException {
            var request = dispatch();
            return responses.respondRound(request.token(), slug, effort, instructions, input,
                    search, delta, progress, request.meter());
        }

        ResponsesClient.Result discussion(String slug, String effort, String instructions, String input,
                                            boolean search, boolean sourced, Consumer<String> delta,
                                            Consumer<ResponsesClient.Progress> progress)
                throws IOException, InterruptedException {
            var request = dispatch();
            return responses.respondDiscussion(request.token(), slug, effort, instructions, input,
                    search, sourced, delta, progress, request.meter());
        }

        ResponsesClient.Result roundWithTools(String slug, String effort, String instructions, String input,
                                               WebSearch search, ResearchTools tools, int maxRequests, Consumer<String> delta,
                                               ResponsesClient.RoundProgress progress)
                throws IOException, InterruptedException {
            var request = dispatch();
            return responses.respondWithTools(request.token(), slug, effort, instructions, input,
                    search, tools, maxRequests, delta, progress, request.meter());
        }

        @Override public void close() {
            responses.close();
        }
    }
}
