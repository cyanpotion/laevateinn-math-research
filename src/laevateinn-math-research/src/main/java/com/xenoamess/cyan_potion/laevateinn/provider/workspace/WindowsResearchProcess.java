package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.formalization.DeclarationNames;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import static java.lang.foreign.MemorySegment.NULL;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Windows Job runner for a persistent author directory or a disposable AppContainer. */
final class WindowsResearchProcess implements AutoCloseable {
    private static final int JOB_PROCESS_LIMIT = 64;
    private static final String ERROR = "无法建立或安全回收 Windows 研究隔离环境。";
    private static final String TOO_LONG = "Windows 命令行过长。请用符号文件导出，或缩短临时目录路径。";
    private static final Set<List<String>> VERIFIER = Set.of(
            List.of("lean.exe", "--version"), List.of("lake.exe", "--version"),
            List.of("lean.exe", "Audit.lean"),
            List.of("lean.exe", "-o", "Challenge.olean", "Challenge.lean"),
            List.of("lean.exe", "-o", "Solution.olean", "Solution.lean"),
            List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson"),
            List.of("lean.exe", "--plugin=tools/bin/libLake_shared.dll=initialize_Lake", "--run", "Driver.lean"),
            List.of("lake.exe", "comparator", "--json", "--challenge-from-export", "Challenge.ndjson",
                    "--solution-from-export", "Solution.ndjson", "--inadvisably-no-sandbox"));
    private enum Use { SHELL, VERIFIER }
    private Use use;
    private Session active;
    private final Path workspace;
    private final String app;
    private final List<String> networkEnvironment;
    private final String authorEnvironment;
    private Object key;
    private volatile boolean closed;
    private boolean registered;

    record Result(int exitCode, String output, boolean timedOut, boolean truncated, String stderr) {
        @Override public String toString() { return "Research process result"; }
    }

    private WindowsResearchProcess(Path workspace, String app, List<String> networkEnvironment, String authorEnvironment) {
        this.networkEnvironment = networkEnvironment;
        this.authorEnvironment = authorEnvironment;
        this.workspace = workspace;
        this.app = app;
    }

    /** The caller owns this directory and supplies the complete, filtered child environment. */
    static WindowsResearchProcess author(Path root, Map<String, String> env) throws IOException {
        if (java.io.File.separatorChar != '\\' || ADDRESS.byteSize() != 8 || env == null) throw new IOException(ERROR);
        var entry = RecoveryFiles.inspect(root);
        if (!entry.attributes().isDirectory()) throw new IOException(ERROR);
        var sorted = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (var variable : env.entrySet()) {
            String name = variable.getKey(), value = variable.getValue();
            if (name == null || name.isEmpty() || name.indexOf('=') >= 0 || name.indexOf('\0') >= 0
                    || value == null || value.indexOf('\0') >= 0 || sorted.put(name, value) != null)
                throw new IOException(ERROR);
        }
        // CreateProcessW needs a sorted, double-NUL-terminated block. wide() adds the final NUL.
        var block = new StringBuilder();
        sorted.forEach((name, value) -> block.append(name).append('=').append(value).append('\0'));
        if (block.isEmpty()) block.append('\0');
        var work = new WindowsResearchProcess(root, null, null, block.toString());
        work.key = entry.key();
        return work;
    }

    static WindowsResearchProcess create(Path parent) throws IOException {
        return create(parent, null);
    }

    static WindowsResearchProcess create(Path parent, NetworkProxy proxy) throws IOException {
        var environment = proxy == null ? null : ResearchNetwork.environment(proxy);
        if (java.io.File.separatorChar != '\\' || ADDRESS.byteSize() != 8) throw new IOException(ERROR);
        var before = RecoveryFiles.inspect(parent);
        if (!before.attributes().isDirectory()) throw new IOException(ERROR);
        var app = "research." + UUID.randomUUID();
        var work = new WindowsResearchProcess(parent.resolve(app), app, environment, null);
        try (var arena = Arena.ofConfined()) {
            // A derived SID alone cannot launch a process. Never attach to an existing profile.
            var id = arena.allocateFrom(app, UTF_16LE);
            var created = arena.allocate(ADDRESS);
            var name = arena.allocate(ADDRESS);
            var descriptor = arena.allocate(ADDRESS);
            if (number(Native.PROFILE, id, id, id, NULL, 0, created) != 0) throw new IOException(ERROR);
            work.registered = true;
            var sid = created.get(ADDRESS, 0);
            try {
                check(Native.SID_TEXT, sid, name);
                String identity = sidText(name.get(ADDRESS, 0));
                // Protect the new root at creation. Children inherit Modify rights and the low label.
                String sddl = "D:P(A;OICI;FA;;;OW)(A;;0x1201bf;;;" + identity
                        + ")(A;OICIIO;0x1301bf;;;" + identity + ")S:(ML;OICI;NW;;;LW)";
                check(Native.SDDL, arena.allocateFrom(sddl, UTF_16LE), 1, descriptor, NULL);
                var security = security(arena, descriptor.get(ADDRESS, 0), 0);
                check(Native.MKDIR, arena.allocateFrom(work.workspace.toString(), UTF_16LE), security);
                if (!before.key().equals(RecoveryFiles.fileKey(parent))) throw new IOException(ERROR);
                work.key = RecoveryFiles.fileKey(work.workspace);
                // Windows rebases the child's TEMP below LOCALAPPDATA for the package.
                Files.createDirectories(work.workspace.resolve("Packages").resolve(app).resolve("AC/Temp"));
                return work;
            } finally {
                call(Native.FREE_SID, sid);
                call(Native.FREE, name.get(ADDRESS, 0));
                call(Native.FREE, descriptor.get(ADDRESS, 0));
            }
        } catch (IOException | RuntimeException | Error failure) {
            if (work.registered) work.close();
            if (!(failure instanceof LinkageError)) throw failure;
            throw new IOException(ERROR);
        }
    }

