package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Path;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.*;

/**
 * A live author command may finish before its first poll. Keep unread bytes in a private
 * delete-on-close file when the in-memory page fills. The caller serializes append/take.
 */
final class CommandPipe implements AutoCloseable {
    static final int STREAM = Integer.MAX_VALUE;
    private static final int PAGE = 64 * 1024;
    private final ByteBuffer page = ByteBuffer.allocate(PAGE);
    private final Charset fallback;
    private Charset encoding = UTF_8;
    private FileChannel spill;
    private long consumed;

    CommandPipe(Charset fallback) { this.fallback = fallback; }

    static FileChannel temporary() throws IOException {
        Path path = Path.of(System.getProperty("java.io.tmpdir"), "research-" + UUID.randomUUID() + ".tmp");
        return FileChannel.open(path, CREATE_NEW, READ, WRITE, DELETE_ON_CLOSE);
    }

    void append(ByteBuffer bytes) throws IOException {
        if (spill == null && bytes.remaining() <= page.remaining()) {
            page.put(bytes);
            return;
        }
        if (spill == null) spill = temporary();
        while (bytes.hasRemaining()) spill.write(bytes);
    }

    boolean empty() { return page.position() == 0 && spill == null; }

    String take(boolean finished) throws IOException {
        if (spill != null) {
            long end = spill.position();
            while (consumed < end && page.hasRemaining()) {
                int count = spill.read(page, consumed);
                if (count <= 0) throw new IOException("Command output unavailable");
                consumed += count;
            }
            if (consumed == end) {
                spill.close();
                spill = null;
                consumed = 0;
            }
        }
        if (page.position() == 0) return "";
        var bytes = page.flip();
        var chars = CharBuffer.allocate(bytes.remaining());
        boolean last = finished && spill == null;
        if (encoding.newDecoder().decode(bytes, chars, last).isError()) {
            encoding = fallback;
            encoding.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(bytes.rewind(), chars.clear(), last);
        }
        page.compact(); // Preserve a split UTF-8/OEM character for the next read.
        return chars.flip().toString();
    }

    @Override public void close() throws IOException {
        if (spill != null) spill.close();
    }
}
