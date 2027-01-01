package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** The owner serializes tool calls. Independent author jobs continue between calls. */
final class WorkspaceCommands implements AutoCloseable {
    private static final Set<String> START = Set.of("cmd", "yield_time_ms", "outputs");
    private static final Set<String> INPUT = Set.of("session_id", "chars", "yield_time_ms", "end_input");
    private static final String INVALID = "命令参数不符，未执行。请核对工具定义。";
    private static final int FIRST_WAIT_MS = 10_000;
    static final int TIMEOUT_MS = 120_000;
    private final WorkspaceSession.Launcher launcher;
    private final BooleanSupplier valid;
    private final CommandTranscript.Archive archive;
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private Function<String, ExperimentArchive.Observation> observe;
    private Thread watcher;
    // A tool call holds the session monitor while reading. A steer must never wait for that lock.
    private final java.util.concurrent.atomic.AtomicBoolean incoming = new java.util.concurrent.atomic.AtomicBoolean();

    void playerMessage() { incoming.set(true); }

    @FunctionalInterface interface Submission {
        void accept(String result) throws IOException, InterruptedException;
    }

    synchronized String experiment(String command, Submission submit) throws IOException, InterruptedException {
        var job = new Job("run_experiment", command, null);
        job.submit = submit;
        return start(job, FIRST_WAIT_MS);
    }

    WorkspaceCommands(WorkspaceSession.Launcher launcher, BooleanSupplier valid) {
        this(launcher, valid, null);
    }

    WorkspaceCommands(WorkspaceSession.Launcher launcher, BooleanSupplier valid, CommandTranscript.Archive archive) {
        this.launcher = launcher;
        this.valid = valid;
        this.archive = archive;
    }

    synchronized boolean active() { return !jobs.isEmpty(); }

    synchronized void observeExperiments(Function<String, ExperimentArchive.Observation> capture) {
        observe = capture;
    }

    synchronized String busy() {
        return "session_id=" + jobs.keySet().iterator().next() + "\n命令占用工作目录。请用 write_stdin 读取至退出，或先用 stop_command 终止。";
    }

    /** A trial accepts no input. Yield the same live child to write_stdin if it hasn't exited. */
    synchronized String trial(String command) throws IOException, InterruptedException {
        return start(new Job("apply_patch_and_check", command, null), FIRST_WAIT_MS);
    }

    synchronized String run(String command) throws IOException, InterruptedException {
        return start(new Job("run_shell", command, null), FIRST_WAIT_MS);
    }

    private String start(Job job, int millis) throws IOException, InterruptedException {
        if (active() && (job.outputs == null || jobs.values().stream().anyMatch(other -> other.outputs == null)))
            return busy(); // No declared outputs means exclusive access, including legacy callers.
        jobs.put(job.id, job);
        return poll(job, null, millis);
    }

