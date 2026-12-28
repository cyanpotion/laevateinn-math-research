package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** A disposable copy for one coordinator request. Even successful commands leave untrusted files. */
public final class PaperWorkspace implements AutoCloseable {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final int OUTPUT = 12 * 1024;
    private static final Pattern DEVICE = Pattern.compile(
            "(?iu)(?:con|prn|aux|nul|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]) *(?:\\..*)?");
    private final Path root;
    private final Object identity;
    private final BooleanSupplier valid;
    private final String leanLock;
    private final Shell shell;
    private final Cleanup cleanup;
    private boolean closed;
    private boolean prepared;
    private boolean missingLean;
    private Page next;

    // A byte position only. Never leave a file handle open between tools or across a shell command.
    private record Page(Path path, RecoveryFiles.Entry entry, long offset, long position) {}

    @FunctionalInterface interface Shell {
        String run(String command) throws IOException, InterruptedException;
    }

    @FunctionalInterface interface Cleanup {
        void remove() throws IOException;
    }

    public static PaperWorkspace open(Path parent, String input, String leanLock, BooleanSupplier valid)
            throws IOException, InterruptedException {
        return open(parent, input, leanLock, valid, OUTPUT);
    }

    // Fixed host operation only. Never expose the unfiltered child output through the research tools.
    public static String trialSolution(Path parent, String lock, String solution, int outputBudget)
            throws IOException, InterruptedException {
        try (var work = open(parent, "", lock, () -> true, outputBudget)) {
            work.restore(new ProofScratch.Draft("", solution));
            String lean = WINDOWS ? "tools\\bin\\lean.exe" : "./tools/bin/lean";
            String version = work.command(lean + " --version");
            if (!version.matches("exit=0\nLean \\(version 4\\.37\\.1, [^\\r\\n]+\\)\\R?")) throw new IOException();
            // The child can change its own copy. No command or file import may follow the trial.
            return work.command(lean + " --root=lean --json lean/Solution.lean");
        }
    }

