package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * One app-server process owns one registration, state directory and conversation.
 * A new process always gets a fresh instance, even when resuming the same native ID.
 * Never derive a game paper, attachment grant or a user message from server metadata.
 */
final class CodexThreadHistory {
    enum Notice {
        STARTED("已建立原生会话"),
        READ("原生会话已读"),
        UNREAD("原生会话有未读内容"),
        ARCHIVED("原生会话已归档，本地记录已保留", true),
        DELETED("原生会话已删除，本地记录已保留", true),
        RESTORED("原生会话已取消归档"),
        CLOSED("原生会话已关闭", true),
        REVERTED("原生会话已回退，本地记录已保留", true),
        ROLLBACK_FAILED("原生会话回退失败，本地记录已保留"),
        RENAMED("原生会话名称已更新"),
        NAME_CLEARED("原生会话名称已清除"),
        SECTION("原生会话分组已更新"),
        REMOVED("原生会话已移出分组"),
        ATTACHED("原生附件已添加，未改变本轮授权"),
        DETACHED("原生附件已移除"),
        ACTIVE("原生目标正在执行"),
        PAUSED("原生目标已暂停"),
        BLOCKED("原生目标受阻"),
        USAGE("原生目标用量受限"),
        BUDGET("原生目标预算受限"),
        FINISHED("原生目标已完成"),
        CLEARED("原生目标已清除"),
        PREDICTED("已生成后续建议，未自动发送"),
        UNAVAILABLE("暂无后续建议"),
        PREDICTION_FAILED("生成后续建议失败"),
        QUEUE("原生队列已变更"),
        EMPTY("原生队列已清空"),
        OCCUPIED("原生队列有待发消息，请核对草稿"),
        UNKNOWN("无法确认原生队列，请核对草稿"),
        PROJECT_CREATED("原生项目已创建"),
        PROJECT_UPDATED("原生项目已更新"),
        PROJECT_DELETED("原生项目已删除，本地论文已保留", true),
        PROJECT_MOVED("原生会话所属项目已变更，请重新核对", true),
        PROJECT_CONFIRMED("原生会话所属项目已确认"),
        ENVIRONMENT_ON("原生环境已连接"),
        ENVIRONMENT_OFF("原生环境已断开"),
        SETTINGS("已核对原生会话设置"),
        UNSAFE("原生会话设置已超出授权，请重新核对", true),
        THREAD_MATCH("原生历史搜索中，结果待确认"),
        FILES("原生文件搜索结果已更新"),
        FILES_DONE("原生文件搜索完成"),
        COMPACTED("");

        final String label;
        final boolean invalidates;

        Notice(String label) { this(label, false); }
        Notice(String label, boolean invalidates) {
            this.label = label;
            this.invalidates = invalidates;
        }

        void display(BiConsumer<String, String> sink) {
            if (sink != null && !label.isEmpty()) sink.accept("Codex", label);
        }
    }

    private String thread, project, model, work, turn, revision;
    private final Set<Integer> searches = new HashSet<>();
    private final Map<Integer, String> fileStarts = new HashMap<>();
    private final Map<String, String> files = new HashMap<>();
    private boolean retired, started, queueMayHaveDrained;
    private boolean playerApprovals;
    private boolean awaitingBaseline;
    private String usageTurn;
    private JsonNode usageTotal;
    private long queueChanged;
    private Notice queue = Notice.EMPTY;

    // 0.180.0 replays the previous cumulative receipt just after cold resume. Only its
    // verified final turn can establish a baseline. Missing or conflicting data stays unknown.
    synchronized JsonNode restoredUsage(String expected) {
        awaitingBaseline = false;
        var total = usageTotal;
        usageTotal = null;
        return !retired && expected.equals(usageTurn) && total != null
                ? total : com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }

    synchronized boolean retired() { return retired; }
    synchronized void disconnected() { retired = true; }
    synchronized boolean canSubmit() { return !retired && queue == Notice.EMPTY; }

