package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preferences.TopicPreferences;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Native consent binds one draw group to the exact selected registration and live authorization. */
final class StudioDraw {
    /** Live ticks and the one-time transcript share the current draw's in-memory public stream. */
    static final class Output implements ResponseActivity {
        private Phase phase, pendingSearch;
        private final ArrayList<String> details = new ArrayList<>();

        @Override public synchronized void searchQuery(String text) {
            if (!finished) ResponsesClient.publicProgress(text).ifPresent(query -> details.add("检索词  ·  " + query));
        }

        @Override public synchronized void openedPage(String url) {
            if (!finished) ResponsesClient.publicPage(url).ifPresent(page -> details.add("已打开  ·  " + page));
        }

        @Override public synchronized void drawCommentary(String text) {
            if (!finished) ResponsesClient.publicProgress(text).ifPresent(message -> details.add("模型说明  ·  " + message));
        }
        private Long pendingAcceptance, pendingRetry;
        private long lastEvent, lastPhase, searchAt;
        private boolean stalled, direct, recheck;
        private String requestId = "";

        void bind(UUID id) { requestId = id.toString(); }

        void bind(UUID id, boolean codex) {
            bind(id);
            direct = !codex;
        }

        StudioDrawWait waitPanel(int count, long startNanos) {
            return new StudioDrawWait(count, startNanos, recheck);
        }

        String requestNote() { return requestId.isEmpty() ? "" : " 请求编号 " + requestId; }

        @Override public void activity(Phase event) {
            activity(event, System.nanoTime());
        }

        synchronized void activity(Phase event, long now) {
            if (finished) return;
            if ((event == Phase.CONNECTING || event == Phase.CONNECTED) && pendingRetry == null) {
                pendingAcceptance = null;
                lastEvent = 0;
            }
            if (event == Phase.CONNECTING || event == Phase.CONNECTED || event == Phase.RETRYING) pendingSearch = null;
            if (event == Phase.ACCEPTED && pendingAcceptance == null) pendingAcceptance = now;
            if (event == Phase.SEARCHING || event == Phase.SEARCHED) {
                pendingSearch = event;
                searchAt = now;
            }
            if (event == Phase.RETRYING) {
                stalled = false;
                pendingRetry = now;
                lastEvent = 0;
                discard();
            } else if (event != Phase.STALLED && event != Phase.CONNECTING && event != Phase.CONNECTED) {
                lastEvent = now;
            }
            if (event != Phase.HEARTBEAT) {
                phase = event;
                lastPhase = now;
            }
            if (event == Phase.STALLED) stalled = true;
        }

        synchronized boolean stalled() { return stalled; }

        synchronized void drainActivity(StudioDrawWait panel) {
            // A single SSE frame can announce both acceptance and a search before the next tick.
            if (pendingAcceptance != null && (phase != Phase.ACCEPTED || lastPhase != pendingAcceptance)) {
                panel.activity(Phase.ACCEPTED, pendingAcceptance);
            }
            if (pendingRetry != null) panel.retry(direct, pendingRetry);
            // Search and text can arrive in one tick. Neither a blank delta nor a heartbeat proves a search.
            if (pendingSearch != null && pendingSearch != phase) panel.activity(pendingSearch, searchAt);
            if (phase != null && phase != Phase.RETRYING) panel.activity(phase, lastPhase);
            if (lastEvent != 0 && lastEvent != lastPhase) panel.activity(Phase.HEARTBEAT, lastEvent);
            clearActivity();
        }

        private void clearActivity() {
            pendingAcceptance = pendingRetry = null;
            phase = pendingSearch = null;
            lastEvent = lastPhase = 0;
        }

        // A block bounds the work of one game tick, never the length of the transcript.
        private static final int BLOCK = 8192;
        private ArrayList<char[]> blocks = new ArrayList<>();
        private int written, drained;
        private String header;
        private boolean visible, finished;

        private void discard() {
            details.clear();
            blocks = new ArrayList<>();
            written = drained = 0;
            visible = false;
        }

        synchronized void next(String progress) {
            if (finished) return;
            header = progress;
            clearActivity();
        }

        @Override public synchronized void accept(String text) {
            if (finished || text.isEmpty()) return;
            if (!visible && !text.isBlank()) visible = true;
            if (header != null) {
                append("\n── ");
                append(header);
                append(" ──\n");
                header = null;
            }
            append(text);
        }

        private void append(String text) {
            for (int i = 0; i < text.length();) {
                int position = written % BLOCK;
                if (position == 0) blocks.add(new char[BLOCK]);
                int copy = Math.min(BLOCK - position, text.length() - i);
                text.getChars(i, i + copy, blocks.getLast(), position);
                written += copy;
                i += copy;
            }
        }

