package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Native consent binds one draw group to the exact selected registration and live authorization. */
final class StudioDraw {
    /** Live ticks and the one-time transcript share the current draw's in-memory public stream. */
    static final class Output implements ResponseActivity {

        // A single offset orders tool events and public text even when both arrive between frames.
        private record Mark(int position, Phase phase, long time, String detail) {}
        private final ArrayDeque<Mark> pending = new ArrayDeque<>();
        private final ArrayList<Mark> replay = new ArrayList<>();
        private int attemptStart;

        private void detail(String text) {
            // A tool event may arrive between two UTF-16 halves. Keep the pair together in replay.
            int offset = written > attemptStart && Character.isHighSurrogate(at(written - 1)) ? written - 1 : written;
            var mark = new Mark(offset, null, 0, text);
            pending.add(mark);
            replay.add(mark);
        }

        @Override public synchronized void searchQuery(String text) {
            if (!finished) ResponsesClient.publicProgress(text).ifPresent(query -> detail("检索词  ·  " + query));
        }

        @Override public synchronized void openedPage(String url) {
            if (!finished) ResponsesClient.publicPage(url).ifPresent(page -> detail("已打开  ·  " + page));
        }

        @Override public synchronized void drawCommentary(String text) {
            if (!finished) ResponsesClient.publicProgress(text).ifPresent(message -> detail("模型说明  ·  " + message));
        }

        @Override public synchronized void drawSummary(String text) {
            if (!finished) ResponsesClient.publicProgress(text).ifPresent(message -> detail("模型摘要  ·  " + message));
        }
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
            var mark = new Mark(written, event, now, null);
            pending.add(mark);
            if (event == Phase.RETRYING) {
                stalled = visible = false;
                attemptStart = written;
                replay.add(mark);
            } else if (event == Phase.STALLED) {
                stalled = true;
            }
        }

        synchronized boolean stalled() { return stalled; }

        // A block bounds the work of one game tick, never the length of the transcript.
        private static final int BLOCK = 8192;
        private ArrayList<char[]> blocks = new ArrayList<>();
        private int written, drained;
        private String header;
        private final ArrayDeque<Heading> headings = new ArrayDeque<>();
        private record Heading(int from, int to) {}

        private boolean visible, finished;

        private void discard() {
            pending.clear();
            headings.clear();
            replay.clear();
            blocks = new ArrayList<>();
            attemptStart = written = drained = 0;
            visible = false;
        }

        synchronized void next(String progress) {
            if (finished) return;
            header = progress;
        }

