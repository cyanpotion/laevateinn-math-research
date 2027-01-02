package com.xenoamess.cyan_potion.laevateinn.storage;

import com.xenoamess.cyan_potion.laevateinn.toolcheck.DistributionTools;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Only local history owned by the desk may be updated. Opening a book never invokes Git. */
final class PaperGit {
    static final String CONFIG = """
            [core]
            \trepositoryformatversion = 0
            \tbare = false
            \tfilemode = false
            \tlogallrefupdates = true
            \tautocrlf = false
            """;
    private final Path root;

    PaperGit(Path root) {
        this.root = root;
    }

    // Only for a freshly created empty directory.
    void init() throws IOException {
        run(List.of("init", "--quiet", "--template=", "--initial-branch=master"));
        Files.writeString(root.resolve(".git/config"), CONFIG);
    }

    private void verifyRepository() throws IOException {
        // Git can write to any loose object bucket. Check each one and recheck the original
        // directories before handing control to Git, even when no loose objects exist yet.
        try (var scan = new PaperStore.DirectoryScan(root, ".git/objects");
             var objects = Files.newDirectoryStream(scan.directory())) {
            verifyMetadata();
            for (Path child : objects) scan.check(child);
        } catch (java.nio.file.DirectoryIteratorException failure) {
            throw failure.getCause();
        }
    }

