package com.xenoamess.cyan_potion.laevateinn.auth;

import java.io.File;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static java.lang.foreign.MemorySegment.NULL;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/** Windows DPAPI in the current user's scope. Callers own and clear their byte arrays. */
final class WindowsUserProtection {
    private static final int MAX_PLAIN = 1024 * 1024;
    private static final int MAX_PROTECTED = MAX_PLAIN + 64 * 1024;
    private static final int MAX_ENTROPY = 64 * 1024;
    private static final int CRYPTPROTECT_UI_FORBIDDEN = 1;
    private static final String FAILURE = "Windows 当前用户无法保护或读取登录数据。";

    private WindowsUserProtection() {}

    static byte[] protect(byte[] data, byte[] entropy) throws IOException {
        return transform(data, entropy, true);
    }

    static byte[] unprotect(byte[] data, byte[] entropy) throws IOException {
        return transform(data, entropy, false);
    }

    @SuppressWarnings("restricted")
    private static byte[] transform(byte[] data, byte[] entropy, boolean protect) throws IOException {
        if (File.separatorChar != '\\' || data == null || data.length == 0
                || data.length > (protect ? MAX_PLAIN : MAX_PROTECTED)
                || entropy == null || entropy.length == 0 || entropy.length > MAX_ENTROPY) {
            throw new IOException(FAILURE);
        }
        try (var arena = Arena.ofConfined()) {
            var linker = Linker.nativeLinker();
            var crypt = systemLibrary("Crypt32.dll", arena);
            var kernel = systemLibrary("Kernel32.dll", arena);
            var free = linker.downcallHandle(kernel.find("LocalFree").orElseThrow(),
                    FunctionDescriptor.of(ADDRESS, ADDRESS));
            // Both DPAPI functions accept NULL for the description, reserved value and prompt.
            var call = linker.downcallHandle(crypt.find(protect ? "CryptProtectData" : "CryptUnprotectData").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS));
            var input = arena.allocate(data.length);
            var extra = arena.allocate(entropy.length);
            try {
                input.copyFrom(MemorySegment.ofArray(data));
                extra.copyFrom(MemorySegment.ofArray(entropy));
                var output = blob(arena, NULL);
                int ok = (int) call.invokeExact(blob(arena, input), NULL, blob(arena, extra), NULL, NULL,
                        CRYPTPROTECT_UI_FORBIDDEN, output);
                if (ok == 0) throw new IOException(FAILURE);
                return takeOutput(output, free, protect ? MAX_PROTECTED : MAX_PLAIN);
            } finally {
                input.fill((byte) 0);
                extra.fill((byte) 0);
            }
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            // Never expose native diagnostics, library paths or user details to the caller.
            throw new IOException(FAILURE);
        }
    }

    @SuppressWarnings("restricted")
    private static SymbolLookup systemLibrary(String name, Arena arena) throws IOException {
        var path = Path.of(System.getenv("SystemRoot"), "System32", name);
        if (!path.isAbsolute() || path.toString().startsWith("\\\\") || !path.equals(path.toRealPath())) {
            throw new IOException(FAILURE);
        }
        return SymbolLookup.libraryLookup(path, arena);
    }

    // DATA_BLOB holds a DWORD byte count followed by a naturally aligned BYTE pointer.
    private static MemorySegment blob(Arena arena, MemorySegment bytes) {
        long pointer = ADDRESS.byteSize();
        var blob = arena.allocate(2 * pointer, pointer);
        blob.set(JAVA_INT, 0, Math.toIntExact(bytes.byteSize()));
        blob.set(ADDRESS, pointer, bytes);
        return blob;
    }

    @SuppressWarnings("restricted")
    private static byte[] takeOutput(MemorySegment output, MethodHandle free, int max) throws Throwable {
        var pointer = output.get(ADDRESS, ADDRESS.byteSize());
        if (pointer.address() == 0) throw new IOException(FAILURE);
        try {
            long size = Integer.toUnsignedLong(output.get(JAVA_INT, 0));
            var bytes = pointer.reinterpret(size);
            try {
                if (size == 0 || size > max) throw new IOException(FAILURE);
                return bytes.toArray(JAVA_BYTE);
            } finally {
                bytes.fill((byte) 0);
            }
        } finally {
            var remaining = (MemorySegment) free.invokeExact(pointer);
            if (remaining.address() != 0) throw new IOException(FAILURE);
        }
    }
}
