package com.xenoamess.cyan_potion.laevateinn.preprints;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.util.regex.Pattern;

/** Literal comparison with an archived plain-text note, never with another edition or a live editor. */
final class DraftComparison {
    private static final Pattern START = Pattern.compile(
            "(?im)^(?:(?:#{1,6}\\h+)?abstract(?:\\h*:\\h*|\\h*$)|(\\\\begin\\{abstract})\\h*$)");
    private static final Pattern END = Pattern.compile(
            "(?im)^(?:(\\\\end\\{abstract})\\h*$|#{1,6}\\h+|key\\h*words\\h*:|(?:1\\.?\\h+)?introduction\\h*$)");
    private static final Pattern SPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private DraftComparison() { }

    static String report(Notebook.Draft draft, ReleaseMetadata fields) {
        if (fields.title().isEmpty() && fields.abstractText().isEmpty()) return "";
        String excerpt = fields.abstractText().isEmpty() ? "" : abstractOf(draft.body());
        return reportText("与本版笔记逐字对照（合并空白） · 题名") + compare(fields.title(), draft.title())
                + reportText(" · 摘要") + compare(fields.abstractText(), excerpt) + reportText("。请人工核对正式稿全文。\n");
    }

    private static String compare(String field, String archived) {
        if (field.isEmpty()) return reportText("待填写");
        String source = compact(archived);
        if (source.isEmpty()) return reportText("需人工定位");
        return compact(field).equals(source) ? reportText("相符") : reportText("有差异");
    }

    private static String compact(String text) {
        return SPACE.matcher(text).replaceAll(" ").strip();
    }

    // Require a single explicit block with an identifiable end. Never infer it from the first paragraph.
    private static String abstractOf(String body) {
        var opening = START.matcher(body);
        if (!opening.find()) return "";
        boolean tex = opening.group(1) != null;
        int from = opening.end();
        if (opening.find()) return "";
        var closing = END.matcher(body);
        if (!closing.find(from) || tex != (closing.group(1) != null)) return "";
        int to = closing.start();
        if (body.indexOf("```", 0, to) >= 0 || body.indexOf("~~~", 0, to) >= 0) return "";
        return body.substring(from, to);
    }
}
