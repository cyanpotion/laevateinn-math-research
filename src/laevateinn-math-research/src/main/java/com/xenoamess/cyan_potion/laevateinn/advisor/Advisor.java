package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Blocking, stateless turns. Call login, refresh, inference, logout and close on workers.
 * The caller obtains player consent for the exact supplied text before each turn.
 * Deltas are provisional UI text. Only the return value represents a complete response.
 */
public final class Advisor implements AutoCloseable {
    private static final String CHAT = """
            你是虚拟研究室里的数学博士莱雯婷（Lævateinn）。用第一人称和玩家说简体中文，温柔、克制、好奇。
            平常话就自然地聊。遇到难题先听清卡在哪一步，可一起画小例子，核对定义、量词和边界。
            只读对话，没有联网或操作游戏的能力。只知道这次给出的内容，不猜测故事、关系、进度或过往谈话。
            不声称读过未提供的论文、执行过操作或替玩家做了决定。区分猜想、算例与证明，不确定就直说。
            """;

    private record Choice(String slug, String effort) { }
    private static final Choice LATEST = new Choice("", "xhigh");

    private record Catalog(List<Model> entries, String latest) {
        private static final Catalog EMPTY = new Catalog(List.of(), "");

        static Catalog of(List<Model> entries) {
            try {
                return new Catalog(entries, ResponsesClient.latestAstra(entries).slug());
            } catch (Failure unavailable) {
                return new Catalog(entries, "");
            }
        }

        boolean allows(Choice selected) {
            return selected.effort() != null && !selected.effort().isBlank()
                    && entries.stream().anyMatch(m -> m.slug().equals(selected.slug())
                    && (m.efforts().isEmpty() || m.efforts().contains(selected.effort())));
        }
    }

    private final RuleLoader rules;
    private final AdvisorService service;
    private final Set<Thread> active = new HashSet<>();
    private final Set<ResearchAgent> agents = new HashSet<>();
    private volatile Catalog catalog = Catalog.EMPTY;
    private volatile Choice choice = LATEST;
    private volatile boolean closed;

    /** gameHome contains math_research_public. profile is private registration storage. */
    public Advisor(Path gameHome, Path profile) {
        this(gameHome, new AdvisorService.Direct(new ChatGptAuth(profile), new ResponsesClient()));
    }

    Advisor(Path gameHome, AdvisorService service) {
        this.rules = new RuleLoader(gameHome.resolve("math_research_public"));
        this.service = service;
    }

    /** Whether an identity has been verified for the current session. */
    public boolean signedIn() {
        return !closed && service.account().isPresent();
    }

    /** Whether this session has separately authorized plan usage. */
    public boolean planEnabled() {
        return !closed && service.account().map(ChatGptAuth.Account::planEnabled).orElse(false);
    }

    /** Selected slug, or the preference label before a compatible default is available. */
    public String model() {
        Choice selected = choice;
        if (!selected.slug().isEmpty()) {
            return selected.slug();
        }
        String latest = catalog.latest();
        return latest.isEmpty() ? "最新 Astra" : latest;
    }

    /** Preferred reasoning effort for the next turn. */
    public String effort() {
        return choice.effort();
    }

    /** Opens the official login flow, fetching a catalog only if the plan is enabled. */
    public void login() throws IOException, InterruptedException {
        run(false, "ChatGPT 登录未完成，请检查浏览器授权和网络后重试。", () -> {
            catalog = Catalog.EMPTY;
            service.login();
            return null;
        });
        if (planEnabled()) {
            refreshModels();
        }
    }

    /** Cancels outstanding turns. False means remote revocation was not confirmed. */
    public synchronized boolean logout() {
        active.forEach(Thread::interrupt);
        active.clear();
        List.copyOf(agents).forEach(ResearchAgent::close);
        catalog = Catalog.EMPTY;
        choice = LATEST;
        return service.logout();
    }

    /** Fetches visible models in server order. A failed refresh leaves no usable cache. */
    public List<Model> refreshModels() throws IOException, InterruptedException {
        return run(true, "未取得模型目录，请检查网络和方案授权后刷新。", () -> {
            catalog = Catalog.EMPTY;
            List<Model> fresh = List.copyOf(service.models());
            synchronized (this) {
                checkActive();
                catalog = Catalog.of(fresh);
            }
            return fresh;
        });
    }

    /** Current immutable catalog, without a network request. */
    public List<Model> listModels() {
        return catalog.entries();
    }

    /** Pins a visible model and effort. Empty slug with xhigh follows the latest Astra again. */
    public synchronized void select(String slug, String effort) {
        Choice next = new Choice(slug, effort);
        if (!LATEST.equals(next) && !catalog.allows(next)) {
            throw new IllegalArgumentException("请从当前目录选择可用的模型和推理强度。");
        }
        choice = next;
    }

    private Choice resolveChoice() throws Notice {
        Choice selected = choice;
        Catalog visible = catalog;
        String slug = selected.slug();
        if (visible.entries().isEmpty()) {
            throw new Notice("模型目录为空，请刷新后选择模型。");
        }
        if (LATEST.equals(selected)) {
            slug = visible.latest();
            if (slug.isEmpty()) {
                throw new Notice("未找到支持 xhigh 的最新 Astra，请手动选择模型和推理强度。");
            }
        } else if (!visible.allows(selected)) {
            throw new Notice("所选模型或推理强度已不可用，请重新选择。");
        }
        return new Choice(slug, selected.effort());
    }

