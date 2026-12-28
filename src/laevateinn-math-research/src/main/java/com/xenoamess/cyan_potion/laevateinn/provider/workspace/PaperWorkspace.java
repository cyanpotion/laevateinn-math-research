package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** A disposable copy for one coordinator request. Even successful commands leave untrusted files. */
public final class PaperWorkspace implements AutoCloseable {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final int FILE_BYTES = 8 * 1024 * 1024;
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

    @FunctionalInterface interface Shell {
        String run(String command) throws IOException, InterruptedException;
    }

    @FunctionalInterface interface Cleanup {
        void remove() throws IOException;
    }

    public static PaperWorkspace open(Path parent, String input, String leanLock, BooleanSupplier valid)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (!valid.getAsBoolean()) throw new IOException();
        if (WINDOWS) {
            var process = WindowsResearchProcess.create(parent);
            return initialize(process.workspace(), input, leanLock, valid, command -> {
                var r = process.run(command, 120_000, OUTPUT);
                return output(r.exitCode(), r.output(), r.timedOut(), r.truncated());
            }, process::close);
        }
        var process = LinuxResearchProcess.create(parent);
        return initialize(process.workspace(), input, leanLock, valid, command -> {
            var r = process.run(command, 120_000, OUTPUT);
            return output(r.exitCode(), r.output(), r.timedOut(), r.truncated());
        }, process::close);
    }

    private static String output(int exit, String text, boolean timeout, boolean truncated) {
        return "exit=" + exit + (timeout ? " timeout" : "") + (truncated ? " truncated" : "") + "\n" + text;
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
        return new ResearchTools(List.of(
                define("read_file", "Read a UTF-8 file. Optional zero-based Unicode offset and length. "
                        + "Read request.txt for this turn's material.", "path", "offset", "length"),
                define("list_files", "List regular files in the research copy."),
                define("search_files", "Find a case-sensitive literal in lines of text in the research copy.", "literal"),
                define("apply_patch", "Apply one *** Begin Patch ... *** End Patch operation. Use *** Add File: "
                        + "or *** Update File: with a relative path and unique @@ context.", "patch"),
                define("write_file", "Create or replace a UTF-8 file in the research copy. Creates parent folders.",
                        "path", "content"),
                define("run_shell", "Run a command in the isolated research copy using "
                        + (WINDOWS ? "Windows cmd.exe" : "/bin/sh") + ". No network. Check exit status and diagnostics.",
                        "command")), this::invoke);
    }

    private void check() throws IOException {
        if (closed || !valid.getAsBoolean() || !identity.equals(RecoveryFiles.fileKey(root))) throw new IOException();
    }

    private static String field(JsonNode args, String name) throws IOException {
        if (!args.path(name).isTextual()) throw new IOException();
        return args.get(name).textValue();
    }

    private static int integer(JsonNode args, String name, int fallback) throws IOException {
        if (!args.hasNonNull(name)) return fallback;
        var value = args.get(name);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) throw new IOException();
        return value.intValue();
    }

    // Do not race a sandbox child, even if the provider issues parallel calls.
    private synchronized String invoke(String name, JsonNode args) throws IOException, InterruptedException {
        check();
        String result;
        try {
            result = switch (name) {
                case "read_file" -> slice(read(field(args, "path")), integer(args, "offset", 0),
                        integer(args, "length", OUTPUT));
                case "list_files" -> ResearchFiles.list(root);
                case "search_files" -> ResearchFiles.search(root, field(args, "literal"));
                case "apply_patch" -> {
                    String patch = field(args, "patch");
                    String path = ResearchPatch.path(patch);
                    String old;
                    try { old = read(path); }
                    catch (NoSuchFileException absent) { old = null; }
                    write(path, ResearchPatch.apply(patch, old));
                    yield "patched";
                }
                case "write_file" -> {
                    write(field(args, "path"), field(args, "content"));
                    yield "saved";
                }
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

    private static String slice(String text, int offset, int length) throws IOException {
        int total = text.codePointCount(0, text.length());
        if (offset > total || length < 1) throw new IOException();
        int start = text.offsetByCodePoints(0, offset);
        int n = Math.min(total - offset, Math.min(length, OUTPUT));
        int end = text.offsetByCodePoints(start, n);
        return text.substring(start, end) + (end < text.length() ? "\n[next offset=" + (offset + n) + "]" : "");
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
        byte[] bytes = RecoveryFiles.read(file(name, false), FILE_BYTES);
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private void write(String name, String content) throws IOException {
        if (content.length() > FILE_BYTES || !UTF_8.newEncoder().canEncode(content)) throw new IOException();
        var bytes = content.getBytes(UTF_8);
        if (bytes.length > FILE_BYTES) throw new IOException();
        Path target = file(name, true);
        Path temp = Files.createTempFile(target.getParent(), "writing-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, target, REPLACE_EXISTING, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static final String CHALLENGE = "lean/Challenge.lean";
    private static final String SOLUTION = "lean/Solution.lean";

    public synchronized void restore(ProofScratch.Draft draft) throws IOException {
        if (!draft.challenge().isEmpty()) write(CHALLENGE, draft.challenge());
        if (!draft.solution().isEmpty()) write(SOLUTION, draft.solution());
    }

    private String optional(String path) throws IOException {
        try { return read(path); }
        catch (NoSuchFileException missing) { return ""; }
    }

    public synchronized ProofScratch.Draft draft() throws IOException {
        return new ProofScratch.Draft(optional(CHALLENGE), optional(SOLUTION));
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            cleanup.remove();
        }
    }
}
