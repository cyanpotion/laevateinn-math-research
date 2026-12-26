package com.xenoamess.cyan_potion.laevateinn.meetings;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class MeetingDeskTest {
    private static final Path HOME = Path.of(".");
    private static final String ID = "book-A";
    @TempDir Path root;
    private Path profile;
    private Notebook notebook;

    @BeforeEach void desk() throws Exception {
        profile = Files.createDirectories(root.resolve("会议记录 Lævateinn"));
        notebook = new Notebook(HOME, profile, root.resolve("shelf"));
        fixture(ID, 1);
        fixture("book-B", 1);
    }

    private Path paper(String id) { return root.resolve("shelf/paper-" + id); }

    // Build a synthetic archived shelf, with no Git, TeX or model subprocess.
    private void fixture(String id, int editions) throws Exception {
        var records = new java.util.ArrayList<String>();
        for (int version = 1; version <= editions; version++) {
            byte[] bytes = ("Statement A. Version " + version).getBytes(UTF_8);
            Path dir = Files.createDirectories(paper(id).resolve("editions/v00" + version));
            Files.write(dir.resolve("main.tex"), bytes);
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            records.add("{\"number\":" + version + ",\"created\":\"time\",\"sourceSha256\":\"" + hash + "\"}");
        }
        Files.writeString(paper(id).resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"anonymous draft","versions":[%s]}
                """.formatted(id, String.join(",", records)));
    }

    private String report() throws IOException { return MeetingDesk.report(notebook, ID, 1, HOME, profile); }
    private String edit() throws IOException { return MeetingDesk.template(notebook, ID, 1, HOME, profile); }
    private String save(String form) throws IOException {
        return MeetingDesk.save(notebook, ID, 1, HOME, profile, form);
    }

    private String open() throws IOException {
        return edit().replace("议题=", "议题=两条最长路径总有公共边").replace("条件=", "条件=无向树")
                .replace("位置=", "位置=第 3 页引理 2");
    }

    private String note(String stance, String text) throws IOException {
        return edit().replace("立场=待核", "立场=" + stance).replace("批注=", "批注=" + text)
                .replace("复核=", "复核=验算路径长度");
    }

    @Test void notesStaySeparateUntilAllSeatsReplyAndSurviveRestart() throws Exception {
        assertTrue(report().contains("新建"));
        assertFalse(Files.exists(profile.resolve("meetings")));
        String form = open();
        assertTrue(save(form).contains("第 1 轮缺少研究者、怀疑者"));
        assertThrows(IOException.class, () -> save(form));
        assertFalse(save(note("支持", "交点在中心")).contains("交点在中心"));
        notebook = new Notebook(HOME, profile, root.resolve("shelf"));
        assertFalse(report().contains("交点在中心"));
        assertFalse(edit().contains("交点在中心"));
        assertThrows(IOException.class, () -> save(edit().replace("回看=", "回看=1/1")));
        assertTrue(edit().contains("发言=怀疑者"));
        assertThrows(IOException.class, () -> save(note("反对", "重复席位").replace("发言=怀疑者", "发言=研究者")));
        String result = save(note("反例", "四叶星有两条边不交的最长路径"));
        assertTrue(result.contains("仍有异议"));
        assertTrue(result.contains("交点在中心"));
        assertTrue(result.contains("四叶星"));
        assertTrue(result.contains("验算路径长度"));
        assertTrue(result.contains("人工批注"));
        assertTrue(result.contains("第 3 页引理 2"));
        assertTrue(edit().contains("第 2 轮"));
        String next = save(note("支持", "新一轮待补"));
        assertTrue(next.contains("四叶星"));
        assertFalse(next.contains("新一轮待补"));
        String agreement = save(note("支持", "认为需要额外条件"));
        assertTrue(agreement.contains("意见一致，仍需核对证明"));
        assertTrue(agreement.contains("早期反例待核"));
        assertTrue(edit().contains("操作=归档"));
        assertTrue(save(edit().replace("复核=", "复核=改成共点后另议")).contains("已归档"));
        assertTrue(save(open().replace("公共边", "公共点")).contains("议题 2"));
        assertTrue(report().contains("改成共点后另议"));
        var previous = edit();
        assertTrue(save(previous.replace("回看=", "回看=1/1")).contains("交点在中心"));
        assertEquals(previous, edit());
        assertFalse(Files.exists(paper(ID).resolve("research")));
        assertEquals("Statement A. Version 1", notebook.store().readVersion(ID, 1));
    }

    @Test void archiveWithMissingOpinionsNeverCountsAsAgreement() throws IOException {
        save(open().replace("研究者、怀疑者", "审稿人、形式化专家、怀疑者"));
        String result = save(note("待核", "需要缺失的原文"));
        assertTrue(result.contains("第 1 轮缺少形式化专家、怀疑者"));
        String archive = save(edit().replace("操作=批注", "操作=归档").replace("复核=", "复核=保留异议"));
        assertTrue(archive.contains("保留异议"));
        assertTrue(archive.contains("第 1 轮缺少形式化专家、怀疑者"));
        assertFalse(archive.contains("意见一致"));
    }

    @Test void bindingRejectsCrossVersionCrossPaperAndChangedSource() throws Exception {
        String form = open();
        assertThrows(IOException.class, () -> MeetingDesk.save(notebook, ID, 2, HOME, profile, form));
        assertThrows(IOException.class, () -> MeetingDesk.save(notebook, "book-B", 1, HOME, profile, form));
        save(form);
        String old = note("待核", "旧版批注");
        fixture(ID, 2);
        assertThrows(IOException.class, () -> save(old));
        assertThrows(IOException.class, this::edit);
        assertTrue(report().contains("最长路径"));
        assertFalse(MeetingDesk.report(notebook, ID, 2, HOME, profile).contains("最长路径"));
        assertTrue(MeetingDesk.report(notebook, ID, 0, HOME, profile).contains("先保存"));
        Files.writeString(paper(ID).resolve("editions/v001/main.tex"), "tampered");
        var failure = assertThrows(IOException.class, this::report);
        assertFalse(failure.getMessage().contains(root.toString()));
    }

    @Test void invalidSeatListsPrivateInputsAndMissingRulesAreRejected() throws IOException {
        for (String invalid : new String[]{"研究者", "研究者、研究者", "研究者、主持人"}) {
            assertThrows(IOException.class, () -> save(open().replace("研究者、怀疑者", invalid)));
        }
        for (String value : new String[]{"D:\\personal\\book.tex", "/home/player/paper", "author@example.invalid",
                "API_KEY=example", "凭据", "x".repeat(401)}) {
            assertThrows(IOException.class, () -> save(open().replace("第 3 页引理 2", value)));
        }
        assertThrows(IOException.class, () -> save(open() + "\n议题=重复"));
        assertThrows(IOException.class, () -> MeetingDesk.save(notebook, ID, 1, root, profile, open()));
        assertFalse(Files.exists(profile.resolve("meetings")));
    }

    @Test void malformedLocalArchiveNeverBecomesAnEmptyDiscussion() throws Exception {
        save(open());
        try (var files = Files.list(profile.resolve("meetings"))) {
            var file = files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow();
            Files.writeString(file, "NOT JSON");
            assertThrows(IOException.class, this::report);
            assertThrows(IOException.class, this::edit);
            assertEquals("NOT JSON", Files.readString(file));
        }
    }
}
