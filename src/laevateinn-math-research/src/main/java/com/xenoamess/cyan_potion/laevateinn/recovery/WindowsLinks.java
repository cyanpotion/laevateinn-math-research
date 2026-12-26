package com.xenoamess.cyan_potion.laevateinn.recovery;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Windows NIO omits link counts. Query read-only metadata directly, without a subprocess. */
final class WindowsLinks {
    private static final int SHARE_READ_WRITE_DELETE = 7;
    private static final int OPEN_EXISTING = 3;
    private static final int OPEN_REPARSE_POINT = 0x00200000;
    private static final int FILE_STANDARD_INFO = 1;
    private static final int BACKUP_SEMANTICS = 0x02000000;
    private static final int FILE_ID_INFO = 18;

    // https://learn.microsoft.com/windows/win32/api/winbase/ns-winbase-file_standard_info
    // Two LARGE_INTEGER fields, then NumberOfLinks (DWORD), two BOOLEANs and padding.
    private static final int LINKS_OFFSET = 16;
    private static final int INFO_SIZE = 24;

    private WindowsLinks() {}

    @SuppressWarnings("restricted")
    private static final class Kernel {
        private static final Linker LINKER = Linker.nativeLinker();
        private static final SymbolLookup LIBRARY = SymbolLookup.libraryLookup("Kernel32.dll", Arena.global());

        private static final MethodHandle OPEN = bind("CreateFileW", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT,
                JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS));
        private static final MethodHandle INFO = bind("GetFileInformationByHandleEx", FunctionDescriptor.of(JAVA_INT,
                ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));
        private static final MethodHandle CLOSE = bind("CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS));

        private static MethodHandle bind(String name, FunctionDescriptor descriptor) {
            return LINKER.downcallHandle(LIBRARY.find(name).orElseThrow(), descriptor);
        }
    }

    record Key(long volume, long first, long second) {}

    static void requireSingleLink(Path path) throws IOException {
        query(path, FILE_STANDARD_INFO);
    }

    // A Windows NIO fileKey may be null. The volume and 128-bit ID identify the directory.
    static Key directoryKey(Path path) throws IOException {
        return query(path, FILE_ID_INFO);
    }

    private static Key query(Path path, int queryClass) throws IOException {
        try (var arena = Arena.ofConfined()) {
            var name = arena.allocateFrom("\\\\?\\" + path, StandardCharsets.UTF_16LE);
            int flags = OPEN_REPARSE_POINT | (queryClass == FILE_ID_INFO ? BACKUP_SEMANTICS : 0);
            var handle = (MemorySegment) Kernel.OPEN.invokeExact(name, 0, SHARE_READ_WRITE_DELETE,
                    MemorySegment.NULL, OPEN_EXISTING, flags, MemorySegment.NULL);
            if (handle.address() == -1L || handle.address() == 0L) throw new RecoveryFiles.UnsafePath();
            try {
                var info = arena.allocate(INFO_SIZE, Long.BYTES);
                int ok = (int) Kernel.INFO.invokeExact(handle, queryClass, info, INFO_SIZE);
                if (ok == 0) throw new RecoveryFiles.UnsafePath();
                if (queryClass == FILE_ID_INFO) {
                    return new Key(info.get(JAVA_LONG, 0), info.get(JAVA_LONG, 8), info.get(JAVA_LONG, 16));
                }
                if (info.get(JAVA_INT, LINKS_OFFSET) != 1) throw new RecoveryFiles.UnsafePath();
                return null;
            } finally {
                int closed = (int) Kernel.CLOSE.invokeExact(handle);
                if (closed == 0) throw new RecoveryFiles.UnsafePath();
            }
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            throw new RecoveryFiles.UnsafePath();
        }
    }
}
