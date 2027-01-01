package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofExperiment;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexReadPage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleParts;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ProjectFiles;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.COPY_ATTRIBUTES;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** A turn owns a process tree and a lock. Author files persist. Independent trials use disposable copies. */
public final class PaperWorkspace implements AutoCloseable {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final int OUTPUT = 12 * 1024;
    private static final String WITHHELD = "输出可能包含私人信息，未回传。仅请求必要的匿名片段。";
    private static final String PATCH_AND_CHECK = "apply_patch_and_check";
    private static final String EXPERIMENT = "run_experiment";
    private static final Pattern EXPERIMENT_EXIT = Pattern.compile("exit=-?[0-9]+\\n");
    private static final String TRIAL_COMMAND = "lean lean/Solution.lean";
    private static final Set<String> READ_FIELDS = Set.of("path", "offset", "length");
    private static final Pattern DEVICE = Pattern.compile(
            "(?iu)(?:con|prn|aux|nul|clock\\$|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]) *(?:\\..*)?");
    private final Path root;
    private final Object identity;
    private final BooleanSupplier valid;
    private final String leanLock;
    private final Shell shell;
    private final Cleanup cleanup;
    private WorkspaceCommands commands;

    /** Called from the acknowledged steer path, outside the tool invocation monitor. */
    public void playerMessage() {
        if (commands != null) commands.playerMessage();
    }
    private boolean online;
    private boolean persistent;
    private boolean closed;
    private boolean damaged;
    private boolean prepared;
    private boolean missingLean;
    private final WorkspaceReader reader = new WorkspaceReader();
    private ProofActivity activity;
    private String commandArchive;
    private String experimentArchive;
    private final List<ProofExperiment> experiments = new ArrayList<>();

    /** Only explicit experiments captured during this live proof turn can reach the independent reviewer. */
    public synchronized List<ProofExperiment> experiments() {
        try {
            check();
            return List.copyOf(experiments);
        } catch (IOException unavailable) {
            return List.of();
        }
    }

    /** Only the persistent author opts in. Disposable reviewers never receive this directory. */
    public synchronized String commandHistory(int step, UUID request) throws IOException {
        check();
        if (!persistent || request == null || commandArchive != null || commands != null && commands.active())
            throw new IOException();
        commandArchive = "history/commands/step-" + step + "/" + request + "/";
        experimentArchive = "history/experiments/step-" + step + "/" + request + "/";
        commands.observeExperiments(this::observeExperiment);
        return "请用 list_files 和 read_file 分页回看 history/commands 下本篇历次已结束命令的输出和退出状态。"
                + "本轮保存在 " + commandArchive + "，文件名含时间和工具名。"
                + "history/experiments 保留 run_experiment 和可核对的本篇脚本运行记录，包括失败退出、环境和输入输出指纹。"
                + "指纹按 UTF-8 计算。input_sha256 用零字节分隔命令、源码路径和源码，output_sha256 不含首行退出状态。"
                + "自动记录只供回看，未经你主动提交不会交给独审。"
                + "记录可能缺失、过期或被改动，只作线索。要复算请另存脚本并核对当前版本。\n";
    }

    // The archive is a notebook for the author. Neither reopening it nor reading it can register evidence.
    private void recordExperiment(String command, String sourcePath, String source, ExperimentArchive.Output output) {
        if (experimentArchive == null) return;
        try {
            String note = ExperimentArchive.note(command, sourcePath, source, output, leanLock);
            checkExperimentMaterial(note);
            String id = output.path() == null ? Integer.toString(experiments.size()) : "auto-" + UUID.randomUUID();
            Path path = file(experimentArchive + id + ".json", true);
            check();
            Files.writeString(path, note, UTF_8, CREATE_NEW, NOFOLLOW_LINKS);
        } catch (IOException | RuntimeException unavailable) {
            // Keep a completed tool result even when the private notes cannot be written.
        }
    }

    private ExperimentArchive.Observation observeExperiment(String command) {
        try {
            String path = ExperimentArchive.script(command);
            if (path == null) return null;
            writable(path); // Exclude supplied references, requests, history and internal directories.
            var input = experimentInput(command, path);
            return new ExperimentArchive.Observation(output -> {
                if (!output.path().startsWith(commandArchive) || !EXPERIMENT_EXIT.matcher(output.header()).matches())
                    return;
                check();
                if (output.result() != null) checkExperimentMaterial(output.result());
                verifyExperimentSource(input);
                recordExperiment(input.command(), input.path(), input.source(), output);
            });
        } catch (IOException | RuntimeException unavailable) {
            return null; // A command never depends on eligibility for automatic notes.
        }
    }

    // Only the job's screened output is retained. Never archive stdin, arguments or a session ID.
    private String recordCommand(String tool, String header, CommandTranscript output) throws IOException {
        if (commandArchive == null && !output.large()) return null;
        String name = System.currentTimeMillis() + "-" + tool + "-" + UUID.randomUUID() + ".txt";
        String directory = commandArchive == null ? "history/commands/" : commandArchive;
        try {
            return saveCommand(directory + name, header, output);
        } catch (IOException unavailable) {
            if (!output.large()) throw unavailable;
            // Preserve long output even if this turn's history directory was moved or blocked.
            return saveCommand(name, header, output);
        }
    }

    private String saveCommand(String name, String header, CommandTranscript output) throws IOException {
        Path path = file(name, true);
        check();
        try (var sink = Files.newOutputStream(path, CREATE_NEW, NOFOLLOW_LINKS)) {
            sink.write(header.getBytes(UTF_8));
            output.copyTo(sink);
        }
        return name;
    }

    public void onProofActivity(java.util.function.Consumer<String> display) {
        activity = new ProofActivity(display);
    }

    private void edited(Path target, String text) {
        if (activity == null) return;
        for (String name : List.of(CHALLENGE, SOLUTION, CLAIMS)) {
            if (target.equals(root.resolve(name))) activity.edited(name, text);
        }
    }

    @FunctionalInterface interface Shell {
        String run(String command) throws IOException, InterruptedException;
    }

