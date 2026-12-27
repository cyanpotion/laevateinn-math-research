package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseHistoryTest {
    // Synthetic format-1 journal for SANDBOX / paper / v3 / account.
    private static final String FILE = "8a45a3509bc93fc80d66b03aa0b0cefa1cd3f48f161c043ef3b7f90aa489f3d9.jsonl";
    private static final String BINDING = "90f3d7ccad0f9d5304c51df6c5093fd38032a84b13ea28ed7f0511d544442450";
    private static final String DIGEST = "ab".repeat(32);
    @TempDir Path profile;

    private String report() throws IOException {
        return ReleaseHistory.report(profile, "paper", 3, DIGEST, "account", Site.SANDBOX);
    }

    private Path checkpoint(Stage last) throws IOException {
        Path file = Files.createDirectories(profile.resolve("publications")).resolve(FILE);
        var lines = new StringBuilder();
        for (Stage stage : Stage.values()) {
            if (last == Stage.CREATE_REJECTED && stage != Stage.CREATING && stage != last) continue;
            boolean verified = stage == Stage.VERIFIED;
            lines.append(String.format(Locale.ROOT, """
                    {"format":1,"millis":1780000000000,"binding":"%s","stage":"%s","depositId":%d,"doi":"%s","conceptDoi":"%s"}
                    """, BINDING, stage, stage == Stage.CREATING || stage == Stage.CREATE_REJECTED ? 0 : 71,
                    verified ? "10.5072/zenodo.71" : "", verified ? "10.5072/zenodo.70" : ""));
            if (stage == last) break;
        }
        return Files.writeString(file, lines);
    }

    @Test
    void noProfileOrAccountDoesNotCreateAnyJournalDirectory() throws IOException {
        assertTrue(ReleaseHistory.report(profile, "paper", 3, DIGEST, "", Site.SANDBOX).contains("本地标识"));
        assertTrue(report().contains("未找到本版"));
        assertFalse(Files.exists(profile.resolve("publications")));
        var missing = profile.resolve("unopened");
        assertTrue(ReleaseHistory.report(missing, "paper", 3, DIGEST, "account", Site.SANDBOX).contains("未找到本版"));
        assertFalse(Files.exists(missing));
    }

    @Test
    void ambiguousOutcomesAndKnownDraftsHaveDifferentRecoveryGuidance() throws IOException {
        checkpoint(Stage.CREATING);
        assertTrue(report().contains("勿重复创建"));
        assertFalse(report().contains("编号 0"));
        checkpoint(Stage.DRAFT);
        assertTrue(report().contains("上传结果仍需确认"));
        checkpoint(Stage.UPLOADED);
        assertTrue(report().contains("已收到上传回执"));
        checkpoint(Stage.PUBLISHING);
        assertTrue(report().contains("勿重新发布"));
        checkpoint(Stage.PENDING);
        assertTrue(report().contains("等待公开记录"));
        assertFalse(report().contains("10.5072/"));
        assertFalse(report().contains("https://"));
    }

    @Test
    void verifiedReceiptIsClearlyHistoricalAndSpecificToSiteAndEdition() throws IOException {
        Path file = checkpoint(Stage.VERIFIED);
        String contents = Files.readString(file);
        var before = Files.getLastModifiedTime(file);
        String text = report();
        assertTrue(text.contains("沙盒"));
        assertTrue(text.contains("本次未联网复核"));
        assertTrue(text.contains("版本 DOI 10.5072/zenodo.71"));
        assertTrue(text.contains("系列 DOI 10.5072/zenodo.70"));
        assertTrue(text.contains("https://sandbox.zenodo.org/records/71"));
        assertTrue(ReleaseHistory.report(profile, "paper", 3, DIGEST, "account", Site.PRODUCTION).contains("未找到本版"));
        assertTrue(ReleaseHistory.report(profile, "paper", 4, DIGEST, "account", Site.SANDBOX).contains("未找到本版"));
        assertEquals(contents, Files.readString(file));
        assertEquals(before, Files.getLastModifiedTime(file));
        try (var files = Files.list(file.getParent())) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void onlyProductionVerificationDescribesAPublicPreprint() throws IOException {
        String production = "673dfe3f29c45b26729694f0d10a248833b893a65f8a3ddbf04a3c4b241e4b40.jsonl";
        String binding = "1dc4ad285f43ba3d4bd09f1f325965126376d6d205028503f9bc2f5aef5a995f";
        for (Stage stage : Stage.values()) {
            Path sandbox = checkpoint(stage);
            Files.writeString(sandbox.resolveSibling(production), Files.readString(sandbox)
                    .replace(BINDING, binding).replace("10.5072/", "10.5281/"));
            String text = ReleaseHistory.report(profile, "paper", 3, DIGEST, "account", Site.PRODUCTION);
            assertEquals(stage == Stage.VERIFIED, text.contains("正式站公开预印本记录"));
            boolean unresolved = stage != Stage.VERIFIED && stage != Stage.CREATE_REJECTED;
            assertEquals(unresolved, text.contains("待复核"));
            assertEquals(unresolved, text.contains("只读恢复"));
            if (stage == Stage.CREATE_REJECTED) {
                assertTrue(text.contains("拒绝创建草稿") && text.contains("仅最新版"));
                assertFalse(text.contains("编号 0"));
            }
            assertFalse(report().contains("正式站公开预印本记录"));
            if (stage == Stage.DRAFT) assertTrue(text.contains("远端草稿"));
        }
        checkpoint(Stage.VERIFIED);
        assertTrue(report().contains("不计入正式预印本"));
    }

    @Test
    void conflictsOrTornCheckpointsNeverImplyNoAttemptOrDisclosePrivateData() throws IOException {
        Path file = checkpoint(Stage.VERIFIED);
        String secret = "private-test-id";
        String wrongAccount = ReleaseHistory.report(profile, "paper", 3, DIGEST, secret, Site.SANDBOX);
        String wrongPdf = ReleaseHistory.report(profile, "paper", 3, "ac".repeat(32), "account", Site.SANDBOX);
        Files.writeString(file, secret);
        for (String text : new String[]{wrongAccount, wrongPdf, report()}) {
            assertTrue(text.contains("无法核对发布记录"));
            assertFalse(text.contains("未找到本版"));
            assertFalse(text.contains("10.5072/"));
            assertFalse(text.contains(secret));
            assertFalse(text.contains(profile.toString()));
        }
        assertEquals(secret, Files.readString(file));
    }
}