    private static PaperWorkspace open(Path parent, String input, String leanLock, BooleanSupplier valid, int outputBudget)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (!valid.getAsBoolean()) throw new IOException();
        if (WINDOWS) {
            var process = WindowsResearchProcess.create(parent);
            return initialize(process.workspace(), input, leanLock, valid, command -> {
                var r = process.run(command, 120_000, outputBudget);
                return output(r.exitCode(), r.output(), r.timedOut(), r.truncated());
            }, process::close);
        }
        var process = LinuxResearchProcess.create(parent);
        return initialize(process.workspace(), input, leanLock, valid, command -> {
            var r = process.run(command, 120_000, outputBudget);
            return output(r.exitCode(), r.output(), r.timedOut(), r.truncated());
        }, process::close);
    }

    private static String output(int exit, String text, boolean timeout, boolean truncated) {
        return "exit=" + exit + (timeout ? " timeout" : "") + (truncated ? " truncated" : "") + "\n" + text;
    }

    /** Match the first read_file page without scanning the rest of an authorized request. */
    public static String preview(String text) {
        if (text.length() <= OUTPUT) return text;
        int end = 0;
        for (int i = 0; i < OUTPUT && end < text.length(); i++)
            end += Character.charCount(text.codePointAt(end));
        return end == text.length() ? text : text.substring(0, end) + continuation(OUTPUT);
    }

    private static String continuation(long offset) {
        return "\n[next offset=" + offset + "]";
    }

    static PaperWorkspace initialize(Path root, String input, String leanLock, BooleanSupplier valid,
                                     Shell shell, Cleanup cleanup) throws IOException {
        try {
            var work = new PaperWorkspace(root, leanLock, valid, shell, cleanup);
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
            if (key.equals("offset") || key.equals("length")) {
                // Strict Responses schemas express optional values as required but nullable.
                var value = properties.putObject(key).put("minimum", key.equals("offset") ? 0 : 1);
                value.putArray("type").add("integer").add("null");
            } else properties.putObject(key).put("type", "string");
        }
        return new ResearchTools.Definition(name, description, schema);
    }

    public ResearchTools tools() {
        return tools(false);
    }

    public ResearchTools tools(boolean proofInventory) {
        return new ResearchTools(List.of(
                define("read_file", "Read up to 12288 Unicode code points from a UTF-8 file. Use the next offset "
                        + "to continue. Offset is zero-based. Pass null for defaults. Read request.txt for this turn's material.",
                        "path", "offset", "length"),
                define("list_files", "List regular files. Pass null or the next offset to page through results.", "offset"),
                define("search_files", "Find lines containing a case-sensitive literal. Pass null or the next match "
                        + "offset to page through results.", "literal", "offset"),
                define("apply_patch", "Apply one *** Begin Patch ... *** End Patch operation. Use *** Add File: "
                        + "or *** Update File: with a relative path and unique @@ context. For a large file send only "
                        + "the changes. To append, put @@, +lines, then *** End of File on separate lines.", "patch"),
                define("write_file", "Create or replace a UTF-8 file in the research copy. Creates parent folders.",
                        "path", "content"),
                define("run_shell", "Run a command in the isolated research copy using "
                        + (WINDOWS ? "Windows cmd.exe" : "/bin/sh") + ". No network. Check exit status and diagnostics.",
                        "command")), this::invoke, proofInventory);
    }

    private void check() throws IOException {
        if (closed || !valid.getAsBoolean() || !identity.equals(RecoveryFiles.fileKey(root))) throw new IOException();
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
        String result;
        try {
            result = switch (name) {
                case "read_file" -> page(field(args, "path"), integer(args, "offset", 0),
                        integer(args, "length", OUTPUT));
                case "list_files" -> ResearchFiles.list(root, integer(args, "offset", 0));
                case "search_files" -> ResearchFiles.search(root, field(args, "literal"), integer(args, "offset", 0));
                case "apply_patch" -> {
                    var patch = ResearchPatch.parse(field(args, "patch"));
                    String path = patch.path();
                    String old;
                    try { old = read(path); }
                    catch (NoSuchFileException absent) { old = null; }
                    yield writeProposal(path, patch.apply(old), "patched");
                }
                case "write_file" -> writeProposal(field(args, "path"), field(args, "content"), "saved");
                case "run_shell" -> command(field(args, "command"));
                default -> throw new IOException();
            };
        } catch (IOException | InvalidPathException denied) {
            result = name.equals("run_shell") ? "隔离命令无法运行。检查隔离环境和参数，不算编译成功。"
                    : name.equals("apply_patch") ? "未应用补丁。请检查路径、单文件格式与唯一上下文。"
                    : "无法访问该路径。请使用当前副本内的普通文件和相对路径。";
        }
        check();
        try {
            OutboundMaterial.check(result, false);
            return result;
        } catch (IOException sensitive) {
            return "输出可能包含私人信息，未回传。仅请求必要的匿名片段。";
        }
    }

    private String command(String command) throws IOException, InterruptedException {
        if (command.isBlank() || command.indexOf('\0') >= 0) throw new IOException();
        next = null;
        // Never install across paths a child may have changed.
        if (!prepared) {
            prepared = true;
            if (!leanLock.isBlank()) {
                try { LeanWorkspaceKit.install(root, leanLock); }
                catch (IOException missing) { missingLean = true; }
            }
        }
        check();
        String result = shell.run(command);
        return missingLean ? "本机无法准备锁定的 Lean 工具链。\n" + result : result;
    }

    static boolean unchanged(RecoveryFiles.Entry a, RecoveryFiles.Entry b) {
        return a.key().equals(b.key()) && a.attributes().size() == b.attributes().size()
                && a.attributes().lastModifiedTime().equals(b.attributes().lastModifiedTime());
    }

    private String page(String name, long offset, long length) throws IOException {
        Path path = file(name, false);
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isRegularFile() || offset > entry.attributes().size()
                || length < 1 || length > Integer.MAX_VALUE) throw new IOException();
        long index = 0, position = 0;
        if (next != null && next.path.equals(path) && next.offset <= offset && unchanged(next.entry, entry)) {
            index = next.offset;
            position = next.position;
        }
        var result = new StringBuilder();
        try (var channel = Files.newByteChannel(path, NOFOLLOW_LINKS);
             var reader = new BufferedReader(Channels.newReader(channel, UTF_8.newDecoder(), -1))) {
            channel.position(position);
            while (index - offset < Math.min(length, OUTPUT)) {
                if ((index & 65535) == 0 && Thread.currentThread().isInterrupted()) throw new IOException();
                int ch = reader.read();
                if (ch == -1) break;
                if (Character.isHighSurrogate((char) ch)) ch = Character.toCodePoint((char) ch, (char) reader.read());
                if (index++ >= offset) result.appendCodePoint(ch);
                position += ch < 128 ? 1 : ch < 2048 ? 2 : ch < 65536 ? 3 : 4;
            }
        }
        if (index < offset || !unchanged(entry, RecoveryFiles.inspect(path))) throw new IOException();
        next = new Page(path, entry, index, position);
        if (position < entry.attributes().size()) result.append(continuation(index));
        return result.toString();
    }

    private Path file(String name, boolean createParents) throws IOException {
        check();
        var parts = name.replace('\\', '/').split("/", -1);
        Path path = root;
        for (int i = 0; i < parts.length; i++) {
            var part = parts[i];
            if (part.isBlank() || part.endsWith(" ") || part.endsWith(".") || part.contains(":")
                    || part.codePoints().anyMatch(Character::isISOControl) || DEVICE.matcher(part).matches()
                    || Set.of(".git", "tools", "packages").contains(part.toLowerCase(Locale.ROOT)))
                throw new IOException();
            path = path.resolve(part);
            if (!path.startsWith(root)) throw new IOException();
            boolean dir = i + 1 < parts.length;
            try {
                if (RecoveryFiles.inspect(path).attributes().isDirectory() != dir) throw new IOException();
            } catch (NoSuchFileException missing) {
                if (!createParents) throw missing;
                if (dir) {
                    Files.createDirectory(path);
                    if (!RecoveryFiles.attributes(path).isDirectory()) throw new IOException();
                }
            }
        }
        return path;
    }

    private String read(String name) throws IOException {
        Path path = file(name, false);
        var entry = RecoveryFiles.inspect(path);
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

    // Check the entire proposed module before replacing a recoverable draft. A tool can retry in this turn.
    private String writeProposal(String name, String content, String success) throws IOException {
        Path target = file(name, true);
        if (target.equals(root.resolve(CHALLENGE)) || target.equals(root.resolve(SOLUTION))) {
            int line = ProofScratch.unsafeLine(content);
            if (line > 0) return "未写入。Lean 源码第 " + line + " 行含无法保存的字符。请用空格代替制表符，"
                    + "删除其他控制字符或不可见格式字符，换行用 LF 或 CRLF，修正后重试。";
        } else if (target.equals(root.resolve(CLAIMS))) {
            try { ProofScratch.checkClaims(content); }
            catch (IOException unsafe) { return "未写入。请检查结论清单中的不可见字符和私人信息。"; }
        }
        write(target, content);
        return success;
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
            next = null;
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
        check();
        if (body == null || body.isEmpty()) return;
        checkManuscript(body);
        write(MANUSCRIPT, body);
    }

    /**
     * Return the complete draft, including a restored draft explicitly referenced in this round.
     * The caller compares it with the current manuscript before proposing any change.
     */
    public synchronized Optional<String> manuscript() throws IOException {
        String body;
        try {
            body = read(MANUSCRIPT);
        } catch (NoSuchFileException absent) {
            check();
            return Optional.empty();
        }
        checkManuscript(body);
        check();
        return Optional.of(body);
    }

    public synchronized void restore(ProofScratch.Draft draft) throws IOException {
        check();
        ProofScratch.checkClaims(draft.claims());
        if (!draft.challenge().isEmpty()) write(CHALLENGE, draft.challenge());
        if (!draft.solution().isEmpty()) write(SOLUTION, draft.solution());
        if (!draft.claims().isEmpty()) write(CLAIMS, draft.claims());
    }

    private String optional(String path) throws IOException {
        try { return read(path); }
        catch (NoSuchFileException missing) { return ""; }
    }

    public synchronized ProofScratch.Draft draft() throws IOException {
        var draft = new ProofScratch.Draft(optional(CHALLENGE), optional(SOLUTION), optional(CLAIMS));
        ProofScratch.checkClaims(draft.claims());
        check();
        return draft;
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            cleanup.remove();
        }
    }
}