        // Take progress and the matching prefix under one lock, even when a retry races a tick.
        synchronized String drainTo(StudioDrawWait panel) {
            drainActivity(panel);
            details.forEach(panel::detail);
            details.clear();
            return read(drained, drained + Math.min(BLOCK, written - drained), null);
        }

        synchronized String drain() {
            return read(drained, written, null);
        }

        private static String remainingIssues(int count) {
            return "\n另有 " + count + " 项未收录，完整记录见本批 selection.txt。";
        }

        private StringBuilder audit(TopicDraw.Result result) {
            var batch = result.batch();
            var review = new StringBuilder("本机审核  ·  ");
            if (batch == null || batch.cutoff().isBlank()) {
                review.append("本次没有完整审核记录。").append(requestNote());
            } else {
                review.append("本批登记 ").append(batch.registered()).append(" 题，实际收录 ")
                        .append(batch.cards().size()).append(" 张。");
                if (batch.pendingCount() > 0) review.append("待核 ").append(batch.pendingCount()).append(" 张，可继续核查。");
                if (batch.rejectedCount() > 0) {
                    review.append("另有 F 废牌 ").append(batch.rejectedCount()).append(" 张（未入池）。");
                }
                review.append("\n请求编号 ").append(batch.id()).append("  ·  目标 ").append(batch.target()).append(" 张");
                // A ten-card result can have ten different reasons. Keep the local audit readable.
                var issues = batch.issues();
                for (int i = 0; i < issues.size(); i++) {
                    int remaining = issues.size() - i - 1;
                    int reserve = remaining > 0 ? remainingIssues(remaining).length() : 0;
                    if (review.length() + 1L + issues.get(i).length() + reserve > 16_384) {
                        review.append(remainingIssues(remaining + 1));
                        break;
                    }
                    review.append("\n").append(issues.get(i));
                }
            }
            return review.append("\n\n模型公开输出");
        }

        String finishTranscript() { return finishTranscript(null); }

        synchronized String finishTranscript(TopicDraw.Result result) {
            try {
                if (!visible) return "";
                // Build the one-time report directly from the blocks, including text not yet painted.
                return read(0, written, result == null ? new StringBuilder() : audit(result));
            } finally {
                finished = true;
                header = null;
                clearActivity();
                discard();
            }
        }

        private char at(int index) { return blocks.get(index / BLOCK)[index % BLOCK]; }

        private String read(int from, int end, StringBuilder report) {
            if (from == end) return "";
            // A pair can straddle deltas, cache blocks or successive frames.
            if (Character.isHighSurrogate(at(end - 1))) end--;
            if (report == null) drained = end;
            if (Character.isLowSurrogate(at(from))) from++;
            if (from >= end) return "";
            if (report == null && end - from <= BLOCK - from % BLOCK) {
                return new String(blocks.get(from / BLOCK), from % BLOCK, end - from);
            }
            if (report == null) report = new StringBuilder(end - from);
            if (!report.isEmpty() && at(from) != '\n') report.append('\n');
            report.ensureCapacity(report.length() + (end - from));
            while (from < end) {
                int count = Math.min(BLOCK - from % BLOCK, end - from);
                report.append(blocks.get(from / BLOCK), from % BLOCK, count);
                from += count;
            }
            return report.toString();
        }
    }

    private final TopicDraw draw;
    private final Advisor.Choice model;
    private final boolean codex, recheck;
    private final String previous;

    private final StudioDrawRequest trace;

    private StudioDraw(TopicDraw draw, Advisor.Choice model, boolean codex, StudioDrawRequest trace,
                       String previous, boolean recheck) {
        this.trace = trace;
        this.draw = draw;
        this.model = model;
        this.codex = codex;
        this.previous = previous;
        this.recheck = recheck;
    }

    static StudioDraw prepare(ResearchSession room, Path profile, int n, String focus, int attempts) throws IOException {
        return prepare(room, profile, n, focus, attempts, ignored -> {});
    }

    static StudioDraw prepare(ResearchSession room, Path profile, int n, String focus, int attempts,
                              Consumer<String> output) throws IOException {
        return prepare(room, profile, n, focus, attempts, output, null);
    }

