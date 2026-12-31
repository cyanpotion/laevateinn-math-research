package com.xenoamess.cyan_potion.laevateinn.texbuild;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TexInstallationTest {
    // These files are only inventoried. No executable or package from this fixture may be run.
    private static void provision(TexInstallation installation) throws IOException {
        for (var file : List.of(installation.executable(), installation.format(), installation.fontMap())) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "synthetic");
        }
        assertTrue(installation.executable().toFile().setExecutable(true));
        for (String name : List.of("base/article.cls", "base/size11.clo", "amsmath/amsmath.sty",
                "amsfonts/amsfonts.sty", "amsfonts/amssymb.sty", "l3backend/l3backend-pdftex.def")) {
            var file = installation.tree().resolve("tex/latex/" + name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "synthetic");
        }
    }

    @Test void explicitRootMustBeLocalCompleteAndCannotBeSuppliedByPath(@TempDir Path dir) throws Exception {
        var root = dir.toRealPath().resolve("TeX Live/2026");
        var expected = TexInstallation.release(root);
        provision(expected);
        var env = Map.of("PATH", expected.executable().getParent().toString());
        assertEquals(expected, TexInstallation.discover(root.toString(), env).getFirst());
        for (String other : List.of(".", "2026", "//remote/share", root.resolve("../2026").toString(),
                expected.executable().toString(), root + "\n")) {
            assertFalse(TexInstallation.discover(other, env).contains(expected));
        }
        Files.delete(expected.fontMap());
        assertFalse(TexInstallation.discover(root.toString(), env).contains(expected));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void discoversIndependentWindowsInstallationsWithoutDuplicatingThePreferredOne(@TempDir Path dir) throws Exception {
        Path local = dir.toRealPath().resolve("Local");
        Path programs = dir.toRealPath().resolve("Programs");
        Path shared = dir.toRealPath().resolve("Shared");
        var env = Map.of("LOCALAPPDATA", local.toString(), "ProgramFiles", programs.toString(),
                "ProgramData", shared.toString(), "SystemRoot", "relative");
        var user = miktex(local.resolve("Programs/MiKTeX"), local.resolve("MiKTeX"));
        var global = miktex(programs.resolve("MiKTeX"), shared.resolve("MiKTeX"));
        provision(user);
        provision(global);
        var found = TexInstallation.discover(user.tree().toString(), env);
        assertEquals(user, found.getFirst());
        assertEquals(1, found.stream().filter(user::equals).count());
        assertTrue(found.contains(global));
        Files.delete(user.format());
        assertEquals(List.of(global), TexInstallation.discover(null, env));
    }

    private static TexInstallation miktex(Path tree, Path data) {
        return new TexInstallation(tree.resolve("miktex/bin/x64/pdflatex.exe"), tree,
                data.resolve("miktex/data/le/pdftex/pdflatex.fmt"), data.resolve("fonts/map/pdftex/pdftex.map"), true);
    }
}
