package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** One complete proposal and the immutable desk snapshots from which it was requested. */
final class StudioProposal {
    private static final String OPEN = "<<<DRAFT>>>";
    private static final String CLOSE = "<<<END_DRAFT>>>";
    private static final String PLACEHOLDER = "【没有可提取的英文稿，请将本行替换为英文标题，在下一行粘贴英文正文】";
    private static final Pattern LATIN = Pattern.compile("\\p{IsLatin}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}&&[^\\t\\r\\n]]");
    private static final Pattern FENCE = Pattern.compile("(?m)^\\h*(`{3,}|~{3,})");
    private static final Pattern MARKER = Pattern.compile("(?i)<<<\\h*(?:END_)?DRAFT\\h*>>>");
    private static final Pattern QUOTE_TAG = Pattern.compile(
            "(?i)<(/?)(blockquote|pre|code)\\b[^<>]*>|\\\\(begin|end)\\{(quote|quotation|verbatim|lstlisting)}");
    private static final Pattern OLD_DRAFT = Pattern.compile(
            "(?i)(?:#{1,6}\\h*)?(?:(?:以下为|引用|转引)?(?:旧稿|原稿|上一版草稿)|"
                    + "(?:previous|original|quoted|old)\\h+(?:draft|manuscript))\\h*[:：]?");
    private static final Pattern REPORT = Pattern.compile(
            "(?m)^\\h*(?:#{1,6}\\h*)?(?:中文研究报告|研究报告|修订说明|待核事项)\\h*(?:[:：]|$)");
    private static final Pattern SAMPLE = Pattern.compile("(?i)\\b(?:English\\h+title|Complete\\h+English\\h+manuscript)\\b");

    private final Notebook owner;
    private final Paper paper;
    private final ResearchRun run;
    private final byte[] sourceDigest;
    private final String reply;

    private StudioProposal(Notebook notebook, Paper paper, ResearchRun run, String reply) {
        owner = Objects.requireNonNull(notebook);
        this.paper = Objects.requireNonNull(paper);
        this.run = run;
        sourceDigest = snapshot();
        this.reply = Objects.requireNonNullElse(reply, "");
    }

    // Bind the source before starting inference. Late responses cannot authorize a different manuscript.
    private StudioProposal(StudioProposal request, String result) {
        owner = request.owner;
        paper = request.paper;
        run = request.run;
        sourceDigest = request.sourceDigest;
        reply = Objects.requireNonNull(result);
    }

    StudioProposal withReply(String result) {
        return new StudioProposal(this, result);
    }

