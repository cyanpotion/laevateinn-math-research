package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Read-only view of one edition. Never retain a candidate excerpt or a diagnostic from disk. */
final class StudioAssistantUsage {
    private static final List<String> KEYS = List.of(
            "prior", "claims", "venues", "auditdesk", "refdesk", "leandesk", "texdesk", "lessonsdesk",
            "preprints", "letters", "ideas", "meetings", "crosspaper", "bibdesk", "sources", "revisiondesk");
    private static final long SCAN_BUDGET = TimeUnit.SECONDS.toNanos(15);

    private StudioAssistantUsage() { }

    static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        checkCancelled();
        long started = System.nanoTime();
        var versions = notebook.store().open(paperId).versions();
        if (edition < 1 || edition > versions.size() || versions.get(edition - 1).number() != edition) {
            throw new IOException("请先选择本篇已保存的稿件版本。");
        }
        boolean latest = edition == versions.size();
        boolean readOnly = latest && notebook.kind(paperId) != Notebook.Kind.NOTES;
        int available = 0;
        var rows = new StringBuilder();
        for (String key : KEYS) {
            checkCancelled();
            if (readOnly) break;
            String state;
            if (!latest) {
                state = reportText("历史版只读，请打开最新版");
            } else if (System.nanoTime() - started >= SCAN_BUDGET) {
                state = reportText("未检查，已到时限，请重试");
            } else {
                try {
                    String candidate = ReportText.canonical(() -> StudioAssistantActions.excerpt(
                            key, notebook, paperId, edition, gameHome, profile));
                    if (candidate.isBlank()) {
                        state = reportText("本版暂无可用摘录");
                    } else if (key.equals("sources") && SourceDesk.needsReview(candidate)) {
                        state = reportText("原件或登记状态待核，请查看资料档案");
                    } else {
                        state = reportText("可预览摘录");
                        available++;
                    }
                } catch (InterruptedIOException cancelled) {
                    throw cancelled;
                } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
                    state = reason(unavailable);
                }
            }
            rows.append('\n').append(reportText(StudioAssistantActions.title(key))).append(reportText("（")).append(key)
                    .append(reportText("）  ")).append(state);
        }
        checkCancelled();
        if (latest) {
            // The version list contains paths only. An in-place change can leave the entire list equal.
            try {
                notebook.store().readVersion(paperId, edition);
            } catch (IOException | SecurityException unavailable) {
                checkCancelled();
                return heading(edition, 0) + reportText("\n归档原稿无法核对，请检查本版文件后重新查看。");
            }
            checkCancelled();
            try {
                notebook.store().verifyArchivedPdf(paperId, edition);
            } catch (IOException | SecurityException unavailable) {
                checkCancelled();
                return heading(edition, 0) + reportText("\n归档 PDF 无法核对，请检查本版文件后重新查看。");
            }
            if (!versions.equals(notebook.store().open(paperId).versions())) {
                throw new IOException("扫描期间稿件版本已变更，请打开最新版重新查看。");
            }
            // Shelving can disable the desktop's excerpt action without changing the edition.
            if (readOnly || notebook.kind(paperId) != Notebook.Kind.NOTES) {
                checkCancelled();
                return heading(edition, 0) + reportText("\n本篇只读，可浏览助手报告。摘录仅限最新版可编辑研究笔记。");
            }
        }
        checkCancelled();
        return heading(edition, available) + rows;
    }

    private static String heading(int edition, int available) {
        return reportText("本篇研究助手  ·  第 ") + edition + reportText(" 版  ·  可预览 ") + available + " / " + KEYS.size()
                + reportText("\n本机只读，未发送。摘录不会自动选入讨论，可预览不代表研究完成或通过验收。");
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消检查研究助手。");
    }

    // Report a category only. Low-level exceptions may contain local paths or private form values.
    private static String reason(Exception failure) {
        String message = String.valueOf(failure.getMessage());
        if (message.contains("私人信息") || message.contains("凭据") || message.contains("隐私")) {
            return reportText("隐私检查未通过，请核对本机资料");
        }
        if (message.contains("损坏")) return reportText("资料读取或校验失败，请查看助手");
        if (message.contains("版本不符") || message.contains("与本版不符") || message.contains("失效")) {
            return reportText("记录与本版不符，请重新核对");
        }
        return reportText("资料读取或校验失败，请查看助手");
    }
}
