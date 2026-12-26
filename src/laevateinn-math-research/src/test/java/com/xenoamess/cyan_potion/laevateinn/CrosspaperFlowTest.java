package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CrosspaperFlowTest {
    @TempDir Path root;

    @Test
    void sharingTheSearchScopeIsExplicitAndLastsForOneQueryOnly() throws Exception {
        Path home = Files.isDirectory(Path.of("math_research_public")) ? Path.of("") : Path.of("src/laevateinn-math-research");
        Path profile = root.resolve("profile");
        Path collection = root.resolve("papers");
        var notebook = new Notebook(home, profile, collection);
        String paths = notebook.start(notebook.topics().add("Paths", "Count path endpoints.").id(), "stable").id();
        String trees = notebook.start(notebook.topics().add("Trees", "Count tree leaves.").id(), "stable").id();
        notebook.saveDraft(paths, 0, "Paths", "Lemma 1. A nontrivial path has two leaves.");
        notebook.saveDraft(paths, 1, "Paths", "Theorem 1. A nontrivial path has two endpoints.");
        notebook.saveDraft(trees, 0, "Trees", "Theorem 1. Every nontrivial tree has two leaves or more.");
        var before = snapshot();

        String template = StudioAssistantActions.template("crosspaper", notebook, paths, 2, home, profile);
        String local = template.replace("词句=", "词句=TWO LEAVES").replace("类型=全文", "类型=定理");
        String result = StudioAssistantActions.save("crosspaper", notebook, paths, 2, home, profile, local);
        assertTrue(result.contains("已查 1 版，命中 0 处"), result);
        String shelf = local.replace("范围=本篇", "范围=书架").replace("版本=所选", "版本=全部");
        String expanded = StudioAssistantActions.save("crosspaper", notebook, paths, 2, home, profile, shelf);
        assertTrue(expanded.contains("已查 3 版，命中 2 处"), expanded);
        assertTrue(expanded.contains("Paths · 第 1 版 · 源码第"), expanded);
        assertTrue(expanded.contains("Trees · 第 1 版 · 源码第"), expanded);
        assertFalse(expanded.contains("Every nontrivial"));
        assertEquals(result, StudioAssistantActions.save("crosspaper", notebook, paths, 2, home, profile, local));
        assertEquals(before, snapshot());

        var reopened = new Notebook(home, profile, collection);
        assertEquals(template, StudioAssistantActions.template("crosspaper", reopened, trees, 1, home, profile));
        String current = StudioAssistantActions.save("crosspaper", reopened, trees, 1, home, profile, local);
        assertTrue(current.contains("Trees · 第 1 版"), current);
        assertFalse(current.contains("Paths"));
        String prior = StudioAssistantActions.save("crosspaper", reopened, trees, 1, home, profile,
                shelf.replace("范围=书架", "范围=" + paths).replace("版本=全部", "版本=旧版"));
        assertTrue(prior.contains("Paths · 第 1 版"), prior);
        assertFalse(prior.contains("Trees"));
        assertEquals(before, snapshot());
    }

    // Include local Git objects, working copies, versioned documents and the whole profile.
    private Map<Path, String> snapshot() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var files = new HashMap<Path, String>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.toList()) {
                files.put(root.relativize(path), Files.isDirectory(path) ? "dir"
                        : HexFormat.of().formatHex(digest.digest(Files.readAllBytes(path))));
            }
        }
        return files;
    }
}
