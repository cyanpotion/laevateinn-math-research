package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The same paper, request and stored-text binding is required for continuation and local duplicate checks. */
public final class OpeningGoal {
    private static final String HEADER = "经玩家选择 A 的衍生目标\n";

    private OpeningGoal() { }

    public static String text(String target) { return HEADER + target + "\n"; }

    public static String path(String paper, String request, String text) {
        return path(paper, request, text.getBytes(UTF_8));
    }

    // Preserve the original binding without rebuilding the full UTF-8 document on every read.
    private static String path(String paper, String request, byte[] stored) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((paper + "\0" + request + "\0").getBytes(UTF_8));
            return "research/opening/goal-" + HexFormat.of().formatHex(digest.digest(stored)) + ".txt";
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @FunctionalInterface
    private interface Reader { Optional<byte[]> read(String location) throws IOException; }

    public static Optional<String> read(PaperStore store, String paper, ResearchRun.Event event) throws IOException {
        return read(paper, event, name -> store.readEvidence(paper, name));
    }

    static Optional<String> read(PaperStore.TopicArchive archive, ResearchRun.Event event) throws IOException {
        return read(archive.id(), event, archive::goal);
    }

    private static Optional<String> read(String paper, ResearchRun.Event event, Reader reader) throws IOException {
        if (event.step() != 1 || event.action() != ResearchRun.Action.PASS || event.report() == null)
            return Optional.empty();
        var report = event.report();
        var goals = report.receipts().stream().filter(r -> r.check() == StepReport.Check.DERIVATIVE).toList();
        // An older search can have an intact goal file for the same paper and edition.
        var searches = report.receipts().stream().filter(r -> r.check() == StepReport.Check.PRIOR_WORK).toList();
        if (goals.size() != 1 || searches.size() != 1) return Optional.empty();
        var goal = goals.getFirst();
        var search = searches.getFirst();
        if (!goal.source().equals(search.source()) || !goal.revision().equals(search.revision())
                || !goal.revision().equals(report.revision())
                || !goal.location().matches("research/opening/goal-[a-f0-9]{64}\\.txt")) return Optional.empty();
        byte[] stored = reader.read(goal.location()).orElseThrow(() -> new IOException("未找到本篇已通过的衍生目标。"));
        if (!goal.location().equals(path(paper, goal.source(), stored))) return Optional.empty();
        try {
            String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(stored)).toString();
            if (text.length() <= HEADER.length() + 1 || !text.startsWith(HEADER) || !text.endsWith("\n"))
                return Optional.empty();
            String value = text.substring(HEADER.length(), text.length() - 1);
            if (value.isBlank() || value.contains("\n")) return Optional.empty();
            OutboundMaterial.check(value, true);
            return Optional.of(value);
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法完整核对衍生目标。", unavailable);
        }
    }
}
