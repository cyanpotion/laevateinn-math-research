package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ProjectSessionsTest {
    private static final String ID = "01983c43-f168-7bd6-8ed8-edfc77e312bf";
    private static final String DAY = "private/codex/sessions/2026/12/31/";
    private static final String NAME = "rollout-2026-12-31T23-32-41-" + ID + ".jsonl";

    @Test void onlyNativeFilesRequestIndexesAndTheirOwnParentFoldersAreIncluded() {
        for (String path : List.of("private/codex", "private/codex/requests", "private/codex/sessions",
                "private/codex/sessions/2026", "private/codex/sessions/2026/12", "private/codex/sessions/2026/12/31")) {
            assertTrue(ProjectSessions.underRoot(path), path);
            assertTrue(ProjectSessions.include(path, true), path);
            assertFalse(ProjectSessions.include(path, false), path);
        }
        assertTrue(ProjectSessions.include(DAY + "resumed-" + ID, true));
        for (String path : List.of(DAY + NAME, DAY + "resumed-" + ID + "/" + NAME,
                "private/codex/requests/" + ID + ".json")) {
            assertTrue(ProjectSessions.underRoot(path), path);
            assertTrue(ProjectSessions.include(path, false), path);
            assertFalse(ProjectSessions.include(path, true), path);
        }
    }

    @Test void rejectNoncanonicalNamesExtraFilesAndCodexHomes() {
        assertTrue(ProjectSessions.underRoot("Private/Codex/config.toml"));
        assertFalse(ProjectSessions.underRoot("private/codex-home/sessions"));
        for (String path : List.of("private/codex/auth.json", "private/codex/config.toml", "private/codex/.codex",
                "private/codex/requests/auth.json", "private/codex/requests/" + ID + ".json.tmp",
                "private/codex/sessions/" + NAME, "private/codex/sessions/../" + NAME,
                DAY + NAME + ".tmp", DAY + "history.jsonl", DAY + "rollout-2026-12-31T23-32-41-test.jsonl",
                DAY + "resumed-other/" + NAME, DAY + "resumed-" + ID + "/auth.json",
                DAY + "resumed-" + ID + "/resumed-" + ID + "/" + NAME,
                DAY + "nested/" + NAME, "private/workspace/" + DAY + NAME, "Private/Codex/requests/" + ID + ".json")) {
            assertFalse(ProjectSessions.include(path, false), path);
            assertFalse(ProjectSessions.include(path, true), path);
        }
    }
}