    @SuppressWarnings("restricted")
    private static String sidText(MemorySegment sid) throws IOException {
        int length = number(Native.LENGTH, sid);
        if (length <= 0 || length > 256) throw new IOException(ERROR);
        return sid.reinterpret(2L * (length + 1)).getString(0, UTF_16LE);
    }

    private static MemorySegment security(Arena arena, MemorySegment descriptor, int inherit) {
        var sa = arena.allocate(24, 8);
        sa.set(JAVA_INT, 0, 24);
        sa.set(ADDRESS, 8, descriptor);
        sa.set(JAVA_INT, 16, inherit);
        return sa;
    }

    private MemorySegment sid(Arena arena) throws IOException {
        var sid = arena.allocate(ADDRESS);
        if (number(Native.DERIVE, arena.allocateFrom(app, UTF_16LE), sid) != 0)
            throw new IOException(ERROR);
        return sid.get(ADDRESS, 0);
    }

    Path workspace() { return workspace; }

    synchronized Result run(String command, int timeoutMillis, int maxOutputBytes)
            throws IOException, InterruptedException {
        if (authorEnvironment != null) throw new IOException(ERROR);
        reserve(Use.SHELL, timeoutMillis, maxOutputBytes);
        return invokeShell(command, timeoutMillis, maxOutputBytes, null);
    }

    private Result invokeShell(String command, int timeoutMillis, int maxOutputBytes, Session session)
            throws IOException, InterruptedException {
        try (var script = CommandScript.windows(workspace, command)) {
            return invoke(Native.SYSTEM.resolve("cmd.exe"), "/d /s /c \"" + script.invocation() + "\"",
                    false, timeoutMillis, maxOutputBytes, session);
        }
    }

    synchronized Session start(String command, int timeoutMillis, int maxOutputBytes, BooleanSupplier valid)
            throws IOException, InterruptedException {
        if (command == null || command.isBlank() || command.indexOf('\0') >= 0) throw new IOException(ERROR);
        var session = new Session(command, timeoutMillis, maxOutputBytes, valid);
        session.authorize();
        reserve(Use.SHELL, timeoutMillis, maxOutputBytes);
        session.worker.start();
        active = session;
        return session;
    }

    // Trusted replay only. No verifier may use a workspace that has ever hosted a shell.
    synchronized Result runVerifier(List<String> argv, int timeoutMillis, int maxOutputBytes)
            throws IOException, InterruptedException {
        return replay(argv, false, timeoutMillis, maxOutputBytes);
    }

    synchronized Result runExporter(List<String> argv, int timeoutMillis, int maxOutputBytes)
            throws IOException, InterruptedException {
        return replay(argv, true, timeoutMillis, maxOutputBytes);
    }

    private Result replay(List<String> argv, boolean export, int timeoutMillis, int maxOutputBytes)
            throws IOException, InterruptedException {
        if (closed || use == Use.SHELL || networkEnvironment != null || authorEnvironment != null)
            throw new IOException(ERROR);
        var command = verification(workspace, argv, export);
        if (!RecoveryFiles.inspect(command.executable()).attributes().isRegularFile()) throw new IOException(ERROR);
        return execute(Use.VERIFIER, command.executable(), command.arguments(), export, timeoutMillis, maxOutputBytes);
    }

    record Verification(Path executable, String arguments) {
        @Override public String toString() { return "Windows verification command"; }
    }

    static Verification verification(Path workspace, List<String> argv, boolean export) throws IOException {
        if (argv == null || argv.isEmpty()) throw new IOException(ERROR);
        try {
            argv = List.copyOf(argv);
        } catch (NullPointerException invalid) {
            throw new IOException(ERROR);
        }
        boolean driver = argv.equals(WindowsLeanExporter.command("Challenge"))
                || argv.equals(WindowsLeanExporter.command("Solution"));
        if (export && !driver) {
            if (argv.size() < 4 || !argv.getFirst().equals("leanexport.exe")
                    || !Set.of("Challenge", "Solution").contains(argv.get(1)) || !argv.get(2).equals("--"))
                throw new IOException(ERROR);
            for (String symbol : argv.subList(3, argv.size()))
                if (!DeclarationNames.symbol(symbol)) throw new IOException(ERROR);
        } else if (!export && !VERIFIER.contains(argv)) throw new IOException(ERROR);
        var executable = workspace.resolve("tools/bin").resolve(argv.getFirst());
        // All following arguments are exact literals or dotted identifiers. No shell or PATH lookup.
        // CreateProcessW limits the complete UTF-16 line, including terminator, to 32767 code units.
        long units = executable.toString().length() + 3L;
        for (String argument : argv.subList(1, argv.size())) {
            units += 1L + argument.length();
            if (units > 32767) throw new IOException(TOO_LONG);
        }
        var arguments = String.join(" ", argv.subList(1, argv.size()));
        // In an AppContainer Lean's realPath can leave a relative source name unresolved.
        if (argv.get(1).equals("-o"))
            arguments = "-o " + argv.get(2) + " \"" + workspace.resolve(argv.getLast()) + "\"";
        if (executable.toString().length() + arguments.length() + 4L > 32767) throw new IOException(TOO_LONG);
        return new Verification(executable, arguments);
    }

