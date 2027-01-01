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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/** The local reading list survives a restart. Only a local start schedules papers in this room. */
final class StudioQueue implements AutoCloseable {
    private final ResearchSession room;
    private final Path profile;
    private final RuleLoader rules;
    private final StudioConsent consent;
    private final Map<String, Card> cards = new HashMap<>();
    private final Set<String> queuedIds = new HashSet<>();
    private final Map<String, String> status = new HashMap<>();
    // Keep the selected order and a fast lookup for each displayed row.
    private final LinkedHashMap<Entry, Grant> waiting = new LinkedHashMap<>();
    private final Map<Entry, String> deferred = new HashMap<>();
    private TopicQueue store;
    private Snapshot snapshot;
    private int page = -1;
    private long ticket;
    private Opening opening;
    private long retryAt = System.nanoTime();
    private boolean roomBudgetWait;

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

    /** Only scheduled openings constrain model choices. A cancelled opening may still be creating files. */
    List<String> approvedPapers() {
        var ids = new ArrayList<String>();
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
        if (waiting.containsKey(entry)) {
            if (roomBudgetWait) return "等待全室预算";
            var reason = deferred.get(entry);
            if (reason != null) return reason;
            int parallel = room.schedule.parallel();
            return parallel > 0 && room.delegatedPapers() >= parallel ? "等待空位" : "等待开题";
        }
        return status.getOrDefault(c.id(), available(c) ? "待开始" : "暂缓");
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
                room.message = active() ? "暂缓的题卡保留原位，条件恢复后自动重试。" : "队列保存在本机。点「开始研究」按顺序开题。";
            }
            case "queue_back" -> { hide(); room.refreshQueueCards(); }
            case "queue_next" -> page++;
            case "queue_prev" -> page--;
            case "queue_add" -> add(List.of(room.cards.get(room.selected)));
            case "queue_add_all" -> add(matches().toList());
            case "queue_edit" -> edit();
            case "queue_start" -> {
                try {
                    start();
                } catch (StudioConsent.Unavailable blocked) {
                    room.message = blocked.getMessage();
                }
            }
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
        room.localizeNotice(manualOnly == 0 ? "queue.added" : "queue.skipped",
                "added", list.size() - before, "total", size(), "skipped", manualOnly);
    }

    private void edit() throws IOException {
        if (active()) throw new IllegalStateException();
        reload();
        var before = snapshot;
        long visit = ticket;
        room.editFields("队列排序与逐篇目标  ·  移出不会删除原卡或论文",
                StudioQueueEditor.template(entries(), cards, room.language), value -> {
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

    // Each start pins the exact card, rules, settings and login in memory.
    private record Candidate(Entry entry, Card card, String id, int priorGoal) { }
    private record Grant(Entry entry, Card card, Snapshot selection, String version, String policy,
                         int limit, int priorGoal, UUID owner, StudioChannel channel) { }
    private record Opening(Grant grant, long ticket, CompletableFuture<Boolean> created) { }

    private String version() { return LeanToolchains.resolve(room.lean, room.releases).orElse("stable"); }
    private String policy() throws IOException { return rules.snapshot(1, RuleLoader.Role.COORDINATOR).digest(); }

    private List<Profile> currentAccounts() {
        return StudioAccounts.approvalBlock(room.advisor, true).isEmpty() ? room.advisor.profiles() : List.of();
    }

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

    private void start() throws IOException {
        if (!showing() || active()) throw new IllegalStateException();
        String block = StudioAccounts.approvalBlock(room.advisor, true);
        if (!block.isEmpty()) {
            room.message = block;
            return;
        }
        if (!room.advisor.planEnabled()) {
            room.message = "请到「账号管理」登录并启用 ChatGPT 账号。未开题。";
            return;
        }
        var before = snapshot;
        reload();
        if (!snapshot.equals(before)) {
            room.message = "其他窗口改过队列。已重新读取，请核对后再开始。";
            return;
        }
        var selected = StudioConsent.previewAccount(room.advisor.profiles());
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
        var candidates = new ArrayList<Candidate>();
        var skipped = new ArrayList<String>();
        for (var entry : entries()) {
            if (!eligible(entry)) continue;
            var card = cards.get(entry.cardId());
            if (available.contains(card)) {
                String id = Notebook.paperId(card);
                candidates.add(new Candidate(entry, card, id, StudioGoal.target(profile, id)));
            } else {
                skipped.add(card.id());
            }
        }
        if (candidates.isEmpty()) {
            skipped.forEach(id -> status.put(id, "重复或待核对"));
            room.message = "没有可开始的新题卡。请核对重复题、复评变化和已开题记录。";
            return;
        }
        // A first-use notice may remain open or be cancelled. Hold only the selection until confirmed.
        long start = ++ticket;
        room.approval.usage(() -> {
            var list = new ArrayList<Grant>();
            try {
                if (!showing() || active() || start != ticket || !before.equals(snapshot) || !store.read().equals(before)) {
                    room.message = "队列已变化，未开始研究。请重新核对。";
                    return;
                }
                for (var item : candidates) {
                    var channel = new StudioChannel(room, item.id, profile, item.entry.goal(), settings);
                    list.add(new Grant(item.entry, item.card, before, lean, policy, schedule.attempts(),
                            item.priorGoal, selected.id(), channel));
                }
                var ids = candidates.stream().map(Candidate::id).toList();
                consent.bindBatch(ids, selected, this::currentAccounts, () -> {
                    if (!room.schedule.equals(schedule) || !store.read().equals(before) || !version().equals(lean)
                            || !validBatch(list, settings) || !policy().equals(policy)) {
                        throw new StudioConsent.Unavailable("账号、队列、规范或研究设置已变，未开始研究。请重新核对。");
                    }
                    for (var grant : list) waiting.put(grant.entry, grant);
                });
                skipped.forEach(id -> status.put(id, "重复或待核对"));
                room.message = "已安排研究 " + list.size() + " 篇。暂缓的题卡保留原位，其他题卡依次递补。"
                        + (skipped.isEmpty() ? "" : "已跳过 " + skipped.size() + " 张重复或待核对的题卡。");
            } catch (StudioConsent.Unavailable blocked) {
                room.message = blocked.getMessage();
            } catch (IOException unavailable) {
                room.message = "无法核对队列、账号或研究设置，未开始研究。请重新核对。";
            } finally {
                for (var grant : list) {
                    if (waiting.get(grant.entry) != grant) grant.channel.close();
                }
            }
        });
    }

    private void pause() {
        ticket++;
        for (var g : waiting.values()) {
            if (opening == null || opening.grant != g) g.channel.close();
        }
        waiting.clear();
        deferred.clear();
        roomBudgetWait = false;
        retryAt = System.nanoTime();
        room.message = "已暂停递补。已开始的论文继续研究，可在各自研究桌暂停。";
    }

    private boolean stillValid(Grant grant) throws IOException {
        return grant.selection.equals(store.read()) && grant.version.equals(version())
                && grant.limit == room.schedule.attempts() && grant.channel.validWithGoal(grant.priorGoal)
                && grant.policy.equals(policy())
                && grant.owner.equals(consent.binding(Notebook.paperId(grant.card)));
    }

    private String waitReason(Grant grant, StudioBudget.QueueBudget budget) {
        String id = Notebook.paperId(grant.card);
        if (!budget.paperAvailable().test(id)) return "等待本篇预算";
        try {
            if (StudioGoal.target(profile, id) != grant.priorGoal) {
                return "本篇目标已变化，恢复到 " + grant.priorGoal + "% 后自动重试";
            }
        } catch (IOException unreadable) {
            return "无法读取本篇目标，等待恢复";
        }
        return null;
    }

    boolean tick() {
        if (opening != null) {
            if (!opening.created.isDone()) return false;
            var finished = opening;
            opening = null;
            waiting.remove(finished.grant.entry);
            settle(finished);
            return true;
        }
        int parallel = room.schedule.parallel();
        if (waiting.isEmpty() || parallel > 0 && room.delegatedPapers() >= parallel) return false;
        if (System.nanoTime() - retryAt < 0) return false;
        StudioBudget.QueueBudget budget;
        try {
            budget = room.budget.queueBudget();
        } catch (IOException damaged) {
            pause();
            room.message = "无法核对研究预算，已停止递补。请检查本机预算记录。";
            return true;
        }
        boolean wasWaiting = roomBudgetWait;
        roomBudgetWait = !budget.roomAvailable();
        boolean changed = roomBudgetWait != wasWaiting;
        if (!roomBudgetWait) {
            // Leave every grant in its original position until its opening settles. Recheck
            // from the front whenever a slot is free, using one ledger read for the pass.
            for (var grant : waiting.values()) {
                var reason = waitReason(grant, budget);
                if (reason == null) {
                    deferred.remove(grant.entry);
                    open(grant);
                    return true;
                }
                changed |= !reason.equals(deferred.put(grant.entry, reason));
            }
        }
        retryAt = System.nanoTime() + 1_000_000_000L;
        return changed;
    }

    // Reserve one room slot and perform repository creation off the frame loop. A second room
    // must pass the same card comparison inside the opening lock. No model runs on this worker.
    private void open(Grant grant) {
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
            pause();
            room.message = "账号、目标、规范或队列已变化，已停止递补。请核对后重新开始。";
        }
    }

    private void settle(Opening done) {
        Grant grant = done.grant;
        String id = Notebook.paperId(grant.card);
        boolean delegated = false;
        try {
            if (!done.created.join()) {
                status.put(grant.card.id(), "待核对开题");
                room.message = "本项未开始，请核对原题、重复论文和论文目录。";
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
            room.message = "开题后资料或设置发生变化，未自动发送。请打开已建论文检查。";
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
