package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class ProofActivityTest {
    @Test void publishesOnlyAppliedChangesAndNeverClaimsVerification(@TempDir Path root) throws Exception {
        var log = new ArrayList<String>();
        try (var work = PaperWorkspace.initialize(root, "private", "", () -> true, cmd -> {
            assertTrue(log.getLast().contains("Lean 试编中"));
            return "exit=1\nprivate diagnostic";
        }, () -> {})) {
            work.onProofActivity(log::add);
            var tools = work.tools(true, true);
            String patch = "*** Begin Patch\n*** Add File: lean/Solution.lean\n"
                    + "+theorem hidden : True := by trivial\n+public theorem other : True := by trivial\n*** End Patch";
            var args = JsonNodeFactory.instance.objectNode().put("patch", patch);
            assertTrue(tools.call("first", "apply_patch_and_check", args).startsWith("patched\nexit=1"));
            assertTrue(log.getLast().contains("解答草稿 2 条声明"));
            assertTrue(tools.call("again", "apply_patch_and_check",
                    args.put("patch", patch.replace("\n+public theorem other : True := by trivial", "")))
                    .contains("未应用补丁"));
            assertTrue(log.getLast().contains("工具 2 已返回 · 上次写入解答草稿 2 条声明"));
            assertEquals(1, log.stream().filter(line -> line.contains("试编中")).count());
            var write = JsonNodeFactory.instance.objectNode().put("path", "lean/claims.json");
            tools.call("inventory", "write_file", write.put("content", "[{\"hidden\":[]},{}]"));
            assertTrue(log.getLast().contains("清单草稿 2 项"));
            tools.call("draft", "write_file", write.put("content", "[{\"hidden\":{}}"));
            assertTrue(log.getLast().endsWith("清单草稿"));
            assertFalse(log.stream().anyMatch(line -> line.matches(".*(private|hidden|other|核验通过).*")));
        }
    }

    @Test void brokenStatusConsumerCannotFailAToolOrTriggerAnotherPatch(@TempDir Path root) throws Exception {
        try (var work = PaperWorkspace.initialize(root, "", "", () -> true, cmd -> fail(), () -> {})) {
            work.onProofActivity(line -> { throw new IllegalStateException(); });
            var tools = work.tools(true, true);
            var write = JsonNodeFactory.instance.objectNode().put("path", "lean/claims.json").put("content", "[]");
            assertEquals("saved", tools.call("one", "write_file", write));
            assertEquals("[]", work.draft().claims());
        }
    }
}
