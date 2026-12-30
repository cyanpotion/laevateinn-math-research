package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Entry;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/** The local reading list survives a restart. Each permission to send a new paper lives only in this room. */
final class StudioQueue implements AutoCloseable {
    private final ResearchSession room;
    private final Path profile;
    private final RuleLoader rules;
    private final StudioConsent consent;
    private final Map<String, Card> cards = new HashMap<>();
    private final Set<String> queuedIds = new HashSet<>();
    private final Map<String, String> status = new HashMap<>();
    // Preserve the approved order without scanning every grant for each displayed card.
    private final LinkedHashMap<Entry, Grant> waiting = new LinkedHashMap<>();
    private TopicQueue store;
    private Snapshot snapshot;
    private int page = -1;
    private long ticket;
    private Opening opening;

    StudioQueue(ResearchSession room, Path profile, Path home, StudioConsent consent) {
        this.room = room;
        this.profile = profile;
        this.rules = RuleLoader.selected(home, profile);
        this.consent = consent;
    }

    void attach() {
        attach(readSelection(profile, room.collection));
    }

    record Selection(TopicQueue store, Snapshot snapshot) {}

    static Selection readSelection(Path profile, Path collection) {
        var store = new TopicQueue(profile, collection);
        try {
            return new Selection(store, store.read());
        } catch (IOException damaged) {
            return new Selection(store, null); // A damaged list must not be overwritten.
        }
    }

    void attach(Selection selection) {
        hide();
        cards.clear();
        status.clear();
        store = selection.store();
        setSnapshot(selection.snapshot());
    }

    boolean showing() { return page >= 0 && room.screen == ResearchSession.Screen.POOL; }
    void hide() { page = -1; if (!active()) ticket++; }
    boolean active() { return opening != null || !waiting.isEmpty(); }

    /** Only current grants constrain model choices. A cancelled opening may still be creating files. */
    List<String> approvedPapers() {
        var ids = new ArrayList<String>();
        if (opening != null && opening.ticket == ticket) ids.add(Notebook.paperId(opening.grant.card));
        for (Grant grant : waiting.values()) ids.add(Notebook.paperId(grant.card));
        return ids;
    }

    private List<Entry> entries() { return snapshot == null ? List.of() : snapshot.entries(); }
    private void setSnapshot(Snapshot next) {
        snapshot = next;
        queuedIds.clear();
        for (var entry : entries()) queuedIds.add(entry.cardId());
    }

    int size() { return entries().size(); }
    boolean contains(String id) { return queuedIds.contains(id); }
    static boolean available(Card c) {
        return c != null && !c.started() && !c.trashed() && !c.pendingReview()
                && !"冻结".equals(c.grade()) && !"F".equals(c.grade());
    }

    private Stream<Card> matches() {
        return room.queueFromDeck() ? room.deck.poolMatches() : room.cards.stream();
    }

    private boolean eligible(Entry e) {
        var c = cards.get(e.cardId());
        return available(c) && e.matches(c);
    }

    private String label(Entry entry, Card c) {
        if (c == null) return "缺少原卡";
        if (c.trashed()) return "已丢弃";
        if (!entry.matches(c)) return "题卡已变化";
        if (c.started()) return room.queuedProgress(c.paperId());
        if ("F".equals(c.grade())) return "仅可手动开题";
        if (opening != null && opening.grant.entry.equals(entry)) return "正在开题";
        if (waiting.containsKey(entry)) return room.schedule.parallel() < 0 ? "等待开题" : "等待空位";
        return status.getOrDefault(c.id(), available(c) ? "待授权" : "暂缓");
    }

    StudioQueueView.Page view() {
        if (!showing()) return null;
        var rows = new ArrayList<StudioQueueView.Row>();
        for (var e : entries()) {
            var c = cards.get(e.cardId());
            rows.add(new StudioQueueView.Row(c == null ? "题卡不可用" : c.title(),
                    c == null ? "?" : c.badge(), e.goal(), label(e, c), c != null && c.started()));
        }
        return new StudioQueueView.Page(rows, page, room.runningPapers(), room.schedule.parallel(), active(),
                !active() && matches().anyMatch(c -> available(c) && !contains(c.id())),
                !active() && entries().stream().anyMatch(this::eligible));
    }

