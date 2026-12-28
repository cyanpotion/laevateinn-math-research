package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** Pin a player's delegation to the approved registration, live login, model and manuscript. */
final class StudioChannel implements ResearchPilot.Channel {
    private static final String CODEX_SEARCH = """
            本轮须先调用 web_search 搜索公开资料，再用 open_page 打开相关公开来源网页，核对内容后再回答。
            仅列出网址或搜索结果不算打开来源。不得把未公开的稿件或私人资料放进检索词。""";
    private final ResearchSession room;
    private final Advisor advisor;
    private final StudioBudget budget;
    private final Profile owner;
    private final String id;
    private final StudioModels.Snapshot models;
    private final int firstStep;
    private final StudioExecution.Mode mode;
    private final boolean requiresRuntime;
    private final Path profile;
    private final int target;
    private final ResearchRoutes routes;
    private final NetworkProxy network;
    private final RuleLoader rules;
    private final String selectionRevision;
    private final boolean privateRules;
    private volatile String approvedSummary;
    private StudioBudget.Preview budgetPreview;
    private volatile boolean receivedOpening;
    private volatile ResearchPilot.Unavailable.Issue issue = ResearchPilot.Unavailable.Issue.UNKNOWN;
    private volatile boolean closed;
    private record Live(UUID request, ResearchRoutes.Opened opened) { }
    private volatile Live active;

    StudioChannel(ResearchSession room, String id, Path profile, int target, int firstStep) throws IOException {
        this(room, id, profile, target, firstStep, null);
    }

    StudioChannel(ResearchSession room, String id, Path profile, int target, int firstStep,
                  ResearchRoutes approved) throws IOException {
        this.room = room;
        budget = room.budget;
        advisor = room.advisor;
        this.firstStep = firstStep;
        mode = room.paperMode(id);
        requiresRuntime = approved == null && mode == StudioExecution.Mode.CODEX;
        models = room.models.snapshot(room, id, firstStep);
        this.id = id;
        this.profile = profile;
        this.target = target;
        owner = advisor.profiles().stream().filter(Profile::selected).findFirst().orElseThrow(IOException::new);
        routes = approved == null ? StudioProviders.research(room, owner.id(), profile, id, mode) : approved;
        network = room.network;
        rules = room.notebook.rules();
        selectionRevision = rules.selectionRevision();
        privateRules = rules.isPrivate();
    }

    StudioExecution.Mode mode() { return mode; }

    void previewSummary(String summary) { approvedSummary = summary; }

    StudioBudget.Preview previewBudget() throws IOException {
        var current = budget.preview(id);
        if (budgetPreview == null) budgetPreview = current;
        if (!budgetPreview.matches(current)) throw new IOException("研究预算或占用已变化，请再次核对。");
        return budgetPreview;
    }

    @Override public boolean allowsOpeningSummary(String summary) {
        // Subsequent retries may only use the latest checked reply produced within this delegation.
        return receivedOpening || summary.equals(approvedSummary);
    }

    String unconfirmedNotice() {
        String cause = issue.label();
        return (cause.isEmpty() ? "" : cause + "，") + "请求状态不明，未自动重发，请核对。";
    }

    boolean limited() {
        return advisor.profiles().stream().anyMatch(p -> p.id().equals(owner.id()) && p.usageLimited());
    }

    String description() {
        var text = new StringBuilder();
        var coordinator = routes.label(false).orElseThrow();
        var path = mode == StudioExecution.Mode.DIRECT ? " 直连" : " 只读";
        if (firstStep == 7) {
            text.append(coordinator).append(path).append("　第 7 步整理经验，不检索");
        } else {
            text.append(routes.description()).append(path).append("\n公开检索　")
                    .append(routes.label(true).orElse("无可用通道")).append("　");
            if (firstStep <= 3) text.append(steps(firstStep, 3)).append("、");
            if (firstStep <= 5) text.append("第 5 步独立审稿、");
            text.append("第 6 步引用核验及按需补审");
            text.append("\n不检索　").append(coordinator).append("　");
            if (firstStep <= 4) text.append("第 4 步形式化、");
            if (firstStep <= 5) text.append("第 5 步协调修稿、");
            text.append("第 7 步整理经验");
        }
        if (mode == StudioExecution.Mode.CODEX && firstStep < 7) {
            text.append("\n每轮检索须由 Codex 搜索并打开公开来源网页，缺少访问记录时停下核对。");
        }
        text.append(privateRules ? "\n研究规范　仅使用逐段核准的私人摘录" : "\n研究规范　内置公共规范");
        for (int start = firstStep; start <= 7;) {
            var choice = models.choice(start);
            int end = start;
            while (end < 7 && choice.equals(models.choice(end + 1))) end++;
            text.append('\n').append(steps(start, end)).append("　")
                    .append(choice.slug()).append(" · ").append(choice.effort());
            start = end + 1;
        }
        return text.toString();
    }

