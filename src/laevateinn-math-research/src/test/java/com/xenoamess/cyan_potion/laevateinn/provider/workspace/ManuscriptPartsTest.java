package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ManuscriptPartsTest {
    @Test void unfinishedOrPrivatePartsNeverReplaceTheSavedRootAndCanBeRepaired(@TempDir Path root)
            throws Exception {
        try (var work = PaperWorkspace.initialize(root, "Write.", "", () -> true,
                command -> fail("No shell required"), () -> {})) {
            String template = "\\input{section}\n\\include{proof.tex}\n";
            work.restoreManuscript(template);
            Path part = Files.writeString(root.resolve("manuscript/section.tex"), "\\section{Statement}\nA claim.");
            assertEquals(template, work.manuscript().orElseThrow());
            Path proof = Files.writeString(root.resolve("manuscript/proof.tex"), "private@example.invalid");
            assertEquals(template, work.manuscript().orElseThrow());
            assertThrows(IOException.class, () -> ArticleSource.write("A claim", template));
            Files.writeString(proof, "\\section{Proof}\nBy expansion, $(x+1)^2=x^2+2x+1$.");
            String snapshot = work.manuscript().orElseThrow();
            assertEquals("# Statement\nA claim.\n# Proof\nBy expansion, $(x+1)^2=x^2+2x+1$.\n", snapshot);
            assertEquals(template, Files.readString(root.resolve("manuscript/main.tex")));
            String source = ArticleSource.write("A claim", snapshot);
            Files.delete(part);
            Files.delete(proof);
            assertEquals(snapshot, ArticleSource.read(source).orElseThrow().body());
            if (TexCompiler.available()) {
                assertTrue(TexCompiler.compile("A claim", snapshot, source).log().contains("exitCode=0"));
            }
        }
    }
}