    private void reload() throws IOException {
        var current = store.read();
        if (active() && !current.equals(snapshot)) pause();
        if (!current.equals(snapshot)) status.clear();
        var pool = room.notebook.topics().cards();
        setSnapshot(current);
        cards.clear();
        for (var c : pool) cards.put(c.id(), c);
        clampPage();
    }

    private void clampPage() {
        if (page >= 0) page = Math.min(page, Math.max(0, size() - 1) / StudioQueueView.PAGE_SIZE);
    }

    private boolean reloadForEdit() throws IOException {
        var before = snapshot;
        reload();
        if (matches().anyMatch(c -> !c.equals(cards.get(c.id())))) room.refreshQueueCards();
        if (snapshot.equals(before)) return true;
        room.message = "其他窗口改过队列。已重新读取，请核对后再操作。";
        return false;
    }

    void act(String id) throws IOException {
        if (room.screen != ResearchSession.Screen.POOL || room.trash || room.discards) throw new IllegalStateException();
        if (!showing() && !id.equals("queue_open") && !id.equals("queue_add")) throw new IllegalStateException();
        switch (id) {
            case "queue_open", "queue_refresh" -> {
                room.refreshQueueCards();
                reload();
                if (id.equals("queue_open")) page = 0;
                room.message = active() ? "等待开题的题卡已获本次授权。" : "清单只存在本机。确认批量授权后才会开始研究。";
            }
            case "queue_back" -> { hide(); room.refreshQueueCards(); }
            case "queue_next" -> page++;
            case "queue_prev" -> page--;
            case "queue_add" -> add(List.of(room.cards.get(room.selected)));
            case "queue_add_all" -> add(matches().toList());
            case "queue_edit" -> edit();
            case "queue_start" -> authorize();
            case "queue_pause" -> pause();
            default -> {
                if (!id.matches("queue_paper_[0-4]")) throw new IllegalArgumentException();
                int index = page * StudioQueueView.PAGE_SIZE + id.charAt(id.length() - 1) - '0';
                var c = cards.get(entries().get(index).cardId());
                if (c == null || !c.started()) throw new IOException();
                room.openQueued(c.paperId());
            }
        }
    }

    private void add(List<Card> chosen) throws IOException {
        if (active()) {
            room.message = "这一批正在递补，请先暂停递补再添加。";
            return;
        }
        if (!reloadForEdit()) return;
        var list = new ArrayList<>(entries());
        int before = list.size();
        int manualOnly = 0;
        for (var item : chosen) {
            if ("F".equals(item.grade()) && !item.started()) manualOnly++;
            if (available(item) && item.equals(cards.get(item.id())) && !contains(item.id())) {
                list.add(Entry.of(item, 70));
            }
        }
        if (before < list.size()) setSnapshot(store.replace(snapshot, list));
        room.message = "已加入 " + (list.size() - before) + " 张，队列共 " + size() + " 张。"
                + (manualOnly == 0 ? "未创建论文或发送请求。" : "已跳过 " + manualOnly + " 张 F 档废牌，仅可手动开题。");
    }

    private void edit() throws IOException {
        if (active()) throw new IllegalStateException();
        reload();
        var before = snapshot;
        long visit = ticket;
        room.edit("队列排序与逐篇目标  ·  移出不会删除原卡或论文",
                StudioQueueEditor.template(entries(), cards), value -> {
                    if (!showing() || active() || visit != ticket || !before.equals(snapshot)) throw new IOException();
                    // A second window can open or reappraise a card without changing the queue revision.
                    if (!reloadForEdit()) return;
                    try {
                        var edited = StudioQueueEditor.parse(before.entries(), cards, value);
                        setSnapshot(store.replace(before, edited));
                        clampPage();
                        room.message = "已保存 " + size() + " 项，未开始研究。";
                    } catch (IllegalArgumentException invalid) {
                        room.message = "未更新。请核对编号、目标、已变更的题卡及清空确认。";
                    }
                });
    }