    private Result execute(Use requested, Path executable, String arguments, boolean export, int timeoutMillis,
                           int maxOutputBytes) throws IOException, InterruptedException {
        reserve(requested, timeoutMillis, maxOutputBytes);
        return invoke(executable, arguments, export, timeoutMillis, maxOutputBytes, null);
    }

    private void reserve(Use requested, int timeoutMillis, int maxOutputBytes)
            throws IOException, InterruptedException {
        if (closed || active != null || use != null && use != requested || maxOutputBytes < 0
                || timeoutMillis < 0 || timeoutMillis == 0 && requested == Use.SHELL && authorEnvironment == null
                || !key.equals(RecoveryFiles.fileKey(workspace))) throw new IOException(ERROR);
        use = requested;
        if (Thread.interrupted()) throw new InterruptedException();
    }

    private Result invoke(Path executable, String arguments, boolean export, int timeoutMillis, int maxOutputBytes,
                          Session session) throws IOException, InterruptedException {
        try (var arena = Arena.ofConfined()) {
            var sid = authorEnvironment == null ? sid(arena) : NULL;
            try (var child = new Child(arena, export, session)) {
                child.launch(sid, executable, arguments);
                return child.collect(timeoutMillis, maxOutputBytes);
            } finally {
                if (sid != NULL) call(Native.FREE_SID, sid);
            }
        }
    }

    // Grow once per power of two, without materializing an additional full-sized byte array or
    // char array for a large NDJSON export. Only diagnostics may be truncated or use the OEM page.
    static final class Capture {
        private final int limit;
        private final boolean strict;
        private byte[] buffer;
        private int size;
        private boolean truncated;

        Capture(int limit, boolean strict) throws IOException {
            if (limit < 0) throw new IOException(ERROR);
            // Recheck available heap after staging the modules. Strict exports must fit both
            // the caller's budget and this one, including the full UTF-8 conversion.
            this.limit = strict ? Math.min(limit, Formalization.readBudget()) : limit;
            this.strict = strict;
            buffer = new byte[Math.min(8192, this.limit)];
        }

        void append(MemorySegment source, int length) throws IOException {
            int kept = Math.min(limit - size, length);
            if (kept < length) {
                if (strict) throw new IOException(ERROR);
                truncated = true;
            }
            if (size + kept > buffer.length) {
                int capacity = (int) Math.min(limit, Math.max(size + kept, 2L * buffer.length));
                buffer = Arrays.copyOf(buffer, capacity);
            }
            MemorySegment.copy(source, JAVA_BYTE, 0, buffer, size, kept);
            size += kept;
        }

        String decode() throws IOException {
            var input = ByteBuffer.wrap(buffer, 0, size);
            if (strict) {
                var decoder = UTF_8.newDecoder();
                var block = CharBuffer.allocate(8192);
                while (true) {
                    var status = decoder.decode(input, block.clear(), true);
                    if (status.isError()) throw new IOException(ERROR);
                    if (!status.isOverflow()) break;
                }
                return new String(buffer, 0, size, UTF_8);
            }
            try {
                return UTF_8.newDecoder().decode(input).toString();
            } catch (CharacterCodingException malformed) {
                return new String(buffer, 0, size, Charset.forName("cp" + number(Native.OEM), UTF_8));
            }
        }
    }

    // The collector owns the job and all confined native state. Only the pipe's write end
    // changes owners, so a child that never consumes input cannot stall cancellation.
    final class Session implements WorkspaceSession {
        private final BooleanSupplier valid;
        private final long timeoutNanos;
        private final Thread worker;
        private final WorkspaceInput input = new WorkspaceInput();
        private final Capture output;
        private final CommandPipe stream;
        private FutureTask<Void> checking;
        private int cursor;
        private Charset charset = UTF_8;
        private Result result;
        private volatile boolean cancelled, completed, writeFailed;
        private boolean cleanupFailed;

        private Session(String arguments, int timeoutMillis, int maxOutputBytes, BooleanSupplier valid)
                throws IOException {
            this.valid = valid;
            timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            output = new Capture(maxOutputBytes, false);
            stream = authorEnvironment != null && maxOutputBytes == CommandPipe.STREAM
                    ? new CommandPipe(Charset.forName("cp" + number(Native.OEM), UTF_8)) : null;
            worker = Thread.ofPlatform().name("research-job").daemon().unstarted(() -> {
                Result exit = null;
                try {
                    exit = invokeShell(arguments, timeoutMillis, maxOutputBytes, this);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException | RuntimeException failure) {
                    // Only a fully reclaimed job may publish its exit status.
                } finally {
                    input.clear();
                    synchronized (this) {
                        result = exit;
                        completed = true;
                        notifyAll();
                    }
                }
            });
        }

        private void authorize() throws IOException {
            try {
                if (closed || cancelled) throw new IOException(ERROR);
                if (!valid.getAsBoolean() || !key.equals(RecoveryFiles.fileKey(workspace)) || closed || cancelled)
                    throw new IOException(ERROR);
            } catch (RuntimeException denied) {
                throw new IOException(ERROR);
            }
        }

