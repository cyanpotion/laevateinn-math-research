package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PublicationDeskTest {
    @TempDir Path home;

    @Test void deskNeverLabelsASandboxOrSeriesIdentifierAsAVerifiedProductionRecord() throws Exception {
        Path profile = home.resolve("player");
        Path folder = profile.resolve("publications");
        var notebook = new Notebook(home, profile);
        var pdf = PaperPdf.draft("Paths", "A synthetic note.");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));
        String id = notebook.importPdf(Files.write(home.resolve("note.pdf"), pdf)).id();
        var editor = PreprintDesk.template(notebook, id, 1, home, profile)
                .replace("站点=沙盒", "站点=正式站").replace("本机账号=", "本机账号=local-only");
        assertTrue(PreprintDesk.save(notebook, id, 1, home, profile, editor).startsWith("已保存"));
        var journal = new PublicationJournal(folder, "local-only", Site.PRODUCTION, id, "v1", digest);
        for (Stage stage : Stage.values()) {
            boolean verified = stage == Stage.VERIFIED;
            journal.checkpoint(new Receipt(Site.PRODUCTION, id, "v1", digest, stage, stage == Stage.CREATING ? 0 : 71,
                    verified ? "10.5281/zenodo.71" : "", verified ? "10.5281/zenodo.70" : ""));
        }
        String valid = PreprintDesk.report(notebook, id, 1, home, profile);
        assertTrue(valid.contains("正式站公开预印本记录") && valid.contains("版本 DOI 10.5281/zenodo.71"), valid);
        Path file;
        try (var files = Files.list(folder)) {
            file = files.findFirst().orElseThrow();
        }
        String original = Files.readString(file);
        for (String conflict : List.of(original.replace("10.5281/", "10.5072/"),
                original.replace("10.5281/zenodo.70", "10.5072/zenodo.70"),
                original.replace("zenodo.70", "zenodo.71"), original.replace("zenodo.70", "zenodo.0"))) {
            Files.writeString(file, conflict);
            String result = PreprintDesk.report(notebook, id, 1, home, profile);
            assertTrue(result.contains("无法核对发布记录"), result);
            assertFalse(result.contains("正式站公开预印本记录") || result.contains("版本 DOI"));
            assertEquals(conflict, Files.readString(file));
        }
    }
}
