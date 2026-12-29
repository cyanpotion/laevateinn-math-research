package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One interactive child at a time. The owner serializes calls with worktree access. */
final class WorkspaceCommands implements AutoCloseable {
    private static final Set<String> START = Set.of("cmd", "yield_time_ms");
    private static final Set<String> INPUT = Set.of("session_id", "chars", "yield_time_ms", "end_input");
    private static final String INVALID = "命令参数不符，未执行。请核对工具定义。";
    private static final String HIDDEN = "输出可能包含私人信息，未回传。";
    private static final int FIRST_WAIT_MS = 10_000;
    static final int TIMEOUT_MS = 120_000;
    private final WorkspaceSession.Launcher launcher;
    private final BooleanSupplier valid;
    private final int timeoutMillis;
    private WorkspaceSession session;
    private String id;
    private boolean ended;
    private boolean withheld;
    private final StringBuilder pending = new StringBuilder();

    WorkspaceCommands(WorkspaceSession.Launcher launcher, BooleanSupplier valid) {
        this(launcher, valid, TIMEOUT_MS);
    }

    WorkspaceCommands(WorkspaceSession.Launcher launcher, BooleanSupplier valid, int timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
        this.launcher = launcher;
        this.valid = valid;
    }

    boolean active() { return session != null; }

    String busy() {
        return "session_id=" + id + "\n命令占用工作目录。请用 write_stdin 读取至退出，或先用 stop_command 终止。";
    }

    /** A trial accepts no input. Yield the same live child to write_stdin if it hasn't exited. */
    String trial(String command) throws IOException, InterruptedException {
        if (active()) throw new IOException("Command still running");
        launch(command);
        session.endInput();
        ended = true;
        return read(FIRST_WAIT_MS);
    }

    private void launch(String command) throws IOException, InterruptedException {
        id = UUID.randomUUID().toString();
        session = launcher.start(command, timeoutMillis, ResearchTools.REPLY_BUFFER, valid);
    }

    String invoke(String name, JsonNode args) throws IOException, InterruptedException {
        boolean start = name.equals("exec_command");
        if (!start && (session == null || !id.equals(args.path("session_id").textValue())))
            return "此命令编号在本轮中无效。";
        if (name.equals("stop_command")) {
            if (args.size() != 1) return INVALID;
            close();
            return "stopped";
        }
        var wait = args.get("yield_time_ms");
        if (wait != null && !wait.isNull() && (!wait.isIntegralNumber() || !wait.canConvertToLong()
                || wait.longValue() < 0)) return INVALID;
        int millis = wait == null || wait.isNull() ? (start ? FIRST_WAIT_MS : 1_000)
                : (int) Math.min(Integer.MAX_VALUE, wait.longValue());
        if (start) {
            if (active()) return busy();
            String cmd = args.path("cmd").textValue();
            if (cmd == null || cmd.isBlank() || cmd.indexOf('\0') >= 0 || args.properties().stream().anyMatch(entry -> !START.contains(entry.getKey())))
                return INVALID;
            launch(cmd);
        } else {
            String input = args.path("chars").textValue();
            if (input == null || args.hasNonNull("end_input") && !args.get("end_input").isBoolean()
                    || args.properties().stream().anyMatch(entry -> !INPUT.contains(entry.getKey()))) return INVALID;
            boolean end = args.path("end_input").asBoolean(false);
            if (ended && (!input.isEmpty() || end)) return "标准输入已关闭。请用空串轮询。";
            if (!input.isEmpty()) session.write(input);
            if (end) {
                session.endInput();
                ended = true;
            }
        }
        return read(millis);
    }

    private String read(int millis) throws IOException, InterruptedException {
        var update = session.read(millis);
        boolean finished = update.exitCode() != null;
        String header = (finished ? "exit=" + update.exitCode() : "session_id=" + id)
                + (update.timedOut() ? " timeout" : "") + (update.truncated() ? " truncated" : "");
        String body = lines(update.output(), finished && !update.truncated());
        if (finished) close();
        return header + "\n" + body;
    }

    // A read can split a path or a credential. Screen whole lines and never release a truncated tail.
    private String lines(String chunk, boolean finalFrame) {
        if (withheld) return HIDDEN;
        int end = finalFrame ? chunk.length() : chunk.lastIndexOf('\n') + 1;
        if (!finalFrame && end == 0) {
            pending.append(chunk);
            return "";
        }
        String text = pending.append(chunk, 0, end).toString();
        pending.setLength(0);
        pending.append(chunk, end, chunk.length());
        try {
            OutboundMaterial.check(text, false);
            return text;
        } catch (IOException sensitive) {
            withheld = true;
            return HIDDEN;
        }
    }

    @Override public void close() throws IOException {
        if (session == null) return;
        session.close();
        session = null;
        id = null;
        withheld = ended = false;
        pending.setLength(0);
    }
}
