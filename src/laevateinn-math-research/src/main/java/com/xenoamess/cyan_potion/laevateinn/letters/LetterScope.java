package com.xenoamess.cyan_potion.laevateinn.letters;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local reading aids. Numbers are lookup hints, never evidence that a statement follows. */
final class LetterScope {
    private static final Pattern RESULT = Pattern.compile(
            "(?i)\\b(theorem|lemma|proposition|claim|corollary)\\h+(\\d++(?:\\.\\d++)*+)(?!\\w|\\.\\d)");
    private static final Pattern HEADING = Pattern.compile("^[#*_\\h]*+" + RESULT.pattern());
    private static final Pattern CONTRIBUTION = Pattern.compile(
            "(?i)\\b(?:we|I|this (?:paper|work)|the manuscript)\\s+(?:also\\s+)?"
                    + "(?:prov(?:e|es|ed)|show(?:s|ed)?|establish(?:es|ed)?|characteriz(?:e|es|ed)|solve[sd]?)\\b");
    private static final Pattern CONDITION = Pattern.compile(
            "(?i)\\b(?:if|assuming|whenever|under|provided|subject to|suppose|at least|at most)\\b|[<>≤≥]");

    private LetterScope() {}

    // Only expose rule locations, never unchecked text from a modified rules package.
    static String guidance(String snapshot) {
        boolean checklist = false;
        int number = 0;
        var matches = new ArrayList<String>();
        for (var lines = snapshot.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (line.startsWith("--- ") && line.endsWith(" ---")) {
                checklist = line.equals("--- docs/paper_lessons_learned/paper_checklist.md ---");
                number = 0;
            } else if (checklist) {
                number++;
                if (line.contains("投稿信") || line.contains("投稿附信")) matches.add(Integer.toString(number));
            }
        }
        return matches.isEmpty() ? "" : reportText("\n投稿信相关要求见公共检查表第 ") + String.join(reportText("、"), matches) + reportText(" 行。");
    }

    private record Heading(int line, boolean conditional) {}

    // Exclude the quoted title, never every occurrence of a short title such as "AI".
    static String withoutQuotedTitle(String body, String title) {
        return title == null ? body : body.replace("“" + title + "”", "").replace("\"" + title + "\"", "");
    }

    static String report(String manuscript, String letter, String title) {
        if (manuscript == null) return reportText("\n本版没有英文笔记正文，请打开原稿手动比对各句贡献和前提。");
        letter = withoutQuotedTitle(letter, title);
        var references = new HashSet<String>();
        var labels = RESULT.matcher(letter);
        while (labels.find()) references.add(labels.group(1).toLowerCase(Locale.ROOT) + labels.group(2));
        var statements = new HashMap<String, Heading>();
        int line = 0;
        for (var lines = manuscript.lines().iterator(); lines.hasNext();) {
            String text = lines.next();
            line++;
            var heading = HEADING.matcher(text);
            if (heading.find()) {
                // Repeated numbers in appendices or separate sections must not select an arbitrary statement.
                String key = heading.group(1).toLowerCase(Locale.ROOT) + heading.group(2);
                if (!references.contains(key)) continue;
                statements.merge(key, new Heading(line, CONDITION.matcher(text).find()), (a, b) -> new Heading(0, false));
            }
        }
        var result = new StringBuilder();
        var sentences = BreakIterator.getSentenceInstance(Locale.ENGLISH);
        int row = 0;
        for (var lines = letter.lines().iterator(); lines.hasNext();) {
            String text = lines.next();
            row++;
            sentences.setText(text);
            int sentence = 0;
            for (int start = sentences.first(), end = sentences.next(); end != BreakIterator.DONE;
                    start = end, end = sentences.next()) {
                sentence++;
                String part = text.substring(start, end);
                var reference = RESULT.matcher(part);
                boolean numbered = reference.find();
                if (!numbered && !CONTRIBUTION.matcher(part).find()) continue;
                result.append(reportText("\n附信第 ")).append(row).append(reportText(" 行第 ")).append(sentence).append(reportText(" 句"));
                if (!numbered) {
                    result.append(reportText("，请定位原稿中对应的结论及条件。"));
                    continue;
                }
                var heading = statements.get(reference.group(1).toLowerCase(Locale.ROOT) + reference.group(2));
                if (reference.find() || heading == null || heading.line() == 0) {
                    result.append(reportText("，未能按编号唯一定位，请逐条对照原稿。"));
                    continue;
                }
                result.append(reportText("，请对照正文第 ")).append(heading.line()).append(reportText(" 行。"));
                if (heading.conditional() && !CONDITION.matcher(part).find()) {
                    result.append(reportText("标题行含条件标记，本句未识别到，请检查是否漏写前提。"));
                }
            }
        }
        if (result.isEmpty()) return reportText("\n未识别出常见的英文贡献句，请手动定位结论和必要条件。");
        return reportText("\n贡献句定位仅按英文措辞与编号初筛。附信从首行英文计，按行分句，换行处请合读。") + result;
    }
}
