package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TrialHistoryTest {
    private static ObjectNode args() { return JsonNodeFactory.instance.objectNode(); }

    private static String call(ResearchTools tools, String name, ObjectNode fields) throws Exception {
        return tools.call(UUID.randomUUID().toString(), name, fields);
    }

    private static String trial(ResearchTools tools, String patch, int exit) throws Exception {
        String response = call(tools, "apply_patch_and_check", args().put("patch", patch));
        assertTrue(response.startsWith("patched\n"), response);
        String frame = response.substring("patched\n".length());
        var output = new StringBuilder();
        while (frame.startsWith("session_id=")) {
            int newline = frame.indexOf('\n');
            String session = frame.substring("session_id=".length(), newline);
            output.append(frame.substring(newline + 1));
            frame = call(tools, "write_stdin", args().put("session_id", session)
                    .put("chars", "").put("yield_time_ms", 1000));
        }
        assertTrue(frame.startsWith("exit=" + exit + "\n"), frame);
        return "exit=" + exit + "\n" + output + frame.substring(frame.indexOf('\n') + 1);
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void nextTurnCanReadTheFailedTrialSeparatelyFromItsSuccessfulCorrection(@TempDir Path home) throws Exception {
        var shelf = Files.createDirectory(home.resolve("researches"));
        var proxy = new NetworkProxy(Files.createDirectory(home.resolve("profile")));
        String paper = UUID.randomUUID().toString();
        var request = UUID.randomUUID();
        String archive = "history/commands/step-4/" + request + "/";
        String failed, corrected;
        try (var work = PaperWorkspace.author(home, shelf, paper, "v1", "trial", "v4.37.1", () -> true, proxy)) {
            work.commandHistory(4, request);
            var tools = work.tools(true, true);
            failed = trial(tools, """
                    *** Begin Patch
                    *** Add File: lean/Solution.lean
                    +#check missingTrialName
                    *** End Patch
                    """, 1);
            assertTrue(failed.contains("Solution.lean:1:") && failed.contains("missingTrialName"), failed);
            corrected = trial(tools, """
                    *** Begin Patch
                    *** Update File: lean/Solution.lean
                    @@
                    -#check missingTrialName
                    +#eval IO.println "corrected-trial"
                    *** End Patch
                    """, 0);
            assertEquals("exit=0\ncorrected-trial", corrected.strip());
        }
        try (var next = PaperWorkspace.author(home, shelf, paper, "v1", "review", "v4.37.1", () -> true, proxy)) {
            next.commandHistory(4, UUID.randomUUID());
            var tools = next.tools(true, true);
            var paths = call(tools, "list_files", args()).lines().filter(p -> p.startsWith(archive)).toList();
            assertEquals(2, paths.size(), paths.toString());
            var records = new HashSet<String>();
            for (String path : paths) {
                assertTrue(path.contains("apply_patch_and_check"), path);
                records.add(call(tools, "read_file", args().put("path", path)));
            }
            assertEquals(Set.of(failed, corrected), records);
        }
    }
}