    static StudioDraw prepare(ResearchSession room, Path profile, int n, String focus, int attempts,
                              Consumer<String> output, Card pending) throws IOException {
        Notebook notebook = room.notebook;
        Advisor advisor = room.advisor;
        Path collection = room.collection;
        if (advisor.refreshUsagePause()) throw new IOException(advisor.usageHint());
        Profile selected = StudioConsent.previewAccount(advisor.profiles());
        var models = room.models.snapshot(room, "", 0);
        var choice = models.choice(0);
        var identity = selected.identity().orElseThrow();
        var owner = selected.id();
        // Keep this revision separate from the mutable settings editor, even if a switch is undone.
        var approved = new StudioExecution(profile);
        var feature = StudioExecution.Feature.DRAW;
        boolean codex = room.execution.codex(feature);
        if (room.execution.damaged() || approved.damaged() || !room.execution.current()
                || approved.codex(feature) != codex) {
            throw new StudioConsent.Unavailable("抽卡推理路径已变化或无法读取，请重新核对设置。");
        }
        if (codex && !room.codex.installed()) {
            throw new StudioConsent.Unavailable("抽卡需要随游戏提供的 Codex。请核对发行包是否完整，或在「推理通道」选择直连。");
        }
        var weights = new TopicPreferences(profile).weights();
        BooleanSupplier authorized = () -> approved.current() && room.execution.codex(feature) == codex
                && (!codex || room.codex.installed()) && models.valid(room) && usageAvailable(advisor)
                && advisor.profiles().stream().anyMatch(account -> account.selected() && !account.usageLimited()
                && owner.equals(account.id()) && account.identity().orElse(null) == identity);
        var trace = new StudioDrawRequest(profile, output, codex, n, authorized);
        TopicDraw.PinnedSearch search = codex
                ? new StudioCodexDraw(advisor, room.network, authorized, trace, () ->
                        advisor.codex(owner, room.codex.verified(), profile.resolve("codex-draw"),
                                trace.clientRequestId(), choice, true))
                : (request, digest) -> advisor.draw(owner, request, trace, choice, digest);
        var plan = new TopicDraw(notebook.topics(), owner, collection, n, focus, pending == null ? weights : java.util.Map.of(),
                notebook.topicShelf(), authorized, search, attempts, pending,
                () -> new TopicDraw.Sources(trace.searchSources(), trace.searchReferences()));
        trace.bind(plan.requestId());
        boolean recheck = pending != null;
        if (output instanceof Output panel) {
            panel.bind(plan.requestId(), codex);
            panel.recheck = recheck;
        }
        // Private local history belongs only in the consent caption, never in the search payload.
        String previous = plan.unfinishedRequest()
                .map(id -> (recheck ? "\n上次复核原题未完成。" : "\n上次同条件抽题未完成。") + StudioDrawRequest.previous(profile, id, n)
                        + "。确认后会发起新请求。\n本次通道").orElse("");
        return new StudioDraw(plan, choice, codex, trace, previous, recheck);
    }

    // Another window can pause this account after the preview.
    private static boolean usageAvailable(Advisor advisor) {
        try {
            return !advisor.refreshUsagePause();
        } catch (Advisor.Notice unavailable) {
            return false;
        }
    }

    String description() {
        String route = codex ? "原版 Codex · 必须检索并逐一打开公开网页"
                : "Responses 直连 · 必须进行网页检索。断流或可恢复的失败后，同一批、同一模型最多自动接续 5 次。每次发送遇到临时 HTTP 5xx 时可另重试 4 次，可能额外消耗额度。"
                + "接续时会带上本轮已收到的公开草稿和网页线索";
        String scope = recheck ? "只复核原题，发起 1 轮检索" : "仅发起 1 轮检索，不自动补抽";
        return scope + previous + " · " + route + " · " + model.slug() + " · " + model.effort()
                + (draw.usesPrivateRules() ? " · 私人规范已核准摘录" : " · 内置公共规范");
    }

    int allowance() { return draw.allowance(); }

    String preview() { return draw.preview(); }

    TopicDraw.Result run(String approved, Consumer<String> progress) throws IOException {
        TopicDraw.Result result = null;
        String terminal;
        try {
            result = draw.run(approved, progress);
        } finally {
            terminal = trace.finish(result == null ? null : result.stop());
        }
        String message = result.message();
        if (!terminal.isEmpty()) {
            int reconnects = trace.reconnects();
            message = (recheck ? "" : "本次没有完整审核记录。") + terminal + "。本轮未确认，"
                    + (reconnects == 0 ? "未自动重发。" : "已尝试自动接续 " + reconnects + " 次，未补抽。");
        }
        if (trace.saveFailed()) {
            message += "服务回执或终止记录未能保存。";
        }
        if (recheck) {
            message = (result.batch() == null || result.batch().cutoff().isBlank()
                    ? "复核未完成，可回「待核」查看。" : "原题复核完成。") + message;
        }
        return new TopicDraw.Result(result.batch(), message, result.stop());
    }
}