    void removeBeforeTrash(String id) throws IOException {
        var current = store.read();
        if (current.entries().stream().noneMatch(e -> e.cardId().equals(id))) return;
        if (opening != null && opening.grant.card.id().equals(id)) throw new IOException();
        var next = store.replace(current, current.entries().stream().filter(e -> !e.cardId().equals(id)).toList());
        if (active()) pause();
        setSnapshot(next);
    }

    // No durable entry contains a channel or an authorization. Pin what the player saw.
    private record Grant(Entry entry, Card card, Snapshot selection, String version, String policy,
                         int limit, int priorGoal, StudioChannel channel) { }
    private record Opening(Grant grant, long ticket, CompletableFuture<Boolean> created) { }

    private String version() { return LeanToolchains.resolve(room.lean, room.releases).orElse("stable"); }
    private String policy() throws IOException { return rules.snapshot(1, RuleLoader.Role.COORDINATOR).digest(); }

    // Another window may disable or pause this login while the preview is open. Refresh the
    // local roster at both binding checks. Already approved grants retain their original owner.
    private List<Profile> approvalAccounts() {
        return StudioAccounts.approvalBlock(room.advisor, true).isEmpty() ? room.advisor.profiles() : List.of();
    }

    // Rebuild the preview inputs at both consent boundaries. No settings survive into another batch.
    private boolean validBatch(List<Grant> grants, StudioChannel.QueueSettings settings) throws IOException {
        if (!room.execution.current() || settings.mode() != room.execution.mode(StudioExecution.Feature.RESEARCH)
                || settings.mode() == StudioExecution.Mode.CODEX && !room.codex.installed()
                || !settings.revision().equals(rules.selectionRevision())) return false;
        var current = room.notebook.previewQueued(grants.stream().map(Grant::card).toList());
        for (Grant grant : grants) {
            if (!current.contains(grant.card) || !grant.channel.validPaper(grant.priorGoal)) return false;
        }
        return !room.advisor.refreshUsagePause();
    }

