package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A single consent covers the visible inputs and one group of step-zero searches for the missing places. */
public final class TopicDraw {
    private static final int DEFAULT_LIMIT = 10;
    // This is a filling guide. Only the pinned review tool assigns the grade.
    private static final String DECISION_GUIDE = """
            decision 只表达推荐意见。填“未入选”的候选也要登记，仍可经本机审核收录。
            先查冻结和缺项。八项原分齐全时，按 points 顺序，前四项用权重 3、4、4、3 加权求和得 V，后四项用 2、2、1、1 得 E。
            “条件预研”至少要求 V≥50 且 V+E≥70，“优先审议”要求 V≥56 且 V+E≥85。达线后仍须逐项满足相应档位的全部条件。
            例如 V=53、E=16 时总分只有 69，decision 必填“未入选”。有限预研的建议写入 reason，复评所需证据写入 condition。
            """;

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > 999) throw new IllegalArgumentException("每组检索上限须为 1 至 999 次。");
    }

    /** Search via the authorized advisor. The caller must require an actual completed search. */
    @FunctionalInterface public interface Search {
        String draw(String request) throws IOException, InterruptedException;
    }

    /** The desktop must verify the reserved digest against the instructions sent to the service. */
    @FunctionalInterface public interface PinnedSearch {
        String draw(String request, String rulesDigest) throws IOException, InterruptedException;
    }

    private static PinnedSearch adapt(Search search) {
        Objects.requireNonNull(search);
        return (request, ignored) -> search.draw(request);
    }

    /** Only the original titles snapshot can enter the preview. Additional exclusions are local to admission. */
    @FunctionalInterface public interface Shelf {
        List<String> titles() throws IOException;

        default Collection<String> localExclusions() throws IOException { return titles(); }
    }

    /** Aggregate of the persisted reviews, including partial progress on cancellation or failure. */
    public record Result(Batch batch, String message) {
        @Override public String toString() { return message; }
    }

    @FunctionalInterface interface Work { Result run() throws IOException; }
    record Snapshot(Checkpoint checkpoint, List<Card> cards, List<Batch> batches) { }

    // An empty batch ID means a request was reserved without a durable review. Never resend on launch.
    record Turn(String rules, String batch) {
        Turn {
            if (!rules.matches("[0-9a-f]{64}") || !batch.isEmpty() && !UUID.fromString(batch).toString().equals(batch)) {
                throw new IllegalArgumentException();
            }
        }
    }

    record Checkpoint(String id, List<Turn> turns, int limit) {
        Checkpoint {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
            turns = List.copyOf(turns);
            validateLimit(limit);
        }

        // The pool requires all creator fields. Only the original two-field format can
        // omit the bound. An invalid or null stored bound must not silently grant ten tries.
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static Checkpoint read(JsonNode node) {
            boolean legacy = !node.has("limit");
            if (!node.isObject() || node.size() != (legacy ? 2 : 3) || !node.path("id").isTextual()
                    || !node.path("turns").isArray() || !legacy && !node.path("limit").isInt()) {
                throw new IllegalArgumentException();
            }
            List<Turn> turns = new ArrayList<>();
            for (var item : node.path("turns")) {
                if (!item.isObject() || item.size() != 2 || !item.path("rules").isTextual()
                        || !item.path("batch").isTextual()) throw new IllegalArgumentException();
                turns.add(new Turn(item.get("rules").textValue(), item.get("batch").textValue()));
            }
            return new Checkpoint(node.get("id").textValue(), turns, legacy ? DEFAULT_LIMIT : node.get("limit").intValue());
        }

        Checkpoint reserve(String rules) {
            var next = new ArrayList<>(turns);
            next.add(new Turn(rules, ""));
            return new Checkpoint(id, next, limit);
        }

        int remaining() { return limit - turns.size() % limit; }
    }

    record Reservation(String key, Checkpoint reserved, Map<String, Card> approved, Set<String> taken,
                       BooleanSupplier authorized, Shelf shelf) {
        String rules() { return reserved.turns.getLast().rules; }

        void requireCurrent(Map<String, Checkpoint> draws) throws IOException {
            if (Thread.currentThread().isInterrupted() || !reserved.equals(draws.get(key))) {
                throw new IOException("选题已中断或进度已变化。");
            }
            if (!authorized.getAsBoolean()) throw new GrantChanged();
        }

        Checkpoint confirmed(String batchId) {
            var finished = new ArrayList<>(reserved.turns);
            finished.set(finished.size() - 1, new Turn(rules(), batchId));
            return new Checkpoint(reserved.id, finished, reserved.limit);
        }
    }

    private final TopicPool pool;
    private final String key;
    private final PinnedSearch search;
    private final Shelf shelf;
    private final BooleanSupplier authorized;
    private final List<String> titles;
    private final List<Card> history;
    private final Checkpoint expected;
    private final Checkpoint initial;
    private final int configuredLimit;
    private final int allowance;
    private final Batch saved;
    private final String selectionRevision;
    private final String privateDigest;
    private final String preview;
    private final AtomicBoolean consumed = new AtomicBoolean();

    /** Take a disclosure snapshot. No reservation or network request occurs before confirmation. */
    public TopicDraw(TopicPool pool, UUID owner, Path collection, int target, String focus, Map<String, Integer> weights,
                     Shelf shelf, BooleanSupplier authorized, Search search) throws IOException {
        this(pool, owner, collection, target, focus, weights, shelf, authorized, search, DEFAULT_LIMIT);
    }

    /** New batches use the selected group size. Resumption cannot expand an existing group or this consent. */
    public TopicDraw(TopicPool pool, UUID owner, Path collection, int target, String focus, Map<String, Integer> weights,
                     Shelf shelf, BooleanSupplier authorized, Search search, int limit) throws IOException {
        this(pool, owner, collection, target, focus, weights, shelf, authorized, adapt(search), limit);
    }

    /** Recheck each attempt against the selected source. Bundled rules still refresh between attempts. */
    public TopicDraw(TopicPool pool, UUID owner, Path collection, int target, String focus, Map<String, Integer> weights,
                     Shelf shelf, BooleanSupplier authorized, PinnedSearch search, int limit) throws IOException {
        validateLimit(limit);
        configuredLimit = limit;
        this.pool = Objects.requireNonNull(pool);
        this.shelf = Objects.requireNonNull(shelf);
        this.authorized = Objects.requireNonNull(authorized);
        this.search = Objects.requireNonNull(search);
        var distribution = Collections.unmodifiableMap(new LinkedHashMap<>(weights));
        var targets = TopicPool.allocate(target, distribution);
        try {
            // Preserve the field order, including ties. Neither the path nor the account ID is sent.
            byte[] bytes = JsonMapper.builder().build().writeValueAsBytes(List.of(owner.toString(),
                    collection.toAbsolutePath().normalize().toString(), target, focus, distribution));
            key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        titles = List.copyOf(shelf.titles());
        Snapshot snapshot = pool.drawSnapshot(key);
        history = snapshot.cards;
        expected = snapshot.checkpoint;
        var fresh = new Checkpoint(UUID.randomUUID().toString(), List.of(), limit);
        var checkpoint = expected == null ? fresh : expected;
        Batch summary = empty(checkpoint.id, target, focus, distribution, targets);
        if (expected != null) {
            Map<String, Integer> archived = new HashMap<>();
            for (int i = 0; i < snapshot.batches.size(); i++) {
                if (archived.put(snapshot.batches.get(i).id(), i) != null) throw new IOException("选题审核批次重复。");
            }
            int previous = -1;
            for (Turn turn : expected.turns) {
                if (turn.batch.isEmpty()) continue;
                Integer index = archived.get(turn.batch);
                if (index == null || index <= previous) throw new IOException("选题断点与审核批次不符。");
                previous = index;
                var part = snapshot.batches.get(index);
                // A resumed review must be as trustworthy as a replay before it reduces a paid search's deficit.
                try {
                    checkRevealPart(part);
                } catch (IOException | RuntimeException invalid) {
                    throw new IOException("选题断点的审核记录无效。请检查 pool.json 或从备份恢复。");
                }
                summary = merge(summary, part);
            }
            if (summary.deficit() == 0) {
                checkpoint = fresh;
                summary = empty(fresh.id, target, focus, distribution, targets);
            }
        }
        initial = checkpoint;
        allowance = Math.min(limit, initial.remaining());
        saved = summary;
        selectionRevision = pool.rules().selectionRevision();
        privateDigest = pool.rules().isPrivate() ? pool.drawRules().digest() : null;
        requireSelection();
        preview = request(initial, saved, allowance);
    }

    /** Local consent label only. No private path, revision or digest belongs in the search input. */
    public boolean usesPrivateRules() { return privateDigest != null; }

    private void requireSelection() throws IOException {
        if (!selectionRevision.equals(pool.rules().selectionRevision())) {
            throw new IOException("规范来源或核准内容已变化，请重新预览。");
        }
    }

    /** The actual per-confirmation cap, including any remainder in the restored group. */
    public int allowance() { return allowance; }

    /** Exact first request, including the scope and limit of deficit-only follow-ups. */
    public String preview() { return preview; }

    private String request(Checkpoint checkpoint, Batch progress, int left) throws IOException {
        int used = checkpoint.turns.size();
        int limit = checkpoint.limit;
        String state = used == 0 ? "新批次" : used % limit == 0 ? "上一组已到限，确认后再续一组" : "从本机断点补抽";
        String bounds = configuredLimit == limit ? "每组上限 " + limit + " 次。"
                : "本批沿用原上限，每组 " + limit + " 次。当前设置为 " + configuredLimit + " 次，本次按较小的额度检索。";
        String warning = used > 0 && checkpoint.turns.getLast().batch.isEmpty()
                ? "上次请求未取得完整审核记录，可能已送达。请先核对，确认后将新发检索请求。\n" : "";
        var fields = new StringBuilder();
        progress.remaining().forEach((name, missing) -> fields.append(name).append(" · 已收录 ")
                .append(progress.targets().get(name) - missing).append(" / ").append(progress.targets().get(name))
                .append("，缺额 ").append(missing).append(" 张。\n"));
        return state + " · 目标 " + progress.target() + " 张，已收录 " + progress.cards().size()
                + " 张，缺额 " + progress.deficit() + " 张。\n" + warning
                + bounds + "第 " + (used / limit + 1) + " 组，第 " + (used % limit + 1) + " 次。含本次最多再检索 "
                + left + " 次，补齐即停。只沿用下列资料及本次选定的第 0 步规范，后续按缺额调整本轮建议候选数，更新剩余轮次和本批已收录题名。"
                + "taken 中的题目已占本批名额，不再复评或重复提交。\n" + fields
                + DECISION_GUIDE
                + TopicPool.requestFor(progress.deficit(), progress.focus(), titles, history, progress.remaining(),
                progress.cards().stream().map(Card::title).toList());
    }

    /** Run on a cancellable worker. Every request, including a lost reply, consumes one reserved slot. */
    public Result run(String approved, Consumer<String> progress) throws IOException {
        if (!consumed.compareAndSet(false, true) || !preview.equals(approved)) {
            throw new IOException("确认内容已变化或已使用，请重新预览。");
        }
        if (Thread.currentThread().isInterrupted()) return result(saved, "已取消。");
        return pool.withDrawLock(key, () -> {
            if (!Objects.equals(expected, pool.drawSnapshot(key).checkpoint())) {
                throw new IOException("选题进度已变化，请重新预览。");
            }
            return execute(Objects.requireNonNull(progress));
        });
    }

    /** Only locally defined categories may be displayed for a failed search. */
    public enum DrawProblem {
        INTERRUPTED_STREAM("检索回复传输中断"),
        MISSING_COMPLETION("检索连接已关闭，未收到完成信号"),
        INVALID_STREAM("检索回复的事件格式或顺序异常"),
        INCOMPLETE("检索回复未完整生成"),
        SEARCH_UNVERIFIED("未收到可核验的网页检索记录"),
        NO_ANSWER("检索已结束，未收到可用正文"),
        TIMEOUT("等待检索服务超时"),
        CONNECTION("检索服务连接异常"),
        UNKNOWN("检索连接失败或未收到完整回复");

        private final String description;
        DrawProblem(String description) { this.description = description; }
    }

    public interface SearchNotice {
        DrawProblem drawProblem();
    }

    // Never quote a search error, parser excerpt, local path or tool log in the player's status.
    private enum Stage {
        PREPARE, RESERVE, SEARCH, REVIEW;

        String diagnostic(Exception failure) {
            return switch (this) {
                case PREPARE -> "审核工具或第 0 步规范不可用，已停止。本次未发起检索。请核对 Python 和规范后重新预览。";
                case RESERVE -> "本机进度或规范核对失败，已停止。本次未发起检索。请重新预览。";
                case SEARCH -> (failure instanceof SearchNotice notice
                        ? Objects.requireNonNullElse(notice.drawProblem(), DrawProblem.UNKNOWN) : DrawProblem.UNKNOWN)
                        .description + "。本轮未确认，已停止。请先核对请求是否送达。";
                case REVIEW -> failure instanceof JsonProcessingException || failure instanceof IllegalArgumentException
                        ? "选题返回格式未通过。本轮未确认，已停止。请核对检索日期和候选列表。"
                        : "本机审核未完成。本轮未确认，已停止。请检查审核工具、规范和本机记录。";
            };
        }
    }

    private static final class GrantChanged extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private Result execute(Consumer<String> progress) {
        Batch summary = saved;
        Checkpoint current = initial;
        Checkpoint prior = expected;
        Map<String, Card> approved = new HashMap<>();
        history.forEach(card -> approved.put(card.id(), card));
        int left = allowance;
        while (summary.deficit() > 0 && left > 0) {
            Stage stage = Stage.PREPARE;
            try {
                checkGrant();
                progress.accept("已收录 " + summary.cards().size() + " / " + summary.target()
                        + " 张，检索缺额 " + summary.deficit() + " 张 · 本组第 "
                        + (current.turns.size() % current.limit + 1) + " / " + current.limit + " 次");
                String input = current == initial ? preview : request(current, summary, left);
                requireSelection();
                String digest = pool.prepareDraw();
                requireSelection();
                if (privateDigest != null && !privateDigest.equals(digest)) {
                    throw new IOException("私人规范已变化，请重新预览。");
                }
                stage = Stage.RESERVE;
                var reservation = new Reservation(key, current.reserve(digest), approved,
                        summary.cards().stream().map(Card::id).collect(java.util.stream.Collectors.toUnmodifiableSet()),
                        authorized, shelf);
                checkGrant();
                pool.reserve(key, prior, reservation.reserved);
                checkGrant();
                requireSelection();
                stage = Stage.SEARCH;
                String reply = search.draw(input, reservation.rules());
                checkGrant();
                stage = Stage.REVIEW;
                requireSelection();
                var exclusions = new HashSet<>(titles);
                for (Card card : summary.cards()) {
                    exclusions.add(card.title());
                    exclusions.add(card.question());
                }
                var part = pool.acceptPart(summary.deficit(), summary.focus(), exclusions, summary.weights(),
                        summary.remaining(), reply, reservation);
                summary = merge(summary, part);
                current = reservation.confirmed(part.id());
                prior = current;
                left--;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return result(summary, "已取消。");
            } catch (IOException | IllegalArgumentException failed) {
                if (Thread.currentThread().isInterrupted()) return result(summary, "已取消。");
                if (failed instanceof GrantChanged || !authorized.getAsBoolean()) {
                    return result(summary, "账号或授权已变化，已停止。");
                }
                return result(summary, stage.diagnostic(failed));
            }
        }
        if (summary.deficit() == 0) return result(summary, "");
        return result(summary, current.turns.size() % current.limit == 0
                ? "本组已达 " + current.limit + " 次，按原条件再抽可确认续组。"
                : "本次已达授权上限 " + allowance + " 次，本组还剩 " + current.remaining() + " 次，续抽须重新确认。");
    }

    private void checkGrant() throws InterruptedException, IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!authorized.getAsBoolean()) throw new GrantChanged();
    }

    private static Result result(Batch batch, String status) {
        return new Result(batch, "收录 " + batch.cards().size() + " 张，缺额 " + batch.deficit() + " 张。" + status);
    }

    private static Batch empty(String id, int target, String focus, Map<String, Integer> weights,
                               Map<String, Integer> targets) {
        return new Batch(id, target, focus, "", 0, List.of(), List.of(), "", weights, targets);
    }

    /** Only a persisted checkpoint associates separate review rounds with the same draw. */
    static Optional<Batch> latestReveal(List<Batch> batches, Collection<Checkpoint> draws) throws IOException {
        var positions = new HashMap<String, Integer>();
        Batch latest = null;
        for (int i = 0; i < batches.size(); i++) {
            Batch part = batches.get(i);
            if (positions.put(part.id(), i) != null) throw new IOException();
            checkRevealPart(part);
            if (!part.cards().isEmpty()) latest = part;
        }

        var claimed = new HashSet<String>();
        var drawIds = new HashSet<String>();
        Checkpoint owner = null;
        for (Checkpoint draw : draws) {
            if (positions.containsKey(draw.id) || !drawIds.add(draw.id)) throw new IOException();
            int previous = -1;
            for (Turn turn : draw.turns) {
                if (turn.batch.isEmpty()) continue; // A reservation without a durable review.
                Integer index = positions.get(turn.batch);
                if (index == null || index <= previous || !claimed.add(turn.batch)) throw new IOException();
                previous = index;
                if (batches.get(index) == latest) owner = draw;
            }
        }
        // An older profile, a direct review or a later empty draw may have no checkpoint
        // for this part. Never guess ownership from adjacent timestamps, fields or titles.
        if (owner == null) return Optional.ofNullable(latest);
        Batch summary = null;
        for (Turn turn : owner.turns) {
            if (turn.batch.isEmpty()) continue;
            Batch part = batches.get(positions.get(turn.batch));
            if (summary == null) {
                TopicPool.validateCount(part.target());
                summary = empty(owner.id, part.target(), part.focus(), part.weights(), part.targets());
            }
            summary = merge(summary, part);
        }
        return Optional.of(summary);
    }

    // Validate even standalone/deficit rounds before handing their immutable faces to the renderer.
    // Do not consult the live card list, today's scoring algorithm or a new field allocation.
    private static void checkRevealPart(Batch part) throws IOException {
        if (!UUID.fromString(part.id()).toString().equals(part.id()) || part.target() < 1 || part.target() > 100
                || part.cards().size() > part.target() || part.registered() > 1000
                || part.registered() - part.cards().size() != part.issues().size()) throw new IOException();
        LocalDate.parse(part.cutoff());
        var weights = part.weights();
        var targets = part.targets();
        if (!List.copyOf(weights.keySet()).equals(List.copyOf(targets.keySet()))
                || weights.keySet().stream().anyMatch(String::isBlank)
                || weights.values().stream().anyMatch(n -> n < 0)
                || !weights.isEmpty() && weights.values().stream().noneMatch(n -> n > 0)
                || targets.values().stream().anyMatch(n -> n < 0)
                || !targets.isEmpty() && targets.values().stream().mapToLong(Integer::longValue).sum() != part.target()) {
            throw new IOException();
        }
        var ids = new HashSet<String>();
        for (Card card : part.cards()) {
            if (!UUID.fromString(card.id()).toString().equals(card.id()) || !ids.add(card.id())
                    || !part.id().equals(card.batchId()) || card.trashed() || !card.paperId().isEmpty()
                    || !Set.of("A", "B", "C", "D").contains(card.grade())
                    || card.title().isBlank() || card.question().isBlank() || card.field().isBlank()
                    || card.reason().isBlank() || card.condition().isBlank() || card.evidence().isBlank()
                    || !targets.isEmpty() && !targets.containsKey(card.field())) throw new IOException();
        }
        if (part.remaining().values().stream().anyMatch(n -> n < 0)) throw new IOException();
        int prior = 0;
        for (String issue : part.issues()) {
            int split = issue.indexOf(' ');
            if (split < 2 || !issue.substring(0, split).matches("T[1-9][0-9]{0,3}")
                    || issue.substring(split).isBlank()) throw new IOException();
            int number = Integer.parseInt(issue, 1, split, 10);
            if (number <= prior || number > part.registered()) throw new IOException();
            prior = number;
        }
    }

    private static Batch merge(Batch previous, Batch part) throws IOException {
        if (part.target() != previous.deficit() || !part.focus().equals(previous.focus())
                || !part.targets().equals(previous.remaining()) || !part.weights().equals(previous.weights())
                || !List.copyOf(previous.weights().keySet()).equals(List.copyOf(part.weights().keySet()))
                || part.registered() > Integer.MAX_VALUE - previous.registered()
                || part.cards().size() > part.target() || part.registered() < part.cards().size()) {
            throw new IOException("选题断点与领域配比不符。");
        }
        var cards = new ArrayList<>(previous.cards());
        Set<String> ids = new HashSet<>();
        cards.forEach(card -> ids.add(card.id()));
        for (var card : part.cards()) {
            if (!part.id().equals(card.batchId()) || !ids.add(card.id())) throw new IOException("选题断点含重复卡片。");
            cards.add(card);
        }
        var issues = new ArrayList<>(previous.issues());
        for (String issue : part.issues()) {
            int split = issue.indexOf(' ');
            if (split < 2 || !issue.substring(0, split).matches("T[0-9]{1,4}")) throw new IOException("选题编号无效。");
            issues.add("T" + (previous.registered() + Integer.parseInt(issue, 1, split, 10)) + issue.substring(split));
        }
        return new Batch(previous.id(), previous.target(), previous.focus(), part.cutoff(),
                previous.registered() + part.registered(), cards, issues, "", previous.weights(), previous.targets());
    }
}
