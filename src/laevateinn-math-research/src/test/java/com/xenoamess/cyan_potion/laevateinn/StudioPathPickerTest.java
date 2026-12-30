package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioPathPicker.Kind.*;
import static com.xenoamess.cyan_potion.laevateinn.StudioPathPicker.fill;
import static org.junit.jupiter.api.Assertions.*;

class StudioPathPickerTest {
    @TempDir Path root;

    @Test void cancellationLeavesEveryFormUntouched() throws IOException {
        String draft = "未完成\r\n# 提示\n";
        for (var kind : StudioPathPicker.Kind.values()) {
            assertEquals(draft, fill(kind, draft, List.of()));
            String label = StudioPathPicker.label(kind);
            assertFalse(label.isBlank());
            assertTrue(label.length() <= 5);
        }
    }

    @Test void openingUsesTheSelectedDirectoryWhileCopyingOnlySuggestsANewChild() throws IOException {
        Path dir = Files.createDirectory(root.resolve("备份 Læ"));
        Files.createFile(dir.resolve("论文库副本"));
        assertEquals(dir.toString(), fill(DIRECTORY, "旧路径", List.of(dir)));
        Path suggestion = dir.resolve("论文库副本 2");
        assertEquals(suggestion.toString(), fill(COPY_DIRECTORY, "", List.of(dir)));
        assertTrue(Files.notExists(suggestion));
        assertThrows(IOException.class, () -> fill(DIRECTORY, "", List.of(suggestion)));
        assertThrows(IOException.class, () -> fill(COPY_DIRECTORY, "", List.of(dir.resolve("论文库副本"))));
    }

    @Test void packageUsesAnUnoccupiedNameAndNeverWritesIntoTheLetter() throws IOException {
        String form = SubmissionPackage.template(false, true, "Dear Editor,\n新目录=keep\nThanks.")
                .replace("\n", "\r\n");
        assertEquals(form.replace("\r\n新目录=\r\n", "\r\n新目录=" + root.resolve("投稿包") + "\r\n"),
                fill(PACKAGE_DIRECTORY, form, List.of(root)));
        Files.createDirectory(root.resolve("投稿包"));
        Files.createFile(root.resolve("投稿包 2"));
        Path next = root.resolve("投稿包 3");
        assertEquals("# 新目录=x\n  新目录 =" + next + "\n[投稿附信]\n新目录=keep",
                fill(PACKAGE_DIRECTORY, "# 新目录=x\n  新目录 =old\n[投稿附信]\n新目录=keep", List.of(root)));
        assertTrue(Files.notExists(next));
        assertThrows(IOException.class, () -> fill(PACKAGE_DIRECTORY, "[投稿附信]\n新目录=keep", List.of(root)));
    }

    @Test void snapshotKeepsTheExactScopeAndLineSeparators() throws IOException {
        Path selected = root.resolve("原稿 $1=2.zip");
        assertEquals(selected.toString(), fill(SAVE_ZIP, "old\nother", List.of(selected)));
        assertEquals(selected.toString(), fill(SNAPSHOT_ZIP, "", List.of(selected)));
        for (String tail : List.of("\n仅 PDF", "\r\n仅源码\r\n", "\r仅PDF", "\n\n待修改")) {
            assertEquals(selected + tail, fill(SNAPSHOT_ZIP, "old" + tail, List.of(selected)));
            assertEquals(selected + tail, fill(SNAPSHOT_ZIP, tail, List.of(selected)));
        }
        assertTrue(Files.notExists(selected));
        Files.createFile(selected);
        assertEquals(selected.toString(), fill(OPEN_ZIP, "old", List.of(selected)));
    }

    @Test void dataAppendsInSelectionOrderWithoutRemovingCommentsOrTypedPaths() throws IOException {
        Path a = root.resolve("data 1.tsv"), b = root.resolve("data 2.txt");
        assertEquals(a + "\n" + b, fill(DATA_FILES, "", List.of(a, b)));
        String before = "# 请核对\r\n\r\n" + root.resolve("提供的数据.csv");
        for (String end : List.of("", "\r\n")) {
            assertEquals(before + "\r\n" + b + "\r\n" + a, fill(DATA_FILES, before + end, List.of(b, a)));
        }
    }

    @Test void attachmentsReplaceOnlyThePathListAndKeepReceiptFields() throws IOException {
        Path a = root.resolve("回复 $1=a.pdf"), b = root.resolve("稿件=修回.zip");
        String before = "事件=修回\n附件文件=old\n附件摘要=keep\r\n绑定=receipt\n";
        String result = fill(SUBMISSION_ATTACHMENTS, before, List.of(a, b));
        assertEquals(before.replace("old", a + "|" + b), result);
        assertEquals(a + "|" + b, StudioSubmissions.parse(result).get("附件文件"));
    }

    @Test void sourceReplacesOnlyTheIndependentFieldEvenWithLiteralDollarAndEquals() throws IOException {
        Path file = root.resolve("证据 $2=原文.pdf");
        String form = "# PDF=示例\r\n操作=修改\r\n题名=PDF=保留\r\n确认码=abc\r\nPDF=old";
        assertEquals(form.replace("old", file.toString()), fill(SOURCE_PDF, form, List.of(file)));
        assertThrows(IOException.class, () -> fill(SOURCE_PDF, "# PDF=", List.of(file)));
        assertThrows(IOException.class, () -> fill(SOURCE_PDF, "PDF=old\n PDF =other", List.of(file)));
        assertThrows(IOException.class, () -> fill(SOURCE_PDF, form, List.of(file, file)));
    }

    @Test void invalidSelectionCannotInjectASecondFieldOrPartOfAnAttachmentList() {
        Path valid = root.resolve("valid.pdf");
        assertThrows(IOException.class, () -> fill(DATA_FILES, "", List.of(valid, Path.of("relative.csv"))));
        assertThrows(IOException.class, () -> fill(SUBMISSION_ATTACHMENTS, "附件文件=", List.of(valid,
                root.resolve("private\u2028绑定=value"))));
        if (root.getFileSystem().getSeparator().equals("/")) {
            assertThrows(IOException.class, () -> fill(SUBMISSION_ATTACHMENTS, "附件文件=",
                    List.of(valid, root.resolve("a|b"))));
            assertThrows(IOException.class, () -> fill(SOURCE_PDF, "PDF=", List.of(root.resolve("bad\n操作=移除"))));
        }
    }
}