    private void authorize() throws IOException {
        if (!showing() || active()) throw new IllegalStateException();
        String block = StudioAccounts.approvalBlock(room.advisor, true);
        if (!block.isEmpty()) {
            room.message = block;
            return;
        }
        if (!room.advisor.planEnabled()) {
            room.message = "请在账号管理中启用已授权的 ChatGPT 账号。未开题。";
            return;
        }
        var before = snapshot;
        reload();
        if (!snapshot.equals(before)) {
            room.message = "其他窗口改过队列。已重新读取，请核对后再授权。";
            return;
        }
        var list = new ArrayList<Grant>();
        var ids = new ArrayList<String>();
        var preview = new StringBuilder();
        String lean = version();
        if (!room.execution.current()) {
            room.message = "推理通道设置已变化或损坏，请重新打开游戏后核对。";
            return;
        }
        String revision = rules.selectionRevision();
        var openingRules = rules.snapshot(1, RuleLoader.Role.COORDINATOR);
        String policy = openingRules.digest();
        var settings = new StudioChannel.QueueSettings(room.execution.mode(StudioExecution.Feature.RESEARCH),
                revision, openingRules.privateSource());
        var available = room.notebook.previewQueued(entries().stream().filter(this::eligible)
                .map(e -> cards.get(e.cardId())).toList());
        var schedule = room.schedule;
        var budgets = room.budget.summaries();
        int skipped = 0;
        for (var entry : entries()) {
            if (!eligible(entry)) continue;
            var card = cards.get(entry.cardId());
            if (!available.contains(card)) {
                status.put(card.id(), "重复或待核对");
                skipped++;
                continue;
            }
            String id = Notebook.paperId(card);
            int prior = StudioGoal.target(profile, id);
            var channel = new StudioChannel(room, id, profile, entry.goal(), settings);
            list.add(new Grant(entry, card, before, lean, policy, schedule.attempts(), prior, channel));
            ids.add(id);
            preview.append("\n\n【第 ").append(list.size()).append(" 篇】  目标 ").append(entry.goal())
                    .append("%  ·  ").append(card.manual() ? "手录" : "抽取")
                    .append("\n").append(channel.description()).append("\n").append(budgets.apply(id))
                    .append("\n题名\n").append(card.title()).append("\n题面\n").append(card.question());
        }
        if (list.isEmpty()) {
            room.message = "没有可授权的新题卡。请核对重复题、复评变化和已开题记录。";
            return;
        }
        boolean unlimited = schedule.attempts() == ResearchRun.UNLIMITED;
        String parallel = schedule.parallel() < 0 ? "并行篇数不限" : "最多同时研究 " + schedule.parallelText() + " 篇";
        String rounds = unlimited ? "" : "，每步每组最多 " + schedule.attemptsText() + " 轮";
        String directCosts = room.execution.debugEnabled() && settings.mode() == StudioExecution.Mode.DIRECT
                ? "使用直连时，每次回传工具结果另计一次请求。\n" + StudioBudget.DIRECT_REVIEW : "";
        String payload = """
                %s
                本次只委托下列 %d 篇，每篇从第 1 步研究至上架。%s%s。
                %s
                按队列顺序逐篇开题。另有 %d 张冲突或待核题卡未纳入。
                %s
                每篇开题时才创建独立本机 Git。Lean 选择 %s。模型会收到各篇题名、问题、后续英文稿、
                研究指令与证据、审稿和引用材料、经验以及每轮重读的所选规范。不会发送本机身份卡。
                本机按篇保存通过隐私检查的开题答复和核查记录。同一账号、同一通道且稿件、指令和规范不变时，
                主笔可在本次委托中续读本篇新记录。开题线索须重新核实，不带入以往的开题历史。
                公开检索、写作、独立审稿与盲核可能多次消耗 ChatGPT 方案用量。允许在各自目录保存修订、
                编译 PDF、自动启用各篇生成的证明，执行受限本机核验并由独立模型复核全文。允许记录本机经验并上架。
                %s
                确认后，主笔可在各篇独立的持久工作目录中读写文件，以当前用户权限执行 Shell 命令。
                工具结果会发送给模型。%s
                审稿双方可只读本版正文、PDF 文字层、构建摘要、已核验证明、执行记录与匿名轮次和核验计时。
                %s主笔可按需检索并续读本篇同账号、同通道、同一步的修稿和检索记录。独立审稿不能操作工作区。
                主笔可向 Crossref 匿名查询公开期刊 DOI 的更正和撤稿记录，结果发回模型。
                盲核不使用本机工具。不投稿或发布预印本。暂停递补只会停止尚未委托的论文。
                已委托的论文可单独插话或暂停。退出后待开题项须重新授权。请逐篇核对题目，原样确认。"""
                .formatted(StudioResearch.authorizationHeading(1), list.size(), parallel, rounds,
                        StudioApproval.researchLimits(1, unlimited), skipped, budgets.apply(null), lean,
                        StudioResearch.SOURCE_CONSENT, directCosts, ResearchSession.REVIEW_PAIR_CONSENT)
                + preview;
        long permission = ++ticket;
        // Check before requestBatch records the account for unopened papers, then again at handoff.
        var panel = room.review("批量委托", false);
        StudioConsent.Dialog review = (title, text, accept) -> panel.show(title, text, value -> {
            if (!revision.equals(rules.selectionRevision()) || !policy.equals(policy())) {
                room.message = "研究规范已变，未关联账号或开始委托。请重新核对。";
                return;
            }
            if (!showing() || permission != ticket || active() || !room.schedule.equals(schedule)
                    || !store.read().equals(before) || !version().equals(lean)
                    || !validBatch(list, settings)) {
                room.message = "账号、队列或研究设置已变。未开始委托，请重新核对。";
                return;
            }
            accept.accept(value);
        });
        consent.requestBatch(this::approvalAccounts, review, text -> room.message = text, ids, payload, value -> {
            if (!showing() || permission != ticket || active() || !value.equals(payload)
                    || !room.schedule.equals(schedule) || !store.read().equals(before)
                    || !version().equals(lean) || !validBatch(list, settings)
                    || !policy().equals(policy)) {
                room.message = "账号、队列、规范或研究设置已变。未开始委托，请重新核对。";
                return;
            }
            for (var grant : list) waiting.put(grant.entry, grant);
            room.message = "已批准 " + list.size() + " 篇。按队列顺序开题，退出后不会自动重发。";
        });
    }