    // Bind search subscriptions to this connection's actual outgoing request IDs. A
    // notification alone can never open a session or authorize a file search.
    synchronized void sending(int id, String method, Map<String, ?> params) throws CodexExchangeException {
        switch (method) {
            case "thread/start", "thread/resume" -> playerApprovals = "untrusted".equals(params.get("approvalPolicy"))
                    && "user".equals(params.get("approvalsReviewer"));
            case "turn/start", "turn/steer", "thread/inject_items" -> {
                if (thread != null && (!thread.equals(params.get("threadId")) || !canSubmit())) {
                    throw new CodexExchangeException(CodexExchangeException.Stage.BEFORE_WRITE,
                            CodexExchangeException.Reason.MISMATCH);
                }
            }
            case "thread/search/stream" -> {
                if (thread != null && !retired && Boolean.TRUE.equals(params.get("currentAccountOnly")))
                    searches.add(id);
            }
            case "fuzzyFileSearch/sessionStart" -> {
                if (thread != null && !retired && params.get("sessionId") instanceof String session
                        && !session.isBlank() && params.get("roots") instanceof java.util.List<?> roots
                        && roots.size() == 1 && work.equals(roots.getFirst())) fileStarts.put(id, session);
            }
            case "fuzzyFileSearch/sessionUpdate" -> {
                if (params.get("sessionId") instanceof String session && params.get("query") instanceof String query)
                    files.replace(session, query);
            }
            case "fuzzyFileSearch/sessionStop" -> files.remove(params.get("sessionId"));
            default -> { }
        }
    }

    // Run before dispatch wakes the sender. 0.180.0 first returns thread/start,
    // then emits thread/started. Both can arrive before the caller resumes.
    synchronized void replied(int id, String method, JsonNode result) {
        searches.remove(id);
        String session = fileStarts.remove(id);
        if (result == null || !result.isObject() || retired) return;
        if (session != null) files.put(session, "");
        if ("thread/start".equals(method) || "thread/resume".equals(method)) {
            awaitingBaseline = "thread/resume".equals(method);
            var info = result.path("thread");
            thread = info.path("id").textValue();
            project = info.path("projectId").textValue();
            model = result.path("model").textValue();
            work = result.path("cwd").asText("");
        } else if ("turn/start".equals(method)) {
            awaitingBaseline = false;
            turn = result.at("/turn/id").textValue();
        } else if ("thread/queue/list".equals(method) && turn == null) {
            queueMayHaveDrained = true;
        }
    }

    private static boolean present(JsonNode field) {
        return field.isTextual() && !field.textValue().isBlank();
    }

    private static boolean sameDirectory(String work, JsonNode cwd) {
        try {
            return present(cwd) && Path.of(work).equals(Path.of(cwd.textValue()));
        } catch (InvalidPathException invalid) {
            return false;
        }
    }

    private boolean approved(JsonNode settings) {
        var sandbox = settings.path("sandboxPolicy");
        var network = sandbox.path("networkAccess");
        if (!sameDirectory(work, settings.path("cwd"))
                || !(playerApprovals ? "untrusted" : "never").equals(settings.path("approvalPolicy").textValue())
                || playerApprovals && !"user".equals(settings.path("approvalsReviewer").textValue())
                || !"readOnly".equals(sandbox.path("type").textValue())
                || !network.isMissingNode() && (!network.isBoolean() || network.booleanValue())
                || !CodexProcess.PROVIDER.equals(settings.path("modelProvider").textValue())
                || !Objects.equals(model, settings.path("model").textValue())) return false;
        if (settings.hasNonNull("environments")) {
            var environments = settings.path("environments");
            if (!environments.isArray()) return false;
            for (var environment : environments) {
                if (!present(environment.path("environmentId")) || !sameDirectory(work, environment.path("cwd")))
                    return false;
            }
        }
        return true;
    }

    // Called in wire order, including while no one is collecting. A parked
    // conversation must stop accepting work immediately on a destructive change.
    synchronized Notice observe(long sequence, String method, JsonNode params) {
        if (thread == null || retired || !params.isObject()) return null;
        Notice notice = switch (method) {
            case "thread/started" -> started(params.path("thread"));
            case "project/changed" -> project(params);
            case "thread/search/partial" -> partial(params);
            case "fuzzyFileSearch/sessionUpdated" -> {
                String id = params.path("sessionId").textValue();
                yield files.containsKey(id) && files.get(id).equals(params.path("query").textValue())
                        && params.path("files").isArray() ? Notice.FILES : null;
            }
            case "fuzzyFileSearch/sessionCompleted" -> files.remove(params.path("sessionId").textValue()) == null
                    ? null : Notice.FILES_DONE;
            default -> thread.equals(params.path("threadId").textValue()) ? change(sequence, method, params) : null;
        };
        if (notice != null && notice.invalidates) retired = true;
        return notice;
    }