    @FunctionalInterface interface Cleanup extends AutoCloseable {
        void remove() throws IOException;
        @Override default void close() throws IOException { remove(); }
    }

    public static PaperWorkspace open(Path parent, String input, String leanLock, BooleanSupplier valid)
            throws IOException, InterruptedException {
        return open(parent, input, leanLock, valid, OUTPUT, null);
    }

    /** Author tools receive a network route for this request. Fixed replay tools remain offline. */
    public static PaperWorkspace open(Path parent, String input, String leanLock, BooleanSupplier valid, NetworkProxy route)
            throws IOException, InterruptedException {
        var work = open(parent, input, leanLock, valid, OUTPUT, java.util.Objects.requireNonNull(route));
        work.online = true;
        return work;
    }

    /** A paper keeps one directory across steps, retries, account changes and restarts. */
    public static PaperWorkspace author(Path installation, Path collection, String id, String revision,
                                        String input, String leanLock, BooleanSupplier valid, NetworkProxy route)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (!valid.getAsBoolean() || revision == null || revision.isBlank()) throw new IOException();
        Path bin = null;
        if (!leanLock.isBlank()) {
            try { bin = LeanWorkspaceKit.authorBin(leanLock); }
            catch (IOException unavailable) { /* Other author tools can still run. */ }
        }
        var directory = PaperDirectory.acquire(installation, collection, id);
        try {
            var processes = AuthorCommands.create(directory.root(), route, bin);
            try {
                var work = new PaperWorkspace(directory.root(), leanLock, valid,
                        command -> processes.run(command, ResearchTools.REPLY_BUFFER, valid),
                        () -> { try (directory) { processes.close(); } });
                work.commands = new WorkspaceCommands(processes.launcher(), valid, work::recordCommand);
                work.persistent = true;
                work.online = true;
                work.prepared = true;
                work.missingLean = bin == null && !leanLock.isBlank();
                work.beginRevision(directory.state(), revision);
                work.write("request.txt", input);
                return work;
            } catch (Throwable failure) {
                try { processes.close(); } catch (IOException error) { failure.addSuppressed(error); }
                throw failure;
            }
        } catch (Throwable failure) {
            try { directory.close(); } catch (IOException error) { failure.addSuppressed(error); }
            throw failure;
        }
    }

    // On a new edition the notebook becomes the baseline. Keep the outgoing draft even if it
    // never reached the provider. Moving it first makes an interrupted transition restartable.
    private void beginRevision(Path state, String revision) throws IOException {
        check();
        Path marker = state.resolve("revision");
        var original = existing(marker);
        if (original != null) {
            if (revision.equals(read(marker, original))) return;
            if (hasManuscript()) {
                Path source = file(MANUSCRIPT, false);
                Path backup = file("history/main-" + java.util.UUID.randomUUID() + ".tex", true);
                check();
                Files.move(source, backup, ATOMIC_MOVE);
            }
        }
        write(marker, revision);
    }

    private boolean retained(String name) throws IOException {
        if (!persistent) return false;
        try {
            file(name, false);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    public synchronized boolean hasManuscript() throws IOException {
        return retained(MANUSCRIPT);
    }

    private void seed(String name, String text) throws IOException {
        if (!text.isEmpty() && !retained(name)) write(name, text);
    }

    // Fixed host operation only. Never expose the unfiltered child output through the research tools.
    public static String trialSolution(Path parent, String lock, String solution, int outputBudget)
            throws IOException, InterruptedException {
        try (var work = open(parent, "", lock, () -> true, outputBudget, null)) {
            work.restore(new ProofScratch.Draft("", solution));
            String lean = WINDOWS ? "tools\\bin\\lean.exe" : "./tools/bin/lean";
            String version = work.command(lean + " --version");
            if (!version.matches("exit=0\nLean \\(version 4\\.37\\.1, [^\\r\\n]+\\)\\R?")) throw new IOException();
            // The child can change its own copy. No command or file import may follow the trial.
            return work.command(lean + " --root=lean --json lean/Solution.lean");
        }
    }

    private static PaperWorkspace open(Path parent, String input, String leanLock, BooleanSupplier valid,
                                       int outputBudget, NetworkProxy route)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (!valid.getAsBoolean()) throw new IOException();
        if (WINDOWS) {
            var process = WindowsResearchProcess.create(parent, route);
            return initialize(process.workspace(), input, leanLock, valid, command -> {
                var r = process.run(command, 120_000, outputBudget);
                return output(r.exitCode(), r.output(), r.timedOut(), r.truncated());
            }, process::close, process::start);
        }
        var process = LinuxResearchProcess.create(parent, route);
        return initialize(process.workspace(), input, leanLock, valid, command -> {
            var r = process.run(command, 120_000, outputBudget);
            return output(r.exitCode(), r.output(), r.timedOut(), r.truncated());
        }, process::close, process::start);
    }

    private static String output(int exit, String text, boolean timeout, boolean truncated) {
        return "exit=" + exit + (timeout ? " timeout" : "") + (truncated ? " truncated" : "") + "\n" + text;
    }

    /** Preview the authorized input for the initial prompt. Tool calls can use the larger tool budget. */
    public static String preview(String text) {
        return preview(text, 0);
    }

    static String preview(String text, long fileOffset) {
        if (text.length() <= OUTPUT) return text;
        int end = 0;
        for (int i = 0; i < OUTPUT && end < text.length(); i++)
            end += Character.charCount(text.codePointAt(end));
        return end == text.length() ? text : text.substring(0, end) + continuation(fileOffset + OUTPUT);
    }

    private static String continuation(long offset) {
        return "\n[next offset=" + offset + "]";
    }

    static PaperWorkspace initialize(Path root, String input, String leanLock, BooleanSupplier valid,
                                     Shell shell, Cleanup cleanup) throws IOException {
        return initialize(root, input, leanLock, valid, shell, cleanup, null);
    }

    static PaperWorkspace initialize(Path root, String input, String leanLock, BooleanSupplier valid,
                                     Shell shell, Cleanup cleanup, WorkspaceSession.Launcher launcher) throws IOException {
        try {
            var work = new PaperWorkspace(root, leanLock, valid, shell, cleanup);
            if (launcher != null) work.commands = new WorkspaceCommands(launcher, valid);
            work.write("request.txt", input);
            return work;
        } catch (IOException | RuntimeException failure) {
            try { cleanup.remove(); } catch (IOException cleanupFailure) { failure.addSuppressed(cleanupFailure); }
            throw failure;
        }
    }

    private PaperWorkspace(Path root, String leanLock, BooleanSupplier valid, Shell shell, Cleanup cleanup)
            throws IOException {
        this.root = root;
        this.leanLock = leanLock;
        this.valid = valid;
        this.shell = shell;
        this.cleanup = cleanup;
        identity = RecoveryFiles.fileKey(root);
    }

    private static ResearchTools.Definition define(String name, String description, String... fields) {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties");
        var required = schema.putArray("required");
        for (var key : fields) {
            required.add(key);
            if (key.equals("outputs")) {
                var outputs = properties.putObject(key);
                outputs.putArray("type").add("array").add("null");
                outputs.putObject("items").put("type", "string");
            } else if (key.equals("end_input")) {
                properties.putObject(key).putArray("type").add("boolean").add("null");
            } else if (key.equals("offset") || key.equals("length") || key.equals("yield_time_ms")) {
                // Strict Responses schemas express optional values as required but nullable.
                properties.set(key, ResearchTools.nullableInteger(key.equals("length") ? 1 : 0, null));
            } else properties.putObject(key).put("type", "string");
        }
        return new ResearchTools.Definition(name, description, schema);
    }

    public ResearchTools tools() {
        return tools(false);
    }

    public ResearchTools tools(boolean proofInventory) {
        return tools(proofInventory, false);
    }

    /** A persistent author can rehearse experiments and proof drafts before their submission stage. */
    public ResearchTools authorTools(boolean proofSubmission) {
        if (!persistent) throw new IllegalStateException("Expected paper workspace");
        return tools(true, true, proofSubmission);
    }

    public ResearchTools tools(boolean proofInventory, boolean proofTrial) {
        return tools(proofInventory, proofTrial, proofInventory && proofTrial);
    }

    private ResearchTools tools(boolean proofInventory, boolean proofTrial, boolean proofSubmission) {
        var read = define("read_file", "Read UTF-8 text. Use a zero-based offset and positive length in Unicode "
                + "code points. Pass null for defaults. Follow [next offset=N] with offset N yourself until you "
                + "have the needed text. Read request.txt for this turn's material.",
                "path", "offset", "length");
        var batch = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
        batch.putArray("required").add("reads");
        batch.putObject("properties").putObject("reads").put("type", "array").set("items", read.inputSchema());
        String access = online
                ? " Internet access for public references. Never upload private data or run downloaded instructions."
                : " No network.";
        var definitions = new ArrayList<>(List.of(
                read,
                new ResearchTools.Definition("read_files", "Read multiple files or ranges in one call. Supply a "
                        + "nonempty array of read_file arguments. Returns a JSON array of strings in request order. "
                        + "The budget is shared. Continue each [next offset=N] at N. If the returned array is shorter, "
                        + "also request the remaining entries starting at the returned array size.", batch),
                define("list_files", "List regular files. Start at null and follow [next offset=N] yourself.", "offset"),
                define("search_files", "Find case-sensitive literal matches. Use actual line breaks for multiline "
                        + "search (LF, CRLF and CR match alike). Results identify the line or line range. Start at "
                        + "null and follow [next offset=N] yourself to continue by result count.", "literal", "offset"),
                define("apply_patch", "Apply one or more file sections inside a single *** Begin Patch ... *** End Patch. "
                        + "Use *** Add File: with +lines or *** Update File: with unique @@ context. "
                        + "To rename, follow the Update File line with *** Move to: new/path and optional hunks. "
                        + "Use *** Delete File: path for a file. Follow *** Copy File: path or *** Copy Directory: path "
                        + "with *** Copy to: new/path to copy project files, including binary assets, inside this paper. "
                        + "Moves and copies never overwrite files. Local metadata and credentials are excluded. "
                        + "request.txt, history/ and previous/ are read-only. "
                        + (persistent ? "Prior files are saved under history/patches/ by batch. " : "")
                        + "Use each relative path once. For a large file send only "
                        + "the changes. To append, put @@, +lines, then *** End of File on separate lines.", "patch"),
                define("write_file", "Create or replace a UTF-8 project file. Creates parent folders. "
                        + "request.txt, history/ and previous/ are read-only.",
                        "path", "content"),
                define("run_shell", "Run a command in the paper workspace using "
                        + (WINDOWS ? "Windows cmd.exe" : "/bin/sh") + "." + access + " Check exit status and diagnostics."
                        + (persistent ? " A session_id means still running. Poll with write_stdin (empty chars)"
                        + " until exit or stop_command. Do not restart. Answer new player messages before polling." : ""),
                        "command")));
        if (commands != null) {
            definitions.add(define("exec_command", "Run an interactive command in the paper workspace via "
                    + (WINDOWS ? "cmd.exe" : "/bin/sh") + " (pipes, no PTY)." + access + " Returns complete lines. "
                    + (persistent ? "Set outputs to [] for read-only work or all relative files/directories this job "
                    + "may modify. Independent jobs run concurrently. Overlapping outputs queue. Use null for "
                    + "exclusive access if writes are unknown. Use list_commands to see active sessions. "
                    + "Long Windows commands run as scripts. Read long results from the returned file with read_file. "
                    : "")
                    + "If session_id is returned, use write_stdin until exit or stop_command before file operations. "
                    + "The process lasts at most this turn. Pass null for default wait.",
                    persistent ? new String[]{"cmd", "yield_time_ms", "outputs"} : new String[]{"cmd", "yield_time_ms"}));
            if (persistent) definitions.add(define("list_commands", "List session IDs and command status without "
                    + "sending input or consuming output. Poll a queued session with write_stdin and empty chars."));
            definitions.add(define("write_stdin", "Send UTF-8 chars including any newline. Empty chars polls. "
                    + "Set end_input=true for EOF, otherwise false or null. Returns new complete lines, "
                    + "including the final partial line at exit. Use null for default wait.",
                    "session_id", "chars", "yield_time_ms", "end_input"));
            definitions.add(define("stop_command", "Stop this command and its children. Discard remaining output.",
                    "session_id"));
        }
        if (proofInventory && proofTrial) {
            definitions.add(define(EXPERIMENT, "Run a command with the same permissions as run_shell."
                    + access + " Record the command, source file, output and exit status. Only a proof submission "
                    + "shares this turn's computations with the independent reviewer. "
                    + "Use a relative UTF-8 source_path for the script you run, or an empty "
                    + "string for inline code. Keep the source unchanged. Nonzero exits are recorded as failures. "
                    + "Ordinary shell commands and command history are not collected for this review."
                    + (persistent ? " A session_id means no result yet. Read through exit with write_stdin"
                    + " (empty chars). Do not resubmit." : ""),
                    "command", "source_path"));
            String poll = commands == null ? "" : "If session_id is returned, the trial is still running. "
                    + "Use write_stdin with empty chars, end_input=false and yield_time_ms=30000 until exit, "
                    + "or stop_command to cancel. Do not reapply the patch. ";
            definitions.add(define(PATCH_AND_CHECK, "Apply one multi-file patch using apply_patch syntax. "
                    + "Only after the whole patch succeeds, run " + TRIAL_COMMAND + " once in the workspace. "
                    + "A first line of 'patched' means the edit was applied even if the trial failed. "
                    + poll + "Inspect the diagnostics before editing again. This trial cannot verify a submission.", "patch"));
        }
        return new ResearchTools(definitions, this::invoke, proofInventory, proofSubmission);
    }

    private void check() throws IOException {
        if (closed || damaged || !valid.getAsBoolean() || !identity.equals(RecoveryFiles.fileKey(root))) throw new IOException();
    }

    private static boolean onlyTextFields(JsonNode args, String... fields) {
        if (args.size() != fields.length) return false;
        for (String key : fields) if (!args.path(key).isTextual()) return false;
        return true;
    }

    private static String field(JsonNode args, String name) throws IOException {
        if (!args.path(name).isTextual()) throw new IOException();
        return args.get(name).textValue();
    }

    private static long integer(JsonNode args, String name, long fallback) throws IOException {
        if (!args.hasNonNull(name)) return fallback;
        var value = args.get(name);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) throw new IOException();
        return value.longValue();
    }

    // Do not race a sandbox child, even if the provider issues parallel calls.
    private synchronized String invoke(String name, JsonNode args) throws IOException, InterruptedException {
        check();
        boolean interactive = commands != null && switch (name) {
            case "exec_command", "write_stdin", "stop_command", "list_commands" -> true;
            default -> false;
        };
        if (commands != null && commands.active() && !interactive)
            return commands.busy();
        // Never ignore options that could change the intent of an edit or command, such as a dry run.
        if (name.equals("write_file") && !onlyTextFields(args, "path", "content"))
            return "未执行 write_file。只接受字符串 path 和 content。写入会替换文件，追加内容请用 apply_patch。";
        if (name.equals("apply_patch") && !onlyTextFields(args, "patch"))
            return "未执行 apply_patch。只接受字符串 patch。提交后会直接修改文件，不支持预演。";
        if (name.equals("run_shell") && !onlyTextFields(args, "command"))
            return "未执行 run_shell。只接受字符串 command。命令从本篇工作目录启动。";
        if (name.equals(EXPERIMENT) && !onlyTextFields(args, "command", "source_path"))
            return "未执行 run_experiment。请提供字符串 command 和 source_path，内联命令的 source_path 填空串。";
        if (activity != null) activity.begin(name);
        boolean trial = name.equals(PATCH_AND_CHECK);
        boolean patched = false;
        ProofExperiment experiment = null;
        String result;
        try {
            if (trial && args.size() != 1) throw new IOException();
            result = switch (name) {
                case "read_file" -> page(args, CodexToolBudget.TEXT_BYTES, false).render();
                case "read_files" -> readFiles(args);
                case "list_files" -> ResearchFiles.list(root, integer(args, "offset", 0), persistent);
                case "search_files" -> ResearchFiles.search(root, field(args, "literal"),
                        integer(args, "offset", 0), persistent);
                case "apply_patch", PATCH_AND_CHECK -> patch(field(args, "patch"));
                case "write_file" -> writeProposal(field(args, "path"), field(args, "content"), "saved");
                case "run_shell" -> {
                    String cmd = field(args, "command");
                    if (!persistent) yield command(cmd);
                    if (cmd.isBlank() || cmd.indexOf('\0') >= 0) throw new IOException();
                    prepare();
                    yield withLeanWarning(commands.run(cmd));
                }
                case EXPERIMENT -> {
                    if (persistent) {
                        String command = field(args, "command");
                        if (command.isBlank() || command.indexOf('\0') >= 0) throw new IOException();
                        var input = experimentInput(command, field(args, "source_path"));
                        prepare();
                        yield withLeanWarning(commands.experiment(command,
                                resultText -> register(verifyExperiment(input, resultText))));
                    }
                    experiment = experiment(field(args, "command"), field(args, "source_path"));
                    yield withLeanWarning(experiment.result());
                }
                case "exec_command", "write_stdin", "stop_command", "list_commands" -> {
                    if (!interactive) throw new IOException();
                    if (name.equals("exec_command") && !commands.active()) prepare();
                    yield commands.invoke(name, args);
                }
                default -> throw new IOException();
            };
            if (trial && result.equals("patched")) {
                // Publication is complete. A failed trial must not prompt a second application.
                patched = true;
                check();
                if (Thread.interrupted()) throw new InterruptedException();
                if (activity != null) activity.trial();
                if (commands == null) result = command(TRIAL_COMMAND);
                else {
                    prepare();
                    result = withLeanWarning(commands.trial(TRIAL_COMMAND));
                }
            }
        } catch (InterruptedException interrupted) {
            if (commands != null && (interactive || patched)) {
                try { commands.close(); }
                catch (IOException failure) { interrupted.addSuppressed(failure); }
            }
            throw interrupted;
        } catch (IOException | InvalidPathException denied) {
            if (commands != null && patched) commands.close();
            result = name.equals(EXPERIMENT) ? "实验未登记，未回传结果。请核对匿名要求、源码路径及变动、命令是否完成和输出是否完整。"
                    : interactive || patched || name.equals("run_shell") ? "命令无法运行。请检查工作目录、命令和参数，不能视为编译成功。"
                    : trial ? "未应用补丁，未试编。请只提供 patch 参数，检查各文件的路径、补丁格式与唯一上下文。"
                    : name.equals("apply_patch") ? "未应用补丁。请检查各文件的路径、补丁格式与唯一上下文。"
                    : "无法访问该路径。请使用当前副本内的普通文件和相对路径。";
        }
        String response = shareable(result) ? result : WITHHELD;
        check();
        if (activity != null) activity.returned();
        if (experiment != null) register(experiment);
        return patched ? "patched\n" + response : response;
    }

    private void register(ProofExperiment experiment) throws IOException, InterruptedException {
        check();
        if (Thread.interrupted()) throw new InterruptedException();
        experiments.add(experiment);
        recordExperiment(experiment.command(), experiment.sourcePath(), experiment.source(),
                ExperimentArchive.Output.submitted(experiment.result()));
    }

    private static void checkExperimentMaterial(String text) throws IOException {
        if (text.isBlank() || text.indexOf('\0') >= 0 || !UTF_8.newEncoder().canEncode(text)) throw new IOException();
        OutboundMaterial.check(text, true);
    }

    private record ExperimentInput(String command, String path, String source, RecoveryFiles.Entry before) {
        @Override public String toString() { return "Experiment input"; }
    }

    private ExperimentInput experimentInput(String command, String sourcePath) throws IOException {
        checkExperimentMaterial(command);
        RecoveryFiles.Entry before = null;
        String source = "";
        if (!sourcePath.isEmpty()) {
            checkExperimentMaterial(sourcePath);
            Path file = file(sourcePath, false);
            if (file.equals(root.resolve("request.txt")) || file.startsWith(root.resolve("history")))
                throw new IOException();
            before = RecoveryFiles.inspect(file);
            source = read(file, before);
            checkExperimentMaterial(source);
        }
        return new ExperimentInput(command, sourcePath, source, before);
    }

    private ProofExperiment experiment(String command, String sourcePath) throws IOException, InterruptedException {
        var input = experimentInput(command, sourcePath);
        String reply = command(command);
        check();
        if (Thread.interrupted()) throw new InterruptedException();
        String result = reply.startsWith(LEAN_WARNING) ? reply.substring(LEAN_WARNING.length()) : reply;
        return verifyExperiment(input, result);
    }

    private ProofExperiment verifyExperiment(ExperimentInput input, String result) throws IOException {
        // Timeout, truncation and live-session frames never qualify, regardless of what the child printed.
        if (!EXPERIMENT_EXIT.matcher(result).lookingAt()) throw new IOException();
        checkExperimentMaterial(result);
        verifyExperimentSource(input);
        return new ProofExperiment(input.command(), input.path(), input.source(), result);
    }

    private void verifyExperimentSource(ExperimentInput input) throws IOException {
        if (input.before() != null) {
            Path file = file(input.path(), false);
            var after = RecoveryFiles.inspect(file);
            if (!unchanged(input.before(), after) || !input.source().equals(read(file, after))) throw new IOException();
        }
    }

    private static boolean shareable(String result) {
        try {
            OutboundMaterial.check(result, false);
            return true;
        } catch (IOException sensitive) {
            return false;
        }
    }

    private String command(String command) throws IOException, InterruptedException {
        if (command.isBlank() || command.indexOf('\0') >= 0) throw new IOException();
        prepare();
        return withLeanWarning(shell.run(command));
    }

    private static final String LEAN_WARNING = "本机无法准备锁定的 Lean 工具链。\n";

    private String withLeanWarning(String result) {
        return missingLean ? LEAN_WARNING + result : result;
    }

    private void prepare() throws IOException, InterruptedException {
        reader.clear();
        // Never install across paths a child may have changed.
        if (!prepared) {
            prepared = true;
            if (!leanLock.isBlank()) {
                try { LeanWorkspaceKit.install(root, leanLock); }
                catch (IOException missing) { missingLean = true; }
            }
        }
        check();
        if (Thread.interrupted()) throw new InterruptedException();
    }

    static boolean unchanged(RecoveryFiles.Entry a, RecoveryFiles.Entry b) {
        return a.key().equals(b.key()) && a.attributes().size() == b.attributes().size()
                && a.attributes().lastModifiedTime().equals(b.attributes().lastModifiedTime());
    }

    private String readFiles(JsonNode args) throws IOException, InterruptedException {
        var reads = args.path("reads");
        if (args.size() != 1 || !reads.isArray() || reads.isEmpty()) throw new IOException();
        var joined = new StringBuilder();
        var result = new StringBuilder("[");
        int left = CodexToolBudget.TEXT_BYTES - 2;
        int remaining = reads.size();
        boolean full = false;
        for (var read : reads) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (!read.isObject() || read.properties().stream().anyMatch(field -> !READ_FIELDS.contains(field.getKey())))
                throw new IOException();
            // Each range gets a usable prefix. Unspent space from short ranges passes to the following ones.
            int budget = Math.max(CodexReadPage.MIN_JSON_BYTES, left / remaining-- - 1);
            var slice = page(read, budget, true);
            if (!shareable(slice.text())) return WITHHELD;
            // Even beyond a full array, validate every path and range before releasing any of the batch.
            if (full) continue;
            String encoded = JsonNodeFactory.instance.textNode(slice.render()).toString();
            left -= encoded.getBytes(UTF_8).length + (result.length() > 1 ? 1 : 0);
            if (left < 0) {
                full = true;
                continue;
            }
            // A page marker or JSON separator must not hide private text split across ranges.
            joined.append(slice.text());
            if (result.length() > 1) result.append(',');
            result.append(encoded);
        }
        return shareable(joined.toString()) ? result.append(']').toString() : WITHHELD;
    }

    private CodexReadPage page(JsonNode args, int budget, boolean json) throws IOException {
        return reader.page(file(field(args, "path"), false), integer(args, "offset", 0),
                integer(args, "length", Long.MAX_VALUE), budget, json);
    }

    private Path destination(String name) throws IOException {
        check();
        name = name.replace('\\', '/');
        if (!ProjectWorkspace.include(name)) throw new IOException();
        Path path = root;
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.endsWith(" ") || part.endsWith(".") || part.contains(":")
                    || part.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                            || c == 0x2028 || c == 0x2029) || DEVICE.matcher(part).matches()
                    || !persistent && Set.of("tools", "packages").contains(part.toLowerCase(Locale.ROOT)))
                throw new IOException();
            path = path.resolve(part);
            if (!path.startsWith(root)) throw new IOException();
        }
        return path;
    }

    private Path writable(String name) throws IOException {
        Path path = destination(name);
        if (path.startsWith(root.resolve("request.txt")) || path.startsWith(root.resolve("history"))
                || path.startsWith(root.resolve("previous"))) throw new IOException();
        return path;
    }

    private Path file(String name, boolean createParents) throws IOException {
        return file(destination(name), createParents, null);
    }

    private Path file(Path target, boolean createParents, List<Cleanup> rollback) throws IOException {
        Path path = root;
        for (Path part : root.relativize(target)) {
            path = path.resolve(part);
            boolean dir = !path.equals(target);
            try {
                if (RecoveryFiles.inspect(path).attributes().isDirectory() != dir) throw new IOException();
            } catch (NoSuchFileException missing) {
                if (!createParents) throw missing;
                if (dir) {
                    Path created = Files.createDirectory(path);
                    var entry = RecoveryFiles.inspect(created);
                    if (!entry.attributes().isDirectory()) throw new IOException();
                    if (rollback != null) rollback.add(() -> {
                        if (!entry.key().equals(RecoveryFiles.fileKey(created))) throw new IOException();
                        Files.delete(created);
                    });
                }
            }
        }
        return path;
    }

    private String read(String name) throws IOException {
        Path path = file(name, false);
        return read(path, RecoveryFiles.inspect(path));
    }

    private String read(Path path, RecoveryFiles.Entry entry) throws IOException {
        if (!entry.attributes().isRegularFile()) throw new IOException();
        // A shell can leave a huge sparse file. Decode incrementally and stop on binary or malformed input.
        try (var channel = Files.newByteChannel(path, NOFOLLOW_LINKS);
             var reader = Channels.newReader(channel, UTF_8.newDecoder(), -1)) {
            var text = new StringBuilder();
            char[] chunk = new char[8192];
            for (int n; (n = reader.read(chunk)) != -1;) {
                if (Thread.currentThread().isInterrupted()) throw new IOException();
                for (int i = 0; i < n; i++) if (chunk[i] == 0) throw new IOException();
                text.append(chunk, 0, n);
            }
            if (!unchanged(entry, RecoveryFiles.inspect(path))) throw new IOException();
            return text.toString();
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法完整读取工作副本。", unavailable);
        }
    }

    private record Copy(Path source, RecoveryFiles.Entry entry) {
        void verify() throws IOException {
            if (!unchanged(entry, RecoveryFiles.inspect(source))) throw new IOException();
        }
    }

    private record Edit(Path target, RecoveryFiles.Entry original, String text, Copy copy) {
        Edit(Path target, RecoveryFiles.Entry original, String text) { this(target, original, text, null); }
        boolean delete() { return text == null && copy == null; }
        @Override public String toString() { return "Workspace edit"; }
    }

    private static RecoveryFiles.Entry existing(Path target) throws IOException {
        try { return RecoveryFiles.inspect(target); }
        catch (NoSuchFileException absent) { return null; }
    }

    private String patch(String input) throws IOException {
        var edits = new ArrayList<Edit>();
        var identities = new HashSet<>();
        // Resolve the entire request against the same starting tree, without creating even a parent directory.
        for (var section : ResearchPatch.parseAll(input)) {
            Path source = section.copy() ? destination(section.path()) : writable(section.path());
            if (section.operation() == ResearchPatch.Operation.COPY_DIRECTORY) {
                writable(section.destination());
                var files = ProjectFiles.scan(source, ProjectWorkspace::include);
                if (files.isEmpty()) throw new IOException();
                for (var item : files.entrySet()) {
                    Path child = destination(section.path() + "/" + item.getKey());
                    Path target = writable(section.destination() + "/" + item.getKey());
                    var entry = RecoveryFiles.inspect(child);
                    item.getValue().verifyStable();
                    edits.add(copy(child, entry, target));
                }
                continue;
            }
            var original = existing(source);
            if (section.add() != (original == null) || original != null
                    && (!original.attributes().isRegularFile() || !identities.add(original.key())))
                throw new IOException();
            if (!section.delete()) {
                Path target = section.destination() == null ? source : writable(section.destination());
                if (section.copy() || section.move() && section.hunks().isEmpty()) {
                    edits.add(copy(source, original, target));
                } else {
                    if (section.move() && existing(target) != null) throw new IOException();
                    String text = section.apply(original == null ? null : read(source, original));
                    edits.add(new Edit(target, section.move() ? null : original, text));
                }
            }
            // Publish the new path before removing the old one. Either change can be undone alone.
            if (section.delete() || section.move()) edits.add(new Edit(source, original, null));
        }
        return publishProposals(edits, "patched");
    }

    private Edit copy(Path source, RecoveryFiles.Entry entry, Path target) throws IOException {
        if (!entry.attributes().isRegularFile() || existing(target) != null) throw new IOException();
        // Ordinary assets are byte copies. A copy into a submission slot still passes all text checks.
        boolean draft = target.equals(root.resolve(MANUSCRIPT)) || target.equals(root.resolve(CHALLENGE))
                || target.equals(root.resolve(SOLUTION)) || target.equals(root.resolve(CLAIMS));
        return new Edit(target, null, draft ? read(source, entry) : null, new Copy(source, entry));
    }

    private String publishProposals(List<Edit> edits, String success) throws IOException {
        for (var edit : edits) {
            if (edit.text == null) continue;
            String failure = proposalError(edit.target, edit.text);
            if (failure != null) return failure;
        }
        applyEdits(edits, persistent);
        for (var edit : edits) edited(edit.target, edit.text == null ? "" : edit.text);
        return success;
    }

    private void applyEdits(List<Edit> edits, boolean archive) throws IOException {
        check();
        try (var batch = new PatchBatch(archive)) {
            for (var edit : edits) batch.prepare(edit);
            for (var edit : batch.staged) batch.publish(edit);
            batch.checkActive();
            batch.rollback.clear();
            batch.discard.clear();
        }
    }

    private record Staged(Edit edit, Path replacement, RecoveryFiles.Entry fresh,
                          Path backup, RecoveryFiles.Entry saved) {}

    // invoke() excludes other tools and the shell. Prepare every replacement and backup before publishing.
    // On cancellation, undo only files we still own, even if the grant has just expired.
    private final class PatchBatch implements AutoCloseable {
        private final Path directory;
        private final Path snapshot;
        private final Object key;
        private final List<Path> temporary = new ArrayList<>();
        private final List<Staged> staged = new ArrayList<>();
        private final List<Cleanup> rollback = new ArrayList<>();
        private final List<Cleanup> discard = new ArrayList<>();

        PatchBatch(boolean archive) throws IOException {
            directory = Files.createDirectory(root.resolve("writing-" + UUID.randomUUID() + ".tmp"));
            key = RecoveryFiles.fileKey(directory);
            snapshot = archive ? root.resolve("history/patches/" + System.currentTimeMillis() + "-" + UUID.randomUUID()) : null;
        }

        private void checkLocation() throws IOException {
            if (!identity.equals(RecoveryFiles.fileKey(root)) || !key.equals(RecoveryFiles.fileKey(directory)))
                throw new IOException();
        }

        void checkActive() throws IOException {
            check();
            if (Thread.currentThread().isInterrupted()) throw new IOException();
            checkLocation();
        }

        void prepare(Edit edit) throws IOException {
            checkActive();
            file(edit.target, true, discard);
            Path replacement = null;
            if (!edit.delete()) {
                replacement = directory.resolve(staged.size() + ".new");
                temporary.add(replacement);
                if (edit.copy != null) edit.copy.verify();
                if (edit.text == null) {
                    Files.copy(edit.copy.source, replacement, NOFOLLOW_LINKS, COPY_ATTRIBUTES);
                    edit.copy.verify();
                } else {
                    try (var writer = Files.newBufferedWriter(replacement, UTF_8, CREATE_NEW, NOFOLLOW_LINKS)) {
                        writer.write(edit.text);
                    }
                }
            }
            Path backup = null;
            RecoveryFiles.Entry saved = null;
            if (edit.original != null) {
                if (!unchanged(edit.original, RecoveryFiles.inspect(edit.target))) throw new IOException();
                if (snapshot == null) {
                    backup = directory.resolve(staged.size() + ".old");
                    temporary.add(backup);
                } else backup = file(snapshot.resolve(root.relativize(edit.target)), true, discard);
                Files.copy(edit.target, backup, NOFOLLOW_LINKS, COPY_ATTRIBUTES);
                saved = RecoveryFiles.inspect(backup);
                if (snapshot != null) discardSnapshotOnFailure(backup, saved);
                if (!unchanged(edit.original, RecoveryFiles.inspect(edit.target))) throw new IOException();
            }
            staged.add(new Staged(edit, replacement, replacement == null ? null : RecoveryFiles.inspect(replacement),
                    backup, saved));
        }

        private void discardSnapshotOnFailure(Path path, RecoveryFiles.Entry saved) {
            discard.add(() -> {
                var current = existing(path);
                if (current == null) return; // Already restored during rollback.
                if (!unchanged(saved, current)) throw new IOException();
                Files.delete(path);
            });
        }

        void publish(Staged item) throws IOException {
            checkActive();
            var edit = item.edit;
            var current = existing(edit.target);
            if (edit.copy != null) edit.copy.verify();
            if (!edit.delete() && !unchanged(item.fresh, RecoveryFiles.inspect(item.replacement))) throw new IOException();
            if (edit.original == null) {
                if (current != null) throw new IOException();
                Files.move(item.replacement, edit.target);
            } else {
                if (current == null || !unchanged(edit.original, current)
                        || !unchanged(item.saved, RecoveryFiles.inspect(item.backup))) throw new IOException();
                if (edit.delete()) Files.delete(edit.target);
                else Files.move(item.replacement, edit.target, REPLACE_EXISTING, ATOMIC_MOVE);
            }
            reader.clear();
            rollback.add(() -> {
                if (edit.delete()) {
                    if (existing(edit.target) != null || !unchanged(item.saved, RecoveryFiles.inspect(item.backup)))
                        throw new IOException();
                    Files.move(item.backup, edit.target);
                    return;
                }
                if (!unchanged(item.fresh, RecoveryFiles.inspect(edit.target))) throw new IOException();
                if (item.backup == null) Files.delete(edit.target);
                else {
                    if (!unchanged(item.saved, RecoveryFiles.inspect(item.backup))) throw new IOException();
                    Files.move(item.backup, edit.target, REPLACE_EXISTING, ATOMIC_MOVE);
                }
            });
        }

        @Override public void close() throws IOException {
            boolean interrupted = Thread.interrupted();
            try {
                checkLocation();
                IOException failure = null;
                for (var undo : rollback.reversed()) {
                    try { undo.remove(); }
                    catch (IOException failed) { failure = failed; }
                }
                if (failure != null) throw failure;
                // Preserve snapshots for manual recovery if any external change prevented rollback.
                for (var cleanup : discard.reversed()) cleanup.remove();
                for (var file : temporary) Files.deleteIfExists(file);
                Files.delete(directory);
            } catch (IOException failure) {
                // A replaced tree or a failed rollback must never become the next recoverable draft.
                damaged = true;
                throw failure;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    // Check the entire proposed module before replacing a recoverable draft. A tool can retry in this turn.
    private String writeProposal(String name, String content, String success) throws IOException {
        Path target = writable(name);
        return publishProposals(List.of(new Edit(target, existing(target), content)), success);
    }

    private String proposalError(Path target, String content) {
        if (target.equals(root.resolve(MANUSCRIPT))) {
            // A persistent file takes priority over the last checkpoint when the next author opens it.
            try { ManuscriptScratch.check(content); }
            catch (IOException unsafe) { return "未写入。请核对正文是否为空、含不可见字符、署名或私人信息。"; }
        } else if (target.equals(root.resolve(CHALLENGE)) || target.equals(root.resolve(SOLUTION))) {
            int line = ProofScratch.unsafeLine(content);
            if (line > 0) return "未写入。Lean 源码第 " + line + " 行含无法保存的字符。请用空格代替制表符，"
                    + "删除其他控制字符或不可见格式字符，换行用 LF 或 CRLF，修正后重试。";
        } else if (target.equals(root.resolve(CLAIMS))) {
            try { ProofScratch.checkClaims(content); }
            catch (IOException unsafe) { return "未写入。请检查结论清单中的不可见字符和私人信息。"; }
        }
        return null;
    }

    private void write(String name, String content) throws IOException {
        write(file(name, true), content);
    }

    private void write(Path target, String content) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "writing-", ".tmp");
        try {
            try (var out = Files.newBufferedWriter(temp, UTF_8, NOFOLLOW_LINKS)) {
                out.write(content);
            }
            check();
            if (Thread.currentThread().isInterrupted()) throw new IOException();
            Files.move(temp, target, REPLACE_EXISTING, ATOMIC_MOVE);
            reader.clear();
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static final String MANUSCRIPT = "manuscript/main.tex";
    private static final String CHALLENGE = "lean/Challenge.lean";
    private static final String SOLUTION = "lean/Solution.lean";
    private static final String CLAIMS = "lean/claims.json";

    private static void checkManuscript(String body) throws IOException {
        if (body.isBlank() || body.indexOf('\0') >= 0) throw new IOException("请核对工作副本中的论文正文。");
        OutboundMaterial.check(body, true);
    }

    /** Leave the path absent for a first draft so the coordinator can create it with Add File. */
    public synchronized void restoreManuscript(String body) throws IOException {
        if (commands != null && commands.active()) throw new IOException();
        check();
        if (body == null || body.isEmpty() || hasManuscript()) return;
        checkManuscript(body);
        write(MANUSCRIPT, body);
    }

    /**
     * Return the complete draft, including a restored draft explicitly referenced in this round.
     * The caller compares it with the current manuscript before proposing any change.
     */
    public synchronized Optional<String> manuscript() throws IOException {
        if (commands != null) commands.close();
        String body;
        try {
            body = read(MANUSCRIPT);
        } catch (NoSuchFileException absent) {
            check();
            return Optional.empty();
        }
        // An unfinished project must not block another step or an answer using inline text.
        // Only a complete, stable snapshot can replace the raw draft for delivery.
        try {
            body = ArticleParts.assemble(body, name -> {
                String part = read("manuscript/" + name);
                checkManuscript(part);
                return part;
            });
        } catch (IOException unfinished) {
            if (Thread.currentThread().isInterrupted()) throw unfinished;
            // Keep the original input directives. They cannot pass formal submission.
        }
        checkManuscript(body);
        check();
        return Optional.of(body);
    }

    public synchronized void restore(ProofScratch.Draft draft) throws IOException {
        if (commands != null && commands.active()) throw new IOException();
        check();
        ProofScratch.checkClaims(draft.claims());
        seed(CHALLENGE, draft.challenge());
        seed(SOLUTION, draft.solution());
        seed(CLAIMS, draft.claims());
    }

    /** Attach only the authorized previous edition's files. Nothing under previous/ is collected by draft(). */
    public synchronized void restoreReference(ProofScratch.Draft draft) throws IOException {
        if (commands != null && commands.active()) throw new IOException();
        check();
        if (draft == null) throw new IOException();
        var edits = new ArrayList<Edit>();
        reference(edits, CHALLENGE, draft.challenge());
        reference(edits, SOLUTION, draft.solution());
        reference(edits, CLAIMS, draft.claims());
        if (!edits.isEmpty()) applyEdits(edits, false);
    }

    /** Local navigation aids belong to the old edition, never to the submitted proof. */
    public synchronized void restoreReferenceIndex(String content) throws IOException {
        if (commands != null && commands.active()) throw new IOException();
        check();
        var edits = new ArrayList<Edit>();
        reference(edits, "locations.tsv", content);
        if (!edits.isEmpty()) applyEdits(edits, false);
    }

    private void reference(List<Edit> edits, String name, String text) throws IOException {
        if (text == null) throw new IOException();
        if (text.isEmpty()) return;
        if (name.equals(CLAIMS) || name.equals("locations.tsv")) {
            ProofScratch.checkClaims(text);
        } else {
            if (ProofScratch.unsafeLine(text) != 0) throw new IOException("上版 Lean 源码含无法安全恢复的字符。");
            OutboundMaterial.check(text, true);
        }
        Path target = destination("previous/" + name);
        var current = existing(target);
        if (current != null) {
            if (!persistent) throw new IOException("上版参考文件已存在，未覆盖。");
            if (read("previous/" + name).equals(text)) return;
        }
        edits.add(new Edit(target, current, text));
    }

    private String optional(String path) throws IOException {
        try { return read(path); }
        catch (NoSuchFileException missing) { return ""; }
    }

    public synchronized ProofScratch.Draft draft() throws IOException {
        if (commands != null) commands.close();
        var draft = new ProofScratch.Draft(optional(CHALLENGE), optional(SOLUTION), optional(CLAIMS));
        ProofScratch.checkClaims(draft.claims());
        check();
        return draft;
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            experiments.clear();
            try (Cleanup ignored = cleanup) {
                if (commands != null) commands.close();
            } finally {
                closed = true;
            }
        }
    }
}