    private static List<Path> outputs(JsonNode value) {
        if (value == null || value.isNull()) return null;
        if (!value.isArray()) throw new IllegalArgumentException();
        var targets = new ArrayList<Path>();
        for (var target : value) {
            if (!target.isTextual()) throw new IllegalArgumentException();
            String path = target.textValue().replace('\\', '/');
            for (var part : path.split("/", -1)) {
                if (part.isBlank() || part.endsWith(".") || part.endsWith(" ") || part.contains(":")
                        || part.codePoints().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException();
            }
            targets.add(Path.of(path));
        }
        return targets;
    }

    synchronized String invoke(String name, JsonNode args) throws IOException, InterruptedException {
        if (name.equals("list_commands")) {
            if (!args.isEmpty() || archive == null) return INVALID;
            schedule();
            var list = new StringBuilder();
            for (var job : jobs.values())
                list.append("session_id=").append(job.id).append(' ').append(job.status()).append('\n');
            return list.isEmpty() ? "没有活动命令。" : list.toString();
        }
        boolean start = name.equals("exec_command");
        String id = args.path("session_id").textValue();
        Job job = jobs.get(id);
        if (!start && job == null) return "此命令编号在本轮中无效。";
        if (name.equals("stop_command")) {
            if (args.size() != 1) return INVALID;
            remove(job);
            schedule();
            return "stopped";
        }
        var wait = args.get("yield_time_ms");
        if (wait != null && !wait.isNull() && (!wait.isIntegralNumber() || !wait.canConvertToLong()
                || wait.longValue() < 0)) return INVALID;
        int millis = wait == null || wait.isNull() ? (start ? FIRST_WAIT_MS : 1_000)
                : (int) Math.min(Integer.MAX_VALUE, wait.longValue());
        if (start) {
            String cmd = args.path("cmd").textValue();
            if (cmd == null || cmd.isBlank() || cmd.indexOf('\0') >= 0 || archive == null && args.has("outputs")
                    || args.properties().stream().anyMatch(entry -> !START.contains(entry.getKey()))) return INVALID;
            List<Path> targets;
            try { targets = outputs(args.get("outputs")); }
            catch (IllegalArgumentException invalid) { return INVALID; }
            return start(new Job(name, cmd, targets), millis);
        }
        if (!name.equals("write_stdin") || !args.path("chars").isTextual()
                || args.hasNonNull("end_input") && !args.get("end_input").isBoolean()
                || args.properties().stream().anyMatch(entry -> !INPUT.contains(entry.getKey()))) return INVALID;
        return poll(job, args, millis);
    }

    // A queued job cannot pass an earlier writer of an overlapping path, even if that writer
    // is itself waiting. A job frees its paths after its process tree exits, even before a poll.
    private void schedule() throws InterruptedException {
        var earlier = new ArrayList<Job>();
        for (var job : jobs.values()) {
            if (job.failed || job.child != null && job.child.done() && job.submit == null) continue;
            if (job.child == null && earlier.stream().noneMatch(job::conflicts)) {
                try {
                    if (Thread.interrupted()) throw new InterruptedException();
                    if (!valid.getAsBoolean()) throw new IOException();
                    // Capture at actual launch. A queued script may have changed since the tool call.
                    if (observe != null && job.submit == null) job.observation = observe.apply(job.command);
                    job.child = launcher.start(job.command, archive == null ? TIMEOUT_MS : 0,
                            archive == null || job.submit != null ? ResearchTools.REPLY_BUFFER : CommandPipe.STREAM, valid);
                    job.command = null;
                } catch (IOException | RuntimeException unavailable) {
                    job.failed = true;
                    continue;
                }
            }
            if (job.child == null && watcher == null)
                watcher = Thread.ofVirtual().name("author-output-queue").start(this::advance);
            earlier.add(job);
        }
    }

    // Only watch while there is a queued writer. Do not consume a completed job's output.
    private synchronized void advance() {
        try {
            while (watcher == Thread.currentThread() && jobs.values().stream().anyMatch(j -> j.child == null && !j.failed)) {
                wait(100);
                if (watcher == Thread.currentThread()) schedule();
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } finally {
            if (watcher == Thread.currentThread()) watcher = null;
        }
    }

    private String poll(Job job, JsonNode args, int millis) throws IOException, InterruptedException {
        try {
            schedule();
            if (job.failed) throw new IOException();
            if (job.child == null)
                return "session_id=" + job.id + "\nqueued\n输出路径占用，尚未执行或接收输入。请轮询或用 stop_command 取消。";
            if (args != null) {
                String input = args.path("chars").textValue();
                boolean end = args.path("end_input").asBoolean(false);
                if (job.ended && (!input.isEmpty() || end)) return "标准输入已关闭。请用空串轮询。";
                if (!input.isEmpty()) {
                    job.observation = null; // No stdin is recorded or inferred from echo.
                    job.child.write(input);
                }
                if (end) job.endInput();
            } else if (!job.tool.equals("exec_command")) job.endInput();
            String reply = job.read(millis);
            if (job.finished) {
                remove(job);
                schedule();
            }
            return reply;
        } catch (IOException | InterruptedException failure) {
            if (jobs.containsKey(job.id)) {
                try { remove(job); }
                catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    private void remove(Job job) throws IOException {
        try (var ignored = job.transcript) {
            if (job.child != null) job.child.close();
        }
        jobs.remove(job.id);
    }

    @Override public synchronized void close() throws IOException {
        watcher = null;
        notifyAll();
        IOException failure = null;
        // Stop remaining writers first. A finished command may still have unread output when
        // the author submits the draft. Preserve it without starting queued jobs or sending input.
        for (boolean collect : new boolean[]{false, true}) {
            for (var job : List.copyOf(jobs.values())) {
                if (!collect && archive != null && job.child != null && job.child.done() && job.submit == null) continue;
                if (collect && failure == null && !job.finished && !Thread.currentThread().isInterrupted()) {
                    try { job.read(0); }
                    catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
                    catch (IOException unavailable) { /* No valid completion to publish. */ }
                }
                try { remove(job); }
                catch (IOException problem) {
                    if (failure == null) failure = problem;
                    else failure.addSuppressed(problem);
                }
            }
        }
        if (failure != null) throw failure;
    }

    private final class Job {
        private final String id = UUID.randomUUID().toString();
        private final String tool;
        private final List<Path> outputs;
        private final CommandTranscript transcript = new CommandTranscript(archive != null);
        private ExperimentArchive.Observation observation;
        private WorkspaceSession child;
        private String command;
        private boolean ended, finished, failed;
        private Submission submit;
        private final StringBuilder experimentOutput = new StringBuilder();
        private boolean invalidOutput;

        Job(String tool, String command, List<Path> outputs) {
            this.tool = tool;
            this.command = command;
            this.outputs = outputs;
        }

        private boolean conflicts(Job other) {
            if (outputs == null || other.outputs == null) return true;
            for (Path target : outputs)
                for (Path taken : other.outputs)
                    if (target.startsWith(taken) || taken.startsWith(target)) return true;
            return false;
        }

        String status() {
            if (failed) return "failed";
            if (child == null) return "queued";
            return child.done() ? "finished" : "running";
        }

        void endInput() throws IOException {
            child.endInput();
            ended = true;
        }

        String read(int millis) throws IOException, InterruptedException {
            var frame = new StringBuilder();
            long deadline = System.nanoTime() + millis * 1_000_000L;
            boolean single = tool.equals("run_shell") || submit != null;
            for (;;) {
                // Keep the caller's requested wait in the absence of a message. Never interrupt
                // the child: interruption revokes its workspace and kills the process tree.
                boolean yieldNow = archive != null && incoming.getAndSet(false);
                int wait = archive == null ? millis : yieldNow ? 0
                        : (int) Math.clamp((deadline - System.nanoTime() + 999_999) / 1_000_000, 0, 200);
                var update = child.read(wait);
                finished = update.exitCode() != null;
                if (submit != null) {
                    // Explicit experiments are private until the complete, original output and
                    // source pass validation. A session receipt is never evidence.
                    invalidOutput |= update.truncated() || update.timedOut();
                    if (!invalidOutput) experimentOutput.append(update.output());
                    if (finished) {
                        if (invalidOutput) throw new IOException();
                        String result = "exit=" + update.exitCode() + "\n" + experimentOutput;
                        submit.accept(result);
                        return result;
                    }
                }
                if (update.truncated() || update.timedOut()) observation = null;
                if (observation != null && !observation.append(update.output(), finished)) observation = null;
                String body = submit != null ? "" : transcript.append(update.output(), finished && !update.truncated());
                if (!transcript.large()) frame.append(body);
                String flags = (update.timedOut() ? " timeout" : "") + (update.truncated() ? " truncated" : "");
                if (finished) {
                    String header = "exit=" + update.exitCode() + flags + "\n";
                    var sink = observation == null ? archive : observation.with(archive);
                    return transcript.finish(sink, tool, header, frame.toString(), false);
                }
                if (archive != null && child.done()) continue;
                if (archive == null || yieldNow || incoming.getAndSet(false) || System.nanoTime() >= deadline
                        || !single && !update.output().isEmpty())
                    return "session_id=" + id + flags + "\n" + (transcript.large() ? body : frame);
            }
        }
    }
}