        // The grant may consult files. A blocked check must never keep a job alive past
        // cancellation or its deadline. No native handle is passed to the checking thread.
        private void recheck(long remaining) throws IOException, InterruptedException {
            var check = new FutureTask<Void>(() -> { authorize(); return null; });
            synchronized (this) {
                if (cancelled) throw new IOException(ERROR);
                checking = check;
            }
            try {
                Thread.startVirtualThread(check);
                if (remaining == 0) check.get(); // close() still cancels a blocked grant check.
                else check.get(remaining, TimeUnit.NANOSECONDS);
            } catch (TimeoutException | ExecutionException | CancellationException denied) {
                throw new IOException(ERROR);
            } finally {
                check.cancel(true);
                synchronized (this) { checking = null; }
            }
        }

        @Override public void write(String text) throws IOException {
            send(text, false);
        }

        @Override public void endInput() throws IOException {
            send(null, true);
        }

        private void send(String text, boolean end) throws IOException {
            try {
                authorize();
                if (Thread.currentThread().isInterrupted() || !end && (completed || writeFailed))
                    throw new IOException(ERROR);
                if (end) input.endInput();
                else input.write(text);
            } catch (IOException failure) {
                abort(failure);
                throw failure;
            }
        }

        private synchronized void append(MemorySegment bytes, int length) throws IOException {
            if (output.truncated) return;
            if (stream == null) output.append(bytes, length);
            else stream.append(bytes.asSlice(0, length).asByteBuffer());
            notifyAll();
        }

        // Leave an incomplete multibyte character in the buffer until the next read or EOF.
        private String next() throws IOException {
            if (stream != null) return stream.take(completed);
            if (cursor == output.size) return "";
            var bytes = ByteBuffer.wrap(output.buffer, cursor, output.size - cursor);
            var chars = CharBuffer.allocate(bytes.remaining());
            var status = charset.newDecoder().decode(bytes, chars, completed || output.truncated);
            if (status.isError()) {
                charset = Charset.forName("cp" + number(Native.OEM), UTF_8);
                charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        .decode(bytes.position(cursor), chars.clear(), completed || output.truncated);
            }
            cursor = bytes.position();
            return chars.flip().toString();
        }

        @Override public Update read(int waitMillis) throws IOException, InterruptedException {
            try {
                if (Thread.interrupted()) throw new InterruptedException();
                if (waitMillis < 0) throw new IOException(ERROR);
                authorize();
                Update update = await(waitMillis);
                authorize();
                if (Thread.interrupted()) throw new InterruptedException();
                return update;
            } catch (IOException | InterruptedException failure) {
                abort(failure);
                throw failure;
            }
        }

        private synchronized Update await(int waitMillis) throws IOException, InterruptedException {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
            for (;;) {
                if (cancelled || completed && result == null) throw new IOException(ERROR);
                String text = next();
                if (completed && (stream == null || stream.empty()))
                    return new Update(text, result.exitCode(), result.timedOut(), output.truncated);
                long left = until - System.nanoTime();
                if (!text.isEmpty() || left <= 0) return new Update(text, null, false, output.truncated);
                TimeUnit.NANOSECONDS.timedWait(this, left);
            }
        }

        @Override public boolean done() { return completed; }

        private void abort(Exception failure) {
            try {
                close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
        }

        @Override public void close() throws IOException {
            synchronized (this) {
                cancelled = true;
                if (checking != null) checking.cancel(true);
                notifyAll();
            }
            input.clear();
            if (!stopped(worker, 6000)) throw new IOException(ERROR);
            if (stream != null) stream.close();
            if (cleanupFailed) throw new IOException(ERROR);
            synchronized (WindowsResearchProcess.this) {
                if (active == this) active = null;
            }
        }
    }

    private static boolean stopped(Thread worker, int timeoutMillis) {
        boolean restore = false;
        try {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (worker.isAlive()) {
                long left = until - System.nanoTime();
                if (left <= 0) return false;
                try {
                    TimeUnit.NANOSECONDS.timedJoin(worker, left);
                } catch (InterruptedException interrupted) {
                    restore = true; // Preserve cancellation, but finish reclaiming the job first.
                }
            }
            return true;
        } finally {
            if (restore) Thread.currentThread().interrupt();
        }
    }

    @FunctionalInterface
    interface ProcessListQuery {
        void read(MemorySegment ids) throws IOException;
    }

    static long[] readJobProcessIds(Arena arena, ProcessListQuery query) throws IOException {
        // JOBOBJECT_BASIC_PROCESS_ID_LIST contains two DWORDs followed by ULONG_PTRs.
        // The buffer already fits the active-process limit set at launch. A shell can be
        // exiting during enumeration. Requery the list only, never repeat the command.
        var ids = arena.allocate(8L + JOB_PROCESS_LIMIT * 8L, 8);
        for (int attempt = 0; attempt < 6; attempt++) {
            if (attempt > 0) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L << (attempt - 1));
            query.read(ids);
            int assigned = ids.get(JAVA_INT, 0);
            int returned = ids.get(JAVA_INT, 4);
            if (assigned < 0 || assigned > JOB_PROCESS_LIMIT || returned < 0 || returned > JOB_PROCESS_LIMIT)
                throw new IOException(ERROR);
            if (returned == assigned) return ids.asSlice(8, returned * 8L).toArray(JAVA_LONG);
        }
        throw new IOException(ERROR);
    }

