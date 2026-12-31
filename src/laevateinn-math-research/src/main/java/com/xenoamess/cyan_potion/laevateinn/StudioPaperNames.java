package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A local shelf label, independent of the title in the paper manifest and its editions. */
final class StudioPaperNames {
    private static final String PATH = "research/display-name.txt";
    private static final int LIMIT = 256;
    private static final Pattern HIDDEN = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}\u034f\u115f\u1160\u2800\u3164\uffa0]");
    private static final Pattern VISIBLE = Pattern.compile("[\\p{L}\\p{N}\\p{P}\\p{S}]");

    private StudioPaperNames() {}

    static String title(PaperStore store, Paper paper) {
        try {
            // Most shelf entries have no label. Avoid another collection scan for each of them.
            if (Files.notExists(paper.directory().resolve(PATH), NOFOLLOW_LINKS)) return paper.title();
            return display(paper, store.readCommittedEvidence(paper.id(), PATH, 4 * LIMIT));
        } catch (IOException | RuntimeException unavailable) {
            return paper.title();
        }
    }

    static void rename(PaperStore store, Paper paper, String expectedTitle, String input) throws IOException {
        var previous = store.readCommittedEvidence(paper.id(), PATH, 4 * LIMIT);
        String current = display(paper, previous);
        if (!current.equals(expectedTitle)) {
            throw new IOException("书架名称已变化，请刷新书架后重新修改。");
        }
        String next = paper.title().equals(input) ? paper.title() : checked(input);
        if (next.equals(current)) return;
        // A committed empty file restores the original title, even when it exceeds the label limit.
        byte[] bytes = next.equals(paper.title()) ? new byte[0] : next.getBytes(UTF_8);
        store.saveEvidence(paper.id(), PATH, previous, bytes);
    }

    private static String display(Paper paper, Optional<byte[]> previous) throws IOException {
        if (previous.isEmpty() || previous.get().length == 0) return paper.title();
        try {
            return checked(UTF_8.newDecoder().decode(ByteBuffer.wrap(previous.get())).toString());
        } catch (IOException invalid) {
            throw new IOException("无法读取已保存的书架名称，请核对本篇的 " + PATH + "。", invalid);
        }
    }

    private static String checked(String input) throws IOException {
        if (input == null || !VISIBLE.matcher(input).find()) throw new IOException("请填写可见的书架名称。");
        if (HIDDEN.matcher(input).find()) throw new IOException("书架名称须为单行，请去掉控制字符和不可见字符。");
        int start = 0, end = input.length();
        while (start < end && Character.isSpaceChar(input.charAt(start))) start++;
        while (end > start && Character.isSpaceChar(input.charAt(end - 1))) end--;
        if (input.codePointCount(start, end) > LIMIT) throw new IOException("书架名称最多 " + LIMIT + " 个字符。");
        return input.substring(start, end);
    }
}