    private static String steps(int start, int end) {
        return "第 " + start + (start == end ? "" : " 至 " + end) + " 步";
    }

    @Override public boolean valid() {
        return validWithGoal(target);
    }

    boolean validWithGoal(int expected) {
        try {
            return !closed && !network.damaged() && owner.identity().isPresent() && advisor.planEnabled()
                    && mode == room.paperMode(id) && (!requiresRuntime || room.codex.installed())
                    && models.valid(room)
                    // Switching back to the same files still requires a fresh delegation.
                    && selectionRevision.equals(rules.selectionRevision())
                    && StudioGoal.target(profile, id) == expected
                    && advisor.profiles().stream().anyMatch(p -> p.id().equals(owner.id()) && p.selected()
                    && !p.usageLimited() && owner.identity().get() == p.identity().orElse(null))
                    // A second window may have paused this registration since the preview.
                    && !advisor.refreshUsagePause() && !closed;
        } catch (IOException invalid) {
            return false;
        }
    }

    @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
            throws IOException, InterruptedException {
        return sendObserved(request, message, search, independent, step).text();
    }

    @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                         boolean independent, int step)
            throws IOException, InterruptedException {
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        var choice = models.choice(step);
        StudioBudget.Ticket ticket;
        try {
            ticket = budget.begin(owner.id(), id, step, independent, choice.slug(), request);
        } catch (IOException unavailable) {
            throw ResearchPilot.Unavailable.budget();
        }
        ResearchPilot.Response reply;
        try (ticket) {
            try {
                if (search && mode == StudioExecution.Mode.CODEX) {
                    message = new Message(message.instructions() + "\n" + CODEX_SEARCH, message.input());
                }
                var input = new ResearchProvider.Request(request, message, choice.slug(), choice.effort(),
                        search, independent);
                reply = deliver(input, ticket);
            } catch (ResearchPilot.Unavailable failure) {
                if (failure.delivery() == ResearchPilot.Delivery.UNKNOWN) issue = failure.issue();
                var outcome = switch (failure.delivery()) {
                    case UNKNOWN -> Outcome.UNKNOWN;
                    case ACCEPTED -> failure.inputTokens() >= 0 ? Outcome.COMPLETED : Outcome.FAILED;
                    case REJECTED -> Outcome.REJECTED;
                };
                ticket.finish(new Usage(outcome, failure.inputTokens(), failure.outputTokens()));
                throw failure;
            }
        }
        // Actual usage has already been recorded. A revoked grant cannot submit the answer.
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.ACCEPTED);
        if (step == 1) receivedOpening = true;
        return reply;
    }

    private ResearchPilot.Response deliver(ResearchProvider.Request request, StudioBudget.Ticket ticket)
            throws IOException, InterruptedException {
        var posts = mode == StudioExecution.Mode.DIRECT && request.tools() != null
                ? new StudioToolPosts(ticket, this::valid) : null;
        var control = posts == null ? new ResearchProvider.Control(this::valid, ticket::remaining) : posts.control();
        control.check();
        try (var opened = routes.open(request)) {
            synchronized (this) {
                if (closed || active != null) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                active = new Live(request.id(), opened);
            }
            try {
                var result = opened.session().execute(control);
                boolean missing = request.search() && result.searchSources().stream().noneMatch(source -> !source.isBlank());
                var usage = new Usage(missing ? Outcome.FAILED : Outcome.COMPLETED, result.inputTokens(), result.outputTokens());
                if (posts == null) ticket.finish(usage);
                else posts.finish(usage);
                if (missing) throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.NO_SOURCE);
                return new ResearchPilot.Response(result.text(), result.searchSources());
            } catch (ResearchPilot.Unavailable failure) {
                throw posts == null ? failure : posts.failed(failure);
            } finally {
                if (posts != null) posts.close();
                synchronized (this) { active = null; }
            }
        }
    }

    @Override public void steer(String text) {
        var current = active;
        if (current != null) steer(current.request(), text, () -> { });
    }

    @Override public void steer(UUID request, String text, Runnable acknowledged) {
        var current = active;
        if (current == null || !current.request().equals(request) || !current.opened().steerable()) return;
        Thread.startVirtualThread(() -> {
            if (!valid() || current != active) return;
            try {
                if (!current.opened().session().steerConfirmed(text)) return;
                synchronized (this) {
                    if (!closed && current == active) acknowledged.run();
                }
            } catch (IOException | IllegalStateException ended) {
                // Keep the instruction, but never infer delivery from an unconfirmed send.
            }
        });
    }

    @Override public void close() {
        Live current;
        synchronized (this) {
            if (closed) return;
            closed = true;
            current = active;
        }
        if (current != null) current.opened().close();
    }
}