    private final class Child implements AutoCloseable {
        private final Arena arena;
        private MemorySegment job = NULL, read = NULL, write = NULL, input = NULL, process = NULL, thread = NULL;
        private MemorySegment errorRead = NULL, errorWrite = NULL;
        private int rootPid;
        private final MemorySegment bytes, count;
        private final boolean export;
        private final boolean split = use == Use.VERIFIER;
        private boolean finished;
        private final Session session;
        private MemorySegment push = NULL;
        private Thread writer;

        Child(Arena arena, boolean export, Session session) {
            this.session = session;
            this.export = export;
            this.arena = arena;
            bytes = arena.allocate(export ? 256 * 1024 : 8192, 8);
            count = arena.allocate(JAVA_INT);
        }

        void launch(MemorySegment sid, Path executable, String arguments) throws IOException, InterruptedException {
            job = handle(Native.JOB, NULL, NULL);
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION, kill descendants when the last job handle closes.
            var limits = arena.allocate(144, 8);
            limits.set(JAVA_INT, 16, 0x2000 | 8); // KILL_ON_JOB_CLOSE | ACTIVE_PROCESS
            limits.set(JAVA_INT, 40, JOB_PROCESS_LIMIT);
            check(Native.LIMITS, job, 9, limits, 144);
            // Keep window handles, the clipboard, global atoms and desktop settings out of the job.
            check(Native.LIMITS, job, 4, arena.allocateFrom(JAVA_INT, 0xff), 4);
            var sa = security(arena, NULL, 1);
            var r = arena.allocate(ADDRESS);
            var w = arena.allocate(ADDRESS);
            check(Native.PIPE, r, w, sa, (int) bytes.byteSize());
            read = r.get(ADDRESS, 0);
            write = w.get(ADDRESS, 0);
            check(Native.HANDLE_FLAGS, read, 1, 0);
            if (session == null) {
                input = handle(Native.OPEN, wide("NUL"), 0x80000000, 3, sa, 3, 0, NULL);
            } else {
                check(Native.PIPE, r, w, sa, 8192);
                input = r.get(ADDRESS, 0);
                push = w.get(ADDRESS, 0);
                check(Native.HANDLE_FLAGS, push, 1, 0);
            }
            if (split) {
                check(Native.PIPE, r, w, sa, 8192);
                errorRead = r.get(ADDRESS, 0);
                errorWrite = w.get(ADDRESS, 0);
                check(Native.HANDLE_FLAGS, errorRead, 1, 0);
            }
            var internet = use == Use.SHELL && networkEnvironment != null ? internetClient() : NULL;
            // Author commands retain the calling process token. Both modes inherit only the listed handles.
            int attributeCount = authorEnvironment == null ? 3 : 2;
            var size = arena.allocate(JAVA_LONG);
            number(Native.INIT, NULL, attributeCount, 0, size);
            var attributes = arena.allocate(size.get(JAVA_LONG, 0), 8);
            check(Native.INIT, attributes, attributeCount, 0, size);
            try {
                if (authorEnvironment == null) capabilities(attributes, sid, internet);
                attribute(attributes, 13, arena.allocateFrom(ADDRESS, job));
                var handles = arena.allocate(split ? 24 : 16, 8);
                handles.set(ADDRESS, 0, input);
                handles.set(ADDRESS, 8, write);
                if (split) handles.set(ADDRESS, 16, errorWrite);
                attribute(attributes, 2, handles);
                // STARTUPINFOEXW and PROCESS_INFORMATION, Win64 ABI. Whitelist only NUL and our pipes.
                var startup = arena.allocate(112, 8);
                startup.set(JAVA_INT, 0, 112);
                startup.set(JAVA_INT, 60, 0x100);
                startup.set(ADDRESS, 80, input);
                startup.set(ADDRESS, 88, write);
                startup.set(ADDRESS, 96, split ? errorWrite : write);
                startup.set(ADDRESS, 104, attributes);
                var info = arena.allocate(24, 8);
                String line = "\"" + executable + "\" " + arguments;
                String env = authorEnvironment != null ? authorEnvironment : "APPDATA=" + workspace + "\0"
                        + (use == Use.SHELL ? "COMSPEC=" + executable + "\0" : "")
                        + "HOME=" + workspace + "\0"
                        + (internet == NULL || networkEnvironment.isEmpty() ? "" : String.join("\0", networkEnvironment) + "\0")
                        + (use == Use.VERIFIER
                        ? "LEAN_PATH=.\0LEAN_SYSROOT=" + workspace.resolve("tools") + "\0" : "")
                        + "LOCALAPPDATA=" + workspace + "\0PATH=" + (use == Use.SHELL ? Native.SYSTEM + ";" : "")
                        + workspace.resolve("tools/bin") + "\0SystemRoot=" + Native.SYSTEM.getParent()
                        + "\0TEMP=" + workspace + "\0TMP=" + workspace + "\0TMPDIR=" + workspace
                        + "\0USERPROFILE=" + workspace + "\0";
                // CREATE_NO_WINDOW | EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT | CREATE_SUSPENDED
                check(Native.CREATE, wide(executable.toString()), wide(line), NULL, NULL, 1, 0x08080404, wide(env),
                        wide(workspace.toString()), startup, info);
                process = info.get(ADDRESS, 0);
                thread = info.get(ADDRESS, 8);
                rootPid = info.get(JAVA_INT, 16);
            } finally {
                call(Native.DELETE, attributes);
            }
            check(Native.HANDLE_FLAGS, write, 1, 0);
            check(Native.HANDLE_FLAGS, input, 1, 0);
            if (split) check(Native.HANDLE_FLAGS, errorWrite, 1, 0);
            verify(sid, internet);
            if (session != null) {
                // The job must own every reader before WriteFile can block. Killing the job
                // then breaks the pipe even if a descendant never reads its inherited stdin.
                check(Native.CLOSE, input);
                input = NULL;
                session.recheck(session.timeoutNanos);
            }
            if (Thread.interrupted()) throw new InterruptedException();
            if (closed) throw new IOException(ERROR);
            if (number(Native.RESUME, thread) != 1) throw new IOException(ERROR);
            if (session != null) {
                long handle = push.address();
                writer = Thread.ofPlatform().name("research-stdin").daemon().start(() -> pump(handle));
                push = NULL;
            }
        }

