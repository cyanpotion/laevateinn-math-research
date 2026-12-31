package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexReadPage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Per-workspace sparse Unicode index. Only byte positions survive a read, never the file contents. */
final class WorkspaceReader {
    private final Map<Path, Index> indexes = new HashMap<>();

    private static final class Index {
        final RecoveryFiles.Entry entry;
        final TreeMap<Long, Long> positions = new TreeMap<>();
        long lastOffset;
        long lastPosition;

        Index(RecoveryFiles.Entry entry) {
            this.entry = entry;
            positions.put(0L, 0L);
        }
    }

    void clear() { indexes.clear(); }

    CodexReadPage page(Path path, long offset, long length, int budget, boolean json) throws IOException {
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isRegularFile() || offset > entry.attributes().size()
                || length < 1) throw new IOException();
        var index = indexes.get(path);
        if (index == null || !PaperWorkspace.unchanged(index.entry, entry)) index = new Index(entry);
        var floor = index.positions.floorEntry(offset);
        long point = floor.getKey();
        long position = floor.getValue();
        if (index.lastOffset > point && index.lastOffset <= offset) {
            point = index.lastOffset;
            position = index.lastPosition;
        }
        var result = new StringBuilder();
        try (var channel = Files.newByteChannel(path, NOFOLLOW_LINKS);
             var reader = new BufferedReader(Channels.newReader(channel, UTF_8.newDecoder(), -1))) {
            channel.position(position);
            // Even a one-byte-per-point range cannot fit more than the available bytes.
            while (point - offset < Math.min(length, budget)) {
                if ((point & 65535) == 0 && Thread.currentThread().isInterrupted()) throw new IOException();
                int ch = reader.read();
                if (ch == -1) break;
                if (Character.isHighSurrogate((char) ch)) ch = Character.toCodePoint((char) ch, (char) reader.read());
                if (point++ >= offset) result.appendCodePoint(ch);
                position += ch < 128 ? 1 : ch < 2048 ? 2 : ch < 65536 ? 3 : 4;
                if (point % CodexToolBudget.TEXT_BYTES == 0) index.positions.put(point, position);
            }
            if (point < offset || !PaperWorkspace.unchanged(entry, RecoveryFiles.inspect(path))) throw new IOException();
        } catch (IOException failure) {
            indexes.remove(path);
            throw failure;
        }
        var page = CodexReadPage.fit(result.toString(), offset, position < entry.attributes().size(), budget, json);
        if (page.nextOffset() >= 0) {
            index.lastOffset = page.nextOffset();
            index.lastPosition = position - result.substring(page.text().length()).getBytes(UTF_8).length;
        }
        if (page.nextOffset() >= 0 || index.positions.size() > 1) indexes.put(path, index);
        return page;
    }
}