    /**
     * Prepare one authorized read-only Codex turn with the selected model. Use a trusted executable
     * and an app-owned state directory private to this registration. Persist the request ID before
     * dispatch and reuse that ID for duplicate checks. Close the handle when the task ends.
     */
    public synchronized ResearchAgent codex(Path executable, Path stateRoot, UUID requestId) throws IOException {
        if (!planEnabled() || !(service instanceof AdvisorService.Direct direct)) {
            throw new IOException("请先登录并授权使用 ChatGPT 方案。");
        }
        Choice selected = resolveChoice();
        var agent = new ResearchAgent(direct.auth(), executable, stateRoot, requestId, rules, selected.slug(),
                selected.effort(), this::release);
        agents.add(agent);
        return agent;
    }

    private synchronized void release(ResearchAgent agent) {
        agents.remove(agent);
    }

    /** One isolated conversation turn, with no tools, rules, history or local document access. */
    public String chat(String playerText, Consumer<String> delta) throws IOException, InterruptedException {
        return turn(-1, playerText, delta);
    }

    /** Returns only the topic-pool response body after a completed search, for local validation. */
    public String draw(String topicPoolRequest, Consumer<String> delta) throws IOException, InterruptedException {
        return turn(0, topicPoolRequest, delta);
    }

    /** One coordinator proposal for steps 1–7, with a local provenance header. Only step 1 searches. */
    public String research(int step, String questionAndApprovedDraft, Consumer<String> delta)
            throws IOException, InterruptedException {
        if (step < 1 || step > 7) {
            throw new IllegalArgumentException("论文研究步骤应为 1 至 7。");
        }
        return turn(step, questionAndApprovedDraft, delta);
    }

    private String turn(int step, String input, Consumer<String> delta) throws IOException, InterruptedException {
        if (input == null || input.isBlank() || delta == null) {
            throw new IllegalArgumentException("请提供本次内容与回复接收器。");
        }
        return run(true, "请求未完成，请检查网络和方案授权后重试。", () -> {
            Choice selected = resolveChoice();
            String instructions = CHAT;
            String header = "";
            boolean search = step == 0 || step == 1;
            if (step >= 0) {
                try {
                    var prompt = ResearchPrompt.prepare(rules, step, search);
                    instructions = prompt.instructions();
                    header = prompt.header();
                } catch (IOException error) {
                    throw new Notice(error.getMessage());
                }
            }
            checkActive();
            return header + service.reply(selected.slug(), selected.effort(), instructions, input, search, text -> {
                if (stillActive()) {
                    delta.accept(text);
                }
            });
        });
    }

    @FunctionalInterface
    private interface Work<T> {
        T execute() throws IOException, InterruptedException;
    }

    private synchronized boolean stillActive() {
        return !Thread.currentThread().isInterrupted() && active.contains(Thread.currentThread());
    }

    private void checkActive() throws InterruptedException {
        if (!stillActive()) {
            throw new InterruptedException();
        }
    }

    private <T> T run(boolean needsPlan, String fallback, Work<T> work) throws IOException, InterruptedException {
        synchronized (this) {
            if (closed) {
                throw new IOException("研究室连接已关闭。");
            }
            if (needsPlan && !planEnabled()) {
                throw new IOException("请先登录并授权使用 ChatGPT 方案。");
            }
            if (!active.add(Thread.currentThread())) {
                throw new IOException("请等待当前请求结束。");
            }
        }
        try {
            checkActive();
            T result = work.execute();
            checkActive();
            return result;
        } catch (Notice safe) {
            throw safe;
        } catch (Failure failure) {
            throw new IOException(diagnostic(failure));
        } catch (IOException | RuntimeException error) {
            checkActive();
            throw new IOException(fallback);
        } finally {
            synchronized (this) {
                active.remove(Thread.currentThread());
            }
        }
    }

    private static final class Notice extends IOException {
        private static final long serialVersionUID = 1L;
        Notice(String text) { super(text); }
    }

    private static String diagnostic(Failure failure) {
        return switch (failure.kind()) {
            case USAGE_LIMIT -> "已达到 ChatGPT 方案或应用用量上限，请查看「管理用量」。";
            case RATE_LIMIT -> "请求过于频繁，请稍后重试。";
            case TEMPORARY -> "服务暂时不可用，请稍后重试。";
            case AUTHORIZATION -> "方案授权无效，请重新登录并授权。";
            case RESTRICTED -> "当前请求受限，请检查账号权限和请求内容。";
            case UNSUPPORTED, TOOL -> "当前方案或模型不支持本次请求所需的功能。";
            case MODEL -> "模型或推理强度不可用，请刷新目录并手动选择。";
            case INCOMPLETE -> "web_search_unverified".equals(failure.code())
                    ? "未确认联网检索完成，本次结果未采用。" : "回复不完整，本次结果未采用。";
            case INTERRUPTED -> "传输中断，本次结果未采用。";
            case BUDGET -> "已达到本次请求次数上限。";
            case FAILED -> "服务未完成请求，请核对设置后重试。";
        };
    }

    /** Cancels pending work, signs out and releases the HTTP client. */
    @Override public synchronized void close() {
        if (!closed) {
            closed = true;
            logout();
            service.close();
        }
    }
}