        private void pump(long address) {
            var handle = MemorySegment.ofAddress(address);
            try (var local = Arena.ofConfined()) {
                var length = local.allocate(JAVA_INT);
                var block = local.allocate(4096);
                for (;;) {
                    byte[] data = session.input.take();
                    if (data == null) return;
                    for (int offset = 0; offset < data.length;) {
                        if (closed || session.cancelled) return;
                        int n = Math.min((int) block.byteSize(), data.length - offset);
                        MemorySegment.copy(data, offset, block, JAVA_BYTE, 0, n);
                        check(Native.WRITE, handle, block, n, length, NULL);
                        int sent = length.get(JAVA_INT, 0);
                        if (sent <= 0 || sent > n) throw new IOException(ERROR);
                        offset += sent;
                    }
                    session.input.done(data);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                session.writeFailed = true;
            } catch (IOException | RuntimeException failure) {
                session.writeFailed = true;
            } finally {
                try {
                    check(Native.CLOSE, handle);
                } catch (IOException failure) {
                    session.cleanupFailed = true;
                    session.writeFailed = true;
                }
            }
        }

        private MemorySegment wide(String text) { return arena.allocateFrom(text, UTF_16LE); }

        private void attribute(MemorySegment attributes, int index, MemorySegment data) throws IOException {
            check(Native.UPDATE, attributes, 0, 0x20000L + index, data, data.byteSize(), NULL, NULL);
        }

        private void capabilities(MemorySegment attributes, MemorySegment sid, MemorySegment internet) throws IOException {
            var caps = arena.allocate(24, 8);
            caps.set(ADDRESS, 0, sid);
            if (internet != NULL) {
                // SECURITY_CAPABILITIES points to a single enabled SID_AND_ATTRIBUTES (Win64).
                var capability = arena.allocate(16, 8);
                capability.set(ADDRESS, 0, internet);
                capability.set(JAVA_INT, 8, 4); // SE_GROUP_ENABLED
                caps.set(ADDRESS, 8, capability);
                caps.set(JAVA_INT, 16, 1);
            }
            attribute(attributes, 9, caps);
        }

        private MemorySegment internetClient() throws IOException {
            var size = arena.allocateFrom(JAVA_INT, 68); // SECURITY_MAX_SID_SIZE
            var sid = arena.allocate(68, 4);
            check(Native.WELL_KNOWN, 85, NULL, sid, size); // WinCapabilityInternetClientSid
            return sid;
        }

        private void verify(MemorySegment sid, MemorySegment internet) throws IOException {
            check(Native.MEMBER, process, job, count);
            if (count.get(JAVA_INT, 0) != 1) throw new IOException(ERROR);
            var handle = arena.allocate(ADDRESS);
            check(Native.TOKEN, process, 8, handle);
            var token = handle.get(ADDRESS, 0);
            try {
                // TokenIsAppContainer, TokenCapabilities, TokenAppContainerSid.
                check(Native.INFO, token, 29, bytes, 8192, count);
                if (authorEnvironment != null) {
                    if (bytes.get(JAVA_INT, 0) != 0) throw new IOException(ERROR);
                    return;
                }
                if (bytes.get(JAVA_INT, 0) != 1) throw new IOException(ERROR);
                check(Native.INFO, token, 30, bytes, 8192, count);
                if (bytes.get(JAVA_INT, 0) != (internet == NULL ? 0 : 1)) throw new IOException(ERROR);
                if (internet != NULL) {
                    check(Native.EQUAL, internet, bytes.get(ADDRESS, 8));
                    if (bytes.get(JAVA_INT, 16) != 4) throw new IOException(ERROR);
                }
                check(Native.INFO, token, 31, bytes, 8192, count);
                check(Native.EQUAL, sid, bytes.get(ADDRESS, 0));
            } finally {
                check(Native.CLOSE, token);
            }
        }

        Result collect(int timeoutMillis, int maxOutputBytes) throws IOException, InterruptedException {
            var output = session == null ? new Capture(maxOutputBytes, export) : session.output;
            var errors = split ? new Capture(maxOutputBytes, export) : null;
            long started = System.nanoTime();
            long recheck = started + TimeUnit.SECONDS.toNanos(1);
            boolean timed = timeoutMillis > 0;
            long deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            boolean timedOut = false;
            for (;;) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (closed) throw new IOException(ERROR);
                if (session != null) {
                    if (session.cancelled || !finished && session.writeFailed
                            && number(Native.WAIT, process, 0) != 0) throw new IOException(ERROR);
                    long now = System.nanoTime();
                    if (!finished && recheck - now <= 0 && (!timed || deadline - now > 0)) {
                        session.recheck(timed ? deadline - now : 0);
                        recheck = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                    }
                }
                if (!finished && timed && deadline - System.nanoTime() <= 0) {
                    timedOut = true;
                    terminate();
                }
                // Drain both pipes fairly. leanexport can emit a panic on stderr and still exit zero.
                boolean progressed = drain(read, output);
                if (split) progressed |= drain(errorRead, errors);
                if (progressed) continue;
                if (finished) break;
                switch (number(Native.WAIT, process, export ? 1 : 15)) {
                    case 0 -> terminate();
                    case 258 -> { }
                    default -> throw new IOException(ERROR);
                }
            }
            check(Native.EXIT, process, count);
            if (session != null) session.recheck(session.timeoutNanos);
            return new Result(timedOut ? -1 : count.get(JAVA_INT, 0), session == null ? output.decode() : "", timedOut,
                    output.truncated || split && errors.truncated, split ? errors.decode() : "");
        }

