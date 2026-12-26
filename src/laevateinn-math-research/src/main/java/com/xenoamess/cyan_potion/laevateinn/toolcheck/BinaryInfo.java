package com.xenoamess.cyan_potion.laevateinn.toolcheck;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** Bounded reads of native file headers. No loading of executable code or dynamic libraries. */
final class BinaryInfo {
    private static final byte[] VERSION_KEY = "VS_VERSION_INFO\0".getBytes(UTF_16LE);
    private static final int VS_FF_PRERELEASE = 0x0000_0002;

    private BinaryInfo() {}

    // Empty Optional means a wrapper, script, or unreadable image. Empty text means no version metadata.
    static Optional<String> inspect(Path file, boolean windows) {
        try (var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS)) {
            var header = read(channel, 0, 64);
            if (!windows) {
                return header.getInt(0) == 0x464c457f ? Optional.of("") : Optional.empty();
            }
            if (header.getShort(0) != 0x5a4d) {
                return Optional.empty();
            }
            long offset = Integer.toUnsignedLong(header.getInt(60));
            var pe = read(channel, offset, 24);
            int sections = Short.toUnsignedInt(pe.getShort(6));
            if (pe.getInt(0) != 0x4550 || sections == 0 || sections > 96) {
                return Optional.empty();
            }
            var table = read(channel, offset + 24 + Short.toUnsignedInt(pe.getShort(20)), 40 * sections);
            for (int i = 0; i < table.limit(); i += 40) {
                // .rsrc section. Only look for a version resource in the first MiB.
                if (table.getLong(i) == 0x0000_0063_7273_722eL) {
                    long size = Integer.toUnsignedLong(table.getInt(i + 16));
                    long start = Integer.toUnsignedLong(table.getInt(i + 20));
                    return Optional.of(fileVersion(read(channel, start, (int) Math.min(size, 1 << 20))));
                }
            }
            return Optional.of("");
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static ByteBuffer read(FileChannel channel, long offset, int size) throws IOException {
        var buffer = ByteBuffer.allocate(size).order(LITTLE_ENDIAN);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) <= 0) {
                throw new IOException("Incomplete executable metadata");
            }
        }
        return buffer.flip();
    }

    // VS_VERSIONINFO has a six-byte header, UTF-16 key, padding, then VS_FIXEDFILEINFO.
    private static String fileVersion(ByteBuffer resources) {
        for (int pos = 40; pos + 52 <= resources.limit(); pos += 4) {
            if (resources.getInt(pos) != 0xfeef04bd) continue;
            int start = pos - 40;
            int length = Short.toUnsignedInt(resources.getShort(start));
            if (length >= 92 && start + length <= resources.limit()
                    && resources.getShort(start + 2) == 52 && resources.getShort(start + 4) == 0
                    && Arrays.equals(resources.array(), pos - 34, pos - 2, VERSION_KEY, 0, VERSION_KEY.length)) {
                int ms = resources.getInt(pos + 8);
                int ls = resources.getInt(pos + 12);
                if (ms != 0 || ls != 0) {
                    int flags = resources.getInt(pos + 24) & resources.getInt(pos + 28);
                    String suffix = (flags & VS_FF_PRERELEASE) == 0 ? "" : "（预发布）";
                    return (ms >>> 16) + "." + (ms & 0xffff) + "." + (ls >>> 16) + "." + (ls & 0xffff) + suffix;
                }
            }
        }
        return "";
    }
}
