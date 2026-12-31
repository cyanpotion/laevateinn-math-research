package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.LessonSubmission.Anchor;
import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Rebuilt from the bound archive. Only coordinates and already verified comparisons leave this index. */
final class LessonsStageLocations {
    private static final Pattern LETTER = Pattern.compile("[A-Za-z]");
    private static final Pattern BIBLIOGRAPHY = Pattern.compile("(?i)#+\\h*(?:References|Bibliography|参考文献)\\h*:?\\h*");
    private final Map<String, Anchor> paragraphs = new LinkedHashMap<>();
    private final List<LessonRevision> revisions;

    LessonsStageLocations(int edition, String body, List<LessonRevision> revisions) {
        this.revisions = revisions;
        var lines = OptimizeStageProposal.mainText(body).lines().toList();
        int section = 0, paragraph = 0;
        for (int next = 0; next < lines.size();) {
            int start = next;
            String line = lines.get(next++).stripLeading();
            if (line.isBlank()) continue;
            if (line.startsWith("#")) {
                if (BIBLIOGRAPHY.matcher(line).matches()) break;
                section++;
                paragraph = 0;
                continue;
            }
            while (next < lines.size() && !lines.get(next).isBlank()
                    && !lines.get(next).stripLeading().startsWith("#")) next++;
            // Keep the original ordinal even if this paragraph cannot be offered.
            paragraph++;
            var span = lines.subList(start, next);
            if (!span.stream().allMatch(LessonSubmission::singleLine)) continue;
            String quote = span.stream().map(String::strip).collect(Collectors.joining(" "));
            if (!LETTER.matcher(quote).find() || Lesson.privateField(quote)) continue;
            try {
                OutboundMaterial.check(String.join("\n", span), true);
                if (span.size() > 1) OutboundMaterial.check(ReviewStage.withoutWhitespace(quote), true);
            } catch (IOException privateMaterial) {
                continue;
            }
            String code = "【V" + edition + "-S" + section + "-P" + paragraph + "】";
            paragraphs.put(code, new Anchor(0, start + 1, next, quote));
        }
    }

    private static String code(LessonRevision item) {
        return "【V" + item.before().edition() + "-V" + item.after().edition() + "】";
    }

    String material() {
        var text = new StringBuilder();
        if (!paragraphs.isEmpty()) {
            text.append("\n本版正文段落定位码和对应行号（含空行，从正文首行算起）");
            paragraphs.forEach((code, anchor) -> text.append('\n').append(code).append(" 第")
                    .append(anchor.lines("至")).append("行"));
        }
        if (!revisions.isEmpty()) {
            text.append("\n第 3 步修订对照。旧摘句已不见于修订后正文及本版正文。");
            for (var item : revisions) text.append("\n修订定位码 ").append(code(item)).append(item.material());
        }
        return text.toString();
    }

    Anchor resolve(String code) {
        var paragraph = paragraphs.get(code);
        if (paragraph != null) return paragraph;
        var matches = revisions.stream().filter(item -> code(item).equals(code)).toList();
        return matches.size() == 1 ? matches.getFirst().before() : null;
    }
}