    // Paper describes paths, so restoring another valid copy can leave Paper.equals unchanged.
    // Reading may fail while a reply arrives. Keep the reply available but never bind it retroactively.
    private byte[] snapshot() {
        if (paper.versions().isEmpty()) return new byte[0];
        try {
            // Covers the maximum editable note even after escaping all characters as TeX.
            String source = owner.store().readVersion(paper.id(), paper.versions().getLast().number(), 32 * 1024 * 1024);
            return MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | SecurityException unavailable) {
            return null;
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static StudioProposal bind(Notebook notebook, Paper paper, ResearchRun run, String reply) {
        return new StudioProposal(notebook, paper, run, reply);
    }

    /** Only an unambiguous, complete pair of standalone marker lines can prefill the form. */
    String template() {
        // A malformed or quoted second candidate is ambiguous even when only one pair is well formed.
        if (MARKER.matcher(reply).results().limit(3).count() != 2) {
            return PLACEHOLDER + "\n";
        }
        var lines = reply.lines().toList();
        int start = lines.indexOf(OPEN);
        int end = lines.indexOf(CLOSE);
        if (start >= 0 && end >= start + 3 && !insideExample(lines.subList(0, start))) {
            var draft = parse(String.join("\n", lines.subList(start + 1, end)));
            if (draft != null && !draft.title().startsWith(">") && draft.body().lines()
                    .map(StudioProposal::strip).anyMatch(line -> !line.isEmpty() && !line.startsWith(">"))) {
                return draft.title() + "\n" + draft.body();
            }
        }
        return PLACEHOLDER + "\n";
    }

    // Reports may contain examples. A closing fence has to match its opener and be at least as long.
    private static boolean insideExample(List<String> before) {
        String open = null;
        var wrappers = new ArrayDeque<String>();
        String previous = "";
        for (String raw : before) {
            String line = strip(raw);
            if (!line.isEmpty()) previous = line;
            var fence = FENCE.matcher(line);
            if (fence.lookingAt()) {
                String mark = fence.group(1);
                if (open == null) open = mark;
                else if (mark.startsWith(open) && fence.end() == line.length()) open = null;
                continue;
            }
            if (open != null) continue;
            var tags = QUOTE_TAG.matcher(line);
            while (tags.find()) {
                boolean html = tags.group(2) != null;
                String kind = html ? tags.group(2) : tags.group(4);
                boolean close = html ? !tags.group(1).isEmpty() : tags.group(3).equalsIgnoreCase("end");
                if (!close) wrappers.push(kind);
                else if (kind.equalsIgnoreCase(wrappers.peek())) wrappers.pop();
            }
        }
        return open != null || !wrappers.isEmpty() || OLD_DRAFT.matcher(previous).matches()
                || !before.isEmpty() && strip(before.getLast()).startsWith(">");
    }

    /** Archive only the text approved by the player. Saving never dispatches or settles research. */
    Paper save(Notebook notebook, String form) throws IOException {
        if (owner != notebook || run == null || !paper.id().equals(run.id())) {
            throw new IOException("提案与当前论文集合或研究任务不符，请重新核对。");
        }
        var draft = parse(form);
        String report = strip(normalize(reply));
        if (draft == null || draft.equals(parse(report)) || draft.body().equals(report)) {
            throw new IOException("请填写英文标题和正文，勿将整份研究报告或提示文字存为稿件。");
        }
        synchronized (owner) {
            if (!run.equals(owner.run(paper.id()).orElse(null)) || !paper.equals(owner.store().open(paper.id()))) {
                throw new IOException("研究记录或稿件已有更新，请先核对最新版。");
            }
            // Recheck both artifacts of the reviewed edition. A replacement can keep the same
            // path and still change the manuscript or its preview.
            if (!paper.versions().isEmpty()) {
                var base = paper.versions().getLast();
                if (sourceDigest == null || !MessageDigest.isEqual(sourceDigest, snapshot())
                        || owner.draft(paper.id()).isEmpty()
                        || !base.pdf().equals(owner.store().pdf(paper.id(), base.number()))) {
                    throw new IOException("原稿或存档预览已变化，请核对当前版本。");
                }
            }
            return owner.saveDraft(paper.id(), paper.versions().size(), draft.title(), draft.body());
        }
    }

    private static Notebook.Draft parse(String form) {
        if (form == null || form.contains(PLACEHOLDER) || MARKER.matcher(form).find()
                || CONTROL.matcher(form).find()) return null;
        String text = normalize(form);
        int split = text.indexOf('\n');
        if (split < 1) return null;
        String title = strip(text.substring(0, split));
        String body = strip(text.substring(split + 1));
        // The model may echo the sample lines from ResearchPrompt instead of replacing them.
        if (SAMPLE.matcher(title).find() || SAMPLE.matcher(body).find()
                || FENCE.matcher(text).find() || body.endsWith("```") || REPORT.matcher(text).find()) return null;
        // Reject blank and non-Latin prose without excluding equations or original-language citations.
        if (!LATIN.matcher(title).find() || !LATIN.matcher(body).find()) return null;
        return new Notebook.Draft(title, body);
    }

    // Copied reports and quotations may include non-breaking spaces. Keep spacing inside the manuscript.
    private static String strip(String text) {
        int start = 0, end = text.length();
        while (start < end && space(text.charAt(start))) start++;
        while (end > start && space(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static boolean space(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static String normalize(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }
}