        private boolean drain(MemorySegment pipe, Capture target) throws IOException {
            check(Native.PEEK, pipe, NULL, 0, NULL, count, NULL);
            int available = count.get(JAVA_INT, 0);
            if (available == 0) return false;
            check(Native.READ, pipe, bytes, Math.min(available, (int) bytes.byteSize()), count, NULL);
            if (session == null) target.append(bytes, count.get(JAVA_INT, 0));
            else session.append(bytes, count.get(JAVA_INT, 0));
            return true;
        }

        private long[] jobProcessIds() throws IOException {
            return readJobProcessIds(arena, ids -> check(Native.QUERY, job, 3, ids, (int) ids.byteSize(), NULL));
        }

        private void captureDescendants(List<MemorySegment> handles) throws IOException {
            for (long pid : jobProcessIds()) {
                if ((int) pid == rootPid) continue;
                // SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION. Only the job may terminate processes.
                var child = (MemorySegment) call(Native.OPEN_PROCESS, 0x101000, 0, (int) pid);
                if (child.equals(NULL)) {
                    // The process may have already exited since the snapshot.
                    if (Arrays.stream(jobProcessIds()).anyMatch(id -> id == pid)) throw new IOException(ERROR);
                    continue;
                }
                handles.add(child);
                check(Native.MEMBER, child, job, count);
                if (count.get(JAVA_INT, 0) == 0) { // PID reused outside this job
                    check(Native.CLOSE, handles.removeLast());
                }
            }
        }

        private void terminate() throws IOException {
            // ActiveProcesses can reach zero while a nested cmd still holds its script.
            // Pin the processes before terminating the job and wait for their actual exit signals.
            var descendants = new ArrayList<MemorySegment>();
            try {
                try {
                    captureDescendants(descendants);
                } finally {
                    check(Native.KILL, job, 1);
                }
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                if (number(Native.WAIT, process, 2000) != 0) throw new IOException(ERROR);
                for (var child : descendants) {
                    int remaining = (int) Math.max(0, Math.ceilDiv(until - System.nanoTime(), 1_000_000L));
                    if (number(Native.WAIT, child, remaining) != 0) throw new IOException(ERROR);
                }
            } finally {
                boolean ok = true;
                for (var child : descendants) ok &= number(Native.CLOSE, child) != 0;
                if (!ok) throw new IOException(ERROR);
            }
            var accounting = arena.allocate(48, 8);
            for (int i = 0; i < 200; i++) {
                check(Native.QUERY, job, 1, accounting, 48, NULL);
                if (accounting.get(JAVA_INT, 40) == 0) {
                    finished = true;
                    return;
                }
                java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
            }
            throw new IOException(ERROR);
        }

        @Override public void close() throws IOException {
            try {
                if (!finished && !process.equals(NULL)) terminate();
            } finally {
                boolean ok = true;
                for (var h : new MemorySegment[]{job, thread, process, input, push, errorWrite, errorRead, write, read})
                    if (!h.equals(NULL)) ok &= number(Native.CLOSE, h) != 0;
                if (session != null) {
                    session.input.clear();
                    if (writer != null) ok &= stopped(writer, 2000);
                    if (!ok || !finished && !process.equals(NULL)) session.cleanupFailed = true;
                    if (session.cleanupFailed) throw new IOException(ERROR);
                }
                if (!ok) throw new IOException(ERROR);
            }
        }
    }

    @Override public void close() throws IOException {
        closed = true; // A running caller sees the cancellation before we wait for it to release its Job.
        synchronized (this) {
            if (active != null) active.close();
            if (authorEnvironment != null) return;
            try {
                if (key != null) remove();
            } finally {
                if (registered) {
                    try (var arena = Arena.ofConfined()) {
                        if (number(Native.DELETE_PROFILE, arena.allocateFrom(app, UTF_16LE)) != 0)
                            throw new IOException(ERROR);
                        registered = false;
                    }
                }
            }
        }
    }