    private Notice started(JsonNode info) {
        if (!thread.equals(info.path("id").textValue()) || started) return null;
        started = true;
        if (info.hasNonNull("parentThreadId") || info.hasNonNull("forkedFromId")
                || info.has("ephemeral") && !info.path("ephemeral").isBoolean()
                || info.path("ephemeral").booleanValue()
                || info.has("cwd") && !sameDirectory(work, info.path("cwd"))
                || info.has("modelProvider") && !CodexProcess.PROVIDER.equals(info.path("modelProvider").textValue())
                || info.has("projectId") && !Objects.equals(project, info.path("projectId").textValue()))
            return Notice.UNSAFE;
        return Notice.STARTED;
    }

    private Notice project(JsonNode params) {
        if (project == null || !project.equals(params.path("projectId").textValue())) return null;
        return switch (params.path("changeType").asText("")) {
            case "created" -> Notice.PROJECT_CREATED;
            case "updated" -> Notice.PROJECT_UPDATED;
            case "deleted" -> Notice.PROJECT_DELETED;
            default -> null;
        };
    }

    private Notice partial(JsonNode params) {
        var id = params.path("requestId");
        if (!id.isIntegralNumber() || !id.canConvertToInt() || !searches.contains(id.intValue())
                || !params.path("data").isArray()) return null;
        for (var row : params.path("data")) {
            if (thread.equals(row.at("/thread/id").textValue())
                    && Objects.equals(project, row.at("/thread/projectId").textValue())) return Notice.THREAD_MATCH;
        }
        return null;
    }

    private Notice change(long sequence, String method, JsonNode params) {
        return switch (method) {
            case "thread/tokenUsage/updated" -> {
                if (awaitingBaseline) {
                    String id = params.path("turnId").textValue();
                    var total = params.at("/tokenUsage/total");
                    if (usageTotal != null && (!Objects.equals(usageTurn, id) || !usageTotal.equals(total))) {
                        usageTotal = null;
                        awaitingBaseline = false;
                    } else {
                        usageTurn = id;
                        usageTotal = total;
                    }
                }
                yield null;
            }
            case "turn/started" -> {
                // A native queue starts its own turn as soon as the thread
                // becomes idle. That turn never inherits the game's grant.
                if (queueChanged != 0 && "inProgress".equals(params.at("/turn/status").textValue())
                        && present(params.at("/turn/id")) && !params.at("/turn/id").textValue().equals(turn)) {
                    queueMayHaveDrained = true;
                    queue = Notice.UNKNOWN;
                }
                yield null;
            }
            case "turn/completed" -> {
                if (turn != null && turn.equals(params.at("/turn/id").textValue())) turn = null;
                yield null;
            }
            case "thread/readState/changed" -> read(params.path("readState"));
            case "thread/archived" -> Notice.ARCHIVED;
            case "thread/deleted" -> Notice.DELETED;
            case "thread/unarchived" -> Notice.RESTORED;
            case "thread/closed" -> Notice.CLOSED;
            case "thread/reverted" -> Notice.REVERTED;
            case "thread/name/updated" -> !params.has("threadName") ? Notice.NAME_CLEARED
                    : present(params.path("threadName")) ? Notice.RENAMED : null;
            case "thread/section/changed" -> params.path("sectionId").isNull() ? Notice.REMOVED
                    : present(params.path("sectionId")) ? Notice.SECTION : null;
            case "thread/attachment/updated" -> {
                if (!present(params.path("attachmentType")) || !present(params.path("attachmentId"))
                        || !present(params.path("identityKey"))) yield null;
                yield switch (params.path("operation").asText("")) {
                    case "created" -> Notice.ATTACHED;
                    case "deleted" -> Notice.DETACHED;
                    default -> null;
                };
            }
            case "thread/goal/updated" -> goal(params);
            case "thread/goal/cleared" -> Notice.CLEARED;
            case "thread/prediction/updated" -> {
                if (turn == null || !turn.equals(params.path("sourceTurnId").textValue())) yield null;
                yield switch (params.at("/result/type").asText("")) {
                    case "completed" -> present(params.at("/result/text")) ? Notice.PREDICTED : Notice.UNAVAILABLE;
                    case "failed" -> Notice.PREDICTION_FAILED;
                    default -> null;
                };
            }
            case "thread/queue/changed" -> {
                // An empty page after an observed enqueue or overlapping
                // updates cannot distinguish deletion from automatic dispatch.
                queueMayHaveDrained |= turn == null || queue != Notice.EMPTY;
                queueChanged = sequence;
                queue = Notice.QUEUE;
                yield Notice.QUEUE;
            }
            case "thread/project/updated" -> {
                var updated = params.path("projectId");
                if (!updated.isNull() && !present(updated)) yield null;
                yield Objects.equals(project, updated.textValue()) ? Notice.PROJECT_CONFIRMED : Notice.PROJECT_MOVED;
            }
            case "thread/environment/connected", "thread/environment/disconnected" ->
                    !present(params.path("environmentId")) ? null
                            : method.endsWith("/connected") ? Notice.ENVIRONMENT_ON : Notice.ENVIRONMENT_OFF;
            case "thread/settings/updated" -> approved(params.path("threadSettings")) ? Notice.SETTINGS : Notice.UNSAFE;
            case "thread/compacted" -> turn != null && turn.equals(params.path("turnId").textValue())
                    ? Notice.COMPACTED : null;
            default -> null;
        };
    }

