package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import java.util.regex.Pattern;

/** The first comment of a model-reviewed sheet is copied verbatim into the paper's Git evidence. */
record ReviewDecision(String reviewer, String coordinator, boolean complete,
                      String independentDigest, String coordinatorDigest) {
    private static final String PREFIX = "# @review-decision/";
    private static final String VERSION = PREFIX + "1 ";
    private static final Pattern REQUEST = Pattern.compile("auto-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    ReviewDecision {
        if (reviewer == null || coordinator == null || reviewer.equals(coordinator)
                || !REQUEST.matcher(reviewer).matches() || !REQUEST.matcher(coordinator).matches()
                || independentDigest == null || !DIGEST.matcher(independentDigest).matches()
                || coordinatorDigest == null || !DIGEST.matcher(coordinatorDigest).matches()) throw invalid();
    }

    String attach(String form) {
        var sheet = ReviewDesk.Sheet.read(form);
        if (!reviewer.equals(sheet.id()) || sheet.decision() != null) throw invalid();
        String header = VERSION + (complete ? "COMPLETE" : "INCOMPLETE") + " " + reviewer + " " + coordinator
                + " " + independentDigest + " " + coordinatorDigest;
        String normalized = form.replace("\r\n", "\n");
        return normalized.substring(0, normalized.length() - sheet.comments().length()) + header + "\n" + sheet.comments();
    }

    /** An absent marker preserves legacy handling. Damaged or duplicate metadata cannot change modes. */
    static ReviewDecision read(String comments) {
        if (!comments.contains(PREFIX)) return null;
        var markers = comments.lines().map(String::stripLeading).filter(line -> line.startsWith(PREFIX)).iterator();
        if (!markers.hasNext()) return null;
        String header = markers.next();
        if (!comments.startsWith(VERSION) || markers.hasNext()) throw invalid();
        String[] values = header.substring(VERSION.length()).split(" ", 6);
        if (values.length != 5) throw invalid();
        boolean complete = switch (values[0]) {
            case "COMPLETE" -> true;
            case "INCOMPLETE" -> false;
            default -> throw invalid();
        };
        return new ReviewDecision(values[1], values[2], complete, values[3], values[4]);
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("自动审稿的判断记录无效，请核对审稿与协调请求。");
    }

    @Override public String toString() { return "ReviewDecision[local]"; }
}
