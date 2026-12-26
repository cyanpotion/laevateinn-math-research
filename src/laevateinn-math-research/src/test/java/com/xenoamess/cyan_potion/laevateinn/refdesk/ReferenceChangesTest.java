package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Issue;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Report;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.scanText;
import static com.xenoamess.cyan_potion.laevateinn.refdesk.ReferenceChanges.report;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceChangesTest {
    @Test void comparesRepeatedOccurrencesByKeyWithTheirFirstDifferentPosition() throws IOException {
        var before = scanText("\\cite{Sensitive}\n\\cite{Sensitive}\n\\bibitem{Sensitive} A");
        var after = scanText("\\cite{Sensitive}\n text \\cite{Sensitive,Sensitive}\n\\bibitem{Sensitive} A");
        String text = report(before, after);
        assertTrue(text.contains("正文引用 2 → 3 次"));
        assertTrue(text.contains("第2行第7列 → 文件1 第2行第13列"));
        assertFalse(text.contains("书目定义"));
        assertFalse(text.contains("Sensitive"));
    }

    @Test void distinguishesDefinitionFromInclusionAndMatchesCaseExactly() throws IOException {
        var previous = scanText("\\nocite{Alpha}\\bibitem{Alpha} T");
        var current = scanText("\\cite{Alpha,alpha}\\bibitem{Alpha} T\\bibitem{Alpha} T");
        String text = report(previous, current);
        assertTrue(text.contains("键 1 · 正文引用 0 → 1"));
        assertTrue(text.contains("键 2 · 正文引用 0 → 1"));
        assertTrue(text.contains("键 1 · 仅列入书目 1 → 0"));
        assertTrue(text.contains("键 1 · 书目定义 1 → 2"));
        assertTrue(text.contains("缺少定义的引用或列入请求 0 → 1"));
        assertTrue(text.contains("重复定义涉及的条目 0 → 2"));
    }

    @Test void distinguishesMovedKeysFromChangedCommandsAndChangedText() throws IOException {
        var old = scanText("\\citep{x}\\bibitem{x} Intro");
        String moved = report(old, scanText("\n\\citep{x}\\bibitem{x} Intro"));
        assertTrue(moved.contains("正文引用 1 → 1"));
        assertTrue(moved.contains("第1行第8列 → 文件1 第2行第8列"));
        assertTrue(report(old, scanText("\\citet{x}\\bibitem{x} Intro")).contains("命令或条目类型不同"));
        String revised = report(old, scanText("\\citep{x}\\bibitem{x} Conclusion"));
        assertTrue(revised.contains("文件内容有变"));
        assertTrue(revised.contains("已识别的键、次数、位置及类型未见变化"));
        assertTrue(revised.contains("索引无法判断"));
        assertFalse(revised.contains("Conclusion"));
    }

    @Test void neverExposesDiagnosticsPathsOrCredentialsAndQualifiesPartialChanges() throws IOException {
        var pos = new Location("C:/private/draft.tex", 1, 2);
        var old = new Report(Map.of("secret", "secret"), List.of(),
                List.of(new Citation("private", "secret", pos, pos)), List.of(new Issue(pos, "secret")));
        String text = report(old, scanText(""));
        assertTrue(text.contains("未解析项 1 → 0"));
        assertTrue(text.contains("无法判定实际增删"));
        assertTrue(text.contains("正文引用 1 → 0"));
        assertFalse(text.contains("private"));
        assertFalse(text.contains("secret"));
        assertFalse(text.contains("draft.tex"));
        assertTrue(report(null, old).contains("没有可供比较"));
        assertTrue(report(old, null).contains("无法比较"));
    }

    @Test void limitsTheDisplayWhileCountingEveryDifference() throws IOException {
        var latex = new StringBuilder();
        for (int i = 0; i < 501; i++) latex.append("\\cite{test").append(i).append("}\n");
        String text = report(scanText(""), scanText(latex.toString()));
        assertTrue(text.contains("另有 489 项差异未列出"));
        assertTrue(text.length() < 1600);
    }

    @Test void aNewKeyOrShiftAloneIsNotAReordering() throws IOException {
        var previous = scanText("\\cite{A,B,A}");
        assertFalse(report(previous, scanText("\n\\cite{A,X,B,A}")).contains("正文引用顺序有变"));
        assertFalse(report(previous, scanText("\\cite{A,A,B,A}")).contains("正文引用顺序有变"));
        assertTrue(report(previous, scanText("\\cite{A,A,B}")).contains("正文引用顺序有变"));
    }
}