        @Override public synchronized void accept(String text) {
            if (finished || text.isEmpty()) return;
            if (!visible && !text.isBlank()) visible = true;
            if (header != null) {
                int start = written;
                append("\n── ");
                append(header);
                append(" ──\n");
                headings.add(new Heading(start, written));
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

        // An interrupted preview remains readable but never becomes part of the new answer.
        synchronized String drainTo(StudioDrawWait panel) {
            int from = Math.max(drained, attemptStart);
            int end = from + Math.min(BLOCK, written - from);
            if (end > drained && Character.isHighSurrogate(at(end - 1))) end--;
            while (!pending.isEmpty() && pending.getFirst().position() <= end) {
                var mark = pending.removeFirst();
                if (drained < mark.position()) {
                    paintRange(panel, mark.position());
                }
                if (mark.detail() != null) panel.detail(mark.detail());
                else if (mark.phase() == Phase.RETRYING) panel.retry(direct, mark.time());
                else panel.activity(mark.phase(), mark.time());
            }
            String tail = paintRange(panel, end);
            if (from >= end) return "";
            return tail.length() == end - from ? tail : read(from, end, new StringBuilder());
        }

        // Keep request headings in replay only. They already appear above the live transcript.
        private String paintRange(StudioDrawWait panel, int end) {
            while (!headings.isEmpty() && headings.getFirst().from() < end) {
                var heading = headings.getFirst();
                if (drained < heading.from()) panel.append(read(drained, heading.from(), null));
                drained = Math.max(drained, Math.min(heading.to(), end));
                if (heading.to() > end) break;
                headings.removeFirst();
            }
            String tail = read(drained, end, null);
            if (!tail.isEmpty()) panel.append(tail);
            return tail;
        }

        synchronized String drain() {
            return read(Math.max(drained, attemptStart), written, null);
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
                if (result == null) return visible ? read(attemptStart, written, new StringBuilder()) : "";
                if (!visible && written == 0 && replay.stream().noneMatch(mark -> mark.detail() != null)) return "";
                // Include the unpainted tail. Local acceptance still uses only the final attempt.
                var report = audit(result);
                int cursor = 0;
                if (attemptStart > 0) report.append("\n【已中断，以下片段仅供回看】");
                for (var mark : replay) {
                    appendRange(report, cursor, mark.position());
                    cursor = mark.position();
                    if (mark.detail() != null) report.append('\n').append(mark.detail());
                    else report.append("\n【重连，上一次尝试到此结束，未计入审核】");
                }
                appendRange(report, cursor, written);
                return report.toString();
            } finally {
                finished = true;
                header = null;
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
            appendRange(report, from, end);
            return report.toString();
        }

        private void appendRange(StringBuilder report, int from, int end) {
            if (from >= end) return;
            if (Character.isHighSurrogate(at(end - 1))) end--;
            if (Character.isLowSurrogate(at(from))) from++;
            if (from >= end) return;
            if (!report.isEmpty() && at(from) != '\n') report.append('\n');
            report.ensureCapacity(report.length() + (end - from));
            while (from < end) {
                int count = Math.min(BLOCK - from % BLOCK, end - from);
                report.append(blocks.get(from / BLOCK), from % BLOCK, count);
                from += count;
            }
        }
    }

    private final TopicDraw draw;
    private final Advisor.Choice model;
    private final boolean codex, recheck;
    private final String previous;

    private final StudioDrawSearch search;

    private StudioDraw(TopicDraw draw, Advisor.Choice model, boolean codex, StudioDrawSearch search,
                       String previous, boolean recheck) {
        this.search = search;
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
            throw new StudioConsent.Unavailable("抽卡需要随游戏提供的 Codex。请在「研究设置」点「检查 Codex」，若文件缺失请重新解压完整发行包。");
        }
        var route = room.network.setting();
        BooleanSupplier current = () -> approved.current() && room.execution.codex(feature) == codex
                && (codex ? room.codex.installed() : room.execution.debugEnabled())
                && route.equals(room.network.setting()) && room.notebook == notebook && collection.equals(room.collection)
                && advisor.profiles().stream().anyMatch(account -> account.selected()
                && owner.equals(account.id()) && account.identity().orElse(null) == identity);
        BooleanSupplier authorized = () -> current.getAsBoolean() && usageAvailable(advisor) && models.valid(room);
        BooleanSupplier stoppedForUsage = () -> {
            try {
                return current.getAsBoolean() && advisor.usageLimited()
                        && advisor.selectedGrantRevision() == models.grantRevision() + 1;
            } catch (Advisor.Notice unavailable) {
                return false;
            }
        };
        var search = new StudioDrawSearch(n, pending == null ? attempts : 1, authorized, stoppedForUsage,
                count -> new StudioDrawRequest(profile, output, codex, count, authorized),
                usage -> room.accounts.chatUsage.drawCompleted(selected, advisor::profiles,
                        usage.inputTokens(), usage.outputTokens()),
                (trace, request, digest) -> codex
                        ? new StudioCodexDraw(advisor, room.network, authorized, trace, () ->
                                advisor.codex(owner, room.codex.verified(), profile.resolve("codex-draw"),
                                        trace.clientRequestId(), choice, true)).draw(request, digest)
                        : advisor.draw(owner, request, trace, choice, digest));
        var plan = new TopicDraw(notebook.topics(), owner, collection, n, focus, Map.of(),
                notebook.topicShelf(), search::authorized, search, attempts, pending, search::sources);
        search.bind(plan.requestId());
        boolean recheck = pending != null;
        if (output instanceof Output panel) {
            panel.bind(plan.requestId(), codex);
            panel.recheck = recheck;
        }
        // Private local history belongs only in the consent caption, never in the search payload.
        String previous = plan.unfinishedRequest()
                .map(id -> (recheck ? "\n上次复核原题未完成。" : "\n上次同条件抽题未完成。") + StudioDrawRequest.previous(profile, id, n)
                        + "。确认后会发起新请求。\n本次通道").orElse("");
        return new StudioDraw(plan, choice, codex, search, previous, recheck);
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
        String scope = recheck ? "只复核原题，发起 1 轮检索" : allowance() == 1 ? "仅发起 1 轮检索，不自动补抽"
                : "整批检索一次，每题仅补查一次，不补抽" + (allowance() > 0 ? "，共至多 " + allowance() + " 次" : "")
                        + "。补查另计用量";
        return scope + previous + " · " + route + " · " + model.slug() + " · " + model.effort()
                + (draw.usesPrivateRules() ? " · 私人规范已核准摘录" : " · 内置公共规范");
    }

    int allowance() { return draw.allowance(); }

    String preview() { return draw.preview(); }

    TopicDraw.Result run(String approved, Consumer<String> progress) throws IOException {
        var trace = search.initial;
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
        if (search.saveFailed()) {
            message += "服务回执或终止记录未能保存。";
        }
        if (recheck) {
            message = (result.batch() == null || result.batch().cutoff().isBlank()
                    ? "复核未完成，可回「待核」查看。" : "原题复核完成。") + message;
        }
        return new TopicDraw.Result(result.batch(), message, result.stop());
    }
}
