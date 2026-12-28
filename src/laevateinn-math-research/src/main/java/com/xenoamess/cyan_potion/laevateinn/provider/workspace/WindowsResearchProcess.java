package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.MemorySegment.NULL;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One disposable, zero-capability Windows AppContainer per research workspace. */
final class WindowsResearchProcess implements AutoCloseable {
    private static final String ERROR = "无法建立或安全回收 Windows 研究隔离环境。";
    private final Path workspace;
    private final String app;
    private Object key;
    private volatile boolean closed;
    private boolean registered;

    record Result(int exitCode, String output, boolean timedOut, boolean truncated) {
        @Override public String toString() { return "Research process result"; }
    }

    private WindowsResearchProcess(Path workspace, String app) {
        this.workspace = workspace;
        this.app = app;
    }

    static WindowsResearchProcess create(Path parent) throws IOException {
        if (java.io.File.separatorChar != '\\' || ADDRESS.byteSize() != 8) throw new IOException(ERROR);
        var before = RecoveryFiles.inspect(parent);
        if (!before.attributes().isDirectory()) throw new IOException(ERROR);
        var app = "research." + UUID.randomUUID();
        var work = new WindowsResearchProcess(parent.resolve(app), app);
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
        if (closed || command == null || command.isBlank() || command.indexOf('\0') >= 0 || command.length() > 8000
                || timeoutMillis <= 0 || maxOutputBytes < 0 || !key.equals(RecoveryFiles.fileKey(workspace)))
            throw new IOException(ERROR);
        if (Thread.interrupted()) throw new InterruptedException();
        try (var arena = Arena.ofConfined()) {
            var sid = sid(arena);
            try (var child = new Child(arena)) {
                child.launch(sid, workspace, command);
                return child.collect(timeoutMillis, maxOutputBytes);
            } finally {
                call(Native.FREE_SID, sid);
            }
        }
    }

    private final class Child implements AutoCloseable {
        private final Arena arena;
        private MemorySegment job = NULL, read = NULL, write = NULL, input = NULL, process = NULL, thread = NULL;
        private final MemorySegment bytes, count;
        private boolean finished;

        Child(Arena arena) {
            this.arena = arena;
            bytes = arena.allocate(8192, 8);
            count = arena.allocate(JAVA_INT);
        }

        void launch(MemorySegment sid, Path work, String command) throws IOException, InterruptedException {
            job = handle(Native.JOB, NULL, NULL);
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION, kill descendants when the last job handle closes.
            var limits = arena.allocate(144, 8);
            limits.set(JAVA_INT, 16, 0x2000 | 8); // KILL_ON_JOB_CLOSE | ACTIVE_PROCESS
            limits.set(JAVA_INT, 40, 64);
            check(Native.LIMITS, job, 9, limits, 144);
            // Keep window handles, the clipboard, global atoms and desktop settings out of the job.
            check(Native.LIMITS, job, 4, arena.allocateFrom(JAVA_INT, 0xff), 4);
            var sa = security(arena, NULL, 1);
            var r = arena.allocate(ADDRESS);
            var w = arena.allocate(ADDRESS);
            check(Native.PIPE, r, w, sa, 8192);
            read = r.get(ADDRESS, 0);
            write = w.get(ADDRESS, 0);
            check(Native.HANDLE_FLAGS, read, 1, 0);
            input = handle(Native.OPEN, wide("NUL"), 0x80000000, 3, sa, 3, 0, NULL);
            var size = arena.allocate(JAVA_LONG);
            number(Native.INIT, NULL, 3, 0, size);
            var attributes = arena.allocate(size.get(JAVA_LONG, 0), 8);
            check(Native.INIT, attributes, 3, 0, size);
            try {
                var caps = arena.allocate(24, 8);
                caps.set(ADDRESS, 0, sid);
                attribute(attributes, 9, caps);
                attribute(attributes, 13, arena.allocateFrom(ADDRESS, job));
                var handles = arena.allocate(16, 8);
                handles.set(ADDRESS, 0, input);
                handles.set(ADDRESS, 8, write);
                attribute(attributes, 2, handles);
                // STARTUPINFOEXW and PROCESS_INFORMATION, Win64 ABI. Whitelist only NUL and our output pipe.
                var startup = arena.allocate(112, 8);
                startup.set(JAVA_INT, 0, 112);
                startup.set(JAVA_INT, 60, 0x100);
                startup.set(ADDRESS, 80, input);
                startup.set(ADDRESS, 88, write);
                startup.set(ADDRESS, 96, write);
                startup.set(ADDRESS, 104, attributes);
                var info = arena.allocate(24, 8);
                String shell = Native.SYSTEM.resolve("cmd.exe").toString();
                String line = "\"" + shell + "\" /d /s /c \"" + command + "\"";
                String env = "APPDATA=" + work + "\0COMSPEC=" + shell + "\0HOME=" + work
                        + "\0LOCALAPPDATA=" + work + "\0PATH=" + Native.SYSTEM + ";"
                        + work.resolve("tools\\bin") + "\0SystemRoot=" + Native.SYSTEM.getParent()
                        + "\0TEMP=" + work + "\0TMP=" + work + "\0TMPDIR=" + work
                        + "\0USERPROFILE=" + work + "\0";
                // CREATE_NO_WINDOW | EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT | CREATE_SUSPENDED
                check(Native.CREATE, wide(shell), wide(line), NULL, NULL, 1, 0x08080404, wide(env),
                        wide(work.toString()), startup, info);
                process = info.get(ADDRESS, 0);
                thread = info.get(ADDRESS, 8);
            } finally {
                call(Native.DELETE, attributes);
            }
            check(Native.HANDLE_FLAGS, write, 1, 0);
            check(Native.HANDLE_FLAGS, input, 1, 0);
            verify(sid);
            if (Thread.interrupted()) throw new InterruptedException();
            if (closed) throw new IOException(ERROR);
            if (number(Native.RESUME, thread) != 1) throw new IOException(ERROR);
        }

