package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import java.util.regex.Pattern;

/** The paper's own native transcripts and per-request indexes, never a Codex home. */
public final class ProjectSessions {
    private static final String ROOT = "private/codex";
    public static final String RUNTIME = ".local/threads";
    public static final String SESSIONS = ROOT + "/sessions";
    public static final String REQUESTS = ROOT + "/requests";
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final String RESUMED = "(?:/resumed-" + UUID + ")?";
    private static final Pattern FOLDER = Pattern.compile(SESSIONS + "(?:/\\d{4}(?:/\\d{2}(?:/\\d{2}" + RESUMED + ")?)?)?");
    private static final Pattern ROLLOUT = Pattern.compile(SESSIONS + "/\\d{4}/\\d{2}/\\d{2}" + RESUMED
            + "/rollout-\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}-" + UUID + "\\.jsonl");
    private static final Pattern INDEX = Pattern.compile(REQUESTS + "/" + UUID + "\\.json");

    private ProjectSessions() {}

    /** Reserve the subtree even when a case-insensitive filesystem has preserved a different spelling. */
    public static boolean underRoot(String relative) {
        return relative.equalsIgnoreCase(ROOT) || relative.regionMatches(true, 0, ROOT + "/", 0, ROOT.length() + 1);
    }

    /** Paths are slash-separated, relative to the paper directory, without a trailing slash. */
    public static boolean include(String relative, boolean directory) {
        if (directory) return relative.equals(ROOT) || relative.equals(REQUESTS) || FOLDER.matcher(relative).matches();
        return ROLLOUT.matcher(relative).matches() || INDEX.matcher(relative).matches();
    }
}