    private Notice read(JsonNode state) {
        if (!present(state.path("revision")) || state.path("revision").textValue().equals(revision)) return null;
        var first = state.path("firstUnread");
        if (!first.isNull() && !"threadStart".equals(first.path("type").textValue())
                && !("turn".equals(first.path("type").textValue()) && present(first.path("turnId")))) return null;
        revision = state.path("revision").textValue();
        return first.isNull() ? Notice.READ : Notice.UNREAD;
    }

    private Notice goal(JsonNode params) {
        var goal = params.path("goal");
        if (!thread.equals(goal.path("threadId").textValue())
                || params.hasNonNull("turnId") && (turn == null || !turn.equals(params.path("turnId").textValue())))
            return null;
        return switch (goal.path("status").asText("")) {
            case "active" -> Notice.ACTIVE;
            case "paused" -> Notice.PAUSED;
            case "blocked" -> Notice.BLOCKED;
            case "usageLimited" -> Notice.USAGE;
            case "budgetLimited" -> Notice.BUDGET;
            case "complete" -> Notice.FINISHED;
            default -> null;
        };
    }

    // Only the unloaded sidecar may edit queues. The active inference process must not
    // take, start or match a native item against the game's local pending messages.
    // One row proves occupancy. Only an authoritative empty page releases the guard.
    void refreshQueue(CodexStdio rpc, long sequence, BiConsumer<String, String> sink) throws IOException {
        String id;
        synchronized (this) {
            if (retired || sequence != queueChanged) return;
            id = thread;
        }
        Notice snapshot = Notice.UNKNOWN;
        try {
            var result = rpc.request("thread/queue/list", Map.of("threadId", id, "limit", 1));
            var data = result.path("data");
            if (data.isArray()) {
                if (!data.isEmpty()) snapshot = Notice.OCCUPIED;
                else if (result.path("nextCursor").isNull()) snapshot = Notice.EMPTY;
            }
        } catch (CodexExchangeException unavailable) {
            // A valid turn terminal may already be buffered. The collector still
            // drains it or reports the original disconnect if no terminal came.
        }
        synchronized (this) {
            if (retired || sequence != queueChanged) return;
            if (snapshot == Notice.EMPTY && queueMayHaveDrained) snapshot = Notice.UNKNOWN;
            queue = snapshot;
        }
        snapshot.display(sink);
    }
}
