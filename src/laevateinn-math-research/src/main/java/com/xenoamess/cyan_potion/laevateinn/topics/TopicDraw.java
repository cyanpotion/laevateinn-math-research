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
import java.util.function.Supplier;

/** One approved batch and one review, with optional searches for individual failed questions. */
public final class TopicDraw {
    private static final int DEFAULT_LIMIT = 10;
    /** The provider may revisit each failed question once, subject to the player's remaining budget. */
    public static final int RETRY_FAILED_TOPICS = -1;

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

        default boolean canSupplement() { return false; }

        default String supplement(UUID requestId, String prompt, String rulesDigest) throws IOException, InterruptedException {
            throw new IOException("本通道不支持逐题补查。");
        }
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

    /** The reviewed batch, or its request identity when the operation did not finish. */
    public record Result(Batch batch, String message, Stop stop) {
        public Result(Batch batch, String message) { this(batch, message, null); }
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

    }

    public record Sources(List<String> opened, List<String> cited) {
        public Sources {
            opened = List.copyOf(opened);
            cited = List.copyOf(cited);
        }
    }

    @FunctionalInterface interface Supplement {
        String send(int number, UUID requestId, String prompt) throws IOException;
    }

    record Reservation(String key, Checkpoint reserved, Map<String, Card> approved, Set<String> taken,
                       BooleanSupplier authorized, Shelf shelf, Card pending, Supplier<Sources> sources,
                       int allowance, Supplement supplement) {
        Reservation(String key, Checkpoint reserved, Map<String, Card> approved, Set<String> taken,
                    BooleanSupplier authorized, Shelf shelf) {
            this(key, reserved, approved, taken, authorized, shelf, null, null, 1, null);
        }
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
    private final int allowance;
    private final boolean supplements;
    private final Shelf shelf;
    private final BooleanSupplier authorized;
    private final List<String> titles;
    private final Card pending;
    private final Supplier<Sources> sources;
    private final List<Card> history;
    private final Checkpoint expected;
    private final Checkpoint initial;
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

    /** Retained for callers with a research schedule. It never grants extra draw requests. */
    public TopicDraw(TopicPool pool, UUID owner, Path collection, int target, String focus, Map<String, Integer> weights,
                     Shelf shelf, BooleanSupplier authorized, Search search, int limit) throws IOException {
        this(pool, owner, collection, target, focus, weights, shelf, authorized, adapt(search), limit);
    }

    /** Keep the same local request ID from disclosure through reservation and review. */
    public TopicDraw(TopicPool pool, UUID owner, Path collection, int target, String focus, Map<String, Integer> weights,
                     Shelf shelf, BooleanSupplier authorized, PinnedSearch search, int limit) throws IOException {
        this(pool, owner, collection, target, focus, weights, shelf, authorized, search, limit, null, null);
    }

    public TopicDraw(TopicPool pool, UUID owner, Path collection, int target, String focus, Map<String, Integer> weights,
                     Shelf shelf, BooleanSupplier authorized, PinnedSearch search, int limit,
                     Card pending, Supplier<Sources> sources) throws IOException {
        supplements = pending == null && search.canSupplement();
        if (supplements) {
            if (limit != RETRY_FAILED_TOPICS && limit < 1) throw new IllegalArgumentException("检索次数必须为正数。");
            if (sources == null) throw new IllegalArgumentException("补查需要逐次核对本轮检索记录。");
        } else validateLimit(limit);
        this.allowance = supplements ? limit : 1;
        this.pending = pending;
        this.sources = sources;
        if (pending != null) {
            if (!pending.pendingReview() || target != 1 || !weights.isEmpty() || sources == null) {
                throw new IllegalArgumentException("只能逐题继续核查。");
            }
            focus = "继续核查 " + pending.id();
        }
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
        requirePending(snapshot);
        history = snapshot.cards;
        expected = snapshot.checkpoint;
        // Previous requests, including interrupted ones, are immutable. A new approval always
        // targets the requested count, even if the same topic or distribution was used before.
        if (expected != null) validatePrior(snapshot, empty(expected.id, target, focus, distribution, targets));
        initial = new Checkpoint(UUID.randomUUID().toString(), List.of(), 1);
        saved = empty(initial.id, target, focus, distribution, targets);
        selectionRevision = pool.rules().selectionRevision();
        privateDigest = pool.rules().isPrivate() ? pool.drawRules().digest() : null;
        requireSelection();
        preview = request(saved);
    }

    /** Local consent label only. No private path, revision or digest belongs in the search input. */
    public boolean usesPrivateRules() { return privateDigest != null; }

    private void requireSelection() throws IOException {
        if (!selectionRevision.equals(pool.rules().selectionRevision())) {
            throw new IOException("规范来源或核准内容已变化，请重新预览。");
        }
    }

    public int allowance() { return allowance; }
    public UUID requestId() { return UUID.fromString(initial.id); }
    public String preview() { return preview; }

    /** The exact prior reservation for this owner, collection and selection. Never part of a prompt. */
    public Optional<UUID> unfinishedRequest() {
        return expected != null && expected.turns.getLast().batch.isEmpty()
                ? Optional.of(UUID.fromString(expected.id)) : Optional.empty();
    }

    private void requirePending(Snapshot snapshot) throws IOException {
        if (pending != null && !new TopicPool.Inventory(snapshot.cards(), snapshot.batches()).discards().contains(pending)) {
            throw new IOException("待核题已变更，请重新查看。");
        }
    }

    private String request(Batch batch) throws IOException {
        String warning = unfinishedRequest().isPresent()
                ? "上次请求可能已送达，未取得完整审核记录。确认后将发起独立的新请求。\n" : "";
        if (pending != null) return warning + TopicRecheck.prompt(batch.id(), pending);
        String policy = allowance == 1 ? "仅发起 1 次检索。" : "先检索整批，仅补查失败的原题，每题一次，不重复抽卡。"
                + (allowance == RETRY_FAILED_TOPICS ? "" : "含首轮最多 " + allowance + " 次请求。");
        return "请求编号 " + batch.id() + "\n目标 " + batch.target() + " 张，" + policy
                + "按实际合格数量收录，可能多于或少于目标，也可能为 0 张。"
                + "\n" + warning + TopicPool.requestFor(batch.target(), batch.focus(), titles, history,
                batch.targets(), batch.weights(), batch.id());
    }

    private void validatePrior(Snapshot snapshot, Batch previous) throws IOException {
        var archived = new HashMap<String, Integer>();
        for (int i = 0; i < snapshot.batches.size(); i++) {
            if (archived.put(snapshot.batches.get(i).id(), i) != null) throw new IOException("选题审核批次重复。");
        }
        if (archived.containsKey(expected.id) && (expected.limit != 1 || expected.turns.size() != 1
                || !expected.id.equals(expected.turns.getFirst().batch))) throw new IOException("选题请求编号冲突。");
        int last = -1;
        for (Turn turn : expected.turns) {
            if (turn.batch.isEmpty()) continue;
            int index = archived.getOrDefault(turn.batch, -1);
            if (index <= last) throw new IOException("选题断点与审核批次不符。");
            last = index;
            var part = snapshot.batches.get(index);
            try {
                checkRevealPart(part);
            } catch (RuntimeException malformed) {
                throw new IOException("选题审核记录损坏。", malformed);
            }
            if (part.id().equals(expected.id)) {
                if (expected.turns.size() != 1 || expected.limit != 1 || previous.target() != part.target()
                        || !previous.focus().equals(part.focus()) || !previous.targets().equals(part.targets())
                        || !previous.weights().equals(part.weights())) throw new IOException("选题记录不符。");
            } else previous = merge(previous, part);
        }
    }

    /** Run on a cancellable worker. Every request, including a lost reply, consumes one reserved slot. */
    public Result run(String approved, Consumer<String> progress) throws IOException {
        if (!consumed.compareAndSet(false, true) || !preview.equals(approved)) {
            throw new IOException("确认内容已变化或已使用，请重新预览。");
        }
        if (Thread.currentThread().isInterrupted()) return result(saved, "已取消。");
        return pool.withDrawLock(key, () -> {
            var snapshot = pool.drawSnapshot(key);
            requirePending(snapshot);
            if (!Objects.equals(expected, snapshot.checkpoint())) {
                throw new IOException("选题进度已变化，请重新预览。");
            }
            return execute(Objects.requireNonNull(progress));
        });
    }

    /** Only locally defined categories may be displayed for a failed search. */
    public enum DrawProblem {
        INTERRUPTED_STREAM("检索回复传输中断"),
        TRUNCATED_BODY("检索回复传输中断，数据提前结束"),
        SOCKET_INTERRUPTED("检索回复传输中断，读取时连接异常"),
        SOCKET_RESET("检索回复传输中断，读取时连接被重置"),
        SOCKET_CLOSED("检索回复传输中断，读取时连接已关闭"),
        MISSING_COMPLETION("检索连接已关闭，未收到完成信号"),
        INVALID_STREAM("检索回复的事件格式或顺序异常"),
        MALFORMED_JSON("检索回复的事件数据不是有效的 JSON"),
        CONFLICTING_EVENT("检索回复的事件类型或结束标记异常"),
        MISSING_EVENT_DATA("检索回复缺少事件数据"),
        CONFLICTING_RESPONSE("检索回复的响应编号无效或前后不一致"),
        SEQUENCE_MISSING("检索回复缺少事件序号"),
        SEQUENCE_INVALID("检索回复的事件序号无效"),
        SEQUENCE_REPEATED("检索回复的事件序号重复"),
        SEQUENCE_REVERSED("检索回复的事件序号倒退"),
        SEQUENCE_GAP("检索回复的事件序号不连续"),
        INVALID_DELTA("检索回复的增量片段格式异常"),
        INVALID_MESSAGE("检索回复的消息格式异常"),
        INVALID_TEXT_PART("检索回复的正文片段格式异常"),
        INVALID_COMPLETION("检索回复的完成事件格式异常"),
        INVALID_TOOL_CALL("检索回复的工具调用记录异常"),
        SEARCH_STATUS_MISSING("缺少网页工具的完成状态"),
        SEARCH_ACTION_FAILED("网页操作未成功或回执有误"),
        SEARCH_PAGES_ONLY("已打开网页，但缺少独立检索记录"),
        INCOMPLETE("检索回复未完整生成"),
        SEARCH_UNVERIFIED("未收到可核验的网页检索记录"),
        NO_ANSWER("检索已结束，未收到可用正文"),
        TIMEOUT("等待检索服务超时"),
        CONNECTION("检索服务连接异常"),
        CODEX_RPC("与本机 Codex 通信失败"),
        CODEX_RPC_TIMEOUT("等待本机 Codex 回应超时"),
        CODEX_REJECTED("Codex 拒绝了本轮检索请求"),
        CODEX_RESTRICTED("本轮 Codex 检索受限"),
        CODEX_SERVICE("Codex 检索服务异常"),
        CODEX_SESSION_BUDGET("Codex 报告本次会话的预算已用尽"),
        CODEX_API_KEY_SPEND_LIMIT("Codex 报告 API 密钥已达到支出上限"),
        CODEX_PROJECT_SPEND_LIMIT("Codex 报告项目已达到支出上限"),
        CODEX_ORGANIZATION_SPEND_LIMIT("Codex 报告组织已达到支出上限"),
        CODEX_GATEWAY_SPEND_LIMIT("Codex 报告网关已达到支出上限"),
        CODEX_BAD_REQUEST("Codex 报告请求参数有误"),
        CODEX_ROLLBACK_FAILED("Codex 未能回退对话"),
        CODEX_SANDBOX_ERROR("Codex 报告沙箱错误"),
        CODEX_NOT_STEERABLE("Codex 当前轮次无法接收插话"),
        CODEX_TURN_FAILED("Codex 报告检索失败，未提供可识别的原因"),
        CANCELLED("已取消"),
        GRANT_CHANGED("账号或授权已变化"),
        INVALID_REVIEW("选题返回格式未通过"),
        REVIEW_FAILED("本机审核未完成"),
        UNKNOWN("检索连接失败或未收到完整回复"),
        CONTEXT_WINDOW_EXCEEDED("本轮检索已超出模型的上下文窗口");

        private final String description;
        DrawProblem(String description) { this.description = description; }
        public String description() { return description; }
    }

    public interface SearchNotice {
        DrawProblem drawProblem();
    }

    // Never quote a search error, parser excerpt, local path or tool log in the player's status.
    public record Stop(Stage stage, DrawProblem problem) { }

    public enum Stage {
        PREPARE, RESERVE, SEARCH, REVIEW;

        DrawProblem problem(Exception failure) {
            if (this == REVIEW) {
                return failure instanceof JsonProcessingException || failure instanceof IllegalArgumentException
                        ? DrawProblem.INVALID_REVIEW : DrawProblem.REVIEW_FAILED;
            }
            return this == SEARCH && failure instanceof SearchNotice notice
                    ? Objects.requireNonNullElse(notice.drawProblem(), DrawProblem.UNKNOWN) : DrawProblem.UNKNOWN;
        }

        String diagnostic(DrawProblem problem) {
            return switch (this) {
                case PREPARE -> "内置评分器或第 0 步规范不可用，已停止。本次未发起检索。请核对规范后重新预览。";
                case RESERVE -> "本机进度或规范核对失败，已停止。本次未发起检索。请重新预览。";
                case SEARCH -> problem.description + "。本轮未确认，已停止。请先核对请求是否送达。";
                case REVIEW -> problem == DrawProblem.INVALID_REVIEW
                        ? "选题返回格式未通过。本轮未确认，已停止。请核对检索日期和候选列表。"
                        : "本机审核未完成。本轮未确认，已停止。请检查审核工具、规范和本机记录。";
            };
        }
    }

    private static final class GrantChanged extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private Result execute(Consumer<String> progress) {
        Stage stage = Stage.PREPARE;
        try {
            checkGrant();
            progress.accept((pending != null ? "正在复核原题" : "正在检索 " + saved.target() + " 张") + " · 请求 " + initial.id);
            requireSelection();
            String digest = pool.prepareDraw();
            requireSelection();
            if (privateDigest != null && !privateDigest.equals(digest)) {
                throw new IOException("私人规范已变化，请重新预览。");
            }
            stage = Stage.RESERVE;
            Map<String, Card> approved = new HashMap<>();
            history.forEach(card -> approved.put(card.id(), card));
            var reservation = new Reservation(key, initial.reserve(digest), approved, Set.of(), authorized, shelf,
                    pending, sources, allowance, !supplements ? null
                    : (number, id, prompt) -> supplement(progress, digest, number, id, prompt));
            checkGrant();
            pool.reserve(key, expected, reservation.reserved);
            checkGrant();
            requireSelection();
            stage = Stage.SEARCH;
            String reply = search.draw(preview, reservation.rules());
            checkGrant();
            stage = Stage.REVIEW;
            requireSelection();
            Batch reviewed = pool.acceptPart(saved.target(), saved.focus(), new HashSet<>(titles), saved.weights(),
                    saved.targets(), reply, reservation);
            return result(reviewed, "");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return stopped(stage, DrawProblem.CANCELLED);
        } catch (IOException | IllegalArgumentException failed) {
            if (Thread.currentThread().isInterrupted()) return stopped(stage, DrawProblem.CANCELLED);
            if (failed instanceof GrantChanged || !authorized.getAsBoolean()) {
                return stopped(stage, DrawProblem.GRANT_CHANGED);
            }
            return stopped(stage, stage.problem(failed));
        }
    }

    private String supplement(Consumer<String> progress, String digest, int number, UUID id, String prompt)
            throws IOException {
        try {
            progress.accept("正在补查原题 T" + number + " · 请求 " + id);
            checkGrant();
            requireSelection();
            if (!digest.equals(pool.prepareDraw())) throw new IOException("选题规范已变化。");
            String reply = search.supplement(id, prompt, digest);
            checkGrant();
            requireSelection();
            return reply;
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消补查。");
        }
    }

    private Result stopped(Stage stage, DrawProblem problem) {
        String message = switch (problem) {
            case CANCELLED -> "已取消。";
            case GRANT_CHANGED -> "账号或授权已变化，已停止。";
            default -> stage.diagnostic(problem);
        };
        return new Result(saved, "本次没有完整审核记录。" + message, new Stop(stage, problem));
    }

    private void checkGrant() throws InterruptedException, IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!authorized.getAsBoolean()) throw new GrantChanged();
    }

    private static Result result(Batch batch, String status) {
        if (batch.cutoff().isBlank()) return new Result(batch, "本次没有完整审核记录。" + status);
        if (batch.pendingCount() == 1 && batch.issues().equals(List.of("T1 " + TopicRecheck.MISSING_VISIT))) {
            status = "来源网址缺少本轮打开记录，仍需核查。" + status;
        }
        if (batch.failedSearchCount() > 0) status = batch.failedSearchCount() + " 题检索失败，未评分。" + status;
        return new Result(batch, "实际收录 " + batch.cards().size() + " 张。" + status);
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
            latest = part;
        }

        var claimed = new HashSet<String>();
        var drawIds = new HashSet<String>();
        Checkpoint owner = null;
        for (Checkpoint draw : draws) {
            if (!drawIds.add(draw.id)) throw new IOException();
            if (positions.containsKey(draw.id) && (draw.limit != 1 || draw.turns.size() != 1
                    || !draw.id.equals(draw.turns.getFirst().batch))) throw new IOException();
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
        // An empty review belongs to this request. Do not play cards from an earlier one.
        if (owner == null || owner.id.equals(latest.id())) {
            return Optional.ofNullable(latest).filter(batch -> !batch.faces().isEmpty());
        }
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
        return Optional.of(summary).filter(batch -> !batch.faces().isEmpty());
    }

    // Validate even standalone/deficit rounds before handing their immutable faces to the renderer.
    // Do not consult the live card list, today's scoring algorithm or a new field allocation.
    private static void checkRevealPart(Batch part) throws IOException {
        if (!UUID.fromString(part.id()).toString().equals(part.id()) || part.target() < 1
                || part.registered() != (long) part.cards().size() + part.issues().size()) throw new IOException();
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
            checkFace(part, card, ids);
            if (!Set.of("A", "B", "C", "D").contains(card.grade())
                    || !weights.isEmpty() && weights.getOrDefault(card.field(), 0) <= 0) throw new IOException();
        }
        for (Card card : part.discards()) {
            checkFace(part, card, ids);
            // An excluded field can itself be the reason this candidate was discarded.
            if (card.manual() || !("F".equals(card.grade()) || card.pendingReview())) throw new IOException();
        }
        int prior = 0, discard = 0;
        for (String issue : part.issues()) {
            int number = TopicPool.issueNumber(issue);
            if (number <= prior || number > part.registered() || issue.substring(issue.indexOf(' ')).isBlank()) {
                throw new IOException();
            }
            prior = number;
            // Older reviews can have issues without faces. Each stored F must match one issue in order.
            if (discard < part.discards().size()) {
                String reason = part.discards().get(discard).reason();
                if (reason.equals(issue) || reason.startsWith(issue + "\n")) discard++;
            }
        }
        if (discard != part.discards().size()) throw new IOException();
    }

    private static void checkFace(Batch part, Card card, Set<String> ids) throws IOException {
        if (!UUID.fromString(card.id()).toString().equals(card.id()) || !ids.add(card.id())
                || !part.id().equals(card.batchId()) || card.trashed() || !card.paperId().isEmpty()
                || card.title().isBlank() || card.question().isBlank() || card.field().isBlank()
                || card.reason().isBlank() || card.condition().isBlank() || card.evidence().isBlank()) {
            throw new IOException();
        }
    }

    private static Batch merge(Batch previous, Batch part) throws IOException {
        if (part.target() != previous.deficit() || !part.focus().equals(previous.focus())
                || !part.targets().equals(previous.remaining()) || !part.weights().equals(previous.weights())
                || !List.copyOf(previous.weights().keySet()).equals(List.copyOf(part.weights().keySet()))
                || part.registered() > Integer.MAX_VALUE - previous.registered()
                || part.cards().size() > part.target() || part.registered() < part.cards().size()
                || part.fieldBalance().values().stream().anyMatch(n -> n < 0)) {
            throw new IOException("选题断点与领域配比不符。");
        }
        Set<String> ids = new HashSet<>();
        previous.faces().forEach(card -> ids.add(card.id()));
        for (var card : part.faces()) {
            if (!part.id().equals(card.batchId()) || !ids.add(card.id())) throw new IOException("选题断点含重复卡片。");
        }
        var cards = new ArrayList<>(previous.cards());
        cards.addAll(part.cards());
        var discards = new ArrayList<>(previous.discards());
        discards.addAll(part.discards());
        var issues = new ArrayList<>(previous.issues());
        for (String issue : part.issues()) {
            int number = TopicPool.issueNumber(issue);
            if (number < 1 || number > part.registered()) throw new IOException("选题编号无效。");
            issues.add("T" + (previous.registered() + number) + issue.substring(issue.indexOf(' ')));
        }
        return new Batch(previous.id(), previous.target(), previous.focus(), part.cutoff(),
                previous.registered() + part.registered(), cards, issues, "", previous.weights(), previous.targets(),
                discards);
    }
}