    private void remove() throws IOException {
        if (!key.equals(RecoveryFiles.fileKey(workspace))) throw new IOException(ERROR);
        // Tools can leave junctions and deep trees. Never recurse through a reparse point or reset its ACL.
        var pending = new ArrayDeque<Path>();
        pending.push(workspace);
        while (!pending.isEmpty()) {
            Path directory = pending.peek();
            if (!RecoveryFiles.attributes(directory).isDirectory()) throw new IOException(ERROR);
            try (var files = Files.newDirectoryStream(directory)) {
                for (var file : files) {
                    int attributes = (int) Files.getAttribute(file, "dos:attributes", LinkOption.NOFOLLOW_LINKS);
                    if ((attributes & 0x400) == 0 && (attributes & 0x10) != 0) pending.push(file);
                    else {
                        if ((attributes & 0x401) == 1 && RecoveryFiles.inspect(file).attributes().isRegularFile())
                            Files.setAttribute(file, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS);
                        Files.delete(file);
                    }
                }
            }
            if (directory.equals(pending.peek())) Files.delete(pending.pop());
        }
        key = null;
    }

    private static Object call(MethodHandle fn, Object... arguments) throws IOException {
        try {
            return fn.invokeWithArguments(arguments);
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            throw new IOException(ERROR);
        }
    }

    private static int number(MethodHandle fn, Object... arguments) throws IOException {
        return (int) call(fn, arguments);
    }

    private static void check(MethodHandle fn, Object... arguments) throws IOException {
        if (number(fn, arguments) == 0) throw new IOException(ERROR);
    }

    private static MemorySegment handle(MethodHandle fn, Object... arguments) throws IOException {
        var handle = (MemorySegment) call(fn, arguments);
        if (handle.address() == 0 || handle.address() == -1) throw new IOException(ERROR);
        return handle;
    }

    @SuppressWarnings("restricted")
    private static final class Native {
        static final Path SYSTEM = Path.of(System.getenv("SystemRoot"), "System32");
        static final SymbolLookup K = library("kernel32.dll"), A = library("advapi32.dll"), U = library("userenv.dll");
        static final MemoryLayout P = ADDRESS, I = JAVA_INT, L = JAVA_LONG;
        static final MethodHandle
                PROFILE = fn(U, "CreateAppContainerProfile", I, P, P, P, P, I, P),
                DELETE_PROFILE = fn(U, "DeleteAppContainerProfile", I, P),
                DERIVE = fn(U, "DeriveAppContainerSidFromAppContainerName", I, P, P),
                WELL_KNOWN = fn(A, "CreateWellKnownSid", I, I, P, P, P),
                SID_TEXT = fn(A, "ConvertSidToStringSidW", I, P, P),
                LENGTH = fn(K, "lstrlenW", I, P),
                SDDL = fn(A, "ConvertStringSecurityDescriptorToSecurityDescriptorW", I, P, I, P, P),
                FREE = fn(K, "LocalFree", P, P), FREE_SID = fn(A, "FreeSid", P, P),
                MKDIR = fn(K, "CreateDirectoryW", I, P, P),
                JOB = fn(K, "CreateJobObjectW", P, P, P),
                LIMITS = fn(K, "SetInformationJobObject", I, P, I, P, I),
                PIPE = fn(K, "CreatePipe", I, P, P, P, I),
                HANDLE_FLAGS = fn(K, "SetHandleInformation", I, P, I, I),
                OPEN = fn(K, "CreateFileW", P, P, I, I, P, I, I, P),
                INIT = fn(K, "InitializeProcThreadAttributeList", I, P, I, I, P),
                UPDATE = fn(K, "UpdateProcThreadAttribute", I, P, I, L, P, L, P, P),
                DELETE = fn(K, "DeleteProcThreadAttributeList", null, P),
                CREATE = fn(K, "CreateProcessW", I, P, P, P, P, I, I, P, P, P, P),
                OPEN_PROCESS = fn(K, "OpenProcess", P, I, I, I),
                MEMBER = fn(K, "IsProcessInJob", I, P, P, P),
                TOKEN = fn(A, "OpenProcessToken", I, P, I, P),
                INFO = fn(A, "GetTokenInformation", I, P, I, P, I, P),
                EQUAL = fn(A, "EqualSid", I, P, P),
                RESUME = fn(K, "ResumeThread", I, P),
                CLOSE = fn(K, "CloseHandle", I, P),
                WAIT = fn(K, "WaitForSingleObject", I, P, I),
                PEEK = fn(K, "PeekNamedPipe", I, P, P, I, P, P, P),
                READ = fn(K, "ReadFile", I, P, P, I, P, P),
                WRITE = fn(K, "WriteFile", I, P, P, I, P, P),
                EXIT = fn(K, "GetExitCodeProcess", I, P, P),
                KILL = fn(K, "TerminateJobObject", I, P, I),
                QUERY = fn(K, "QueryInformationJobObject", I, P, I, P, I, P),
                OEM = fn(K, "GetOEMCP", I);

        static MethodHandle fn(SymbolLookup lib, String name, MemoryLayout result, MemoryLayout... args) {
            var descriptor = result == null ? FunctionDescriptor.ofVoid(args) : FunctionDescriptor.of(result, args);
            return Linker.nativeLinker().downcallHandle(lib.find(name).orElseThrow(), descriptor);
        }

        static SymbolLookup library(String name) {
            var path = SYSTEM.resolve(name);
            try {
                if (!path.isAbsolute() || path.toString().startsWith("\\\\") || !path.equals(path.toRealPath()))
                    throw new IOException(ERROR);
                return SymbolLookup.libraryLookup(path, Arena.global());
            } catch (IOException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }
}