    private void pause() {
        ticket++;
        for (var g : waiting.values()) g.channel.close();
        waiting.clear();
        room.message = "已暂停递补。已委托的论文继续研究，可在各自研究桌暂停。";
    }

    private boolean stillValid(Grant grant) throws IOException {
        return grant.selection.equals(store.read()) && grant.version.equals(version())
                && grant.limit == room.schedule.attempts() && grant.channel.validWithGoal(grant.priorGoal)
                && grant.policy.equals(policy());
    }

    // Reserve one room slot and perform repository creation off the frame loop. A second room
    // must pass the same card comparison inside the opening lock. No model runs on this worker.
    boolean tick() {
        if (opening != null) {
            if (!opening.created.isDone()) return false;
            var finished = opening;
            opening = null;
            settle(finished);
            return true;
        }
        int parallel = room.schedule.parallel();
        if (waiting.isEmpty() || parallel > 0 && room.delegatedPapers() >= parallel) return false;
        var grant = waiting.pollFirstEntry().getValue();
        try {
            if (!stillValid(grant)) throw new IOException();
            var notebook = room.notebook;
            var selection = store;
            var created = new CompletableFuture<Boolean>();
            opening = new Opening(grant, ticket, created);
            Thread.startVirtualThread(() -> {
                try {
                    if (!selection.read().equals(grant.selection)) throw new IOException();
                    notebook.startQueued(grant.card, grant.version, grant.limit,
                            Notebook.Harness.valueOf(grant.channel.mode().name()));
                    created.complete(true);
                } catch (IOException | RuntimeException failed) {
                    created.complete(false);
                }
            });
        } catch (IOException | RuntimeException changed) {
            grant.channel.close();
            pause();
            room.message = "账号、目标、规范或队列已变化，已停止递补。请核对后重新授权。";
        }
        return true;
    }

    private void settle(Opening done) {
        Grant grant = done.grant;
        String id = Notebook.paperId(grant.card);
        boolean delegated = false;
        try {
            if (!done.created.join()) {
                status.put(grant.card.id(), "待核对开题");
                room.message = "本项未委托，请核对原题、重复论文和论文目录。";
                return;
            }
            if (done.ticket != ticket || !stillValid(grant)) throw new IOException();
            var run = room.notebook.run(id).orElseThrow(IOException::new);
            var paper = room.notebook.store().open(id);
            if (!run.equals(ResearchRun.start(id, 1, grant.limit)) || !paper.versions().isEmpty()
                    || !paper.title().equals(grant.card.title())) throw new IOException();
            if (grant.priorGoal != grant.entry.goal()) {
                StudioGoal.save(profile, id, Integer.toString(grant.entry.goal()), grant.priorGoal);
            }
            String revision = Stage.revisionOf(room.notebook, id);
            if (!revision.equals("opening-" + id)) throw new IOException();
            grant.channel.prepareQueuedOpening(run, revision, grant.policy);
            room.delegate(run, grant.entry.goal(), revision, grant.channel);
            delegated = true;
            status.remove(grant.card.id());
        } catch (IOException | RuntimeException changed) {
            pause();
            room.message = "开题后未能确认委托范围，未自动发送。请打开已建论文检查。";
        } finally {
            if (!delegated) grant.channel.close();
            try {
                reload();
                if (room.screen == ResearchSession.Screen.POOL) room.refreshQueueCards();
            } catch (IOException unreadable) {
                pause();
                room.message = "无法核对最新题卡，已停止递补。";
            }
        }
    }

    @Override public void close() {
        pause();
        if (opening != null) {
            opening.created.join();
            opening.grant.channel.close();
            opening = null;
        }
    }
}
