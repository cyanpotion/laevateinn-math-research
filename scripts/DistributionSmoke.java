import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.toolcheck.DistributionTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Offline integration check. Run from a verified distribution with an isolated scratch directory. */
class DistributionSmoke {
    public static void main(String[] args) throws Exception {
        var root = Path.of("runtime").toAbsolutePath();
        var git = Path.of(DistributionTools.git());
        if (!git.startsWith(root) || !root.resolve("texlive").toString().equals(DistributionTools.texHome()))
            throw new AssertionError("Missing distribution runtime");
        var work = Files.createTempDirectory("paper-git-");
        Files.writeString(work.resolve("paper.txt"), "A test note");
        for (String command : List.of("init --template= -q", "add paper.txt",
                "-c user.name=Test -c user.email=test@localhost.invalid commit -q -m Test", "log -1 --oneline")) {
            var process = new ProcessBuilder(git.toString()).directory(work.toFile()).inheritIO();
            process.command().addAll(Arrays.asList(command.split(" ")));
            process.environment().putAll(Map.of("HOME", work.toString(), "GIT_CONFIG_NOSYSTEM", "1",
                    "GIT_CONFIG_GLOBAL", work.resolve("empty").toString()));
            if (process.start().waitFor() != 0) throw new AssertionError(command);
        }
        String title = "An elementary identity";
        String body = "# Proof\nFor any real number $x \\in \\mathbb{R}$, expand both sides.\n$$ (1+x)^2=1+2x+x^2. $$\n";
        var result = TexCompiler.compile(title, body, ArticleSource.write(title, body));
        System.out.println(result.log().substring(0, Math.min(150, result.log().length())));
        if (result.pdf().length < 1000 || !result.log().contains("TeX-Live-pdflatex"))
            throw new AssertionError("Missing TeX Live output");
        System.out.println("Compiled PDF, bytes: " + result.pdf().length);
    }
}
