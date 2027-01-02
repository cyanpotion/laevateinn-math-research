package com.xenoamess.cyan_potion.laevateinn.storage;

import com.xenoamess.cyan_potion.laevateinn.toolcheck.DistributionTools;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Explicit project export only. Browsing a paper never starts Git. */
public final class ProjectGit {
    private static final String MASTER = ".git/refs/heads/master";
    private static final String PACKED = ".git/packed-refs";
    private static final Set<String> REQUIRED = Set.of(".git/config", ".git/HEAD", ".git/index");
    private static final Pattern LOOSE = Pattern.compile("\\.git/objects/[0-9a-f]{2}/[0-9a-f]{38}");
    private static final String PACK = "\\.git/objects/pack/pack-[0-9a-f]{40}\\.";
    private static final Pattern PAIR = Pattern.compile(PACK + "(?:pack|idx)");
    private static final Pattern CACHE = Pattern.compile(PACK + "(?:rev|bitmap|mtimes)");
    private static final Pattern BUCKET = Pattern.compile("\\.git/objects/[0-9a-f]{2}");
    private static final Set<String> DIRECTORIES = Set.of(".git/objects", ".git/objects/info", ".git/objects/pack",
            ".git/refs", ".git/refs/heads", ".git/refs/tags", ".git/logs", ".git/logs/refs",
            ".git/logs/refs/heads", ".git/info", ".git/branches", ".git/hooks");
    // These may exist in a managed repository. They are not part of the portable history.
    private static final Set<String> OMIT = Set.of(".git/COMMIT_EDITMSG", ".git/ORIG_HEAD", ".git/description",
            ".git/logs/HEAD", ".git/logs/refs/heads/master", ".git/info/exclude", ".git/info/refs",
            ".git/objects/info/commit-graph", ".git/objects/info/packs", ".git/objects/pack/multi-pack-index");
    private static final String ID = "(?!0{40})[0-9a-f]{40}";
    private static final String HEADER = "# pack-refs with: peeled fully-peeled sorted \n";
    private static final Pattern PACKED_MASTER = Pattern.compile(
            "(?:# pack-refs with:(?: peeled)?(?: fully-peeled)?(?: sorted)? ?\n)?" + ID + " refs/heads/master\n");

    private ProjectGit() {}

    /** File names only. The ZIP writer retains the empty refs directory for a packed master. */
    public static boolean include(String relative) {
        return relative != null && (REQUIRED.contains(relative) || MASTER.equals(relative) || PACKED.equals(relative)
                || LOOSE.matcher(relative).matches() || PAIR.matcher(relative).matches());
    }

    /** Require an independent, settled, single-branch paper with an index matching its published tree. */
    public static void validate(Path paper) throws IOException {
        Path root = paper.toAbsolutePath();
        Path git = root.resolve(".git");
        require(RecoveryFiles.inspect(git).attributes().isDirectory()
                && git.toRealPath().getFileName().toString().equals(".git"));
        Set<String> controls = new HashSet<>(), pairs = new HashSet<>();
        scan(root, ".git", controls, pairs);
        require(pairs.isEmpty() && controls.containsAll(REQUIRED)
                && (controls.contains(MASTER) || controls.contains(PACKED)));
        require(RecoveryFiles.matches(git.resolve("config"), PaperGit.CONFIG.getBytes(UTF_8)));
        require(RecoveryFiles.matches(git.resolve("HEAD"), "ref: refs/heads/master\n".getBytes(US_ASCII)));
        if (controls.contains(MASTER)) {
            require(new String(RecoveryFiles.read(root.resolve(MASTER), 41), US_ASCII).matches(ID + "\n"));
        }
        if (controls.contains(PACKED)) {
            int maximum = HEADER.length() + 40 + " refs/heads/master\n".length();
            String refs = new String(RecoveryFiles.read(root.resolve(PACKED), maximum), US_ASCII);
            require(PACKED_MASTER.matcher(refs).matches());
        }

        // Do not refresh the index or touch the work tree. Also exclude hidden index entries, gitlinks,
        // and unreachable objects which could otherwise carry a discarded draft in a valid object bucket.
        verify(root, "ls-files", "--stage", "-v", "--");
        verify(root, "diff", "--cached", "--quiet", "--no-ext-diff", "--no-textconv", "HEAD", "--");
        verify(root, "fsck", "--full", "--strict", "--no-reflogs", "--unreachable", "--no-progress");
    }

    // Reject any unrecognised control path before invoking Git, including operation markers, shared
    // indexes, alternate object stores, config includes, hooks and symbolic refs in other namespaces.
    private static void scan(Path root, String relative, Set<String> controls, Set<String> pairs) throws IOException {
        try (var scan = new PaperStore.DirectoryScan(root, relative);
             var children = Files.newDirectoryStream(scan.directory())) {
            for (Path child : children) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                String name = relative + "/" + child.getFileName();
                var attributes = RecoveryFiles.inspect(child).attributes();
                if (attributes.isDirectory()) {
                    require(DIRECTORIES.contains(name) || BUCKET.matcher(name).matches());
                    scan(root, name, controls, pairs);
                } else if (PAIR.matcher(name).matches()) {
                    String base = name.substring(0, name.lastIndexOf('.'));
                    if (!pairs.add(base)) pairs.remove(base);
                } else if (REQUIRED.contains(name) || MASTER.equals(name) || PACKED.equals(name)) {
                    require(controls.add(name));
                } else {
                    require(LOOSE.matcher(name).matches() || OMIT.contains(name) || CACHE.matcher(name).matches());
                }
            }
        } catch (DirectoryIteratorException failed) {
            throw failed.getCause();
        }
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("请核对论文的本地 Git 配置、主分支和历史文件，确认没有外部依赖或未完成的操作。");
    }

    private static void verify(Path root, String... args) throws IOException {
        var command = new ArrayList<>(List.of(DistributionTools.git(), "--no-optional-locks", "--no-replace-objects",
                "--git-dir=.git", "--work-tree=.", "-c", "core.longpaths=true", "-c", "core.hooksPath=/dev/null",
                "-c", "core.fsmonitor=false", "-c", "gc.auto=0", "-c", "core.attributesFile=/dev/null",
                "-c", "core.excludesFile=/dev/null"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.remove("LAEVATEINN_REALTIME_API_KEY");
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_ATTR_NOSYSTEM", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_NO_LAZY_FETCH", "1");
        env.put("GIT_ALLOW_PROTOCOL", "");
        Process process = builder.start();
        // Drain without retaining file names or passing diagnostics from private history to the UI.
        var output = new FutureTask<>(() -> {
            try (var lines = process.inputReader(UTF_8)) {
                boolean valid = true;
                for (String line; (line = lines.readLine()) != null;) {
                    if (!args[0].equals("ls-files") || !line.startsWith("H 100644 ")) valid = false;
                }
                return valid;
            }
        });
        try {
            process.getOutputStream().close();
            Thread.startVirtualThread(output);
            if (process.waitFor() != 0 || !output.get()) {
                throw new IOException("论文 Git 历史或索引无法完整导出，请先核对本机提交和暂存区。");
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (ExecutionException failed) {
            throw new IOException("读取论文 Git 核对结果失败。", failed.getCause());
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            output.cancel(true);
        }
    }
}