        private MemorySegment wide(String text) { return arena.allocateFrom(text, UTF_16LE); }

        private void attribute(MemorySegment attributes, int index, MemorySegment data) throws IOException {
            check(Native.UPDATE, attributes, 0, 0x20000L + index, data, data.byteSize(), NULL, NULL);
        }

        private void verify(MemorySegment sid) throws IOException {
            check(Native.MEMBER, process, job, count);
            if (count.get(JAVA_INT, 0) != 1) throw new IOException(ERROR);
            var handle = arena.allocate(ADDRESS);
            check(Native.TOKEN, process, 8, handle);
            var token = handle.get(ADDRESS, 0);
            try {
                // TokenIsAppContainer, TokenCapabilities, TokenAppContainerSid.
                check(Native.INFO, token, 29, bytes, 8192, count);
                if (bytes.get(JAVA_INT, 0) != 1) throw new IOException(ERROR);
                check(Native.INFO, token, 30, bytes, 8192, count);
                if (bytes.get(JAVA_INT, 0) != 0) throw new IOException(ERROR);
                check(Native.INFO, token, 31, bytes, 8192, count);
                check(Native.EQUAL, sid, bytes.get(ADDRESS, 0));
            } finally {
                check(Native.CLOSE, token);
            }
        }

        Result collect(int timeoutMillis, int maxOutputBytes) throws IOException, InterruptedException {
            var output = new ByteArrayOutputStream();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            boolean timedOut = false, truncated = false;
            for (;;) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (closed) throw new IOException(ERROR);
                if (!finished && deadline - System.nanoTime() <= 0) {
                    timedOut = true;
                    terminate();
                }
                check(Native.PEEK, read, NULL, 0, NULL, count, NULL);
                int available = count.get(JAVA_INT, 0);
                if (available > 0) {
                    check(Native.READ, read, bytes, Math.min(available, 8192), count, NULL);
                    int length = count.get(JAVA_INT, 0);
                    int kept = Math.min(length, maxOutputBytes - output.size());
                    output.write(bytes.asSlice(0, kept).toArray(JAVA_BYTE), 0, kept);
                    truncated |= kept < length;
                    continue;
                }
                if (finished) break;
                switch (number(Native.WAIT, process, 15)) {
                    case 0 -> terminate();
                    case 258 -> { }
                    default -> throw new IOException(ERROR);
                }
            }
            check(Native.EXIT, process, count);
            return new Result(timedOut ? -1 : count.get(JAVA_INT, 0), decode(output), timedOut, truncated);
        }

        private static String decode(ByteArrayOutputStream output) throws IOException {
            // Lean emits UTF-8. The built-in console commands may instead use the Windows OEM code page.
            try {
                return UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray())).toString();
            } catch (CharacterCodingException malformed) {
                return output.toString(Charset.forName("cp" + number(Native.OEM), UTF_8));
            }
        }

        private void terminate() throws IOException {
            check(Native.KILL, job, 1);
            if (number(Native.WAIT, process, 2000) != 0) throw new IOException(ERROR);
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
                for (var h : new MemorySegment[]{job, thread, process, input, write, read})
                    if (!h.equals(NULL)) ok &= number(Native.CLOSE, h) != 0;
                if (!ok) throw new IOException(ERROR);
            }
        }
    }

    @Override public void close() throws IOException {
        closed = true; // A running caller sees the cancellation before we wait for it to release its Job.
        synchronized (this) {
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
                MEMBER = fn(K, "IsProcessInJob", I, P, P, P),
                TOKEN = fn(A, "OpenProcessToken", I, P, I, P),
                INFO = fn(A, "GetTokenInformation", I, P, I, P, I, P),
                EQUAL = fn(A, "EqualSid", I, P, P),
                RESUME = fn(K, "ResumeThread", I, P),
                CLOSE = fn(K, "CloseHandle", I, P),
                WAIT = fn(K, "WaitForSingleObject", I, P, I),
                PEEK = fn(K, "PeekNamedPipe", I, P, P, I, P, P, P),
                READ = fn(K, "ReadFile", I, P, P, I, P, P),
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
