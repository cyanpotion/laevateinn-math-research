package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** One reading preview. Each approved passage gets a separate tool-free, metered session. */
final class StudioReadingChannel implements AutoCloseable {
    private static final String CHANGED = "本版论文、账号授权、模型、通道或预算已变化，请重新预览伴读。";
    private final ResearchSession room;
    private final Notebook notebook;
    private final Paper paper;
    private final int edition;
    private final StudioExecution imported;
    private final StudioExecution.Mode mode;
    private final String network;
    private final Profile account;
    private final long grant;
    private final Advisor.Choice model;
    private final UUID binding;
    private final UUID policy;
    private final ResearchRoutes routes;
    private final String description;
    private volatile boolean closed;
    private ResearchRoutes.Opened active;

    static StudioReadingChannel preview(ResearchSession room) throws IOException {
        return new StudioReadingChannel(room, null);
    }

    StudioReadingChannel(ResearchSession room, ResearchRoutes supplied) throws IOException {
        this.room = room;
        notebook = room.notebook;
        paper = room.paper;
        edition = room.edition;
        if (paper == null || edition < 1 || edition > paper.versions().size()
                || paper.versions().get(edition - 1).pdf().isEmpty()) {
            throw new StudioConsent.Unavailable("请先打开要伴读的 PDF。");
        }
        String id = paper.id();
        synchronized (room.advisor) {
            if (room.advisor.refreshUsagePause()) throw new StudioConsent.Unavailable(room.advisor.usageHint());
            account = StudioConsent.previewAccount(room.advisor.profiles());
            grant = room.advisor.selectedGrantRevision();
            model = room.advisor.resolveChoice(null);
        }
        binding = room.consent.binding(id);
        if (binding != null && !binding.equals(account.id())) {
            throw new StudioConsent.Unavailable("本篇已关联其他账号，请切回原账号再预览伴读。");
        }
        // paperMode() can write a legacy workflow. Reading must never bind or migrate the manuscript.
        imported = room.kind == Notebook.Kind.IMPORTED ? new StudioExecution(room.profile) : null;
        mode = imported == null ? notebook.harness(id).map(h -> StudioExecution.Mode.valueOf(h.name()))
                .orElseThrow(() -> new StudioConsent.Unavailable("无法核对本篇固定通道，请重新打开论文。"))
                : imported.mode(StudioExecution.Feature.RESEARCH);
        room.execution.requireAvailable(mode);
        network = room.network.setting();
        routes = supplied == null ? StudioProviders.research(room, account.id(), room.profile, id, mode) : supplied;
        policy = BudgetLog.load(room.profile).revision();
        var summaries = room.budget.summaries();
        String name = account.hasPrivateAlias() ? "" : "「" + account.alias() + "」";
        String path = mode == StudioExecution.Mode.DIRECT ? "直连" : "只读";
        description = "账号第 " + StudioAccounts.chatPosition(room.advisor.profiles()) + " 位" + name
                + " · " + routes.description() + " " + path + " · 不检索\n模型 " + model.slug() + " · 推理强度 "
                + model.effort() + "\n每段单独请求，计入全室和本篇预算，可能消耗 ChatGPT 方案用量。"
                + "\n回复未通过格式或隐私检查时，先译其余段落，再用原文单独补译。每次补译另计请求。"
                + (mode == StudioExecution.Mode.CODEX ? "Codex 可能在单轮内重试。" : "\n" + StudioBudget.DIRECT_RECONNECT)
                + "\n" + summaries.apply(null) + "\n" + summaries.apply(id);
        if (!valid()) throw new StudioConsent.Unavailable(CHANGED);
    }

    String description() { return description; }

    private boolean valid() {
        try {
            if (closed || room.notebook != notebook || !paper.equals(room.paper) || edition != room.edition
                    || room.network.damaged() || !network.equals(room.network.setting())
                    || !Objects.equals(binding, room.consent.binding(paper.id()))
                    || !policy.equals(BudgetLog.load(room.profile).revision())) return false;
            if (imported != null) {
                if (!imported.current() || !room.execution.current()
                        || notebook.kind(paper.id()) != Notebook.Kind.IMPORTED) return false;
            } else if (room.activePaperMode != mode || mode == StudioExecution.Mode.DIRECT && !room.execution.current()
                    || notebook.harness(paper.id()).orElse(null) != Notebook.Harness.valueOf(mode.name())) return false;
            synchronized (room.advisor) {
                return !room.advisor.refreshUsagePause() && grant == room.advisor.selectedGrantRevision()
                        && StudioAccountActions.sameProfile(account, StudioConsent.previewAccount(room.advisor.profiles()))
                        && model.equals(room.advisor.resolveChoice(null)) && !closed;
            }
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    // StudioTranslation.prompt encodes the entire untrusted passage in a single final JSON line.
    static Message message(String prompt) throws StudioConsent.Unavailable {
        int split = prompt == null ? -1 : prompt.lastIndexOf('\n');
        if (split < 1 || !prompt.startsWith("{\"original\":", split + 1)) {
            throw new StudioConsent.Unavailable("请重新预览要翻译的原文段落。");
        }
        return new Message(prompt.substring(0, split), prompt.substring(split + 1));
    }

    String send(String prompt) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!valid()) throw new StudioConsent.Unavailable(CHANGED);
        var request = new ResearchProvider.Request(UUID.randomUUID(), message(prompt), model.slug(), model.effort(),
                false, false);
        try (var opened = routes.open(request)) {
            synchronized (this) {
                if (closed || active != null) throw new StudioConsent.Unavailable("伴读已关闭或正在翻译上一段。");
                active = opened;
            }
            try {
                String text = execute(opened.session(), request.id());
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (!valid()) throw new StudioConsent.Unavailable("本段已收到回复，未采用。" + CHANGED);
                return text;
            } finally {
                synchronized (this) { active = null; }
            }
        }
    }

    private String execute(ResearchProvider.Session session, UUID request) throws IOException, InterruptedException {
        StudioBudget.Ticket ticket;
        try {
            ticket = room.budget.begin(account.id(), paper.id(), 0, false, model.slug(), request);
        } catch (IOException denied) {
            throw new StudioConsent.Unavailable(denied.getMessage());
        }
        try (var posts = new StudioToolPosts(ticket, this::valid, false)) {
            try {
                var result = session.execute(posts.control(mode));
                posts.finish(new Usage(Outcome.COMPLETED, result.inputTokens(), result.outputTokens()));
                return result.text();
            } catch (Unavailable unavailable) {
                var failure = posts.failed(unavailable);
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                String attempts = posts.reconnects() == 0 ? "" : "本段自动接续另计 " + posts.reconnects() + " 次请求。";
                String reason = mode == StudioExecution.Mode.DIRECT && failure.budgetLimited()
                        ? "本机预算不足或记录不可用，已停止伴读。" : "";
                throw new StudioConsent.Unavailable(attempts + reason + switch (failure.delivery()) {
                    case UNKNOWN -> attempts.isEmpty() ? "本段是否送达尚不确定，未自动重发。请先核对账号用量。"
                            : "本段是否送达尚不确定，请先核对账号用量。";
                    case ACCEPTED -> "本段已受理，未取得可用回复。请核对账号用量。";
                    case REJECTED -> "本段请求未受理，请核对账号、通道和预算后重新预览。";
                });
            }
        }
    }

    @Override public void close() {
        ResearchRoutes.Opened current;
        synchronized (this) {
            if (closed) return;
            closed = true;
            current = active;
        }
        if (current != null) current.close();
    }
}
