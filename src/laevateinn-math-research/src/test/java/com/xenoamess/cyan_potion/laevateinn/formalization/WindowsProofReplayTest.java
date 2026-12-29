package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsVerifier.Phase;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsVerifier.Result;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.WindowsProofReplay.diagnostics;
import static org.junit.jupiter.api.Assertions.*;

class WindowsProofReplayTest {
    @Test void unlocatedFailuresGetGuidanceWithoutEchoingCommandOutput() throws IOException {
        var compile = NativeLeanCommands.isolatedStart().getLast();
        String raw = "private text C:\\hidden\\secret.lean token=example";
        var failed = new Result(1, raw, false, false, new byte[0], raw);
        String issue = diagnostics(compile, failed, Phase.OUTPUT);
        assertTrue(issue.contains("未取得可安全转交的源码定位"));
        assertFalse(issue.contains("private") || issue.contains("hidden") || issue.contains("example"));
        var warning = new Result(0, "", false, false, new byte[0], raw);
        assertTrue(diagnostics(compile, warning, Phase.OUTPUT).contains("标准错误流非空"));
        var rejected = new Result(0, "sorry", false, false, new byte[0], "");
        assertTrue(diagnostics(compile, rejected, Phase.OUTPUT).contains("错误或未完成标记"));
        assertTrue(diagnostics(compile, rejected, Phase.MODULE).contains("编译模块"));
    }

    @Test void aCompilerLocationCannotAuthorizeAnotherStreamOrAnExport() throws IOException {
        var compile = NativeLeanCommands.isolatedStart().getLast();
        String message = "Solution.lean:5:3: error: type mismatch";
        var partial = new Result(-1, "C:\\hidden\\" + message, true, true, new byte[0],
                "  unrelated stderr\n  token=example\n");
        String issue = diagnostics(compile, partial, Phase.OUTPUT);
        assertTrue(issue.contains("超时") && issue.contains("截断") && issue.endsWith(message));
        assertFalse(issue.contains("hidden") || issue.contains("unrelated") || issue.contains("example"));
        var export = new NativeLeanCommands.Invocation("exportSolution", List.of(), "Solution.ndjson");
        assertFalse(diagnostics(export, partial, Phase.OUTPUT).contains(message));
    }
}