    private void verifyMetadata() throws IOException {
        for (String name : List.of("config", "HEAD", "index", "refs/heads/master", "logs/HEAD",
                "logs/refs/heads/master", "objects/info/alternates", "objects/pack", "commondir")) {
            PaperStore.inside(root, ".git/" + name);
        }
        for (String marker : List.of("index.lock", "MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD",
                "rebase-apply", "rebase-merge", "sequencer")) {
            if (Files.exists(root.resolve(".git/" + marker), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("本地 Git 尚有未完成的操作，请先核对 " + marker);
            }
        }
        if (Files.exists(root.resolve(".git/commondir"))
                || Files.exists(root.resolve(".git/objects/info/alternates"))
                || Files.size(root.resolve(".git/config")) != CONFIG.length()
                || !CONFIG.equals(Files.readString(root.resolve(".git/config")))
                || !"ref: refs/heads/master\n".equals(Files.readString(root.resolve(".git/HEAD")))) {
            throw new IOException("论文仓库配置或当前分支已变更，暂停写入");
        }
    }

    void checkClean(List<String> paths) throws IOException {
        verifyRepository();
        // Literal Git pathspecs are case-sensitive even when two spellings address the same file.
        // Check existing parents too, before creating a new entry under a differently cased name.
        for (String path : paths) {
            Path existing = PaperStore.inside(root, path);
            while (!existing.equals(root) && Files.notExists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
            }
            if (!root.relativize(existing).toString().equals(root.relativize(existing.toRealPath()).toString())) {
                throw new IOException("目标路径与磁盘上的文件名大小写不符，请先核对");
            }
        }
        Result staged = run(List.of("diff", "--cached", "--name-only", "--"));
        if (!staged.output.isEmpty()) {
            throw new IOException("论文有已暂存的改动，请先处理暂存区");
        }
        staged.requireNoWarnings();
        // Git status can omit locally edited files marked assume-unchanged or skip-worktree.
        // A missing archive must not turn a read-only import into an editable workspace.
        // A clean staging area means the index also records the committed history marker.
        var tracked = new ArrayList<>(List.of("ls-files", "-v", "--"));
        tracked.add(PaperStore.HISTORY_INDEX);
        tracked.addAll(paths);
        var index = new IndexScan();
        run(tracked, index).requireNoWarnings();
        if (index.hidden) {
            throw new IOException("Git 可能隐藏了目标文件的本机修改，请先核对索引标记和工作副本");
        }
        if (index.history
                && !Files.isRegularFile(root.resolve(PaperStore.HISTORY_INDEX), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("旧项目历史清单缺失，请先恢复只读副本");
        }
        var status = new ArrayList<>(List.of("status", "--porcelain", "--ignored", "-uall", "--"));
        status.addAll(paths);
        Result changes = run(status);
        if (!changes.output.isEmpty()) {
            throw new IOException("目标文件有外部修改，请先核对磁盘上的版本");
        }
        // Git may warn on stderr when -uall scans a new nested path. Only tolerate that when
        // every parent is demonstrably absent. Tracked deletions still appear on stdout above.
        if (!changes.warnings.isEmpty()) {
            for (String path : paths) {
                Path parent = PaperStore.inside(root, path).getParent();
                if (!Files.notExists(parent, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    changes.requireNoWarnings();
                }
            }
        }
    }

    void commit(String message, List<String> paths) throws IOException {
        try {
            verifyRepository();
            var add = new ArrayList<>(List.of("add", "--"));
            add.addAll(paths);
            run(add);
            var commit = new ArrayList<>(List.of("commit", "--quiet", "--only", "-m", message, "--"));
            commit.addAll(paths);
            run(commit);
        } catch (IOException failure) {
            throw new IOException("已保留论文文件，尚未记入本地历史。" + failure.getMessage(), failure);
        }
    }

    private record Result(String output, String warnings) {
        void requireNoWarnings() throws IOException {
            if (!warnings.isEmpty()) throw new IOException("无法确认论文仓库状态 " + warnings.strip());
        }
    }

    // The diagnostic prefix may split a flag or filename. Scan whole records from the same
    // process and publish only these two facts when the stdout task finishes.
    private static final class IndexScan {
        private boolean hidden;
        private boolean history;

        void read(byte[] prefix, InputStream rest) throws IOException {
            var full = new SequenceInputStream(new ByteArrayInputStream(prefix), rest);
            try (var lines = new BufferedReader(new InputStreamReader(full, StandardCharsets.UTF_8))) {
                for (String line; (line = lines.readLine()) != null;) {
                    if (!line.startsWith("H ")) hidden = true;
                    if (line.equals("H " + PaperStore.HISTORY_INDEX)) history = true;
                }
            }
        }
    }

    // Both pipes must drain while Git runs, even on a single-core machine.
    private static FutureTask<String> readLog(InputStream input, IndexScan index) {
        var task = new FutureTask<String>(() -> {
            try (input) {
                byte[] prefix = input.readNBytes(4096);
                if (index == null) input.transferTo(OutputStream.nullOutputStream());
                else index.read(prefix, input);
                return new String(prefix, StandardCharsets.UTF_8);
            }
        });
        Thread.ofPlatform().daemon().name("paper-git-output").start(task);
        return task;
    }

    private Result run(List<String> args) throws IOException {
        return run(args, null);
    }

    private Result run(List<String> args, IndexScan index) throws IOException {
        // Hashed evidence paths can exceed MAX_PATH. Keep long-path support local to this process.
        var command = new ArrayList<>(List.of(DistributionTools.git(), "--literal-pathspecs", "--git-dir=.git", "--work-tree=.",
                "-c", "core.longpaths=true",
                "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", "-c", "gc.auto=0",
                "-c", "core.attributesFile=/dev/null", "-c", "core.excludesFile=/dev/null"));
        command.addAll(args);
        var builder = new ProcessBuilder(command).directory(root.toFile());
        Map<String, String> env = builder.environment();
        env.remove("LAEVATEINN_REALTIME_API_KEY");
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_ATTR_NOSYSTEM", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        for (String role : List.of("AUTHOR", "COMMITTER")) {
            env.put("GIT_" + role + "_NAME", "Research Desk");
            env.put("GIT_" + role + "_EMAIL", "desk@example.invalid");
        }
        // A Windows lock on a redirected output file must never turn a completed commit into a failed save.
        Process process = builder.start();
        var output = readLog(process.getInputStream(), index);
        var errors = readLog(process.getErrorStream(), null);
        try {
            process.getOutputStream().close();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                throw new IOException("论文 Git 操作超时");
            }
            String diagnostics = errors.get(2, TimeUnit.SECONDS);
            if (process.exitValue() != 0) {
                String detail = diagnostics.isBlank() ? output.get(2, TimeUnit.SECONDS) : diagnostics;
                throw new IOException("本地 Git 操作失败 " + detail.strip());
            }
            return new Result(output.get(2, TimeUnit.SECONDS), diagnostics);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("本地 Git 操作已中断", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            String message = process.exitValue() == 0 ? "未能读取本地 Git 操作结果" : "本地 Git 操作失败";
            throw new IOException(message, failure);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            output.cancel(true);
            errors.cancel(true);
        }
    }
}
